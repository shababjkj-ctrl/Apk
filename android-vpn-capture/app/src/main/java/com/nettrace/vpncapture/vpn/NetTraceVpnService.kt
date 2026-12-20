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
import android.net.ConnectivityManager
import android.net.IpPrefix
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
import com.nettrace.vpncapture.root.LocalConfigRelayEngine
import com.nettrace.vpncapture.root.RootCaManager
import com.nettrace.vpncapture.root.RootTlsMitmProxy
import com.nettrace.vpncapture.storage.CaptureStore
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.TreeMap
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
        private const val S2C_CHUNK_SIZE = 1360

        private val TARGET_PACKAGES = listOf(
            "com.dts.freefireth",
            "com.dts.freefiremax"
        )

        // Auth / WebView / System overlays that briefly take foreground while logging into Free Fire
        private val AUTH_HELPER_PACKAGES = setOf(
            "com.google.android.gms",
            "com.google.android.play.games",
            "com.android.vending",
            "com.facebook.katana",
            "com.facebook.lite",
            "com.facebook.orca",
            "com.android.chrome",
            "com.google.android.webview",
            "com.android.systemui",
            "com.vkontakte.android",
            "com.twitter.android"
        )

        // Standard DNS & TLS/HTTPS binary ports excluded from raw UDP/TCP noise (plaintext HTTP is captured in VPN)
        private val ALWAYS_EXCLUDED_PORTS = setOf(53, 443, 853)
    }

    private var tunInterface: ParcelFileDescriptor? = null
    private var tunOutput: FileOutputStream? = null
    private val tunWriteLock = Any()

    private var scope: CoroutineScope? = null
    private var selector: Selector? = null

    private fun createCaptureQueue(): Channel<RawPacketEvent> = Channel(
        capacity = 4096,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    @Volatile
    private var captureQueue: Channel<RawPacketEvent> = createCaptureQueue()

    private data class UdpSession(
        val keyStr: String,
        val channel: DatagramChannel,
        val clientIpBytes: ByteArray,
        val clientPort: Int,
        val remoteIpBytes: ByteArray,
        val remoteIp: String,
        val remotePort: Int,
        val excludeCapture: Boolean,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis()
    )

    private enum class TcpState { SYN_RECEIVED, ESTABLISHED, CLOSING }

    private data class UnackedChunk(
        val seqStart: Long,
        val data: ByteArray,
        var lastSentMs: Long
    )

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
        @Volatile var clientAckedSeq: Long,
        @Volatile var clientWindow: Int = 65535,
        @Volatile var dupAckCount: Int = 0,
        @Volatile var clientFinReceived: Boolean = false,
        @Volatile var outputShutDown: Boolean = false,
        @Volatile var serverFinSent: Boolean = false,
        @Volatile var serverFinAtMs: Long = 0L,
        @Volatile var excludeCapture: Boolean = false,
        @Volatile var tlsSniChecked: Boolean = false,
        @Volatile var readPausedForWindow: Boolean = false,
        val outLock: Any = Any(),
        val pendingOut: ArrayDeque<ByteBuffer> = ArrayDeque(),
        val oooSegments: TreeMap<Long, ByteArray> = TreeMap(),
        val s2cLock: Any = Any(),
        val unackedS2c: ArrayDeque<UnackedChunk> = ArrayDeque(),
        @Volatile var unackedBytes: Int = 0,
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
            if (running || CaptureStore.isVpnRunning) {
                stopVpn()
            } else {
                stopSelf()
            }
            return START_NOT_STICKY
        }
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())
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
        try {
            startVpnInternal()
        } catch (t: Throwable) {
            CaptureStore.lastError.value = "VPN start error: ${t.message ?: t.javaClass.simpleName}"
            stopVpn()
        }
    }

    private fun startVpnInternal() {
        val builder = Builder()
            .setSession("NetTrace Free Fire Capture")
            .setMtu(VPN_MTU)
            .addAddress(VPN_ADDR, 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")
            .setBlocking(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                try {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName("127.0.0.0"), 8))
                } catch (_: Exception) {
                }
            }
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val props = cm?.getLinkProperties(cm.activeNetwork)
                props?.dnsServers?.forEach { dns ->
                    if (dns is Inet4Address && !dns.isLoopbackAddress) {
                        val host = dns.hostAddress
                        if (!host.isNullOrBlank() && host != "1.1.1.1" && host != "8.8.8.8") {
                            builder.addDnsServer(dns)
                        }
                    }
                }
            } catch (_: Exception) {
            }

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

            val establishedTun = try {
                builder.establish()
            } catch (e: Exception) {
                CaptureStore.lastError.value = "VPN establish failed: ${e.message ?: "Permission revoked"}"
                null
            } ?: run {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            tunInterface = establishedTun
            tunOutput = FileOutputStream(establishedTun.fileDescriptor)
            selector = Selector.open()

            scope?.cancel()
            val activeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = activeScope
            try { captureQueue.close() } catch (_: Exception) {}
            val activeQueue = createCaptureQueue()
            captureQueue = activeQueue

            pendingRegistrations.clear()
            udpSessions.values.forEach { try { it.channel.close() } catch (_: Exception) {} }
            udpSessions.clear()
            tcpSessions.values.forEach { try { it.channel.close() } catch (_: Exception) {} }
            tcpSessions.clear()

            running = true
            lastTrafficMs = System.currentTimeMillis()
            sawAnyGameTraffic = false
            ProtocolDecoder.resetSessionHints()
            CaptureStore.setVpnRunning(true)
            CaptureStore.startSession(applicationContext)
            if (RootCaManager.isLocalConfigRelayEnabled(applicationContext)) {
                try {
                    val relayStarted = LocalConfigRelayEngine.start(
                        context = applicationContext,
                        protectSocketFn = { sock -> protect(sock) },
                        emitEventFn = { ev -> activeQueue.trySend(ev) },
                        protectDatagramFn = { ds -> protect(ds) }
                    )
                    if (relayStarted) {
                        activeScope.launch(Dispatchers.IO) {
                            try {
                                val res = LocalConfigRelayEngine.installLocalConfigFiles(applicationContext)
                                if (res.installedCount > 0) {
                                    val modeTag = when {
                                        res.usedShizuku -> "Shizuku"
                                        res.usedRoot -> "Root"
                                        else -> "Direct"
                                    }
                                    CaptureStore.localConfigSummary.value =
                                        "HTTP:${LocalConfigRelayEngine.httpPort} · TCP:${LocalConfigRelayEngine.tcpOnlinePort}/${LocalConfigRelayEngine.tcpChatPort} · UDP:${LocalConfigRelayEngine.udpMatchPort} · $modeTag"
                                } else {
                                    CaptureStore.localConfigSummary.value = "Relay ready · Needs Shizuku/Root"
                                    CaptureStore.lastError.value = res.detail
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            if (RootCaManager.isRootHttpsEnabled(applicationContext)) {
                try {
                    RootTlsMitmProxy.start(
                        context = applicationContext,
                        protectFn = { sock -> protect(sock) },
                        emitFn = { ev -> activeQueue.trySend(ev) }
                    )
                } catch (_: Throwable) {
                }
            }

            // 1. Background async decoder worker (strictly decoupled from forwarding hot path)
            activeScope.launch(Dispatchers.Default) {
                for (ev in activeQueue) {
                    if (!running) break
                    try {
                        val decodedList = ProtocolDecoder.decodeBatch(
                            seqProvider = { CaptureStore.nextSeq() },
                            event = ev
                        )
                        for (decoded in decodedList) {
                            CaptureStore.addPacket(decoded)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }

            // 2. Non-blocking upstream NIO Selector loop (handles S2C TCP & UDP reads/connects)
            activeScope.launch {
                runSelectorLoop()
            }

            // 3. Dedicated TUN reader loop (handles C2S packets immediately)
            activeScope.launch {
                runTunReaderLoop()
            }

            // 4. Periodic TCP retransmit check, idle NAT cleanup & safe game-exit auto-stop
            activeScope.launch {
                var sawGameForeground = false
                var leftGameAtMs = 0L

                while (running && isActive) {
                    delay(500)
                    try {
                        val now = System.currentTimeMillis()
                        retransmitStalledS2c(now)
                        cleanupIdleSessions(now)

                        if (hasUsageStatsPermission()) {
                            val state = queryGameForegroundState()
                            if (state == GameFgState.IN_GAME) {
                                sawGameForeground = true
                                leftGameAtMs = 0L
                            } else if (state == GameFgState.LEFT_GAME && sawGameForeground) {
                                if (leftGameAtMs == 0L) {
                                    leftGameAtMs = now
                                } else if (now - leftGameAtMs >= 15_000L) {
                                    stopVpn()
                                    break
                                }
                            }
                        } else if (sawAnyGameTraffic && tcpSessions.isEmpty() && udpSessions.isEmpty() && (now - lastTrafficMs >= 60_000L)) {
                            stopVpn()
                            break
                        }
                    } catch (_: Throwable) {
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
            } catch (_: Throwable) {
                break
            }
            if (len <= 0) continue

            try {
                val parsed = IpPacketCodec.parse(buffer, len) ?: continue
                if (parsed.protocol == IpPacketCodec.PROTO_UDP) {
                    handleC2SUdp(buffer, len, parsed)
                } else if (parsed.protocol == IpPacketCodec.PROTO_TCP) {
                    handleC2STcp(buffer, len, parsed)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun isExcludedPort(port: Int): Boolean = port in ALWAYS_EXCLUDED_PORTS

    private fun shouldExcludePayload(data: ByteArray): Boolean {
        if (data.size >= 5) {
            val ct = data[0].toInt() and 0xFF
            val maj = data[1].toInt() and 0xFF
            val min = data[2].toInt() and 0xFF
            val recLen = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
            if (ct in 0x14..0x17 && maj == 0x03 && min in 0x00..0x04 && recLen in 1..16640) {
                return true
            }
        }
        return false
    }

    private fun seqDiff(a: Long, b: Long): Int = ((a - b) and 0xFFFFFFFFL).toInt()

    private fun handleC2SUdp(raw: ByteArray, rawLen: Int, pkt: IpPacketCodec.ParsedIpPacket) {
        if (RootTlsMitmProxy.isRunning() && pkt.dstPort == 443) {
            // Force QUIC/HTTP3 (UDP:443) clients to fall back to TCP:443 so MITM / SNI inspection can see them
            return
        }
        val key = "${pkt.srcPort}->${pkt.dstIp}:${pkt.dstPort}"
        var session = udpSessions[key]

        if (session == null) {
            try {
                val ch = DatagramChannel.open()
                ch.configureBlocking(false)
                if (!protect(ch.socket())) {
                    ch.close()
                    return
                }
                try {
                    ch.socket().receiveBufferSize = 524288
                    ch.socket().sendBufferSize = 524288
                } catch (_: Exception) {
                }
                ch.connect(InetSocketAddress(pkt.dstIp, pkt.dstPort))

                val exclude = isExcludedPort(pkt.dstPort) || isExcludedPort(pkt.srcPort)
                session = UdpSession(
                    keyStr = key,
                    channel = ch,
                    clientIpBytes = pkt.srcIpBytes,
                    clientPort = pkt.srcPort,
                    remoteIpBytes = pkt.dstIpBytes,
                    remoteIp = pkt.dstIp,
                    remotePort = pkt.dstPort,
                    excludeCapture = exclude
                )
                udpSessions[key] = session
                pendingRegistrations.add {
                    try {
                        ch.register(selector, SelectionKey.OP_READ, session)
                    } catch (_: Exception) {
                        closeUdpSession(session)
                    }
                }
                selector?.wakeup()
            } catch (_: Exception) {
                return
            }
        }

        session.lastActiveMs = System.currentTimeMillis()
        val payload = raw.copyOfRange(pkt.payloadOffset, pkt.payloadOffset + pkt.payloadLength)

        // Forward immediately (including DNS port 53 & UDP 443 QUIC so game stays 100% online)
        if (payload.isNotEmpty()) {
            try {
                session.channel.write(ByteBuffer.wrap(payload))
            } catch (_: Exception) {
                closeUdpSession(session)
                return
            }
        }

        // Capture ONLY non-HTTPS/DNS Game UDP packets
        if (payload.isNotEmpty() && running && !session.excludeCapture) {
            if (payload.size >= 16) {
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
            val expectedClientSeq = (pkt.tcpSeq + 1L) and 0xFFFFFFFFL
            val existing = tcpSessions[key]
            if (existing != null && existing.state == TcpState.SYN_RECEIVED && existing.clientSeq == expectedClientSeq) {
                // Ignore duplicate SYN retransmission while upstream socket is still connecting
                existing.lastActiveMs = System.currentTimeMillis()
                return
            }

            existing?.let { closeTcpSession(it) }
            try {
                val ch = SocketChannel.open()
                ch.configureBlocking(false)

                val useRootMitm = RootTlsMitmProxy.isRunning() &&
                    pkt.dstPort == 443 &&
                    !RootTlsMitmProxy.isPinnedBypass(pkt.dstIp, pkt.dstPort)

                val targetConnectAddr = if (useRootMitm) {
                    // Never protect() loopback sockets: binding fwmark to WAN breaks 127.0.0.1 connect on rooted OEM kernels
                    ch.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
                    val localPort = ch.socket().localPort
                    RootTlsMitmProxy.registerTarget(localPort, pkt.dstIp, pkt.dstPort)
                    InetSocketAddress(InetAddress.getByName("127.0.0.1"), RootTlsMitmProxy.getPort())
                } else {
                    if (!protect(ch.socket())) {
                        ch.close()
                        sendTcpReset(pkt)
                        return
                    }
                    InetSocketAddress(pkt.dstIp, pkt.dstPort)
                }

                try {
                    ch.socket().tcpNoDelay = true
                    ch.socket().receiveBufferSize = 262144
                    ch.socket().sendBufferSize = 262144
                } catch (_: Exception) {
                }

                val connectedNow = ch.connect(targetConnectAddr)
                val initSeq = ((System.nanoTime() xor (pkt.srcPort.toLong() shl 16)) and 0x7FFFFFFFL)
                val exclude = useRootMitm || isExcludedPort(pkt.dstPort) || isExcludedPort(pkt.srcPort)

                val session = TcpSession(
                    keyStr = key,
                    channel = ch,
                    clientIpBytes = pkt.srcIpBytes,
                    clientPort = pkt.srcPort,
                    remoteIpBytes = pkt.dstIpBytes,
                    remoteIp = pkt.dstIp,
                    remotePort = pkt.dstPort,
                    state = if (connectedNow) TcpState.ESTABLISHED else TcpState.SYN_RECEIVED,
                    mySeq = if (connectedNow) (initSeq + 1L) and 0xFFFFFFFFL else initSeq,
                    clientSeq = expectedClientSeq,
                    clientAckedSeq = if (connectedNow) (initSeq + 1L) and 0xFFFFFFFFL else initSeq,
                    clientWindow = pkt.tcpWindow.coerceAtLeast(4096),
                    excludeCapture = exclude
                )
                tcpSessions[key] = session

                if (connectedNow) {
                    writeToTun(
                        IpPacketCodec.buildTcpPacket(
                            srcIp = session.remoteIpBytes,
                            srcPort = session.remotePort,
                            dstIp = session.clientIpBytes,
                            dstPort = session.clientPort,
                            seqNum = initSeq,
                            ackNum = session.clientSeq,
                            flags = IpPacketCodec.TCP_SYN or IpPacketCodec.TCP_ACK
                        )
                    )
                    pendingRegistrations.add {
                        try {
                            if (tcpSessions[key] === session) {
                                ch.register(selector, SelectionKey.OP_READ, session)
                            }
                        } catch (_: Exception) {
                            closeTcpSession(session)
                        }
                    }
                } else {
                    pendingRegistrations.add {
                        try {
                            if (tcpSessions[key] === session) {
                                ch.register(selector, SelectionKey.OP_CONNECT, session)
                            }
                        } catch (_: Exception) {
                            closeTcpSession(session)
                        }
                    }
                }
                selector?.wakeup()
            } catch (_: Exception) {
                sendTcpReset(pkt)
            }
            return
        }

        val session = tcpSessions[key]
        if (session == null) {
            // Send RST for orphaned TCP packets (excluding pure FIN/ACK ack-probes) so client doesn't stall
            if (pkt.payloadLength > 0 || (flags and IpPacketCodec.TCP_FIN) != 0) {
                sendTcpReset(pkt)
            }
            return
        }
        session.lastActiveMs = System.currentTimeMillis()
        session.clientWindow = pkt.tcpWindow.coerceAtLeast(1400)

        // 1. Process incoming ACK -> advance S2C send window & fast-retransmit on dup-ACK
        if ((flags and IpPacketCodec.TCP_ACK) != 0 && session.state != TcpState.SYN_RECEIVED) {
            var retransmitChunk: UnackedChunk? = null
            var resumeRead = false

            synchronized(session.s2cLock) {
                val adv = seqDiff(pkt.tcpAck, session.clientAckedSeq)
                if (adv > 0 && adv <= 512 * 1024) {
                    session.clientAckedSeq = pkt.tcpAck
                    session.dupAckCount = 0
                    while (session.unackedS2c.isNotEmpty()) {
                        val head = session.unackedS2c.first()
                        val endSeq = (head.seqStart + head.data.size.toLong()) and 0xFFFFFFFFL
                        val pastHead = seqDiff(pkt.tcpAck, endSeq)
                        if (pastHead >= 0) {
                            session.unackedS2c.removeFirst()
                            session.unackedBytes = (session.unackedBytes - head.data.size).coerceAtLeast(0)
                        } else {
                            val ackedWithin = seqDiff(pkt.tcpAck, head.seqStart)
                            if (ackedWithin > 0 && ackedWithin < head.data.size) {
                                session.unackedS2c.removeFirst()
                                val rem = head.data.copyOfRange(ackedWithin, head.data.size)
                                session.unackedS2c.addFirst(UnackedChunk(pkt.tcpAck, rem, head.lastSentMs))
                                session.unackedBytes = (session.unackedBytes - ackedWithin).coerceAtLeast(0)
                            }
                            break
                        }
                    }
                    if (session.readPausedForWindow && session.unackedBytes < 32768) {
                        session.readPausedForWindow = false
                        resumeRead = true
                    }
                } else if (adv == 0 && pkt.payloadLength == 0 && session.unackedS2c.isNotEmpty() &&
                    (flags and IpPacketCodec.TCP_FIN) == 0
                ) {
                    session.dupAckCount++
                    if (session.dupAckCount == 2 || session.dupAckCount == 4) {
                        retransmitChunk = session.unackedS2c.firstOrNull()?.also {
                            it.lastSentMs = System.currentTimeMillis()
                        }
                    }
                }
            }

            retransmitChunk?.let { chunk ->
                writeToTun(
                    IpPacketCodec.buildTcpPacket(
                        srcIp = session.remoteIpBytes,
                        srcPort = session.remotePort,
                        dstIp = session.clientIpBytes,
                        dstPort = session.clientPort,
                        seqNum = chunk.seqStart,
                        ackNum = session.clientSeq,
                        flags = IpPacketCodec.TCP_PSH or IpPacketCodec.TCP_ACK,
                        payload = chunk.data
                    )
                )
            }
            if (resumeRead) {
                requestTcpRead(session)
            }
        }

        // 2. Process C2S payload with exact sequence reassembly + head-preserving outbound queue
        if (pkt.payloadLength > 0 && !session.clientFinReceived) {
            val payload = raw.copyOfRange(pkt.payloadOffset, pkt.payloadOffset + pkt.payloadLength)
            val orderedChunks = ArrayList<ByteArray>(4)

            synchronized(session.outLock) {
                val diff = seqDiff(pkt.tcpSeq, session.clientSeq)
                if (diff == 0) {
                    orderedChunks.add(payload)
                    session.clientSeq = (session.clientSeq + payload.size.toLong()) and 0xFFFFFFFFL
                } else if (diff < 0) {
                    val overlap = diff + payload.size
                    if (overlap > 0) {
                        val slice = payload.copyOfRange(-diff, payload.size)
                        orderedChunks.add(slice)
                        session.clientSeq = (session.clientSeq + slice.size.toLong()) and 0xFFFFFFFFL
                    }
                } else if (diff <= 65535 && session.oooSegments.size < 32) {
                    session.oooSegments[pkt.tcpSeq] = payload
                }

                // Drain contiguous out-of-order segments if any are now ready
                while (session.oooSegments.isNotEmpty()) {
                    val readyKey = session.oooSegments.keys.firstOrNull { seqDiff(it, session.clientSeq) <= 0 } ?: break
                    val seg = session.oooSegments.remove(readyKey) ?: break
                    val segDiff = seqDiff(readyKey, session.clientSeq)
                    if (segDiff == 0) {
                        orderedChunks.add(seg)
                        session.clientSeq = (session.clientSeq + seg.size.toLong()) and 0xFFFFFFFFL
                    } else if (segDiff < 0 && segDiff + seg.size > 0) {
                        val slice = seg.copyOfRange(-segDiff, seg.size)
                        orderedChunks.add(slice)
                        session.clientSeq = (session.clientSeq + slice.size.toLong()) and 0xFFFFFFFFL
                    }
                }

                for (chunk in orderedChunks) {
                    session.pendingOut.addLast(ByteBuffer.wrap(chunk))
                }
            }

            if (orderedChunks.isNotEmpty()) {
                requestTcpWrite(session)
            }

            // Immediate ACK for client segment (or dup-ACK if segment was OOO/duplicate)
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

            for (chunk in orderedChunks) {
                if (!session.excludeCapture && shouldExcludePayload(chunk)) {
                    session.excludeCapture = true
                }
                val isClientHelloPeek = running &&
                    session.excludeCapture &&
                    !session.tlsSniChecked &&
                    (session.remotePort != 443 || !RootTlsMitmProxy.isRunning() || RootTlsMitmProxy.isPinnedBypass(session.remoteIp, session.remotePort)) &&
                    chunk.size >= 43 &&
                    (chunk[0].toInt() and 0xFF) == 0x16 &&
                    (chunk[1].toInt() and 0xFF) == 0x03 &&
                    (chunk[5].toInt() and 0xFF) == 0x01
                if (chunk.size >= 5 && (chunk[0].toInt() and 0xFF) == 0x16) {
                    session.tlsSniChecked = true
                }
                if (running && (!session.excludeCapture || isClientHelloPeek)) {
                    if (chunk.size >= 40) {
                        lastTrafficMs = System.currentTimeMillis()
                        sawAnyGameTraffic = true
                    }
                    captureQueue.trySend(
                        RawPacketEvent(
                            timestampMs = System.currentTimeMillis(),
                            protocol = ProtocolType.TCP,
                            direction = Direction.C2S,
                            srcIp = pkt.srcIp,
                            srcPort = pkt.srcPort,
                            dstIp = pkt.dstIp,
                            dstPort = pkt.dstPort,
                            ipPacket = if (isClientHelloPeek) ByteArray(0) else raw.copyOf(rawLen),
                            payload = chunk
                        )
                    )
                }
            }
        }

        // 3. Proper TCP half-close on FIN: flush outbound then shutdownOutput, KEEP OP_READ open for response!
        if ((flags and IpPacketCodec.TCP_FIN) != 0) {
            val finSeqEnd = (pkt.tcpSeq + pkt.payloadLength.toLong()) and 0xFFFFFFFFL
            if (!session.clientFinReceived && seqDiff(finSeqEnd, session.clientSeq) <= 0) {
                session.clientFinReceived = true
                session.clientSeq = (session.clientSeq + 1L) and 0xFFFFFFFFL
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
                requestTcpWrite(session)
            }
            if (session.serverFinSent && session.clientFinReceived) {
                closeTcpSession(session)
            }
        }
    }

    private fun runSelectorLoop() {
        val sel = selector ?: return
        val readBuf = ByteBuffer.allocate(8192)

        while (running) {
            while (true) {
                val task = pendingRegistrations.poll() ?: break
                try {
                    task()
                } catch (_: Throwable) {
                }
            }

            val ready = try {
                sel.select(50)
            } catch (_: Throwable) {
                break
            }
            if (ready <= 0) continue

            val iter = sel.selectedKeys().iterator()
            while (iter.hasNext()) {
                val key = iter.next()
                iter.remove()
                try {
                    if (!key.isValid) continue

                    when (val att = key.attachment()) {
                    is UdpSession -> {
                        if (key.isReadable) {
                            readBuf.clear()
                            val n = try {
                                att.channel.read(readBuf)
                            } catch (_: PortUnreachableException) {
                                0
                            } catch (_: Exception) {
                                closeUdpSession(att)
                                -1
                            }
                            if (n > 0) {
                                att.lastActiveMs = System.currentTimeMillis()
                                val payload = ByteArray(n)
                                readBuf.flip()
                                readBuf.get(payload)
                                val udpFragments = IpPacketCodec.buildUdpPackets(
                                    srcIp = att.remoteIpBytes,
                                    srcPort = att.remotePort,
                                    dstIp = att.clientIpBytes,
                                    dstPort = att.clientPort,
                                    payload = payload
                                )
                                for (frag in udpFragments) {
                                    writeToTun(frag)
                                }

                                if (att.remotePort == 53) {
                                    ProtocolDecoder.recordDnsResponse(payload)
                                } else if (!att.excludeCapture) {
                                    captureQueue.trySend(
                                        RawPacketEvent(
                                            timestampMs = System.currentTimeMillis(),
                                            protocol = ProtocolType.UDP,
                                            direction = Direction.S2C,
                                            srcIp = att.remoteIp,
                                            srcPort = att.remotePort,
                                            dstIp = VPN_ADDR,
                                            dstPort = att.clientPort,
                                            ipPacket = udpFragments.firstOrNull() ?: ByteArray(0),
                                            payload = payload
                                        )
                                    )
                                }
                            }
                        }
                    }

                    is TcpSession -> {
                        if (key.isConnectable) {
                            try {
                                if (att.channel.finishConnect()) {
                                    att.state = TcpState.ESTABLISHED
                                    val synSeq = att.mySeq
                                    att.mySeq = (synSeq + 1L) and 0xFFFFFFFFL
                                    att.clientAckedSeq = att.mySeq
                                    val synAck = IpPacketCodec.buildTcpPacket(
                                        srcIp = att.remoteIpBytes,
                                        srcPort = att.remotePort,
                                        dstIp = att.clientIpBytes,
                                        dstPort = att.clientPort,
                                        seqNum = synSeq,
                                        ackNum = att.clientSeq,
                                        flags = IpPacketCodec.TCP_SYN or IpPacketCodec.TCP_ACK
                                    )
                                    writeToTun(synAck)
                                    val hasOut = synchronized(att.outLock) { att.pendingOut.isNotEmpty() }
                                    key.interestOps(SelectionKey.OP_READ or if (hasOut) SelectionKey.OP_WRITE else 0)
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
                            val maxInFlight = att.clientWindow.coerceIn(4096, 32768)
                            val avail = maxInFlight - att.unackedBytes
                            if (avail < S2C_CHUNK_SIZE) {
                                att.readPausedForWindow = true
                                key.interestOps(key.interestOps() and SelectionKey.OP_READ.inv())
                                continue
                            }

                            readBuf.clear()
                            readBuf.limit(minOf(readBuf.capacity(), avail))
                            val n = try {
                                att.channel.read(readBuf)
                            } catch (_: Exception) {
                                -1
                            }

                            if (n > 0) {
                                val now = System.currentTimeMillis()
                                att.lastActiveMs = now
                                val payload = ByteArray(n)
                                readBuf.flip()
                                readBuf.get(payload)

                                if (!att.excludeCapture && shouldExcludePayload(payload)) {
                                    att.excludeCapture = true
                                }

                                var offset = 0
                                while (offset < payload.size) {
                                    val chunkLen = minOf(S2C_CHUNK_SIZE, payload.size - offset)
                                    val chunk = payload.copyOfRange(offset, offset + chunkLen)
                                    val chunkSeq: Long
                                    synchronized(att.s2cLock) {
                                        chunkSeq = att.mySeq
                                        att.mySeq = (chunkSeq + chunkLen.toLong()) and 0xFFFFFFFFL
                                        att.unackedS2c.addLast(UnackedChunk(chunkSeq, chunk, now))
                                        att.unackedBytes += chunkLen
                                    }

                                    val ipPkt = IpPacketCodec.buildTcpPacket(
                                        srcIp = att.remoteIpBytes,
                                        srcPort = att.remotePort,
                                        dstIp = att.clientIpBytes,
                                        dstPort = att.clientPort,
                                        seqNum = chunkSeq,
                                        ackNum = att.clientSeq,
                                        flags = IpPacketCodec.TCP_PSH or IpPacketCodec.TCP_ACK,
                                        payload = chunk
                                    )
                                    writeToTun(ipPkt)

                                    if (!att.excludeCapture) {
                                        captureQueue.trySend(
                                            RawPacketEvent(
                                                timestampMs = now,
                                                protocol = ProtocolType.TCP,
                                                direction = Direction.S2C,
                                                srcIp = att.remoteIp,
                                                srcPort = att.remotePort,
                                                dstIp = VPN_ADDR,
                                                dstPort = att.clientPort,
                                                ipPacket = ipPkt,
                                                payload = chunk
                                            )
                                        )
                                    }
                                    offset += chunkLen
                                }
                            } else if (n < 0) {
                                if (!att.serverFinSent) {
                                    att.serverFinSent = true
                                    att.serverFinAtMs = System.currentTimeMillis()
                                    val finSeq: Long
                                    synchronized(att.s2cLock) {
                                        finSeq = att.mySeq
                                        att.mySeq = (finSeq + 1L) and 0xFFFFFFFFL
                                    }
                                    writeToTun(
                                        IpPacketCodec.buildTcpPacket(
                                            srcIp = att.remoteIpBytes,
                                            srcPort = att.remotePort,
                                            dstIp = att.clientIpBytes,
                                            dstPort = att.clientPort,
                                            seqNum = finSeq,
                                            ackNum = att.clientSeq,
                                            flags = IpPacketCodec.TCP_FIN or IpPacketCodec.TCP_ACK
                                        )
                                    )
                                }
                                if (key.isValid) {
                                    key.interestOps(key.interestOps() and SelectionKey.OP_READ.inv())
                                }
                                if (att.clientFinReceived) {
                                    closeTcpSession(att)
                                }
                            }
                        }
                    }
                    }
                } catch (_: Throwable) {
                    try { key.cancel() } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun retransmitStalledS2c(now: Long) {
        for (session in tcpSessions.values) {
            if (session.state != TcpState.ESTABLISHED) continue
            var chunkToSend: UnackedChunk? = null
            synchronized(session.s2cLock) {
                val head = session.unackedS2c.firstOrNull()
                if (head != null && now - head.lastSentMs >= 800L) {
                    head.lastSentMs = now
                    chunkToSend = head
                }
            }
            chunkToSend?.let { chunk ->
                writeToTun(
                    IpPacketCodec.buildTcpPacket(
                        srcIp = session.remoteIpBytes,
                        srcPort = session.remotePort,
                        dstIp = session.clientIpBytes,
                        dstPort = session.clientPort,
                        seqNum = chunk.seqStart,
                        ackNum = session.clientSeq,
                        flags = IpPacketCodec.TCP_PSH or IpPacketCodec.TCP_ACK,
                        payload = chunk.data
                    )
                )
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

    private fun requestTcpRead(session: TcpSession) {
        pendingRegistrations.add {
            val sel = selector ?: return@add
            val key = session.channel.keyFor(sel)
            if (key != null && key.isValid && session.state == TcpState.ESTABLISHED && !session.serverFinSent) {
                key.interestOps(key.interestOps() or SelectionKey.OP_READ)
            }
        }
        selector?.wakeup()
    }

    private fun flushTcpPending(session: TcpSession, key: SelectionKey) {
        try {
            var emptyNow: Boolean
            synchronized(session.outLock) {
                while (true) {
                    val head = session.pendingOut.firstOrNull() ?: break
                    session.channel.write(head)
                    if (head.hasRemaining()) {
                        // Leave partially-written ByteBuffer at HEAD so byte stream stays strictly ordered
                        return
                    }
                    session.pendingOut.removeFirst()
                }
                emptyNow = session.pendingOut.isEmpty()
            }

            if (emptyNow) {
                if (key.isValid) {
                    key.interestOps(key.interestOps() and SelectionKey.OP_WRITE.inv())
                }
                if (session.clientFinReceived && !session.outputShutDown) {
                    session.outputShutDown = true
                    try {
                        session.channel.shutdownOutput()
                    } catch (_: Exception) {
                    }
                }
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
                seqNum = if ((pkt.tcpFlags and IpPacketCodec.TCP_ACK) != 0) pkt.tcpAck else 0L,
                ackNum = (pkt.tcpSeq + pkt.payloadLength.toLong() + if ((pkt.tcpFlags and (IpPacketCodec.TCP_SYN or IpPacketCodec.TCP_FIN)) != 0) 1L else 0L) and 0xFFFFFFFFL,
                flags = IpPacketCodec.TCP_RST or IpPacketCodec.TCP_ACK
            )
        )
    }

    private fun closeUdpSession(session: UdpSession) {
        udpSessions.remove(session.keyStr)
        try { session.channel.close() } catch (_: Exception) {}
    }

    private fun closeTcpSession(session: TcpSession) {
        if (tcpSessions.remove(session.keyStr) != null && running && !session.excludeCapture) {
            val now = System.currentTimeMillis()
            captureQueue.trySend(
                RawPacketEvent(
                    timestampMs = now,
                    protocol = ProtocolType.TCP,
                    direction = Direction.C2S,
                    srcIp = VPN_ADDR,
                    srcPort = session.clientPort,
                    dstIp = session.remoteIp,
                    dstPort = session.remotePort,
                    ipPacket = ByteArray(0),
                    payload = ByteArray(0)
                )
            )
            captureQueue.trySend(
                RawPacketEvent(
                    timestampMs = now,
                    protocol = ProtocolType.TCP,
                    direction = Direction.S2C,
                    srcIp = session.remoteIp,
                    srcPort = session.remotePort,
                    dstIp = VPN_ADDR,
                    dstPort = session.clientPort,
                    ipPacket = ByteArray(0),
                    payload = ByteArray(0)
                )
            )
        }
        try { session.channel.close() } catch (_: Exception) {}
    }

    private fun cleanupIdleSessions(now: Long) {
        udpSessions.values.filter { now - it.lastActiveMs > 120_000L }.forEach { closeUdpSession(it) }
        tcpSessions.values.filter { s ->
            (now - s.lastActiveMs > 180_000L) ||
                (s.serverFinSent && s.serverFinAtMs > 0L && now - s.serverFinAtMs > 8_000L)
        }.forEach { closeTcpSession(it) }
    }

    private fun stopVpn() {
        if (!running && !CaptureStore.isVpnRunning) return
        running = false
        CaptureStore.setVpnRunning(false)
        try { LocalConfigRelayEngine.stop(applicationContext) } catch (_: Throwable) {}
        try { RootTlsMitmProxy.stop() } catch (_: Throwable) {}
        try { tunInterface?.close() } catch (_: Exception) {}
        try { selector?.close() } catch (_: Exception) {}
        udpSessions.values.toList().forEach { closeUdpSession(it) }
        tcpSessions.values.toList().forEach { closeTcpSession(it) }
        tunInterface = null
        tunOutput = null
        selector = null
        pendingRegistrations.clear()
        try { captureQueue.close() } catch (_: Exception) {}
        try { CaptureStore.stopSession() } catch (_: Throwable) {}
        val exportCtx = applicationContext
        Thread({
            try {
                CaptureStore.saveAllFilesToDownloads(exportCtx)
            } catch (_: Throwable) {
            }
        }, "NetTraceAutoExport").apply { isDaemon = true }.start()
        scope?.cancel()
        scope = null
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
                if (pkg !in AUTH_HELPER_PACKAGES) {
                    lastPkg = pkg
                }
                if (pkg in TARGET_PACKAGES) {
                    lastGamePaused = false
                }
            } else if (isPaused && pkg in TARGET_PACKAGES) {
                lastGamePaused = true
            }
        }

        if (lastPkg == null) return GameFgState.UNKNOWN
        return if (lastPkg in TARGET_PACKAGES || !lastGamePaused) {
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
