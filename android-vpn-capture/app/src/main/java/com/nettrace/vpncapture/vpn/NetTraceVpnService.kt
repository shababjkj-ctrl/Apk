package com.nettrace.vpncapture.vpn

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.core.app.NotificationCompat
import com.nettrace.vpncapture.MainActivity
import com.nettrace.vpncapture.R
import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.model.Direction
import com.nettrace.vpncapture.model.ProtocolType
import com.nettrace.vpncapture.model.RawPacketEvent
import com.nettrace.vpncapture.storage.CaptureStore
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

class NetTraceVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.nettrace.vpncapture.START"
        const val ACTION_STOP = "com.nettrace.vpncapture.STOP"
        const val EXTRA_FREEFIRE_ONLY = "extra_freefire_only"

        private const val VPN_ADDR = "10.8.0.2"
        private const val VPN_MTU = 1500
        private const val NOTIF_ID = 7071
        private const val CHANNEL_ID = "nettrace_vpn_channel"

        private val TARGET_PACKAGES = listOf(
            "com.dts.freefireth",
            "com.dts.freefiremax"
        )
    }

    private var tunInterface: ParcelFileDescriptor? = null
    private var tunOutput: FileOutputStream? = null
    private val tunWriteLock = Any()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var selector: Selector? = null

    private val captureQueue = Channel<RawPacketEvent>(
        capacity = 4096,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private data class UdpSession(
        val keyStr: String,
        val channel: DatagramChannel,
        val clientIpBytes: ByteArray,
        val clientPort: Int,
        val remoteIpBytes: ByteArray,
        val remoteIp: String,
        val remotePort: Int,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis()
    )

    private enum class TcpState { SYN_RECEIVED, ESTABLISHED, CLOSING }

    private data class TcpSession(
        val keyStr: String,
        val channel: SocketChannel,
        val clientIpBytes: ByteArray,
        val clientPort: Int,
        val remoteIpBytes: ByteArray,
        val remoteIp: String,
        val remotePort: Int,
        @Volatile var state: TcpState,
        @Volatile var mySeq: Long,
        @Volatile var clientSeq: Long,
        val pendingOut: ConcurrentLinkedQueue<ByteArray> = ConcurrentLinkedQueue(),
        @Volatile var lastActiveMs: Long = System.currentTimeMillis()
    )

    private val udpSessions = ConcurrentHashMap<String, UdpSession>()
    private val tcpSessions = ConcurrentHashMap<String, TcpSession>()
    private val pendingRegistrations = ConcurrentLinkedQueue<() -> Unit>()

    @Volatile
    private var running = false

    @Volatile
    private var lastTrafficMs = 0L

    @Volatile
    private var sawAnyGameTraffic = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }
        if (!running) {
            startVpn()
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    private fun startVpn() {
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        val builder = Builder()
            .setSession("NetTrace Free Fire Capture")
            .setMtu(VPN_MTU)
            .addAddress(VPN_ADDR, 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")
            .setBlocking(true)

        var added = 0
        for (pkg in TARGET_PACKAGES) {
            try {
                builder.addAllowedApplication(pkg)
                added++
            } catch (_: Exception) {
            }
        }
        if (added == 0) {
            CaptureStore.lastError.value = "Free Fire (com.dts.freefireth / com.dts.freefiremax) is not installed on this device."
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        CaptureStore.lastError.value = null

        tunInterface = builder.establish() ?: run {
            stopSelf()
            return
        }

        tunOutput = FileOutputStream(tunInterface!!.fileDescriptor)
        selector = Selector.open()
        running = true
        lastTrafficMs = System.currentTimeMillis()
        sawAnyGameTraffic = false
        CaptureStore.setVpnRunning(true)
        CaptureStore.startSession(applicationContext)

        // 1. Background async decoder worker (strictly decoupled from forwarding hot path)
        scope.launch(Dispatchers.Default) {
            for (ev in captureQueue) {
                if (!running) break
                val seq = CaptureStore.nextSeq()
                val decoded = ProtocolDecoder.decode(seq, ev)
                CaptureStore.addPacket(decoded)
            }
        }

        // 2. Non-blocking upstream NIO Selector loop (handles S2C TCP & UDP reads/connects)
        scope.launch {
            runSelectorLoop()
        }

        // 3. Dedicated TUN reader loop (handles C2S packets immediately)
        scope.launch {
            runTunReaderLoop()
        }

        // 4. Periodic idle NAT cleanup & strict auto-stop when user exits Free Fire
        scope.launch {
            var sawGameForeground = false
            var leftGameAtMs = 0L

            while (running) {
                delay(1200)
                val now = System.currentTimeMillis()
                cleanupIdleSessions()

                if (hasUsageStatsPermission()) {
                    val state = queryGameForegroundState()
                    if (state == GameFgState.IN_GAME) {
                        sawGameForeground = true
                        leftGameAtMs = 0L
                    } else if (state == GameFgState.LEFT_GAME && sawGameForeground) {
                        if (leftGameAtMs == 0L) {
                            leftGameAtMs = now
                        } else if (now - leftGameAtMs >= 1500L) {
                            stopVpn()
                            break
                        }
                    }
                } else if (sawAnyGameTraffic && (now - lastTrafficMs >= 12_000L)) {
                    // Fallback: if no real game packet for 12s, auto-stop capture
                    stopVpn()
                    break
                }
            }
        }
    }

    private fun runTunReaderLoop() {
        val fd = tunInterface?.fileDescriptor ?: return
        val input = FileInputStream(fd)
        val buffer = ByteArray(32768)

        while (running) {
            val len = try {
                input.read(buffer)
            } catch (_: Exception) {
                break
            }
            if (len <= 0) continue

            val parsed = IpPacketCodec.parse(buffer, len) ?: continue
            if (parsed.protocol == IpPacketCodec.PROTO_UDP) {
                handleC2SUdp(buffer, len, parsed)
            } else if (parsed.protocol == IpPacketCodec.PROTO_TCP) {
                handleC2STcp(buffer, len, parsed)
            }
        }
    }

    private fun handleC2SUdp(raw: ByteArray, rawLen: Int, pkt: IpPacketCodec.ParsedIpPacket) {
        val key = "${pkt.srcPort}->${pkt.dstIp}:${pkt.dstPort}"
        var session = udpSessions[key]

        if (session == null) {
            try {
                val ch = DatagramChannel.open()
                ch.configureBlocking(false)
                protect(ch.socket())
                ch.socket().receiveBufferSize = 524288
                ch.socket().sendBufferSize = 524288
                ch.connect(InetSocketAddress(pkt.dstIp, pkt.dstPort))

                session = UdpSession(
                    keyStr = key,
                    channel = ch,
                    clientIpBytes = pkt.srcIpBytes,
                    clientPort = pkt.srcPort,
                    remoteIpBytes = pkt.dstIpBytes,
                    remoteIp = pkt.dstIp,
                    remotePort = pkt.dstPort
                )
                udpSessions[key] = session
                pendingRegistrations.add {
                    try {
                        ch.register(selector, SelectionKey.OP_READ, session)
                    } catch (_: Exception) {
                        udpSessions.remove(key)
                    }
                }
                selector?.wakeup()
            } catch (_: Exception) {
                return
            }
        }

        session.lastActiveMs = System.currentTimeMillis()
        val payload = raw.copyOfRange(pkt.payloadOffset, pkt.payloadOffset + pkt.payloadLength)

        // Immediate forward first -> zero game lag
        if (payload.isNotEmpty()) {
            try {
                session.channel.write(ByteBuffer.wrap(payload))
            } catch (_: Exception) {
                closeUdpSession(session)
                return
            }
        }

        // Async capture snapshot
        if (payload.isNotEmpty() && running) {
            if (pkt.dstPort != 53 && pkt.srcPort != 53 && payload.size >= 16) {
                lastTrafficMs = System.currentTimeMillis()
                sawAnyGameTraffic = true
            }
            captureQueue.trySend(
                RawPacketEvent(
                    timestampMs = System.currentTimeMillis(),
                    protocol = ProtocolType.UDP,
                    direction = Direction.C2S,
                    srcIp = pkt.srcIp,
                    srcPort = pkt.srcPort,
                    dstIp = pkt.dstIp,
                    dstPort = pkt.dstPort,
                    ipPacket = raw.copyOf(rawLen),
                    payload = payload
                )
            )
        }
    }

    private fun handleC2STcp(raw: ByteArray, rawLen: Int, pkt: IpPacketCodec.ParsedIpPacket) {
        val key = "${pkt.srcPort}->${pkt.dstIp}:${pkt.dstPort}"
        val flags = pkt.tcpFlags

        if ((flags and IpPacketCodec.TCP_RST) != 0) {
            tcpSessions.remove(key)?.let { closeTcpSession(it) }
            return
        }

        if ((flags and IpPacketCodec.TCP_SYN) != 0 && (flags and IpPacketCodec.TCP_ACK) == 0) {
            // New TCP connection
            tcpSessions.remove(key)?.let { closeTcpSession(it) }
            try {
                val ch = SocketChannel.open()
                ch.configureBlocking(false)
                protect(ch.socket())
                ch.socket().tcpNoDelay = true
                ch.socket().receiveBufferSize = 262144
                ch.socket().sendBufferSize = 262144
                ch.connect(InetSocketAddress(pkt.dstIp, pkt.dstPort))

                val initSeq = (System.nanoTime() and 0x7FFFFFFFL)
                val session = TcpSession(
                    keyStr = key,
                    channel = ch,
                    clientIpBytes = pkt.srcIpBytes,
                    clientPort = pkt.srcPort,
                    remoteIpBytes = pkt.dstIpBytes,
                    remoteIp = pkt.dstIp,
                    remotePort = pkt.dstPort,
                    state = TcpState.SYN_RECEIVED,
                    mySeq = initSeq,
                    clientSeq = (pkt.tcpSeq + 1L) and 0xFFFFFFFFL
                )
                tcpSessions[key] = session
                pendingRegistrations.add {
                    try {
                        ch.register(selector, SelectionKey.OP_CONNECT, session)
                    } catch (_: Exception) {
                        closeTcpSession(session)
                    }
                }
                selector?.wakeup()
            } catch (_: Exception) {
                sendTcpReset(pkt)
            }
            return
        }

        val session = tcpSessions[key] ?: return
        session.lastActiveMs = System.currentTimeMillis()

        if (pkt.payloadLength > 0) {
            val payload = raw.copyOfRange(pkt.payloadOffset, pkt.payloadOffset + pkt.payloadLength)
            val expectedSeq = session.clientSeq
            if (pkt.tcpSeq == expectedSeq) {
                session.clientSeq = (pkt.tcpSeq + pkt.payloadLength.toLong()) and 0xFFFFFFFFL
                session.pendingOut.add(payload)
                requestTcpWrite(session)

                // ACK client immediately so TCP window stays wide open
                writeToTun(
                    IpPacketCodec.buildTcpPacket(
                        srcIp = session.remoteIpBytes,
                        srcPort = session.remotePort,
                        dstIp = session.clientIpBytes,
                        dstPort = session.clientPort,
                        seqNum = session.mySeq,
                        ackNum = session.clientSeq,
                        flags = IpPacketCodec.TCP_ACK
                    )
                )

                if (payload.size >= 40) {
                    lastTrafficMs = System.currentTimeMillis()
                    sawAnyGameTraffic = true
                }
                if (running) {
                    captureQueue.trySend(
                    RawPacketEvent(
                        timestampMs = System.currentTimeMillis(),
                        protocol = ProtocolType.TCP,
                        direction = Direction.C2S,
                        srcIp = pkt.srcIp,
                        srcPort = pkt.srcPort,
                        dstIp = pkt.dstIp,
                        dstPort = pkt.dstPort,
                        ipPacket = raw.copyOf(rawLen),
                        payload = payload
                    )
                )
                }
            } else {
                // Re-ACK expected seq on duplicate/out-of-order segment
                writeToTun(
                    IpPacketCodec.buildTcpPacket(
                        srcIp = session.remoteIpBytes,
                        srcPort = session.remotePort,
                        dstIp = session.clientIpBytes,
                        dstPort = session.clientPort,
                        seqNum = session.mySeq,
                        ackNum = session.clientSeq,
                        flags = IpPacketCodec.TCP_ACK
                    )
                )
            }
        }

        if ((flags and IpPacketCodec.TCP_FIN) != 0) {
            session.clientSeq = (session.clientSeq + 1L) and 0xFFFFFFFFL
            session.state = TcpState.CLOSING
            writeToTun(
                IpPacketCodec.buildTcpPacket(
                    srcIp = session.remoteIpBytes,
                    srcPort = session.remotePort,
                    dstIp = session.clientIpBytes,
                    dstPort = session.clientPort,
                    seqNum = session.mySeq,
                    ackNum = session.clientSeq,
                    flags = IpPacketCodec.TCP_FIN or IpPacketCodec.TCP_ACK
                )
            )
            closeTcpSession(session)
        }
    }

    private fun runSelectorLoop() {
        val sel = selector ?: return
        val readBuf = ByteBuffer.allocate(32768)

        while (running) {
            while (true) {
                val task = pendingRegistrations.poll() ?: break
                task()
            }

            val ready = try {
                sel.select(50)
            } catch (_: Exception) {
                break
            }
            if (ready <= 0) continue

            val iter = sel.selectedKeys().iterator()
            while (iter.hasNext()) {
                val key = iter.next()
                iter.remove()
                if (!key.isValid) continue

                when (val att = key.attachment()) {
                    is UdpSession -> {
                        if (key.isReadable) {
                            readBuf.clear()
                            val n = try {
                                att.channel.read(readBuf)
                            } catch (_: Exception) {
                                closeUdpSession(att)
                                -1
                            }
                            if (n > 0) {
                                att.lastActiveMs = System.currentTimeMillis()
                                val payload = ByteArray(n)
                                readBuf.flip()
                                readBuf.get(payload)
                                val ipPkt = IpPacketCodec.buildUdpPacket(
                                    srcIp = att.remoteIpBytes,
                                    srcPort = att.remotePort,
                                    dstIp = att.clientIpBytes,
                                    dstPort = att.clientPort,
                                    payload = payload
                                )
                                writeToTun(ipPkt)
                                captureQueue.trySend(
                                    RawPacketEvent(
                                        timestampMs = System.currentTimeMillis(),
                                        protocol = ProtocolType.UDP,
                                        direction = Direction.S2C,
                                        srcIp = att.remoteIp,
                                        srcPort = att.remotePort,
                                        dstIp = VPN_ADDR,
                                        dstPort = att.clientPort,
                                        ipPacket = ipPkt,
                                        payload = payload
                                    )
                                )
                            }
                        }
                    }

                    is TcpSession -> {
                        if (key.isConnectable) {
                            try {
                                if (att.channel.finishConnect()) {
                                    att.state = TcpState.ESTABLISHED
                                    val synAck = IpPacketCodec.buildTcpPacket(
                                        srcIp = att.remoteIpBytes,
                                        srcPort = att.remotePort,
                                        dstIp = att.clientIpBytes,
                                        dstPort = att.clientPort,
                                        seqNum = att.mySeq,
                                        ackNum = att.clientSeq,
                                        flags = IpPacketCodec.TCP_SYN or IpPacketCodec.TCP_ACK
                                    )
                                    att.mySeq = (att.mySeq + 1L) and 0xFFFFFFFFL
                                    writeToTun(synAck)
                                    key.interestOps(SelectionKey.OP_READ or if (att.pendingOut.isNotEmpty()) SelectionKey.OP_WRITE else 0)
                                }
                            } catch (_: Exception) {
                                writeToTun(
                                    IpPacketCodec.buildTcpPacket(
                                        srcIp = att.remoteIpBytes,
                                        srcPort = att.remotePort,
                                        dstIp = att.clientIpBytes,
                                        dstPort = att.clientPort,
                                        seqNum = att.mySeq,
                                        ackNum = att.clientSeq,
                                        flags = IpPacketCodec.TCP_RST or IpPacketCodec.TCP_ACK
                                    )
                                )
                                closeTcpSession(att)
                            }
                        }
                        if (key.isValid && key.isWritable) {
                            flushTcpPending(att, key)
                        }
                        if (key.isValid && key.isReadable) {
                            readBuf.clear()
                            val n = try {
                                att.channel.read(readBuf)
                            } catch (_: Exception) {
                                -1
                            }
                            if (n > 0) {
                                att.lastActiveMs = System.currentTimeMillis()
                                val payload = ByteArray(n)
                                readBuf.flip()
                                readBuf.get(payload)

                                // Split into MSS chunks (1400B) so TUN never exceeds MTU
                                var offset = 0
                                while (offset < payload.size) {
                                    val chunkLen = minOf(1400, payload.size - offset)
                                    val chunk = payload.copyOfRange(offset, offset + chunkLen)
                                    val ipPkt = IpPacketCodec.buildTcpPacket(
                                        srcIp = att.remoteIpBytes,
                                        srcPort = att.remotePort,
                                        dstIp = att.clientIpBytes,
                                        dstPort = att.clientPort,
                                        seqNum = att.mySeq,
                                        ackNum = att.clientSeq,
                                        flags = IpPacketCodec.TCP_PSH or IpPacketCodec.TCP_ACK,
                                        payload = chunk
                                    )
                                    att.mySeq = (att.mySeq + chunkLen.toLong()) and 0xFFFFFFFFL
                                    writeToTun(ipPkt)
                                    offset += chunkLen
                                }

                                captureQueue.trySend(
                                    RawPacketEvent(
                                        timestampMs = System.currentTimeMillis(),
                                        protocol = ProtocolType.TCP,
                                        direction = Direction.S2C,
                                        srcIp = att.remoteIp,
                                        srcPort = att.remotePort,
                                        dstIp = VPN_ADDR,
                                        dstPort = att.clientPort,
                                        ipPacket = IpPacketCodec.buildTcpPacket(
                                            srcIp = att.remoteIpBytes,
                                            srcPort = att.remotePort,
                                            dstIp = att.clientIpBytes,
                                            dstPort = att.clientPort,
                                            seqNum = att.mySeq,
                                            ackNum = att.clientSeq,
                                            flags = IpPacketCodec.TCP_PSH or IpPacketCodec.TCP_ACK,
                                            payload = payload
                                        ),
                                        payload = payload
                                    )
                                )
                            } else if (n < 0) {
                                writeToTun(
                                    IpPacketCodec.buildTcpPacket(
                                        srcIp = att.remoteIpBytes,
                                        srcPort = att.remotePort,
                                        dstIp = att.clientIpBytes,
                                        dstPort = att.clientPort,
                                        seqNum = att.mySeq,
                                        ackNum = att.clientSeq,
                                        flags = IpPacketCodec.TCP_FIN or IpPacketCodec.TCP_ACK
                                    )
                                )
                                closeTcpSession(att)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun requestTcpWrite(session: TcpSession) {
        pendingRegistrations.add {
            val sel = selector ?: return@add
            val key = session.channel.keyFor(sel)
            if (key != null && key.isValid && session.state == TcpState.ESTABLISHED) {
                key.interestOps(key.interestOps() or SelectionKey.OP_WRITE)
            }
        }
        selector?.wakeup()
    }

    private fun flushTcpPending(session: TcpSession, key: SelectionKey) {
        try {
            while (true) {
                val next = session.pendingOut.peek() ?: break
                val buf = ByteBuffer.wrap(next)
                session.channel.write(buf)
                if (buf.hasRemaining()) {
                    // Partial write: replace head with remaining slice
                    session.pendingOut.poll()
                    val rem = ByteArray(buf.remaining())
                    buf.get(rem)
                    session.pendingOut.add(rem)
                    return
                } else {
                    session.pendingOut.poll()
                }
            }
            if (key.isValid) {
                key.interestOps(key.interestOps() and SelectionKey.OP_WRITE.inv())
            }
        } catch (_: Exception) {
            closeTcpSession(session)
        }
    }

    private fun writeToTun(packet: ByteArray) {
        synchronized(tunWriteLock) {
            try {
                tunOutput?.write(packet)
            } catch (_: Exception) {
            }
        }
    }

    private fun sendTcpReset(pkt: IpPacketCodec.ParsedIpPacket) {
        writeToTun(
            IpPacketCodec.buildTcpPacket(
                srcIp = pkt.dstIpBytes,
                srcPort = pkt.dstPort,
                dstIp = pkt.srcIpBytes,
                dstPort = pkt.srcPort,
                seqNum = 0L,
                ackNum = (pkt.tcpSeq + 1L) and 0xFFFFFFFFL,
                flags = IpPacketCodec.TCP_RST or IpPacketCodec.TCP_ACK
            )
        )
    }

    private fun closeUdpSession(session: UdpSession) {
        udpSessions.remove(session.keyStr)
        try { session.channel.close() } catch (_: Exception) {}
    }

    private fun closeTcpSession(session: TcpSession) {
        tcpSessions.remove(session.keyStr)
        try { session.channel.close() } catch (_: Exception) {}
    }

    private fun cleanupIdleSessions() {
        val now = System.currentTimeMillis()
        udpSessions.values.filter { now - it.lastActiveMs > 120_000 }.forEach { closeUdpSession(it) }
        tcpSessions.values.filter { now - it.lastActiveMs > 180_000 }.forEach { closeTcpSession(it) }
    }

    private fun stopVpn() {
        if (!running && !CaptureStore.isVpnRunning) return
        running = false
        CaptureStore.setVpnRunning(false)
        try { tunInterface?.close() } catch (_: Exception) {}
        try { selector?.close() } catch (_: Exception) {}
        udpSessions.values.forEach { closeUdpSession(it) }
        tcpSessions.values.forEach { closeTcpSession(it) }
        tunInterface = null
        tunOutput = null
        try { captureQueue.close() } catch (_: Exception) {}
        CaptureStore.stopSession()
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) stopVpn()
        super.onDestroy()
    }

    private enum class GameFgState { IN_GAME, LEFT_GAME, UNKNOWN }

    private fun hasUsageStatsPermission(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun queryGameForegroundState(): GameFgState {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return GameFgState.UNKNOWN
        val end = System.currentTimeMillis()
        val events = usm.queryEvents(end - 120_000L, end) ?: return GameFgState.UNKNOWN
        val ev = UsageEvents.Event()
        var lastPkg: String? = null
        var lastGamePaused = false

        while (events.hasNextEvent()) {
            events.getNextEvent(ev)
            val pkg = ev.packageName ?: continue
            @Suppress("DEPRECATION")
            val isResumed = ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                ev.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            @Suppress("DEPRECATION")
            val isPaused = ev.eventType == UsageEvents.Event.ACTIVITY_PAUSED ||
                ev.eventType == UsageEvents.Event.ACTIVITY_STOPPED ||
                ev.eventType == UsageEvents.Event.MOVE_TO_BACKGROUND

            if (isResumed) {
                lastPkg = pkg
                if (pkg in TARGET_PACKAGES) {
                    lastGamePaused = false
                }
            } else if (isPaused && pkg in TARGET_PACKAGES) {
                lastGamePaused = true
            }
        }

        if (lastPkg == null) return GameFgState.UNKNOWN
        return if (lastPkg in TARGET_PACKAGES && !lastGamePaused) {
            GameFgState.IN_GAME
        } else {
            GameFgState.LEFT_GAME
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, NetTraceVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.vpn_running))
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.stop_capture), stopIntent)
            .setOngoing(true)
            .build()
    }
}
