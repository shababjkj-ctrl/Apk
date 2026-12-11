package com.netpulse.monitor.service

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.netpulse.monitor.crypto.PacketDecoder
import com.netpulse.monitor.crypto.PacketDecoder.toHexPreview
import com.netpulse.monitor.crypto.PacketDecoder.toHexString
import com.netpulse.monitor.model.CaptureBus
import com.netpulse.monitor.model.CaptureEvent
import com.netpulse.monitor.model.Direction
import com.netpulse.monitor.model.ProtocolType
import com.netpulse.monitor.storage.LogStorage
import com.netpulse.monitor.storage.PinManager
import com.netpulse.monitor.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class NetTraceVpnService : VpnService() {

    companion object {
        const val ACTION_START_VPN = "com.netpulse.monitor.ACTION_START_VPN"
        const val ACTION_STOP_VPN = "com.netpulse.monitor.ACTION_STOP_VPN"
        const val ACTION_SET_AUTO_STOP = "com.netpulse.monitor.ACTION_SET_AUTO_STOP"
        const val EXTRA_AUTO_STOP = "auto_stop_on_exit"

        private const val CHANNEL_ID = "nettrace_vpn_channel"
        private const val NOTIFICATION_ID = 1002
        private const val IDLE_AUTO_STOP_MS = 12_000L

        val TARGET_PACKAGES = listOf(
            "com.dts.freefireth",
            "com.dts.freefiremax"
        )

        fun hasUsageAccess(context: Context): Boolean {
            return runCatching {
                val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
                } else {
                    @Suppress("DEPRECATION")
                    appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
                }
                mode == AppOpsManager.MODE_ALLOWED
            }.getOrDefault(false)
        }
    }

    private data class FlowKey(
        val proto: Int,
        val srcIp: Int,
        val srcPort: Int,
        val dstIp: Int,
        val dstPort: Int
    )

    private sealed class NatEntry(val key: FlowKey) {
        abstract val lastActiveMs: Long
        abstract fun closeQuietly()
    }

    private class UdpNatEntry(
        key: FlowKey,
        val channel: DatagramChannel,
        var selKey: SelectionKey?,
        override var lastActiveMs: Long = System.currentTimeMillis()
    ) : NatEntry(key) {
        override fun closeQuietly() {
            runCatching { selKey?.cancel() }
            runCatching { channel.close() }
        }
    }

    private class TcpStreamTracker {
        private val buf = ByteArrayOutputStream()
        fun feedAndDrainFrames(chunk: ByteArray): List<ByteArray> {
            if (chunk.isEmpty()) return emptyList()
            val out = ArrayList<ByteArray>(2)
            buf.write(chunk)
            val data = buf.toByteArray()
            var off = 0
            while (off < data.size) {
                val rem = data.size - off
                if (rem >= 5) {
                    val b0 = data[off].toInt() and 0xFF
                    val b1 = data[off + 1].toInt() and 0xFF
                    val declared = ((data[off + 2].toInt() and 0xFF) shl 16) or
                        ((data[off + 3].toInt() and 0xFF) shl 8) or
                        (data[off + 4].toInt() and 0xFF)
                    if (b0 in 1..15 && b1 in 0..31 && declared in 1..0x100000) {
                        val frameLen = 5 + declared
                        if (rem < frameLen && rem <= 262_144) break
                        if (rem >= frameLen) {
                            out.add(data.copyOfRange(off, off + frameLen))
                            off += frameLen
                            continue
                        }
                    }
                }
                out.add(data.copyOfRange(off, data.size))
                off = data.size
            }
            buf.reset()
            if (off < data.size) {
                buf.write(data, off, data.size - off)
            }
            return out
        }
    }

    private class TcpNatEntry(
        key: FlowKey,
        val channel: SocketChannel,
        var selKey: SelectionKey?,
        var state: Int, // 1=CONNECTING, 2=ESTABLISHED, 3=CLOSING
        var clientNextSeq: Long,
        var serverSeq: Long,
        val outboundQueue: ArrayDeque<ByteArray> = ArrayDeque(),
        val c2sTracker: TcpStreamTracker = TcpStreamTracker(),
        val s2cTracker: TcpStreamTracker = TcpStreamTracker(),
        override var lastActiveMs: Long = System.currentTimeMillis()
    ) : NatEntry(key) {
        override fun closeQuietly() {
            runCatching { selKey?.cancel() }
            runCatching { channel.close() }
        }
    }

    private class RawVpnPacket(
        val isUdp: Boolean,
        val dir: Direction,
        val srcEndpoint: String,
        val dstEndpoint: String,
        val dstPort: Int,
        val data: ByteArray,
        val timestampMs: Long,
        val tracker: TcpStreamTracker? = null
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isRunning = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var logStorage: LogStorage
    private var tunInterface: ParcelFileDescriptor? = null
    private var tunOut: FileOutputStream? = null
    private var selector: Selector? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val inboundTunQueue = ConcurrentLinkedQueue<ByteArray>()
    private val natTable = ConcurrentHashMap<FlowKey, NatEntry>()

    private val decodeChannel = Channel<RawVpnPacket>(
        capacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val eventIdGen = AtomicLong(System.currentTimeMillis() + 500_000L)
    private val udpSeq = AtomicInteger(0)
    private val tcpSeq = AtomicInteger(0)
    private val ipIdGen = AtomicInteger(100)

    @Volatile private var tunReaderThread: Thread? = null
    @Volatile private var selectorThread: Thread? = null
    @Volatile private var vpnStartMs: Long = 0L
    @Volatile private var lastGameTrafficMs: Long = 0L
    @Volatile private var sawGameTraffic: Boolean = false
    @Volatile private var sawFreeFireForeground: Boolean = false
    @Volatile private var nonFfStreak: Int = 0

    private val timeFmtTl = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
    private val isoFmtTl = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
    }

    override fun onCreate() {
        super.onCreate()
        logStorage = LogStorage(this)
        PinManager.ensureLoaded(this)
        createNotificationChannel()
        val prefs = getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val autoStop = prefs.getBoolean("vpn_auto_stop_on_exit", true)
        CaptureBus.updateStats {
            it.copy(
                vpnAutoStopOnExit = autoStop,
                usageAccessGranted = hasUsageAccess(this)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_VPN -> {
                stopVpnEngine()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_AUTO_STOP -> {
                val enabled = intent.getBooleanExtra(EXTRA_AUTO_STOP, true)
                getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("vpn_auto_stop_on_exit", enabled).apply()
                CaptureBus.updateStats {
                    it.copy(vpnAutoStopOnExit = enabled, usageAccessGranted = hasUsageAccess(this))
                }
            }
            ACTION_START_VPN, null -> {
                val startedFg = runCatching {
                    startForeground(NOTIFICATION_ID, buildNotification("Passive VPN · Free Fire TUN active"))
                }.isSuccess
                if (!startedFg) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (isRunning.compareAndSet(false, true)) {
                    startVpnEngine()
                }
            }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        stopVpnEngine()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpnEngine()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun showToast(msg: String) {
        mainHandler.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }

    private fun startVpnEngine() {
        val builder = Builder()
            .setSession("NetTrace Passive Capture")
            .setMtu(1500)
            .addAddress("10.88.0.1", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")
            .setBlocking(true)

        val activeTargets = ArrayList<String>(2)
        for (pkg in TARGET_PACKAGES) {
            try {
                packageManager.getPackageInfo(pkg, 0)
                builder.addAllowedApplication(pkg)
                activeTargets.add(pkg)
            } catch (_: PackageManager.NameNotFoundException) {
            }
        }

        if (activeTargets.isEmpty()) {
            showToast("Free Fire বা Free Fire MAX ইনস্টল করা নেই — শুধুমাত্র এই ২টি অ্যাপের জন্য VPN কাজ করে।")
            isRunning.set(false)
            stopSelf()
            return
        }

        val pfd = runCatching { builder.establish() }.getOrNull()
        if (pfd == null) {
            showToast("VPN permission rejected or already in use.")
            isRunning.set(false)
            stopSelf()
            return
        }

        tunInterface = pfd
        tunOut = FileOutputStream(pfd.fileDescriptor)
        selector = runCatching { Selector.open() }.getOrNull()
        if (selector == null) {
            runCatching { pfd.close() }
            isRunning.set(false)
            stopSelf()
            return
        }

        vpnStartMs = System.currentTimeMillis()
        lastGameTrafficMs = vpnStartMs
        sawGameTraffic = false
        sawFreeFireForeground = false
        nonFfStreak = 0

        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NetTrace:VpnWakeLock").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        }

        CaptureBus.updateStats {
            it.copy(
                isVpnActive = true,
                vpnStartTimeMs = vpnStartMs,
                targetAppsActive = activeTargets.joinToString(", "),
                usageAccessGranted = hasUsageAccess(this)
            )
        }

        startDecodeWorker()
        startAutoStopWatcher()

        selectorThread = Thread(Runnable { runSelectorLoop() }, "NetTrace-Selector").apply {
            isDaemon = true
            start()
        }
        tunReaderThread = Thread(Runnable { runTunReaderLoop(pfd) }, "NetTrace-TunReader").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopVpnEngine() {
        if (!isRunning.getAndSet(false) && tunInterface == null) return
        runCatching { selector?.wakeup() }
        natTable.values.forEach { it.closeQuietly() }
        natTable.clear()
        inboundTunQueue.clear()
        runCatching { tunInterface?.close() }
        tunInterface = null
        tunOut = null
        runCatching { selector?.close() }
        selector = null
        runCatching { tunReaderThread?.interrupt() }
        runCatching { selectorThread?.interrupt() }
        tunReaderThread = null
        selectorThread = null
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
        Thread(Runnable { logStorage.flushAll() }, "NetTrace-Flush").apply {
            isDaemon = true
            start()
        }
        CaptureBus.updateStats { it.copy(isVpnActive = false, vpnStartTimeMs = 0L) }
    }

    private fun runTunReaderLoop(pfd: ParcelFileDescriptor) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val fis = FileInputStream(pfd.fileDescriptor)
        val buf = ByteArray(32768)
        try {
            while (isRunning.get()) {
                val n = fis.read(buf)
                if (n <= 0) {
                    if (!isRunning.get()) break
                    continue
                }
                val pkt = buf.copyOf(n)
                inboundTunQueue.offer(pkt)
                selector?.wakeup()
            }
        } catch (_: Throwable) {
        }
    }

    private fun runSelectorLoop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val sel = selector ?: return
        val readBuf = ByteBuffer.allocate(32768)
        var lastSweepMs = System.currentTimeMillis()

        try {
            while (isRunning.get() && sel.isOpen) {
                var pkt = inboundTunQueue.poll()
                while (pkt != null) {
                    handleTunPacket(pkt, sel)
                    pkt = inboundTunQueue.poll()
                }

                val ready = sel.select(40L)
                if (ready > 0) {
                    val iter = sel.selectedKeys().iterator()
                    while (iter.hasNext()) {
                        val sk = iter.next()
                        iter.remove()
                        if (!sk.isValid) continue
                        val entry = sk.attachment() as? NatEntry ?: continue
                        when (entry) {
                            is UdpNatEntry -> if (sk.isReadable) handleUdpUpstreamRead(entry, readBuf)
                            is TcpNatEntry -> {
                                if (sk.isConnectable) handleTcpConnectFinish(entry, sk)
                                if (sk.isValid && sk.isWritable) handleTcpUpstreamWrite(entry, sk)
                                if (sk.isValid && sk.isReadable) handleTcpUpstreamRead(entry, readBuf)
                            }
                        }
                    }
                }

                val now = System.currentTimeMillis()
                if (now - lastSweepMs >= 5000L) {
                    lastSweepMs = now
                    sweepIdleNat(now)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun sweepIdleNat(now: Long) {
        val it = natTable.entries.iterator()
        while (it.hasNext()) {
            val (k, v) = it.next()
            val maxIdle = if (v is UdpNatEntry) 90_000L else 180_000L
            if (now - v.lastActiveMs > maxIdle) {
                v.closeQuietly()
                it.remove()
            }
        }
    }

    private fun handleTunPacket(pkt: ByteArray, sel: Selector) {
        if (pkt.size < 20) return
        val version = (pkt[0].toInt() and 0xF0) ushr 4
        if (version != 4) return
        val ihl = (pkt[0].toInt() and 0x0F) * 4
        if (ihl < 20 || pkt.size < ihl) return
        val totalLen = minOf(pkt.size, readU16(pkt, 2))
        val proto = pkt[9].toInt() and 0xFF
        val srcIp = readI32(pkt, 12)
        val dstIp = readI32(pkt, 16)

        when (proto) {
            17 -> handleTunUdp(pkt, ihl, totalLen, srcIp, dstIp, sel)
            6 -> handleTunTcp(pkt, ihl, totalLen, srcIp, dstIp, sel)
        }
    }

    private fun handleTunUdp(pkt: ByteArray, ihl: Int, totalLen: Int, srcIp: Int, dstIp: Int, sel: Selector) {
        if (totalLen < ihl + 8) return
        val srcPort = readU16(pkt, ihl)
        val dstPort = readU16(pkt, ihl + 2)
        val udpLen = readU16(pkt, ihl + 4)
        val end = minOf(totalLen, ihl + udpLen)
        if (end <= ihl + 8) return
        val payload = pkt.copyOfRange(ihl + 8, end)

        lastGameTrafficMs = System.currentTimeMillis()
        if (dstPort != 53) sawGameTraffic = true

        val key = FlowKey(17, srcIp, srcPort, dstIp, dstPort)
        var entry = natTable[key] as? UdpNatEntry
        if (entry == null || !entry.channel.isOpen) {
            val ch = runCatching {
                DatagramChannel.open().apply {
                    configureBlocking(false)
                    socket().receiveBufferSize = 524_288
                    socket().sendBufferSize = 524_288
                    protect(socket())
                    connect(InetSocketAddress(intToInet4(dstIp), dstPort))
                }
            }.getOrNull() ?: return
            val sk = runCatching { ch.register(sel, SelectionKey.OP_READ) }.getOrNull()
            if (sk == null) {
                runCatching { ch.close() }
                return
            }
            entry = UdpNatEntry(key, ch, sk)
            sk.attach(entry)
            natTable[key] = entry
        }
        entry.lastActiveMs = System.currentTimeMillis()

        // Zero-lag wire-first forward before decode queue
        runCatching { entry.channel.write(ByteBuffer.wrap(payload)) }.onFailure {
            natTable.remove(key)
            entry.closeQuietly()
            return
        }

        if (CaptureBus.stats.value.captureUdp) {
            decodeChannel.trySend(
                RawVpnPacket(
                    isUdp = true,
                    dir = Direction.C2S,
                    srcEndpoint = "${ipToString(srcIp)}:$srcPort",
                    dstEndpoint = "${ipToString(dstIp)}:$dstPort",
                    dstPort = dstPort,
                    data = payload,
                    timestampMs = entry.lastActiveMs
                )
            )
        }
    }

    private fun handleUdpUpstreamRead(entry: UdpNatEntry, readBuf: ByteBuffer) {
        try {
            while (true) {
                readBuf.clear()
                val n = entry.channel.read(readBuf)
                if (n <= 0) break
                val payload = ByteArray(n)
                readBuf.flip()
                readBuf.get(payload)
                val now = System.currentTimeMillis()
                entry.lastActiveMs = now
                lastGameTrafficMs = now
                if (entry.key.dstPort != 53) sawGameTraffic = true

                val tunPkt = buildUdpIpv4Packet(
                    srcIp = entry.key.dstIp,
                    srcPort = entry.key.dstPort,
                    dstIp = entry.key.srcIp,
                    dstPort = entry.key.srcPort,
                    payload = payload
                )
                writeToTun(tunPkt)

                if (CaptureBus.stats.value.captureUdp) {
                    decodeChannel.trySend(
                        RawVpnPacket(
                            isUdp = true,
                            dir = Direction.S2C,
                            srcEndpoint = "${ipToString(entry.key.dstIp)}:${entry.key.dstPort}",
                            dstEndpoint = "${ipToString(entry.key.srcIp)}:${entry.key.srcPort}",
                            dstPort = entry.key.dstPort,
                            data = payload,
                            timestampMs = now
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            natTable.remove(entry.key)
            entry.closeQuietly()
        }
    }

    private fun handleTunTcp(pkt: ByteArray, ihl: Int, totalLen: Int, srcIp: Int, dstIp: Int, sel: Selector) {
        if (totalLen < ihl + 20) return
        val srcPort = readU16(pkt, ihl)
        val dstPort = readU16(pkt, ihl + 2)
        val seq = readU32(pkt, ihl + 4)
        val dataOff = ((pkt[ihl + 12].toInt() and 0xF0) ushr 4) * 4
        if (dataOff < 20 || ihl + dataOff > totalLen) return
        val flags = pkt[ihl + 13].toInt() and 0x3F
        val isSyn = (flags and 0x02) != 0
        val isRst = (flags and 0x04) != 0
        val isFin = (flags and 0x01) != 0
        val isAck = (flags and 0x10) != 0

        val payload = if (ihl + dataOff < totalLen) pkt.copyOfRange(ihl + dataOff, totalLen) else ByteArray(0)
        val now = System.currentTimeMillis()
        lastGameTrafficMs = now
        if (dstPort != 53) sawGameTraffic = true

        val key = FlowKey(6, srcIp, srcPort, dstIp, dstPort)
        var entry = natTable[key] as? TcpNatEntry

        if (isSyn && !isAck) {
            entry?.let {
                natTable.remove(key)
                it.closeQuietly()
            }
            val ch = runCatching {
                SocketChannel.open().apply {
                    configureBlocking(false)
                    socket().tcpNoDelay = true
                    socket().receiveBufferSize = 262_144
                    socket().sendBufferSize = 262_144
                    protect(socket())
                    connect(InetSocketAddress(intToInet4(dstIp), dstPort))
                }
            }.getOrNull() ?: return

            val initServerSeq = (System.nanoTime() and 0x7FFFFFFFL)
            val created = TcpNatEntry(
                key = key,
                channel = ch,
                selKey = null,
                state = 1,
                clientNextSeq = (seq + 1L) and 0xFFFFFFFFL,
                serverSeq = initServerSeq
            )
            val ops = if (ch.isConnected) SelectionKey.OP_READ else SelectionKey.OP_CONNECT
            val sk = runCatching { ch.register(sel, ops, created) }.getOrNull()
            if (sk == null) {
                runCatching { ch.close() }
                return
            }
            created.selKey = sk
            natTable[key] = created
            if (ch.isConnected) {
                completeTcpHandshake(created, sk)
            }
            return
        }

        if (entry == null) {
            if (!isRst) {
                val rst = buildTcpIpv4Packet(dstIp, dstPort, srcIp, srcPort, 0L, (seq + 1L) and 0xFFFFFFFFL, 0x14, ByteArray(0))
                writeToTun(rst)
            }
            return
        }

        entry.lastActiveMs = now

        if (isRst) {
            natTable.remove(key)
            entry.closeQuietly()
            return
        }

        if (payload.isNotEmpty()) {
            val seqAdvance = ((seq + payload.size.toLong()) - entry.clientNextSeq) and 0xFFFFFFFFL
            if (seqAdvance == 0L || seqAdvance > 0x7FFFFFFFL) {
                // Already received segment (retransmission): re-ACK cleanly without duplicating stream bytes
                val dupAck = buildTcpIpv4Packet(
                    dstIp, dstPort, srcIp, srcPort,
                    entry.serverSeq, entry.clientNextSeq, 0x10, ByteArray(0)
                )
                writeToTun(dupAck)
                return
            }
            val expectedEnd = (seq + payload.size.toLong()) and 0xFFFFFFFFL
            entry.clientNextSeq = expectedEnd
            if (entry.state == 2) {
                enqueueTcpOutbound(entry, payload)
                // Send immediate ACK back to app so zero window stall occurs
                val ackPkt = buildTcpIpv4Packet(
                    dstIp, dstPort, srcIp, srcPort,
                    entry.serverSeq, entry.clientNextSeq, 0x10, ByteArray(0)
                )
                writeToTun(ackPkt)

                if (CaptureBus.stats.value.captureTcp) {
                    decodeChannel.trySend(
                        RawVpnPacket(
                            isUdp = false,
                            dir = Direction.C2S,
                            srcEndpoint = "${ipToString(srcIp)}:$srcPort",
                            dstEndpoint = "${ipToString(dstIp)}:$dstPort",
                            dstPort = dstPort,
                            data = payload,
                            timestampMs = now,
                            tracker = entry.c2sTracker
                        )
                    )
                }
            }
        }

        if (isFin) {
            entry.clientNextSeq = (entry.clientNextSeq + 1L) and 0xFFFFFFFFL
            val finAck = buildTcpIpv4Packet(
                dstIp, dstPort, srcIp, srcPort,
                entry.serverSeq, entry.clientNextSeq, 0x11, ByteArray(0)
            )
            entry.serverSeq = (entry.serverSeq + 1L) and 0xFFFFFFFFL
            writeToTun(finAck)
            natTable.remove(key)
            entry.closeQuietly()
        }
    }

    private fun handleTcpConnectFinish(entry: TcpNatEntry, sk: SelectionKey) {
        val ok = runCatching { entry.channel.finishConnect() }.getOrDefault(false)
        if (!ok) {
            val rst = buildTcpIpv4Packet(
                entry.key.dstIp, entry.key.dstPort,
                entry.key.srcIp, entry.key.srcPort,
                entry.serverSeq, entry.clientNextSeq, 0x14, ByteArray(0)
            )
            writeToTun(rst)
            natTable.remove(entry.key)
            entry.closeQuietly()
            return
        }
        completeTcpHandshake(entry, sk)
    }

    private fun completeTcpHandshake(entry: TcpNatEntry, sk: SelectionKey) {
        entry.state = 2
        val synAck = buildTcpIpv4Packet(
            entry.key.dstIp, entry.key.dstPort,
            entry.key.srcIp, entry.key.srcPort,
            entry.serverSeq, entry.clientNextSeq, 0x12, ByteArray(0)
        )
        entry.serverSeq = (entry.serverSeq + 1L) and 0xFFFFFFFFL
        writeToTun(synAck)
        runCatching {
            sk.interestOps(if (entry.outboundQueue.isEmpty()) SelectionKey.OP_READ else (SelectionKey.OP_READ or SelectionKey.OP_WRITE))
        }
    }

    private fun enqueueTcpOutbound(entry: TcpNatEntry, payload: ByteArray) {
        if (entry.outboundQueue.isEmpty()) {
            val bb = ByteBuffer.wrap(payload)
            val writtenOk = runCatching { entry.channel.write(bb) }.isSuccess
            if (!writtenOk) {
                natTable.remove(entry.key)
                entry.closeQuietly()
                return
            }
            if (!bb.hasRemaining()) return
            val rem = ByteArray(bb.remaining())
            bb.get(rem)
            entry.outboundQueue.addLast(rem)
        } else {
            entry.outboundQueue.addLast(payload)
        }
        runCatching {
            entry.selKey?.let { if (it.isValid) it.interestOps(SelectionKey.OP_READ or SelectionKey.OP_WRITE) }
        }
    }

    private fun handleTcpUpstreamWrite(entry: TcpNatEntry, sk: SelectionKey) {
        try {
            while (entry.outboundQueue.isNotEmpty()) {
                val head = entry.outboundQueue.peekFirst() ?: break
                val bb = ByteBuffer.wrap(head)
                entry.channel.write(bb)
                if (bb.hasRemaining()) {
                    val rem = ByteArray(bb.remaining())
                    bb.get(rem)
                    entry.outboundQueue.pollFirst()
                    entry.outboundQueue.addFirst(rem)
                    return
                }
                entry.outboundQueue.pollFirst()
            }
            if (sk.isValid) sk.interestOps(SelectionKey.OP_READ)
        } catch (_: Throwable) {
            natTable.remove(entry.key)
            entry.closeQuietly()
        }
    }

    private fun handleTcpUpstreamRead(entry: TcpNatEntry, readBuf: ByteBuffer) {
        try {
            readBuf.clear()
            val n = entry.channel.read(readBuf)
            if (n < 0) {
                val fin = buildTcpIpv4Packet(
                    entry.key.dstIp, entry.key.dstPort,
                    entry.key.srcIp, entry.key.srcPort,
                    entry.serverSeq, entry.clientNextSeq, 0x11, ByteArray(0)
                )
                entry.serverSeq = (entry.serverSeq + 1L) and 0xFFFFFFFFL
                writeToTun(fin)
                natTable.remove(entry.key)
                entry.closeQuietly()
                return
            }
            if (n == 0) return

            val allBytes = ByteArray(n)
            readBuf.flip()
            readBuf.get(allBytes)
            val now = System.currentTimeMillis()
            entry.lastActiveMs = now
            lastGameTrafficMs = now
            sawGameTraffic = true

            // Segment to MSS=1380 so every IPv4+TCP frame fits inside MTU 1500
            var off = 0
            val mss = 1380
            while (off < allBytes.size) {
                val segLen = minOf(mss, allBytes.size - off)
                val seg = allBytes.copyOfRange(off, off + segLen)
                val pkt = buildTcpIpv4Packet(
                    entry.key.dstIp, entry.key.dstPort,
                    entry.key.srcIp, entry.key.srcPort,
                    entry.serverSeq, entry.clientNextSeq, 0x18, seg
                )
                entry.serverSeq = (entry.serverSeq + segLen.toLong()) and 0xFFFFFFFFL
                writeToTun(pkt)
                off += segLen
            }

            if (CaptureBus.stats.value.captureTcp) {
                decodeChannel.trySend(
                    RawVpnPacket(
                        isUdp = false,
                        dir = Direction.S2C,
                        srcEndpoint = "${ipToString(entry.key.dstIp)}:${entry.key.dstPort}",
                        dstEndpoint = "${ipToString(entry.key.srcIp)}:${entry.key.srcPort}",
                        dstPort = entry.key.dstPort,
                        data = allBytes,
                        timestampMs = now,
                        tracker = entry.s2cTracker
                    )
                )
            }
        } catch (_: Throwable) {
            natTable.remove(entry.key)
            entry.closeQuietly()
        }
    }

    private fun writeToTun(pkt: ByteArray) {
        val out = tunOut ?: return
        runCatching {
            out.write(pkt)
            out.flush()
        }
    }

    private fun startDecodeWorker() {
        serviceScope.launch(Dispatchers.Default) {
            for (item in decodeChannel) {
                if (!isRunning.get()) break
                runCatching {
                    if (item.isUdp) processVpnUdp(item) else processVpnTcp(item)
                }
                logStorage.flushPending(force = false)
            }
        }
    }

    private fun processVpnUdp(item: RawVpnPacket) {
        val seq = udpSeq.incrementAndGet()
        val isoTs = isoFmtTl.get()?.format(Date(item.timestampMs)) ?: ""
        val timeTs = timeFmtTl.get()?.format(Date(item.timestampMs)) ?: ""
        val pktHex = item.data.toHexPreview(2048)

        if (item.dstPort == 53) {
            val qName = PacketDecoder.parseDnsQueryName(item.data)
            val ev = CaptureEvent(
                id = eventIdGen.incrementAndGet(),
                seq = seq,
                timestamp = timeTs,
                protocol = ProtocolType.UDP,
                direction = item.dir,
                endpoint = "${item.srcEndpoint} → ${item.dstEndpoint}",
                summary = "DNS ${item.dir} ${qName ?: "query"} (${item.data.size}B)",
                lengthBytes = item.data.size,
                hexPreview = item.data.toHexPreview(160),
                wireHex = pktHex,
                decodedMethod = "DNS",
                actionCategory = "CTRL",
                actionTag = "DNS",
                captureSource = "VPN"
            )
            logStorage.appendCategoryEvent(ev)
            CaptureBus.updateStats { it.copy(udpCount = it.udpCount + 1, totalBytes = it.totalBytes + item.data.size) }
            CaptureBus.emitEvent(ev)
            return
        }

        val rawEntry = JSONObject().apply {
            put("seq", seq)
            put("timestamp", isoTs)
            put("source", "vpn")
            put("direction", item.dir.name)
            put("from", item.srcEndpoint)
            put("to", item.dstEndpoint)
            put("length", item.data.size)
            put("packet_hex", pktHex)
        }
        logStorage.appendEntry(LogStorage.UDP_FILE, rawEntry)

        val decoded = PacketDecoder.decodeUdpPacket(item.data)
        val pins = PinManager.ensureLoaded(this)
        val pinTag = decoded.cmd?.let { pins[it] }
        val action = PacketDecoder.classifyUdpAction(decoded, item.dir.name, item.data.size, pinTag)

        var detailJsonStr: String? = null
        if (decoded.decoded) {
            val decEntry = JSONObject().apply {
                put("seq", seq)
                put("timestamp", isoTs)
                put("source", "vpn")
                put("direction", item.dir.name)
                put("from", item.srcEndpoint)
                put("to", item.dstEndpoint)
                put("length", item.data.size)
                put("packet_hex", pktHex)
                put("cmd", decoded.cmd)
                put("cmd_name", decoded.cmdName)
                put("action_category", action.category)
                put("action_tag", action.tag)
                put("layout", decoded.layout)
                decoded.sendOption?.let { put("send_option", it) }
                decoded.orderId?.let { put("order_id", it) }
                decoded.flags?.let { put("flags", it) }
                put("encrypted", decoded.encrypted)
                put("crc7_ok", decoded.crc7Ok)
                put("method", decoded.method)
                decoded.plainBytes?.let { put("plain_hex", it.toHexPreview(2048)) }
                if (!decoded.plainText.isNullOrBlank()) put("plain_text", decoded.plainText)
                if (decoded.tree.isNotEmpty()) put("protobuf", PacketDecoder.protobufTreeToJson(decoded.tree))
            }
            logStorage.appendEntry(LogStorage.UDP_DECODED_FILE, decEntry)
            detailJsonStr = decEntry.toString(2)
        }

        val orderSuffix = decoded.orderId?.let { " #$it" } ?: ""
        val ev = CaptureEvent(
            id = eventIdGen.incrementAndGet(),
            seq = seq,
            timestamp = timeTs,
            protocol = ProtocolType.UDP,
            direction = item.dir,
            endpoint = "${item.srcEndpoint} → ${item.dstEndpoint}",
            summary = if (decoded.decoded) {
                "UDP ${item.dir} [${action.tag}] ${decoded.cmdName}$orderSuffix (${item.data.size}B)"
            } else {
                "UDP ${item.dir} [${action.tag}] (${item.data.size}B)"
            },
            lengthBytes = item.data.size,
            hexPreview = item.data.toHexPreview(160),
            wireHex = pktHex,
            decryptedHex = decoded.plainBytes?.toHexPreview(4096) ?: "",
            asciiPreview = decoded.plainText?.take(240) ?: toAsciiPreview(decoded.plainBytes ?: item.data),
            decodedMethod = decoded.method,
            cmdId = decoded.cmd,
            cmdName = decoded.cmdName,
            actionCategory = action.category,
            actionTag = action.tag,
            captureSource = "VPN",
            crc7Ok = decoded.crc7Ok,
            protobufTree = decoded.tree,
            rawJson = (detailJsonStr ?: rawEntry.toString(2)).take(4000)
        )
        logStorage.appendCategoryEvent(ev)
        CaptureBus.updateStats { st ->
            st.copy(
                udpCount = st.udpCount + 1,
                udpDecodedCount = st.udpDecodedCount + if (decoded.decoded) 1 else 0,
                totalBytes = st.totalBytes + item.data.size,
                activeMatchTarget = if (item.dir == Direction.C2S && item.dstPort != 53) item.dstEndpoint else st.activeMatchTarget
            )
        }
        CaptureBus.emitEvent(ev)
    }

    private fun processVpnTcp(item: RawVpnPacket) {
        val frames = item.tracker?.feedAndDrainFrames(item.data) ?: listOf(item.data)
        for (frame in frames) {
            if (frame.size < 2) continue
            val seq = tcpSeq.incrementAndGet()
            val isoTs = isoFmtTl.get()?.format(Date(item.timestampMs)) ?: ""
            val timeTs = timeFmtTl.get()?.format(Date(item.timestampMs)) ?: ""
            val ptype = frame.copyOfRange(0, 2).toHexString()
            if (ptype in PacketDecoder.SKIP_PACKET_TYPES) continue

            val sni = PacketDecoder.extractTlsClientHelloSni(frame)
            if (sni != null) {
                val tlsEntry = JSONObject().apply {
                    put("seq", seq)
                    put("timestamp", isoTs)
                    put("source", "vpn")
                    put("direction", item.dir.name)
                    put("type", "TLS_HTTPS")
                    put("sni", sni)
                    put("endpoint", item.dstEndpoint)
                    put("length", frame.size)
                    put("packet_hex", frame.toHexPreview(512))
                }
                logStorage.appendEntry(LogStorage.TCP_FILE, tlsEntry)
                val ev = CaptureEvent(
                    id = eventIdGen.incrementAndGet(),
                    seq = seq,
                    timestamp = timeTs,
                    protocol = ProtocolType.TCP,
                    direction = item.dir,
                    endpoint = "$sni (${item.dstEndpoint})",
                    summary = "TLS_HTTPS → $sni (${frame.size}B)",
                    lengthBytes = frame.size,
                    hexPreview = frame.toHexPreview(160),
                    wireHex = frame.toHexPreview(1024),
                    decodedMethod = "TLS_HTTPS",
                    actionCategory = "LOBBY",
                    actionTag = "TLS_HTTPS",
                    captureSource = "VPN",
                    rawJson = tlsEntry.toString(2)
                )
                logStorage.appendCategoryEvent(ev)
                CaptureBus.updateStats {
                    it.copy(
                        tcpCount = it.tcpCount + 1,
                        tlsHttpsCount = it.tlsHttpsCount + 1,
                        lastTlsSni = sni,
                        totalBytes = it.totalBytes + frame.size
                    )
                }
                CaptureBus.emitEvent(ev)
                continue
            }

            // Scan unencrypted HTTP over TCP & /MajorLogin field 22/23 session_keys
            val httpTcp = PacketDecoder.tryParseUnencryptedHttpTcp(frame)
            if (httpTcp != null) {
                var gotSessionKey = false
                httpTcp.majorLoginKeys?.let { (k, v) ->
                    gotSessionKey = true
                    PacketDecoder.sessionKey = k
                    PacketDecoder.sessionIv = v
                    val keyHex = k.toHexString().uppercase(Locale.US)
                    val obj = JSONObject().apply {
                        put("timestamp", isoTs)
                        put("source", "VPN_MajorLogin")
                        put("key_hex", keyHex)
                        put("iv_hex", v.toHexString().uppercase(Locale.US))
                    }
                    logStorage.appendEntry(LogStorage.SESSION_KEYS_FILE, obj)
                    CaptureBus.updateStats { it.copy(keysCount = it.keysCount + 1, activeSessionKeyHex = keyHex) }
                }
                val httpEntry = JSONObject().apply {
                    put("seq", seq)
                    put("timestamp", isoTs)
                    put("source", "vpn_tcp_http")
                    put("direction", item.dir.name)
                    put("summary", httpTcp.summary)
                    put("length", frame.size)
                    put("packet_hex", frame.toHexPreview(4096))
                }
                logStorage.appendEntry(LogStorage.TCP_FILE, httpEntry)
                val ev = CaptureEvent(
                    id = eventIdGen.incrementAndGet(),
                    seq = seq,
                    timestamp = timeTs,
                    protocol = ProtocolType.TCP,
                    direction = item.dir,
                    endpoint = "${item.srcEndpoint} → ${item.dstEndpoint}",
                    summary = "${if (gotSessionKey) "SESSION_KEY · " else ""}${httpTcp.summary}",
                    lengthBytes = frame.size,
                    hexPreview = frame.toHexPreview(160),
                    wireHex = frame.toHexPreview(4096),
                    decodedMethod = if (gotSessionKey) "SESSION_KEY" else "HTTP_API",
                    actionCategory = "LOBBY",
                    actionTag = if (gotSessionKey) "SESSION_KEY" else "HTTP_API",
                    captureSource = "VPN",
                    rawJson = httpEntry.toString(2).take(4000)
                )
                logStorage.appendCategoryEvent(ev)
                CaptureBus.updateStats { it.copy(tcpCount = it.tcpCount + 1, totalBytes = it.totalBytes + frame.size) }
                CaptureBus.emitEvent(ev)
                continue
            }

            // Passive 16B/32B UDP key extraction from 0300 / 0e00 match frames (zero modification!)
            var isMatchRoute = false
            var foundNewKey = false
            if (frame.size > 5 && ptype in PacketDecoder.MATCH_FRAME_TYPES) {
                val info = PacketDecoder.extractAllUdpInfoFromMatchFrame(frame.copyOfRange(5, frame.size))
                if (info.server != null) isMatchRoute = true
                if (info.keys.isNotEmpty() || info.masks.isNotEmpty()) {
                    foundNewKey = info.keys.isNotEmpty()
                    PacketDecoder.setUdpSessionKeys(info.keys, info.masks)
                    val maskLbl = info.masks.joinToString(",").ifEmpty { "auto" }
                    for (k in info.keys) {
                        val kh = k.toHexString().uppercase(Locale.US)
                        logStorage.appendEntry(LogStorage.UDP_KEYS_FILE, JSONObject().apply {
                            put("timestamp", isoTs)
                            put("source", "VPN_$ptype")
                            put("key_hex", kh)
                            put("mask", maskLbl)
                            put("server", info.server ?: "?")
                        })
                        CaptureBus.updateStats {
                            it.copy(
                                activeUdpKeyHex = kh,
                                activeUdpMask = maskLbl,
                                activeMatchTarget = info.server ?: it.activeMatchTarget
                            )
                        }
                    }
                }
            }

            val dec = PacketDecoder.decodeTcpFrame(frame)
            val tag = when {
                foundNewKey -> "SESSION_KEY"
                isMatchRoute -> "MATCH_ROUTE"
                dec.tree.isNotEmpty() -> "LOBBY_PROTO"
                else -> "LOBBY_FRAME"
            }

            val rawTcpEntry = JSONObject().apply {
                put("seq", seq)
                put("timestamp", isoTs)
                put("source", "vpn")
                put("direction", item.dir.name)
                put("type", ptype)
                put("from", item.srcEndpoint)
                put("to", item.dstEndpoint)
                put("length", frame.size)
                put("decode", dec.method ?: JSONObject.NULL)
                put("packet_hex", frame.toHexPreview(4096))
            }
            logStorage.appendEntry(LogStorage.TCP_FILE, rawTcpEntry)

            if (dec.tree.isNotEmpty() || !dec.plainText.isNullOrBlank() || dec.plainBytes != null) {
                val decObj = JSONObject().apply {
                    put("seq", seq)
                    put("timestamp", isoTs)
                    put("source", "vpn")
                    put("direction", item.dir.name)
                    put("type", ptype)
                    put("length", frame.size)
                    put("decode", dec.method ?: tag)
                    dec.plainBytes?.let { put("plain_hex", it.toHexPreview(4096)) }
                    if (!dec.plainText.isNullOrBlank()) put("plain_text", dec.plainText)
                    if (dec.tree.isNotEmpty()) put("protobuf_tree", PacketDecoder.protobufTreeToJson(dec.tree))
                }
                logStorage.appendEntry(LogStorage.TCP_DECODED_FILE, decObj)
            }

            val ev = CaptureEvent(
                id = eventIdGen.incrementAndGet(),
                seq = seq,
                timestamp = timeTs,
                protocol = ProtocolType.TCP,
                direction = item.dir,
                endpoint = if (item.dir == Direction.C2S) item.dstEndpoint else item.srcEndpoint,
                summary = "TCP ${item.dir} [$tag] type=$ptype (${frame.size}B)",
                lengthBytes = frame.size,
                hexPreview = frame.toHexPreview(160),
                wireHex = frame.toHexPreview(4096),
                decryptedHex = dec.plainBytes?.toHexPreview(4096) ?: "",
                asciiPreview = dec.plainText?.take(240) ?: toAsciiPreview(dec.plainBytes ?: frame),
                decodedMethod = dec.method ?: tag,
                actionCategory = "LOBBY",
                actionTag = tag,
                captureSource = "VPN",
                protobufTree = dec.tree,
                rawJson = rawTcpEntry.toString(2).take(4000)
            )
            logStorage.appendCategoryEvent(ev)
            CaptureBus.updateStats { st ->
                st.copy(
                    tcpCount = st.tcpCount + 1,
                    tcpDecodedCount = st.tcpDecodedCount + if (dec.tree.isNotEmpty() || !dec.plainText.isNullOrBlank()) 1 else 0,
                    totalBytes = st.totalBytes + frame.size,
                    activeOnlineTarget = if (item.dir == Direction.C2S && item.dstPort != 443 && item.dstPort != 80) item.dstEndpoint else st.activeOnlineTarget
                )
            }
            CaptureBus.emitEvent(ev)
        }
    }

    private fun startAutoStopWatcher() {
        serviceScope.launch {
            while (isRunning.get()) {
                delay(2500L)
                if (!isRunning.get()) break
                val st = CaptureBus.stats.value
                if (!st.vpnAutoStopOnExit) continue

                val usageGranted = hasUsageAccess(this@NetTraceVpnService)
                if (usageGranted != st.usageAccessGranted) {
                    CaptureBus.updateStats { it.copy(usageAccessGranted = usageGranted) }
                }

                if (usageGranted) {
                    val fgPkg = queryForegroundPackage()
                    if (fgPkg != null && fgPkg in TARGET_PACKAGES) {
                        sawFreeFireForeground = true
                        nonFfStreak = 0
                    } else if (sawFreeFireForeground && fgPkg != null && fgPkg != packageName) {
                        nonFfStreak++
                        if (nonFfStreak >= 3) {
                            showToast("Free Fire বন্ধ হয়েছে — NetTrace VPN অটো-স্টপ হয়েছে")
                            stopVpnEngine()
                            stopSelf()
                            break
                        }
                    }
                } else {
                    val now = System.currentTimeMillis()
                    if (sawGameTraffic && (now - lastGameTrafficMs) >= IDLE_AUTO_STOP_MS) {
                        showToast("12s Free Fire idle — NetTrace VPN অটো-স্টপ হয়েছে")
                        stopVpnEngine()
                        stopSelf()
                        break
                    }
                }
            }
        }
    }

    private fun queryForegroundPackage(): String? {
        return runCatching {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val events = usm.queryEvents(end - 15_000L, end)
            val ev = UsageEvents.Event()
            var lastPkg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                @Suppress("DEPRECATION")
                if (ev.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED)
                ) {
                    lastPkg = ev.packageName
                }
            }
            lastPkg
        }.getOrNull()
    }

    private fun toAsciiPreview(bytes: ByteArray): String {
        val limit = minOf(bytes.size, 160)
        if (limit <= 0) return ""
        val sb = StringBuilder(limit)
        for (i in 0 until limit) {
            val c = bytes[i].toInt() and 0xFF
            sb.append(if (c in 32..126) c.toChar() else '.')
        }
        return sb.toString()
    }

    private fun readU16(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    private fun readI32(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)
    }

    private fun readU32(b: ByteArray, off: Int): Long {
        return readI32(b, off).toLong() and 0xFFFFFFFFL
    }

    private fun writeI32(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v ushr 24) and 0xFF).toByte()
        b[off + 1] = ((v ushr 16) and 0xFF).toByte()
        b[off + 2] = ((v ushr 8) and 0xFF).toByte()
        b[off + 3] = (v and 0xFF).toByte()
    }

    private fun writeU16(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v ushr 8) and 0xFF).toByte()
        b[off + 1] = (v and 0xFF).toByte()
    }

    private fun intToInet4(ip: Int): InetAddress {
        val addr = byteArrayOf(
            ((ip ushr 24) and 0xFF).toByte(),
            ((ip ushr 16) and 0xFF).toByte(),
            ((ip ushr 8) and 0xFF).toByte(),
            (ip and 0xFF).toByte()
        )
        return Inet4Address.getByAddress(addr)
    }

    private fun ipToString(ip: Int): String {
        return "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}"
    }

    private fun checksum16(sumIn: Long): Int {
        var sum = sumIn
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun computeIpHeaderChecksum(pkt: ByteArray, ihl: Int): Int {
        var sum = 0L
        var i = 0
        while (i < ihl) {
            if (i != 10) {
                sum += (((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)).toLong()
            }
            i += 2
        }
        return checksum16(sum)
    }

    private fun computeTransportChecksum(srcIp: Int, dstIp: Int, proto: Int, seg: ByteArray, segOffset: Int, segLen: Int): Int {
        var sum = 0L
        sum += ((srcIp ushr 16) and 0xFFFF).toLong()
        sum += (srcIp and 0xFFFF).toLong()
        sum += ((dstIp ushr 16) and 0xFFFF).toLong()
        sum += (dstIp and 0xFFFF).toLong()
        sum += (proto and 0xFF).toLong()
        sum += (segLen and 0xFFFF).toLong()
        var i = 0
        while (i + 1 < segLen) {
            val hi = seg[segOffset + i].toInt() and 0xFF
            val lo = seg[segOffset + i + 1].toInt() and 0xFF
            sum += ((hi shl 8) or lo).toLong()
            i += 2
        }
        if (i < segLen) {
            sum += ((seg[segOffset + i].toInt() and 0xFF) shl 8).toLong()
        }
        return checksum16(sum)
    }

    private fun buildUdpIpv4Packet(srcIp: Int, srcPort: Int, dstIp: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val totalLen = 28 + payload.size
        val pkt = ByteArray(totalLen)
        pkt[0] = 0x45.toByte()
        pkt[1] = 0x00
        writeU16(pkt, 2, totalLen)
        writeU16(pkt, 4, ipIdGen.incrementAndGet() and 0xFFFF)
        writeU16(pkt, 6, 0x4000)
        pkt[8] = 64.toByte()
        pkt[9] = 17.toByte()
        writeI32(pkt, 12, srcIp)
        writeI32(pkt, 16, dstIp)
        writeU16(pkt, 10, computeIpHeaderChecksum(pkt, 20))

        writeU16(pkt, 20, srcPort)
        writeU16(pkt, 22, dstPort)
        writeU16(pkt, 24, 8 + payload.size)
        writeU16(pkt, 26, 0)
        System.arraycopy(payload, 0, pkt, 28, payload.size)
        val udpSum = computeTransportChecksum(srcIp, dstIp, 17, pkt, 20, 8 + payload.size)
        writeU16(pkt, 26, if (udpSum == 0) 0xFFFF else udpSum)
        return pkt
    }

    private fun buildTcpIpv4Packet(
        srcIp: Int,
        srcPort: Int,
        dstIp: Int,
        dstPort: Int,
        seq: Long,
        ack: Long,
        flags: Int,
        payload: ByteArray
    ): ByteArray {
        val totalLen = 40 + payload.size
        val pkt = ByteArray(totalLen)
        pkt[0] = 0x45.toByte()
        pkt[1] = 0x00
        writeU16(pkt, 2, totalLen)
        writeU16(pkt, 4, ipIdGen.incrementAndGet() and 0xFFFF)
        writeU16(pkt, 6, 0x4000)
        pkt[8] = 64.toByte()
        pkt[9] = 6.toByte()
        writeI32(pkt, 12, srcIp)
        writeI32(pkt, 16, dstIp)
        writeU16(pkt, 10, computeIpHeaderChecksum(pkt, 20))

        writeU16(pkt, 20, srcPort)
        writeU16(pkt, 22, dstPort)
        writeI32(pkt, 24, seq.toInt())
        writeI32(pkt, 28, ack.toInt())
        pkt[32] = 0x50.toByte() // 20B TCP header
        pkt[33] = (flags and 0xFF).toByte()
        writeU16(pkt, 34, 65535) // window
        writeU16(pkt, 36, 0) // checksum placeholder
        writeU16(pkt, 38, 0) // urgent ptr
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, pkt, 40, payload.size)
        }
        val tcpSum = computeTransportChecksum(srcIp, dstIp, 6, pkt, 20, 20 + payload.size)
        writeU16(pkt, 36, tcpSum)
        return pkt
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, "NetTrace Passive VPN", NotificationManager.IMPORTANCE_LOW)
            mgr.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NetTrace VPN Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
