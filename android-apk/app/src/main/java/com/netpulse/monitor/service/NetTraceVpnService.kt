package com.netpulse.monitor.service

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
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.system.OsConstants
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
import kotlinx.coroutines.Job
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
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.nio.ByteBuffer
import java.nio.channels.ClosedSelectorException
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.security.SecureRandom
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

        private const val VPN_ADDRESS = "10.88.0.2"
        private const val VPN_MTU = 1500
        private const val TCP_MSS = 1380
        private const val UDP_SOCKET_BUF = 512 * 1024
        private const val TCP_SOCKET_BUF = 256 * 1024

        private const val IDLE_AUTO_STOP_MS = 60_000L
        private const val STARTUP_GRACE_MS = 30_000L

        private const val TCP_CONNECT_TIMEOUT_MS = 20_000L
        private const val TCP_IDLE_TIMEOUT_MS = 10 * 60_000L
        private const val TCP_TIME_WAIT_MS = 15_000L
        private const val TCP_LAST_ACK_TIMEOUT_MS = 15_000L
        private const val UDP_IDLE_TIMEOUT_MS = 90_000L
        private const val UDP_DNS_TIMEOUT_MS = 30_000L

        private const val INITIAL_RTO_MS = 250L
        private const val MAX_RTO_MS = 4_000L
        private const val MAX_RETRIES = 12
        private const val ZERO_WINDOW_PROBE_MS = 1_500L

        private const val MAX_OOO_SEGMENTS = 64
        private const val MAX_OOO_BYTES = 131_072
        private const val MAX_UNACKED_SEGMENTS = 64
        private const val MAX_OUTBOUND_QUEUE_BYTES = 262_144

        private const val TCP_FIN = 0x01
        private const val TCP_SYN = 0x02
        private const val TCP_RST = 0x04
        private const val TCP_PSH = 0x08
        private const val TCP_ACK = 0x10

        private const val STATE_CONNECTING = 1
        private const val STATE_ESTABLISHED = 2
        private const val STATE_HALF_CLOSED_CLIENT = 3
        private const val STATE_HALF_CLOSED_SERVER = 4
        private const val STATE_LAST_ACK = 5
        private const val STATE_TIME_WAIT = 6

        private val EMPTY_BYTES = ByteArray(0)

        private val IGNORED_FG_PREFIXES = listOf(
            "com.android.systemui",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.inputmethod",
            "com.samsung.android.honeyboard",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.facebook.katana",
            "com.facebook.orca"
        )

        val TARGET_PACKAGES = listOf(
            "com.dts.freefireth",
            "com.dts.freefiremax"
        )

        fun hasUsageAccess(context: Context): Boolean {
            return runCatching {
                val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.packageName
                    )
                } else {
                    @Suppress("DEPRECATION")
                    appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.packageName
                    )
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
        abstract var lastActiveMs: Long
        abstract fun closeQuietly()
    }

    private class UdpNatEntry(
        key: FlowKey,
        val channel: DatagramChannel,
        val remoteAddr: InetSocketAddress,
        var selKey: SelectionKey?,
        override var lastActiveMs: Long = System.currentTimeMillis()
    ) : NatEntry(key) {
        override fun closeQuietly() {
            runCatching { selKey?.cancel() }
            selKey = null
            runCatching { channel.close() }
        }
    }

    private class SentSegment(
        val seq: Long,
        val flags: Int,
        val payload: ByteArray,
        val includeMss: Boolean,
        var sentAtMs: Long,
        var rtoMs: Long,
        var retries: Int = 0
    ) {
        val seqLen: Long
            get() = payload.size.toLong() +
                (if ((flags and TCP_SYN) != 0) 1L else 0L) +
                (if ((flags and TCP_FIN) != 0) 1L else 0L)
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
                        if (rem < frameLen && rem <= 65_536) break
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
        var state: Int,
        val serverIsn: Long,
        var serverSeq: Long,
        var clientAck: Long,
        var clientNextSeq: Long,
        var clientWindow: Int,
        var synAcked: Boolean = false,
        var dupAckCount: Int = 0,
        var lastAdvertisedWindow: Int = 65535,
        var lastWindowProbeMs: Long = System.currentTimeMillis(),
        var clientFinSeq: Long? = null,
        var clientFinAcked: Boolean = false,
        var pendingShutdownOutput: Boolean = false,
        var outputShutDown: Boolean = false,
        var timeWaitUntilMs: Long = 0L,
        var outboundQueueBytes: Int = 0,
        val outboundQueue: ArrayDeque<ByteBuffer> = ArrayDeque(),
        val unackedSegments: ArrayDeque<SentSegment> = ArrayDeque(),
        val oooSegments: HashMap<Long, ByteArray> = HashMap(),
        var oooBytes: Int = 0,
        val c2sTracker: TcpStreamTracker = TcpStreamTracker(),
        val s2cTracker: TcpStreamTracker = TcpStreamTracker(),
        override var lastActiveMs: Long = System.currentTimeMillis()
    ) : NatEntry(key) {
        fun closeSocketOnly() {
            runCatching { selKey?.cancel() }
            selKey = null
            runCatching { channel.close() }
        }

        override fun closeQuietly() {
            closeSocketOnly()
            outboundQueue.clear()
            outboundQueueBytes = 0
            unackedSegments.clear()
            oooSegments.clear()
            oooBytes = 0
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
    private val selectorWakePending = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val rng = SecureRandom()

    private lateinit var logStorage: LogStorage
    private var tunInterface: ParcelFileDescriptor? = null
    private var tunOut: FileOutputStream? = null
    private var selector: Selector? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var decodeJob: Job? = null
    private var watcherJob: Job? = null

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
    private val isnOffset = AtomicLong((System.nanoTime() and 0x0FFFFFFFL) + 0x10000L)

    @Volatile private var tunReaderThread: Thread? = null
    @Volatile private var selectorThread: Thread? = null
    @Volatile private var vpnStartMs: Long = 0L
    @Volatile private var lastGameTrafficMs: Long = 0L
    @Volatile private var sawGameTraffic: Boolean = false
    @Volatile private var sawFreeFireForeground: Boolean = false
    @Volatile private var nonFfStreak: Int = 0

    // Selector-thread-only reusable receive buffers (zero per-packet heap churn)
    private val tcpReadBuf = ByteBuffer.allocate(16_384)
    private val udpReadBuf = ByteBuffer.allocate(65_535)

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
        val autoStop = prefs.getBoolean("vpn_auto_stop_on_exit", false)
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
                val enabled = intent.getBooleanExtra(EXTRA_AUTO_STOP, false)
                getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("vpn_auto_stop_on_exit", enabled).apply()
                CaptureBus.updateStats {
                    it.copy(vpnAutoStopOnExit = enabled, usageAccessGranted = hasUsageAccess(this))
                }
            }
            ACTION_START_VPN, null -> {
                val startedFg = runCatching {
                    startForeground(
                        NOTIFICATION_ID,
                        buildNotification("Passive VPN · Free Fire TUN active")
                    )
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

    private fun resolveUpstreamIpv4Dns(): List<String> {
        val found = LinkedHashSet<String>()
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork
            val lp = active?.let { cm.getLinkProperties(it) }
            lp?.dnsServers?.forEach { addr ->
                if (addr is Inet4Address &&
                    !addr.isLoopbackAddress &&
                    !addr.isLinkLocalAddress &&
                    !addr.isAnyLocalAddress
                ) {
                    addr.hostAddress?.let { found.add(it) }
                }
            }
        }
        if (found.isEmpty()) {
            found.add("1.1.1.1")
            found.add("8.8.8.8")
        } else if (found.size == 1) {
            found.add("1.1.1.1")
        }
        return found.take(3)
    }

    private fun startVpnEngine() {
        // Follow system's active default network seamlessly (Wi-Fi <-> Mobile Data)
        runCatching { setUnderlyingNetworks(null) }

        val dnsServers = resolveUpstreamIpv4Dns()
        val builder = Builder()
            .setSession("NetTrace Passive Capture")
            .setMtu(VPN_MTU)
            .addAddress(VPN_ADDRESS, 32)
            .addRoute("0.0.0.0", 0)
            .allowFamily(OsConstants.AF_INET)
            .setBlocking(true)

        for (dns in dnsServers) {
            runCatching { builder.addDnsServer(dns) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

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

        runCatching { setUnderlyingNetworks(null) }

        tunInterface = pfd
        tunOut = FileOutputStream(pfd.fileDescriptor)
        selector = runCatching { Selector.open() }.getOrNull()
        if (selector == null) {
            runCatching { pfd.close() }
            tunInterface = null
            tunOut = null
            isRunning.set(false)
            stopSelf()
            return
        }

        vpnStartMs = System.currentTimeMillis()
        lastGameTrafficMs = vpnStartMs
        sawGameTraffic = false
        sawFreeFireForeground = false
        nonFfStreak = 0
        inboundTunQueue.clear()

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
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
        tunReaderThread = Thread(Runnable { runTunReaderLoop(pfd) }, "NetTrace-TunReader").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    private fun stopVpnEngine() {
        if (!isRunning.compareAndSet(true, false)) return
        decodeJob?.cancel()
        decodeJob = null
        watcherJob?.cancel()
        watcherJob = null
        runCatching { selector?.wakeup() }
        runCatching { selector?.close() }
        selector = null
        runCatching { tunOut?.close() }
        tunOut = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        natTable.values.forEach { it.closeQuietly() }
        natTable.clear()
        inboundTunQueue.clear()
        runCatching { tunReaderThread?.interrupt() }
        runCatching { selectorThread?.interrupt() }
        tunReaderThread = null
        selectorThread = null
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        runCatching { logStorage.flushPending(force = true) }
        CaptureBus.updateStats {
            it.copy(
                isVpnActive = false,
                vpnStartTimeMs = 0L,
                targetAppsActive = ""
            )
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun runTunReaderLoop(pfd: ParcelFileDescriptor) {
        val buf = ByteArray(32_768)
        val input = FileInputStream(pfd.fileDescriptor)
        while (isRunning.get()) {
            val n = try {
                input.read(buf)
            } catch (_: Throwable) {
                if (!isRunning.get()) break
                continue
            }
            if (n < 20) {
                if (n < 0) break
                continue
            }
            val version = (buf[0].toInt() and 0xF0) ushr 4
            if (version != 4) continue
            val pkt = buf.copyOf(n)
            inboundTunQueue.add(pkt)
            if (selectorWakePending.compareAndSet(false, true)) {
                runCatching { selector?.wakeup() }
            }
        }
    }

    private fun runSelectorLoop() {
        val sel = selector ?: return
        var lastMaintenanceMs = System.currentTimeMillis()
        var lastRtoCheckMs = lastMaintenanceMs

        while (isRunning.get() && sel.isOpen) {
            try {
                sel.select(25L)
            } catch (_: ClosedSelectorException) {
                break
            } catch (_: Throwable) {
                if (!isRunning.get()) break
                continue
            }

            // Clear wakeup gate BEFORE draining queue so concurrent enqueue always wakes next select
            selectorWakePending.set(false)
            val now = System.currentTimeMillis()

            // Drain inbound TUN packets safely (one malformed packet can never kill the loop)
            var drained = 0
            while (drained < 512) {
                val pkt = inboundTunQueue.poll() ?: break
                drained++
                runCatching { handleTunPacket(pkt, sel, now) }
            }

            // Process ready upstream socket events safely per-key
            val keys = try {
                sel.selectedKeys()
            } catch (_: ClosedSelectorException) {
                break
            }
            val iter = keys.iterator()
            while (iter.hasNext()) {
                val sk = iter.next()
                iter.remove()
                if (!sk.isValid) continue
                val entry = sk.attachment() as? NatEntry ?: continue
                runCatching {
                    when (entry) {
                        is UdpNatEntry -> {
                            if (sk.isReadable) handleUdpUpstreamRead(entry, now)
                        }
                        is TcpNatEntry -> {
                            if (sk.isConnectable) {
                                handleTcpConnectFinish(entry, now)
                            }
                            if (sk.isValid && sk.isWritable) {
                                flushTcpOutbound(entry, allowWindowUpdate = true)
                                updateTcpInterestOps(entry)
                            }
                            if (sk.isValid && sk.isReadable) {
                                handleTcpUpstreamRead(entry, now)
                            }
                        }
                    }
                }
            }

            if (now - lastRtoCheckMs >= 100L) {
                lastRtoCheckMs = now
                runCatching { processTcpTimers(now) }
            }

            if (now - lastMaintenanceMs >= 5_000L) {
                lastMaintenanceMs = now
                runCatching { pruneIdleFlows(now) }
            }
        }
    }

    private fun handleTunPacket(pkt: ByteArray, sel: Selector, now: Long) {
        if (pkt.size < 20) return
        val version = (pkt[0].toInt() and 0xF0) ushr 4
        if (version != 4) return
        val ihl = (pkt[0].toInt() and 0x0F) * 4
        if (ihl < 20 || pkt.size < ihl) return
        val ipTotalLen = readU16(pkt, 2).coerceAtMost(pkt.size)
        if (ipTotalLen < ihl) return

        // Skip non-initial IPv4 fragments
        val fragOff = readU16(pkt, 6) and 0x1FFF
        if (fragOff != 0) return

        val proto = pkt[9].toInt() and 0xFF
        val srcIp = readI32(pkt, 12)
        val dstIp = readI32(pkt, 16)

        // Ignore unspecified, multicast (224.0.0.0/4), and broadcast (255.255.255.255)
        if (dstIp == 0 || dstIp == -1 || (dstIp ushr 28) == 0x0E) return

        lastGameTrafficMs = now
        sawGameTraffic = true

        when (proto) {
            17 -> handleTunUdp(pkt, ihl, ipTotalLen, srcIp, dstIp, sel, now)
            6 -> handleTunTcp(pkt, ihl, ipTotalLen, srcIp, dstIp, sel, now)
        }
    }

    // ─── UDP Forwarding (unconnected protected DatagramChannel) ──────────────────

    private fun handleTunUdp(
        pkt: ByteArray,
        ihl: Int,
        ipTotalLen: Int,
        srcIp: Int,
        dstIp: Int,
        sel: Selector,
        now: Long
    ) {
        if (ipTotalLen < ihl + 8) return
        val srcPort = readU16(pkt, ihl)
        val dstPort = readU16(pkt, ihl + 2)
        val udpLen = readU16(pkt, ihl + 4)
        val payloadLen = minOf(udpLen - 8, ipTotalLen - ihl - 8)
        if (payloadLen < 0) return
        val payload = pkt.copyOfRange(ihl + 8, ihl + 8 + payloadLen)

        val key = FlowKey(17, srcIp, srcPort, dstIp, dstPort)
        var entry = natTable[key] as? UdpNatEntry
        if (entry == null || !entry.channel.isOpen) {
            entry?.closeQuietly()
            val ch = try {
                DatagramChannel.open().apply {
                    configureBlocking(false)
                    socket().bind(InetSocketAddress(0))
                    runCatching { socket().receiveBufferSize = UDP_SOCKET_BUF }
                    runCatching { socket().sendBufferSize = UDP_SOCKET_BUF }
                }
            } catch (_: Throwable) {
                return
            }
            if (!protect(ch.socket())) {
                runCatching { ch.close() }
                return
            }
            val remote = InetSocketAddress(intToInet4(dstIp), dstPort)
            val sk = try {
                ch.register(sel, SelectionKey.OP_READ)
            } catch (_: Throwable) {
                runCatching { ch.close() }
                return
            }
            entry = UdpNatEntry(key, ch, remote, sk, now)
            sk.attach(entry)
            natTable[key] = entry
        }

        entry.lastActiveMs = now
        try {
            entry.channel.send(ByteBuffer.wrap(payload), entry.remoteAddr)
        } catch (_: PortUnreachableException) {
            // Keep entry open on transient ICMP port unreachable
        } catch (_: IOException) {
            // Do not crash loop; recreate only if channel actually closed
            if (!entry.channel.isOpen) {
                natTable.remove(key, entry)
                entry.closeQuietly()
            }
            return
        }

        if (payload.isNotEmpty()) {
            decodeChannel.trySend(
                RawVpnPacket(
                    isUdp = true,
                    dir = Direction.C2S,
                    srcEndpoint = "${ipToString(srcIp)}:$srcPort",
                    dstEndpoint = "${ipToString(dstIp)}:$dstPort",
                    dstPort = dstPort,
                    data = payload,
                    timestampMs = now
                )
            )
        }
    }

    private fun handleUdpUpstreamRead(entry: UdpNatEntry, now: Long) {
        var reads = 0
        while (reads < 32 && entry.channel.isOpen) {
            reads++
            udpReadBuf.clear()
            val sender = try {
                entry.channel.receive(udpReadBuf)
            } catch (_: PortUnreachableException) {
                break
            } catch (_: IOException) {
                if (!entry.channel.isOpen) {
                    natTable.remove(entry.key, entry)
                    entry.closeQuietly()
                }
                break
            } ?: break

            udpReadBuf.flip()
            val n = udpReadBuf.remaining()
            if (n <= 0) continue
            val payload = ByteArray(n)
            udpReadBuf.get(payload)
            entry.lastActiveMs = now
            lastGameTrafficMs = now
            sawGameTraffic = true

            // Synthesize reply matching the exact 4-tuple the app socket sent to
            val ipPkt = buildUdpIpv4Packet(
                srcIp = entry.key.dstIp,
                srcPort = entry.key.dstPort,
                dstIp = entry.key.srcIp,
                dstPort = entry.key.srcPort,
                payload = payload
            )
            writeToTun(ipPkt)

            val senderLabel = (sender as? InetSocketAddress)?.let {
                "${it.address?.hostAddress ?: ipToString(entry.key.dstIp)}:${it.port}"
            } ?: "${ipToString(entry.key.dstIp)}:${entry.key.dstPort}"

            decodeChannel.trySend(
                RawVpnPacket(
                    isUdp = true,
                    dir = Direction.S2C,
                    srcEndpoint = senderLabel,
                    dstEndpoint = "${ipToString(entry.key.srcIp)}:${entry.key.srcPort}",
                    dstPort = entry.key.dstPort,
                    data = payload,
                    timestampMs = now
                )
            )
        }
    }

    // ─── TCP Userspace NAT (RFC 1982 seq, OOO queue, window flow control, RTO) ───

    private fun tcpDiff(a: Long, b: Long): Int = ((a - b) and 0xFFFFFFFFL).toInt()

    private fun nextServerIsn(): Long {
        val step = 64_000L + (rng.nextInt(65_535).toLong() and 0xFFFFL)
        return isnOffset.addAndGet(step) and 0xFFFFFFFFL
    }

    private fun advertisedWindow(entry: TcpNatEntry): Int {
        return (65_535 - entry.outboundQueueBytes).coerceIn(0, 65_535)
    }

    private fun handleTunTcp(
        pkt: ByteArray,
        ihl: Int,
        ipTotalLen: Int,
        srcIp: Int,
        dstIp: Int,
        sel: Selector,
        now: Long
    ) {
        if (ipTotalLen < ihl + 20) return
        val srcPort = readU16(pkt, ihl)
        val dstPort = readU16(pkt, ihl + 2)
        val seq = readU32(pkt, ihl + 4)
        val ack = readU32(pkt, ihl + 8)
        val tcpHdrLen = ((pkt[ihl + 12].toInt() and 0xF0) ushr 4) * 4
        if (tcpHdrLen < 20 || ihl + tcpHdrLen > ipTotalLen) return
        val flags = pkt[ihl + 13].toInt() and 0x3F
        val win = readU16(pkt, ihl + 14)

        val payloadStart = ihl + tcpHdrLen
        val payload = if (ipTotalLen > payloadStart) {
            pkt.copyOfRange(payloadStart, ipTotalLen)
        } else {
            EMPTY_BYTES
        }

        val isSyn = (flags and TCP_SYN) != 0
        val isAck = (flags and TCP_ACK) != 0
        val isFin = (flags and TCP_FIN) != 0
        val isRst = (flags and TCP_RST) != 0

        val key = FlowKey(6, srcIp, srcPort, dstIp, dstPort)
        val entry = natTable[key] as? TcpNatEntry

        // Never send RST in response to RST
        if (isRst) {
            if (entry != null) {
                natTable.remove(key, entry)
                entry.closeQuietly()
            }
            return
        }

        if (entry == null) {
            if (isSyn && !isAck) {
                openTcpConnection(key, seq, win, sel, now)
            } else {
                sendStrayRst(key, seq, ack, isSyn, isAck, isFin, payload.size)
            }
            return
        }

        entry.lastActiveMs = now

        // Lingering TIME_WAIT absorbs trailing ACK/FIN without sending buffer-wiping RST
        if (entry.state == STATE_TIME_WAIT) {
            if (isSyn && !isAck) {
                natTable.remove(key, entry)
                entry.closeQuietly()
                openTcpConnection(key, seq, win, sel, now)
            } else if (isFin || payload.isNotEmpty()) {
                entry.timeWaitUntilMs = now + TCP_TIME_WAIT_MS
                sendTcpPacket(entry, entry.serverSeq, entry.clientNextSeq, TCP_ACK, EMPTY_BYTES, false)
            }
            return
        }

        // Duplicate SYN retransmission handling (do NOT destroy an in-flight connect!)
        if (isSyn && !isAck) {
            val expectedNext = (seq + 1L) and 0xFFFFFFFFL
            if (expectedNext == entry.clientNextSeq) {
                entry.clientWindow = win
                if (entry.state == STATE_ESTABLISHED && !entry.synAcked) {
                    sendTcpPacket(entry, entry.serverIsn, entry.clientNextSeq, TCP_SYN or TCP_ACK, EMPTY_BYTES, true)
                }
            } else if (entry.state == STATE_LAST_ACK) {
                natTable.remove(key, entry)
                entry.closeQuietly()
                openTcpConnection(key, seq, win, sel, now)
            } else if (entry.state != STATE_CONNECTING) {
                sendTcpPacket(entry, entry.serverSeq, entry.clientNextSeq, TCP_ACK, EMPTY_BYTES, false)
            }
            return
        }

        if (entry.state == STATE_CONNECTING) {
            return
        }

        var needAck = false

        // 1. Process incoming ACK + receive window update
        if (isAck) {
            val prevAck = entry.clientAck
            val prevWin = entry.clientWindow
            val adv = tcpDiff(ack, prevAck)
            val aheadOfHead = tcpDiff(ack, entry.serverSeq)

            if (adv >= 0 && aheadOfHead <= 0) {
                entry.clientWindow = win
                if (win > 0 && prevWin == 0) {
                    entry.lastWindowProbeMs = now
                }
            }

            if (adv > 0 && aheadOfHead <= 0) {
                entry.clientAck = ack
                entry.dupAckCount = 0
                if (!entry.synAcked && tcpDiff(ack, (entry.serverIsn + 1L) and 0xFFFFFFFFL) >= 0) {
                    entry.synAcked = true
                }
                while (entry.unackedSegments.isNotEmpty()) {
                    val head = entry.unackedSegments.first()
                    val headEnd = (head.seq + head.seqLen) and 0xFFFFFFFFL
                    if (tcpDiff(headEnd, ack) <= 0) {
                        entry.unackedSegments.removeFirst()
                    } else {
                        break
                    }
                }
                if (entry.unackedSegments.isNotEmpty()) {
                    val oldest = entry.unackedSegments.first()
                    oldest.sentAtMs = now
                    oldest.rtoMs = INITIAL_RTO_MS
                }
                if (entry.state == STATE_LAST_ACK && tcpDiff(ack, entry.serverSeq) >= 0) {
                    enterTimeWait(entry, now)
                    return
                }
            } else if (adv == 0 && win == prevWin && payload.isEmpty() && !isFin && entry.unackedSegments.isNotEmpty()) {
                entry.dupAckCount++
                if (entry.dupAckCount == 3) {
                    val oldest = entry.unackedSegments.first()
                    sendTcpPacket(entry, oldest.seq, entry.clientNextSeq, oldest.flags, oldest.payload, oldest.includeMss)
                    oldest.sentAtMs = now
                    oldest.retries++
                }
            }
        }

        // 2. Process incoming C2S TCP payload with overlap trimming & out-of-order reassembly
        if (payload.isNotEmpty() && !entry.clientFinAcked) {
            val relStart = tcpDiff(seq, entry.clientNextSeq)
            val relEnd = relStart + payload.size
            if (relEnd <= 0) {
                // Duplicate segment or TCP keep-alive probe: ACK current nextSeq without forwarding
                needAck = true
            } else if (relStart <= 0) {
                val fresh = if (relStart == 0) payload else payload.copyOfRange(-relStart, payload.size)
                acceptClientBytes(entry, fresh, now)
                drainOooSegments(entry, now)
                needAck = true
            } else {
                // Out-of-order future segment: buffer safely & emit immediate duplicate ACK
                val existing = entry.oooSegments[seq]
                if ((existing == null || payload.size > existing.size) &&
                    entry.oooSegments.size < MAX_OOO_SEGMENTS &&
                    entry.oooBytes - (existing?.size ?: 0) + payload.size <= MAX_OOO_BYTES
                ) {
                    entry.oooBytes += payload.size - (existing?.size ?: 0)
                    entry.oooSegments[seq] = payload
                }
                needAck = true
            }
        }

        // 3. Defer client FIN until all preceding bytes have arrived in order
        if (isFin) {
            val finSeq = (seq + payload.size.toLong()) and 0xFFFFFFFFL
            if (entry.clientFinSeq == null) {
                entry.clientFinSeq = finSeq
            }
        }

        val finTarget = entry.clientFinSeq
        if (finTarget != null && !entry.clientFinAcked && tcpDiff(entry.clientNextSeq, finTarget) == 0) {
            entry.clientFinAcked = true
            entry.clientNextSeq = (entry.clientNextSeq + 1L) and 0xFFFFFFFFL
            entry.pendingShutdownOutput = true
            entry.oooSegments.clear()
            entry.oooBytes = 0
            needAck = true

            when (entry.state) {
                STATE_ESTABLISHED -> entry.state = STATE_HALF_CLOSED_CLIENT
                STATE_HALF_CLOSED_SERVER -> {
                    if (entry.unackedSegments.isEmpty()) {
                        flushTcpOutbound(entry, allowWindowUpdate = false)
                        sendTcpPacket(entry, entry.serverSeq, entry.clientNextSeq, TCP_ACK, EMPTY_BYTES, false)
                        enterTimeWait(entry, now)
                        return
                    } else {
                        entry.state = STATE_LAST_ACK
                    }
                }
            }
        }

        // 4. Flush outbound queue to upstream before sending ACK so advertised window stays fresh
        val alive = flushTcpOutbound(entry, allowWindowUpdate = false)
        if (!alive) return

        if (needAck) {
            sendTcpPacket(entry, entry.serverSeq, entry.clientNextSeq, TCP_ACK, EMPTY_BYTES, false)
        }

        updateTcpInterestOps(entry)
    }

    private fun openTcpConnection(key: FlowKey, clientIsn: Long, clientWin: Int, sel: Selector, now: Long) {
        val ch = try {
            SocketChannel.open().apply {
                configureBlocking(false)
                socket().tcpNoDelay = true
                socket().keepAlive = true
                runCatching { socket().receiveBufferSize = TCP_SOCKET_BUF }
                runCatching { socket().sendBufferSize = TCP_SOCKET_BUF }
            }
        } catch (_: Throwable) {
            sendStrayRst(key, clientIsn, 0L, isSyn = true, isAck = false, isFin = false, payloadLen = 0)
            return
        }

        if (!protect(ch.socket())) {
            runCatching { ch.close() }
            sendStrayRst(key, clientIsn, 0L, isSyn = true, isAck = false, isFin = false, payloadLen = 0)
            return
        }

        val serverIsn = nextServerIsn()
        val entry = TcpNatEntry(
            key = key,
            channel = ch,
            selKey = null,
            state = STATE_CONNECTING,
            serverIsn = serverIsn,
            serverSeq = serverIsn,
            clientAck = serverIsn,
            clientNextSeq = (clientIsn + 1L) and 0xFFFFFFFFL,
            clientWindow = clientWin.coerceAtLeast(1024),
            lastActiveMs = now
        )

        try {
            val connected = ch.connect(InetSocketAddress(intToInet4(key.dstIp), key.dstPort))
            val sk = ch.register(sel, if (connected) 0 else SelectionKey.OP_CONNECT)
            entry.selKey = sk
            sk.attach(entry)
            natTable[key] = entry
            if (connected) {
                onTcpUpstreamConnected(entry, now)
            }
        } catch (_: Throwable) {
            natTable.remove(key, entry)
            entry.closeQuietly()
            sendStrayRst(key, clientIsn, 0L, isSyn = true, isAck = false, isFin = false, payloadLen = 0)
        }
    }

    private fun handleTcpConnectFinish(entry: TcpNatEntry, now: Long) {
        try {
            if (entry.channel.finishConnect()) {
                onTcpUpstreamConnected(entry, now)
            }
        } catch (_: Throwable) {
            natTable.remove(entry.key, entry)
            entry.closeQuietly()
            sendRawTcp(
                srcIp = entry.key.dstIp,
                srcPort = entry.key.dstPort,
                dstIp = entry.key.srcIp,
                dstPort = entry.key.srcPort,
                seq = 0L,
                ack = entry.clientNextSeq,
                flags = TCP_RST or TCP_ACK,
                window = 0,
                payload = EMPTY_BYTES,
                includeMss = false
            )
        }
    }

    private fun onTcpUpstreamConnected(entry: TcpNatEntry, now: Long) {
        entry.state = STATE_ESTABLISHED
        entry.lastActiveMs = now
        val synAckFlags = TCP_SYN or TCP_ACK
        sendTcpPacket(entry, entry.serverIsn, entry.clientNextSeq, synAckFlags, EMPTY_BYTES, true)
        entry.serverSeq = (entry.serverIsn + 1L) and 0xFFFFFFFFL
        entry.unackedSegments.clear()
        entry.unackedSegments.addLast(
            SentSegment(
                seq = entry.serverIsn,
                flags = synAckFlags,
                payload = EMPTY_BYTES,
                includeMss = true,
                sentAtMs = now,
                rtoMs = INITIAL_RTO_MS
            )
        )
        updateTcpInterestOps(entry)
    }

    private fun acceptClientBytes(entry: TcpNatEntry, fresh: ByteArray, now: Long) {
        entry.clientNextSeq = (entry.clientNextSeq + fresh.size.toLong()) and 0xFFFFFFFFL
        if (entry.outboundQueueBytes + fresh.size <= MAX_OUTBOUND_QUEUE_BYTES) {
            entry.outboundQueue.addLast(ByteBuffer.wrap(fresh))
            entry.outboundQueueBytes += fresh.size
        } else {
            // Still append to avoid silently corrupting TLS byte stream; advertised window is 0 for backpressure
            entry.outboundQueue.addLast(ByteBuffer.wrap(fresh))
            entry.outboundQueueBytes += fresh.size
        }
        decodeChannel.trySend(
            RawVpnPacket(
                isUdp = false,
                dir = Direction.C2S,
                srcEndpoint = "${ipToString(entry.key.srcIp)}:${entry.key.srcPort}",
                dstEndpoint = "${ipToString(entry.key.dstIp)}:${entry.key.dstPort}",
                dstPort = entry.key.dstPort,
                data = fresh,
                timestampMs = now,
                tracker = entry.c2sTracker
            )
        )
    }

    private fun drainOooSegments(entry: TcpNatEntry, now: Long) {
        while (entry.oooSegments.isNotEmpty()) {
            var bestKey: Long? = null
            var bestRel = Int.MAX_VALUE
            for (k in entry.oooSegments.keys) {
                val rel = tcpDiff(k, entry.clientNextSeq)
                if (rel < bestRel) {
                    bestRel = rel
                    bestKey = k
                }
            }
            if (bestKey == null || bestRel > 0) break
            val seg = entry.oooSegments.remove(bestKey) ?: break
            entry.oooBytes = (entry.oooBytes - seg.size).coerceAtLeast(0)
            val relEnd = bestRel + seg.size
            if (relEnd > 0) {
                val fresh = if (bestRel == 0) seg else seg.copyOfRange(-bestRel, seg.size)
                acceptClientBytes(entry, fresh, now)
            }
        }
    }

    private fun flushTcpOutbound(entry: TcpNatEntry, allowWindowUpdate: Boolean): Boolean {
        if (!entry.channel.isOpen) return false
        val prevAdvWin = entry.lastAdvertisedWindow
        try {
            while (entry.outboundQueue.isNotEmpty()) {
                val bb = entry.outboundQueue.first()
                val before = bb.remaining()
                val written = entry.channel.write(bb)
                if (written > 0) {
                    entry.outboundQueueBytes = (entry.outboundQueueBytes - (before - bb.remaining())).coerceAtLeast(0)
                }
                if (bb.hasRemaining()) break
                entry.outboundQueue.removeFirst()
            }
            if (entry.pendingShutdownOutput && !entry.outputShutDown && entry.outboundQueue.isEmpty()) {
                entry.outputShutDown = true
                runCatching { entry.channel.shutdownOutput() }
            }
        } catch (_: IOException) {
            abortTcpEntry(entry)
            return false
        }
        if (allowWindowUpdate && prevAdvWin < 8_192 && advertisedWindow(entry) >= 24_576 && entry.state != STATE_TIME_WAIT) {
            sendTcpPacket(entry, entry.serverSeq, entry.clientNextSeq, TCP_ACK, EMPTY_BYTES, false)
        }
        return true
    }

    private fun handleTcpUpstreamRead(entry: TcpNatEntry, now: Long) {
        if (!entry.channel.isOpen || !entry.synAcked) return
        if (entry.state != STATE_ESTABLISHED && entry.state != STATE_HALF_CLOSED_CLIENT) {
            updateTcpInterestOps(entry)
            return
        }

        val inFlight = tcpDiff(entry.serverSeq, entry.clientAck).coerceAtLeast(0)
        val effectiveWin = entry.clientWindow.coerceIn(0, 60_000)
        val avail = effectiveWin - inFlight
        if (avail <= 0 || entry.unackedSegments.size >= MAX_UNACKED_SEGMENTS) {
            updateTcpInterestOps(entry)
            return
        }

        val maxRead = minOf(avail, tcpReadBuf.capacity())
        tcpReadBuf.clear()
        tcpReadBuf.limit(maxRead)
        val n = try {
            entry.channel.read(tcpReadBuf)
        } catch (_: IOException) {
            abortTcpEntry(entry)
            return
        }

        if (n == 0) return

        if (n < 0) {
            // Clean remote EOF -> send FIN|ACK and retain NAT entry during half-close / LAST_ACK
            val finFlags = TCP_FIN or TCP_ACK
            val finSeq = entry.serverSeq
            sendTcpPacket(entry, finSeq, entry.clientNextSeq, finFlags, EMPTY_BYTES, false)
            entry.serverSeq = (finSeq + 1L) and 0xFFFFFFFFL
            entry.unackedSegments.addLast(
                SentSegment(
                    seq = finSeq,
                    flags = finFlags,
                    payload = EMPTY_BYTES,
                    includeMss = false,
                    sentAtMs = now,
                    rtoMs = INITIAL_RTO_MS
                )
            )
            entry.state = when (entry.state) {
                STATE_ESTABLISHED -> STATE_HALF_CLOSED_SERVER
                else -> STATE_LAST_ACK
            }
            entry.lastActiveMs = now
            updateTcpInterestOps(entry)
            return
        }

        tcpReadBuf.flip()
        val raw = ByteArray(n)
        tcpReadBuf.get(raw)
        entry.lastActiveMs = now
        lastGameTrafficMs = now
        sawGameTraffic = true

        var off = 0
        while (off < raw.size) {
            val end = minOf(off + TCP_MSS, raw.size)
            val chunk = raw.copyOfRange(off, end)
            val isLast = end >= raw.size
            val flags = if (isLast) (TCP_PSH or TCP_ACK) else TCP_ACK
            val segSeq = entry.serverSeq
            sendTcpPacket(entry, segSeq, entry.clientNextSeq, flags, chunk, false)
            entry.serverSeq = (segSeq + chunk.size.toLong()) and 0xFFFFFFFFL
            entry.unackedSegments.addLast(
                SentSegment(
                    seq = segSeq,
                    flags = flags,
                    payload = chunk,
                    includeMss = false,
                    sentAtMs = now,
                    rtoMs = INITIAL_RTO_MS
                )
            )
            off = end
        }

        updateTcpInterestOps(entry)

        decodeChannel.trySend(
            RawVpnPacket(
                isUdp = false,
                dir = Direction.S2C,
                srcEndpoint = "${ipToString(entry.key.dstIp)}:${entry.key.dstPort}",
                dstEndpoint = "${ipToString(entry.key.srcIp)}:${entry.key.srcPort}",
                dstPort = entry.key.dstPort,
                data = raw,
                timestampMs = now,
                tracker = entry.s2cTracker
            )
        )
    }

    private fun updateTcpInterestOps(entry: TcpNatEntry) {
        val sk = entry.selKey ?: return
        if (!sk.isValid) return
        if (entry.state == STATE_TIME_WAIT) {
            runCatching { sk.interestOps(0) }
            return
        }
        if (entry.state == STATE_CONNECTING) {
            runCatching { sk.interestOps(SelectionKey.OP_CONNECT) }
            return
        }
        var ops = 0
        if (entry.outboundQueue.isNotEmpty() && !entry.outputShutDown) {
            ops = ops or SelectionKey.OP_WRITE
        }
        if (entry.synAcked && (entry.state == STATE_ESTABLISHED || entry.state == STATE_HALF_CLOSED_CLIENT)) {
            val inFlight = tcpDiff(entry.serverSeq, entry.clientAck).coerceAtLeast(0)
            val effectiveWin = entry.clientWindow.coerceIn(0, 60_000)
            val avail = effectiveWin - inFlight
            val windowReady = (inFlight == 0 && avail > 0) || avail >= TCP_MSS
            if (windowReady && entry.unackedSegments.size < MAX_UNACKED_SEGMENTS) {
                ops = ops or SelectionKey.OP_READ
            }
        }
        runCatching {
            if (sk.interestOps() != ops) sk.interestOps(ops)
        }
    }

    private fun processTcpTimers(now: Long) {
        val it = natTable.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next().value as? TcpNatEntry ?: continue
            if (entry.state == STATE_TIME_WAIT) {
                if (now >= entry.timeWaitUntilMs) {
                    it.remove()
                    entry.closeQuietly()
                }
                continue
            }
            if (entry.state == STATE_CONNECTING) {
                if (now - entry.lastActiveMs >= TCP_CONNECT_TIMEOUT_MS) {
                    it.remove()
                    entry.closeQuietly()
                    sendRawTcp(
                        srcIp = entry.key.dstIp,
                        srcPort = entry.key.dstPort,
                        dstIp = entry.key.srcIp,
                        dstPort = entry.key.srcPort,
                        seq = 0L,
                        ack = entry.clientNextSeq,
                        flags = TCP_RST or TCP_ACK,
                        window = 0,
                        payload = EMPTY_BYTES,
                        includeMss = false
                    )
                }
                continue
            }
            if (entry.unackedSegments.isNotEmpty()) {
                val oldest = entry.unackedSegments.first()
                if (now - oldest.sentAtMs >= oldest.rtoMs) {
                    if (oldest.retries >= MAX_RETRIES) {
                        it.remove()
                        sendRawTcp(
                            srcIp = entry.key.dstIp,
                            srcPort = entry.key.dstPort,
                            dstIp = entry.key.srcIp,
                            dstPort = entry.key.srcPort,
                            seq = entry.serverSeq,
                            ack = entry.clientNextSeq,
                            flags = TCP_RST or TCP_ACK,
                            window = 0,
                            payload = EMPTY_BYTES,
                            includeMss = false
                        )
                        entry.closeQuietly()
                    } else {
                        sendTcpPacket(
                            entry = entry,
                            seq = oldest.seq,
                            ack = entry.clientNextSeq,
                            flags = oldest.flags,
                            payload = oldest.payload,
                            includeMss = oldest.includeMss
                        )
                        oldest.sentAtMs = now
                        oldest.rtoMs = (oldest.rtoMs * 2L).coerceAtMost(MAX_RTO_MS)
                        oldest.retries++
                    }
                }
            } else if (entry.synAcked &&
                entry.clientWindow == 0 &&
                (entry.state == STATE_ESTABLISHED || entry.state == STATE_HALF_CLOSED_CLIENT) &&
                now - entry.lastWindowProbeMs >= ZERO_WINDOW_PROBE_MS
            ) {
                entry.lastWindowProbeMs = now
                val probeSeq = (entry.serverSeq - 1L) and 0xFFFFFFFFL
                sendTcpPacket(entry, probeSeq, entry.clientNextSeq, TCP_ACK, EMPTY_BYTES, false)
            }
        }
    }

    private fun enterTimeWait(entry: TcpNatEntry, now: Long) {
        entry.state = STATE_TIME_WAIT
        entry.timeWaitUntilMs = now + TCP_TIME_WAIT_MS
        entry.closeSocketOnly()
        entry.unackedSegments.clear()
        entry.outboundQueue.clear()
        entry.outboundQueueBytes = 0
        entry.oooSegments.clear()
        entry.oooBytes = 0
    }

    private fun abortTcpEntry(entry: TcpNatEntry) {
        natTable.remove(entry.key, entry)
        if (entry.state != STATE_TIME_WAIT) {
            sendRawTcp(
                srcIp = entry.key.dstIp,
                srcPort = entry.key.dstPort,
                dstIp = entry.key.srcIp,
                dstPort = entry.key.srcPort,
                seq = entry.serverSeq,
                ack = entry.clientNextSeq,
                flags = TCP_RST or TCP_ACK,
                window = 0,
                payload = EMPTY_BYTES,
                includeMss = false
            )
        }
        entry.closeQuietly()
    }

    private fun sendTcpPacket(
        entry: TcpNatEntry,
        seq: Long,
        ack: Long,
        flags: Int,
        payload: ByteArray,
        includeMss: Boolean
    ) {
        val win = advertisedWindow(entry)
        entry.lastAdvertisedWindow = win
        sendRawTcp(
            srcIp = entry.key.dstIp,
            srcPort = entry.key.dstPort,
            dstIp = entry.key.srcIp,
            dstPort = entry.key.srcPort,
            seq = seq,
            ack = ack,
            flags = flags,
            window = win,
            payload = payload,
            includeMss = includeMss
        )
    }

    private fun sendStrayRst(
        key: FlowKey,
        seq: Long,
        ack: Long,
        isSyn: Boolean,
        isAck: Boolean,
        isFin: Boolean,
        payloadLen: Int
    ) {
        if (isAck) {
            sendRawTcp(key.dstIp, key.dstPort, key.srcIp, key.srcPort, ack, 0L, TCP_RST, 0, EMPTY_BYTES, false)
        } else {
            val segLen = payloadLen.toLong() + (if (isSyn) 1L else 0L) + (if (isFin) 1L else 0L)
            val rstAck = (seq + segLen) and 0xFFFFFFFFL
            sendRawTcp(key.dstIp, key.dstPort, key.srcIp, key.srcPort, 0L, rstAck, TCP_RST or TCP_ACK, 0, EMPTY_BYTES, false)
        }
    }

    private fun sendRawTcp(
        srcIp: Int,
        srcPort: Int,
        dstIp: Int,
        dstPort: Int,
        seq: Long,
        ack: Long,
        flags: Int,
        window: Int,
        payload: ByteArray,
        includeMss: Boolean
    ) {
        val pkt = buildTcpIpv4Packet(srcIp, srcPort, dstIp, dstPort, seq, ack, flags, window, payload, includeMss)
        writeToTun(pkt)
    }

    private fun pruneIdleFlows(now: Long) {
        val it = natTable.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next().value
            val expired = when (entry) {
                is UdpNatEntry -> {
                    val ttl = if (entry.key.dstPort == 53) UDP_DNS_TIMEOUT_MS else UDP_IDLE_TIMEOUT_MS
                    (now - entry.lastActiveMs) > ttl
                }
                is TcpNatEntry -> when (entry.state) {
                    STATE_TIME_WAIT -> now >= entry.timeWaitUntilMs
                    STATE_LAST_ACK -> (now - entry.lastActiveMs) > TCP_LAST_ACK_TIMEOUT_MS
                    STATE_CONNECTING -> (now - entry.lastActiveMs) > TCP_CONNECT_TIMEOUT_MS
                    else -> (now - entry.lastActiveMs) > TCP_IDLE_TIMEOUT_MS
                }
            }
            if (expired) {
                it.remove()
                entry.closeQuietly()
            }
        }
    }

    private fun writeToTun(pkt: ByteArray) {
        val out = tunOut ?: return
        runCatching {
            out.write(pkt)
        }
    }

    // ─── Off-Thread Passive Decoder (strictly read-only, zero MITM) ──────────────

    private fun startDecodeWorker() {
        decodeJob?.cancel()
        decodeJob = serviceScope.launch(Dispatchers.Default) {
            for (item in decodeChannel) {
                if (!isRunning.get()) break
                runCatching {
                    if (item.isUdp) processVpnUdp(item) else processVpnTcp(item)
                }
                runCatching { logStorage.flushPending(force = false) }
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
        watcherJob?.cancel()
        watcherJob = serviceScope.launch {
            while (isRunning.get()) {
                delay(2500L)
                if (!isRunning.get()) break
                val st = CaptureBus.stats.value
                if (!st.vpnAutoStopOnExit) continue
                val now = System.currentTimeMillis()
                if (now - vpnStartMs < STARTUP_GRACE_MS) continue

                val usageGranted = hasUsageAccess(this@NetTraceVpnService)
                if (usageGranted != st.usageAccessGranted) {
                    CaptureBus.updateStats { it.copy(usageAccessGranted = usageGranted) }
                }

                if (usageGranted) {
                    val fgPkg = queryForegroundPackage()
                    if (fgPkg != null && fgPkg in TARGET_PACKAGES) {
                        sawFreeFireForeground = true
                        nonFfStreak = 0
                    } else if (sawFreeFireForeground &&
                        fgPkg != null &&
                        fgPkg != packageName &&
                        IGNORED_FG_PREFIXES.none { fgPkg.startsWith(it) }
                    ) {
                        nonFfStreak++
                        if (nonFfStreak >= 5) {
                            showToast("Free Fire বন্ধ হয়েছে — NetTrace VPN অটো-স্টপ হয়েছে")
                            stopVpnEngine()
                            stopSelf()
                            break
                        }
                    }
                } else {
                    if (sawGameTraffic && (now - lastGameTrafficMs) >= IDLE_AUTO_STOP_MS) {
                        showToast("60s Free Fire idle — NetTrace VPN অটো-স্টপ হয়েছে")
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

    // ─── IPv4 / TCP / UDP Packet Builders & Checksums ────────────────────────────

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

    private fun computeTransportChecksum(
        srcIp: Int,
        dstIp: Int,
        proto: Int,
        seg: ByteArray,
        segOffset: Int,
        segLen: Int
    ): Int {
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

    private fun buildUdpIpv4Packet(
        srcIp: Int,
        srcPort: Int,
        dstIp: Int,
        dstPort: Int,
        payload: ByteArray
    ): ByteArray {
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
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, pkt, 28, payload.size)
        }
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
        window: Int,
        payload: ByteArray,
        includeMss: Boolean
    ): ByteArray {
        val tcpHdrLen = if (includeMss) 24 else 20
        val totalLen = 20 + tcpHdrLen + payload.size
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
        pkt[32] = ((tcpHdrLen / 4) shl 4).toByte()
        pkt[33] = (flags and 0xFF).toByte()
        writeU16(pkt, 34, window.coerceIn(0, 65_535))
        writeU16(pkt, 36, 0)
        writeU16(pkt, 38, 0)
        if (includeMss) {
            pkt[40] = 0x02.toByte() // Kind: MSS
            pkt[41] = 0x04.toByte() // Length: 4
            writeU16(pkt, 42, TCP_MSS)
        }
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, pkt, 20 + tcpHdrLen, payload.size)
        }
        val tcpSum = computeTransportChecksum(srcIp, dstIp, 6, pkt, 20, tcpHdrLen + payload.size)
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
