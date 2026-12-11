package com.netpulse.monitor.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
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
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class CaptureForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.netpulse.monitor.ACTION_START_CAPTURE"
        const val ACTION_STOP = "com.netpulse.monitor.ACTION_STOP_CAPTURE"
        const val ACTION_UPDATE_FILTERS = "com.netpulse.monitor.ACTION_UPDATE_FILTERS"
        const val EXTRA_CAPTURE_HTTP = "capture_http"
        const val EXTRA_CAPTURE_TCP = "capture_tcp"
        const val EXTRA_CAPTURE_UDP = "capture_udp"
        const val ACTION_TEST_HTTP_PROBE = "com.netpulse.monitor.ACTION_TEST_HTTP_PROBE"
        const val ACTION_TEST_TCP_UDP_PROBE = "com.netpulse.monitor.ACTION_TEST_TCP_UDP_PROBE"
        private const val CHANNEL_ID = "netpulse_capture_channel"
        private const val NOTIFICATION_ID = 1001

        const val HTTP_PORT = 3030
        const val TCP_ONLINE_PORT = 7090
        const val TCP_CHAT_PORT = 7080
        const val UDP_MATCH_PORT = 5080

        private const val REAL_LOGIN_HOST = "loginbp.ppmainecoonghj.com"
        private const val REAL_CLIENT_HOST = "clientbp.ppmainecoonghj.com"

        private val ROUTE_BY_PATH = mapOf(
            "/ver.php" to "version.ggwhitehawk.com",
            "/MajorLogin" to REAL_LOGIN_HOST,
            "/MajorRegister" to REAL_LOGIN_HOST,
            "/GenerateNickname" to REAL_LOGIN_HOST,
            "/ChooseNewbieChoice" to REAL_LOGIN_HOST,
            "/GetLoginData" to REAL_CLIENT_HOST,
            "/GetWallet" to REAL_CLIENT_HOST,
            "/CreateClan" to REAL_CLIENT_HOST,
            "/Ping" to REAL_CLIENT_HOST,
            "/GetPlayerPersonalInfo" to REAL_CLIENT_HOST,
            "/GetPlayerDailyRankingSummary" to REAL_CLIENT_HOST,
            "/GetPlayerProfile" to REAL_CLIENT_HOST,
            "/GetPlayerStats" to REAL_CLIENT_HOST,
            "/GetRankInfo" to REAL_CLIENT_HOST,
            "/GetPlayerGalleryInfo" to REAL_CLIENT_HOST,
            "/GetPlayerBasicInfo" to REAL_CLIENT_HOST,
            "/GetFriend" to REAL_CLIENT_HOST,
            "/GetFriendList" to REAL_CLIENT_HOST,
            "/GetRecent" to REAL_CLIENT_HOST,
            "/GetRankingList" to REAL_CLIENT_HOST,
            "/GetLeaderboard" to REAL_CLIENT_HOST,
            "/GetAnnouncement" to REAL_CLIENT_HOST,
            "/GetConfig" to REAL_CLIENT_HOST,
            "/GetRegionConfig" to REAL_CLIENT_HOST,
            "/GetStore" to REAL_CLIENT_HOST,
            "/GetStoreItems" to REAL_CLIENT_HOST,
            "/GetInventory" to REAL_CLIENT_HOST,
            "/GetPets" to REAL_CLIENT_HOST,
            "/GetLoadout" to REAL_CLIENT_HOST,
            "/GetLoadoutList" to REAL_CLIENT_HOST,
            "/GetAchievement" to REAL_CLIENT_HOST,
            "/GetQuest" to REAL_CLIENT_HOST,
            "/GetMission" to REAL_CLIENT_HOST,
            "/GetEvent" to REAL_CLIENT_HOST,
            "/GetEvents" to REAL_CLIENT_HOST,
            "/GetMail" to REAL_CLIENT_HOST,
            "/GetMailList" to REAL_CLIENT_HOST,
            "/GetTeam" to REAL_CLIENT_HOST,
            "/GetTeamInfo" to REAL_CLIENT_HOST,
            "/GetLobby" to REAL_CLIENT_HOST,
            "/GetLobbyInfo" to REAL_CLIENT_HOST,
            "/GetAccountWeaponPowerTitleRecord" to REAL_CLIENT_HOST,
            "/GetGiftStoreDetails" to REAL_CLIENT_HOST,
            "/GetItemsWishCnts" to REAL_CLIENT_HOST,
            "/GetPlayerPeriodicRankingInfoByAccountID" to REAL_CLIENT_HOST,
            "/GetPlayerPersonalShow" to REAL_CLIENT_HOST,
            "/GetPlayerTCStats" to REAL_CLIENT_HOST,
            "/GetWishListItems" to REAL_CLIENT_HOST,
            "/QueryOccupationDetail" to REAL_CLIENT_HOST
        )

        private val GARENA_DNS_MAP = mapOf(
            "loginbp.ppmainecoonghj.com" to "202.81.97.46",
            "loginbp.ggpolarbear.com" to "202.81.97.46",
            "login.ind.freefiremobile.com" to "202.81.96.6",
            "client.ind.freefiremobile.com" to "148.222.69.68",
            "clientbp.ppmainecoonghj.com" to "148.222.66.29",
            "clientbp.ggpolarbear.com" to "148.222.66.29",
            "version.ggwhitehawk.com" to "202.81.119.5",
            "ffmconnect.ppmainecoonghj.com" to "34.126.190.150",
            "100067.connect.garena.com" to "49.44.79.236",
            "bdevent.ggpolarbear.com" to "202.81.106.83",
            "dl-bs.ggpolarbear.com" to "103.137.168.56",
            "dl.dir.freefiremobile.com" to "121.244.205.240",
            "dl.cdn.freefiremobile.com" to "34.104.32.54",
            "ffmconnect.live.gop.garenanow.com" to "34.124.158.229"
        )
    }

    private class UdpUpstreamSession(
        val sock: DatagramSocket,
        val target: Pair<String, Int>
    )

    private class UdpLogItem(
        val seq: Int,
        val timestampMs: Long,
        val dir: Direction,
        val fromAddr: String,
        val toAddr: String,
        val data: ByteArray
    )

    private class TcpLogItem(
        val seq: Int,
        val timestampMs: Long,
        val label: String,
        val dir: Direction,
        val ptype: String,
        val data: ByteArray
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isRunning = AtomicBoolean(false)
    private val eventIdGen = AtomicLong(System.currentTimeMillis())
    private val httpSeq = AtomicInteger(0)
    private val tcpSeq = AtomicInteger(0)
    private val udpSeq = AtomicInteger(0)

    private lateinit var logStorage: LogStorage
    private var wakeLock: PowerManager.WakeLock? = null
    private var httpServerSocket: ServerSocket? = null
    private var tcpOnlineServer: ServerSocket? = null
    private var tcpChatServer: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null
    private val udpClients = ConcurrentHashMap<InetSocketAddress, UdpUpstreamSession>()
    private val udpLogQueue = ArrayBlockingQueue<UdpLogItem>(4096)
    private val tcpLogQueue = ArrayBlockingQueue<TcpLogItem>(2048)
    @Volatile private var logWorkerThread: Thread? = null
    @Volatile private var udpRelayThread: Thread? = null

    private val trustAllSslCtx: SSLContext by lazy {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
    }

    @Volatile private var onlineTarget: Pair<String, Int>? = null
    @Volatile private var chatTarget: Pair<String, Int>? = null
    @Volatile private var matchTarget: Pair<String, Int>? = null
    @Volatile private var matchInetAddress: InetAddress? = null

    private val timeFmtTl = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
    private val isoFmtTl = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
    }

    private fun formatTime(ms: Long): String = timeFmtTl.get()?.format(Date(ms)) ?: ""
    private fun formatIso(ms: Long): String = isoFmtTl.get()?.format(Date(ms)) ?: ""

    private fun updateMatchTarget(host: String, port: Int) {
        val pair = host to port
        matchTarget = pair
        matchInetAddress = runCatching { InetAddress.getByName(host) }.getOrNull()
        CaptureBus.updateStats { s -> s.copy(activeMatchTarget = "$host:$port") }
    }

    private fun isHttpCaptureEnabled(): Boolean = CaptureBus.stats.value.captureHttp
    private fun isTcpCaptureEnabled(): Boolean = CaptureBus.stats.value.captureTcp
    private fun isUdpCaptureEnabled(): Boolean = CaptureBus.stats.value.captureUdp

    private fun activeCaptureLabel(): String {
        val st = CaptureBus.stats.value
        val parts = ArrayList<String>(3)
        if (st.captureHttp) parts.add("HTTP :3030")
        if (st.captureTcp) parts.add("TCP :7090")
        if (st.captureUdp) parts.add("UDP :5080")
        return if (parts.isEmpty()) "Capture standby (no protocol selected)" else "Capture active · ${parts.joinToString(" · ")}"
    }

    private fun applyFilterPreferences(intent: Intent?) {
        val prefs = getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val cur = CaptureBus.stats.value
        val http = intent?.getBooleanExtra(EXTRA_CAPTURE_HTTP, prefs.getBoolean(EXTRA_CAPTURE_HTTP, cur.captureHttp))
            ?: prefs.getBoolean(EXTRA_CAPTURE_HTTP, cur.captureHttp)
        val tcp = intent?.getBooleanExtra(EXTRA_CAPTURE_TCP, prefs.getBoolean(EXTRA_CAPTURE_TCP, cur.captureTcp))
            ?: prefs.getBoolean(EXTRA_CAPTURE_TCP, cur.captureTcp)
        val udp = intent?.getBooleanExtra(EXTRA_CAPTURE_UDP, prefs.getBoolean(EXTRA_CAPTURE_UDP, cur.captureUdp))
            ?: prefs.getBoolean(EXTRA_CAPTURE_UDP, cur.captureUdp)
        prefs.edit()
            .putBoolean(EXTRA_CAPTURE_HTTP, http)
            .putBoolean(EXTRA_CAPTURE_TCP, tcp)
            .putBoolean(EXTRA_CAPTURE_UDP, udp)
            .apply()
        CaptureBus.updateStats { it.copy(captureHttp = http, captureTcp = tcp, captureUdp = udp) }
    }

    private fun refreshActiveNotification() {
        if (!isRunning.get()) return
        runCatching {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            mgr.notify(NOTIFICATION_ID, buildNotification(activeCaptureLabel()))
        }
    }

    override fun onCreate() {
        super.onCreate()
        System.setProperty("http.keepAlive", "true")
        System.setProperty("http.maxConnections", "16")
        logStorage = LogStorage(this)
        val prefs = getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val http = prefs.getBoolean(EXTRA_CAPTURE_HTTP, true)
        val tcp = prefs.getBoolean(EXTRA_CAPTURE_TCP, true)
        val udp = prefs.getBoolean(EXTRA_CAPTURE_UDP, true)
        CaptureBus.updateStats {
            it.copy(
                logDirectoryPath = logStorage.logDir.absolutePath,
                captureHttp = http,
                captureTcp = tcp,
                captureUdp = udp
            )
        }
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureEngine()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_FILTERS -> {
                applyFilterPreferences(intent)
                refreshActiveNotification()
            }
            ACTION_TEST_HTTP_PROBE -> {
                if (isRunning.get()) {
                    serviceScope.launch { sendLocalProxyTestProbe() }
                }
            }
            ACTION_TEST_TCP_UDP_PROBE -> {
                if (isRunning.get()) {
                    serviceScope.launch { sendTcpUdpPipelineTestProbe() }
                }
            }
            ACTION_START, null -> {
                applyFilterPreferences(intent)
                val startedFg = runCatching {
                    startForeground(NOTIFICATION_ID, buildNotification(activeCaptureLabel()))
                }.isSuccess
                if (!startedFg) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (isRunning.compareAndSet(false, true)) {
                    startCaptureEngine()
                }
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopCaptureEngine()
        stopSelf()
    }

    override fun onDestroy() {
        stopCaptureEngine()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startCaptureEngine() {
        val startMs = System.currentTimeMillis()
        CaptureBus.updateStats { it.copy(isCapturing = true, captureStartTimeMs = startMs) }

        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FTC:CaptureWakeLock").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        }

        startLogWorker()
        serviceScope.launch { runHttpProxyServer() }
        serviceScope.launch { runTcpServer(TCP_ONLINE_PORT, "online") }
        serviceScope.launch { runTcpServer(TCP_CHAT_PORT, "chat") }
        udpRelayThread = Thread(Runnable { runUdpRelayServer() }, "FTC-UdpRelayC2S").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopCaptureEngine() {
        isRunning.set(false)
        runCatching { httpServerSocket?.close() }
        runCatching { tcpOnlineServer?.close() }
        runCatching { tcpChatServer?.close() }
        runCatching { udpSocket?.close() }
        udpClients.values.forEach { session -> runCatching { session.sock.close() } }
        udpClients.clear()
        httpServerSocket = null
        tcpOnlineServer = null
        tcpChatServer = null
        udpSocket = null
        runCatching { udpRelayThread?.interrupt() }
        runCatching { logWorkerThread?.interrupt() }
        udpRelayThread = null
        logWorkerThread = null
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
        Thread(Runnable { logStorage.flushAll() }, "FTC-LogFlush").apply {
            isDaemon = true
            start()
        }
        CaptureBus.updateStats { it.copy(isCapturing = false, captureStartTimeMs = 0L) }
    }

    private fun sendLocalProxyTestProbe() {
        try {
            Socket("127.0.0.1", HTTP_PORT).use { sock ->
                sock.soTimeout = 10000
                val out = sock.getOutputStream()
                val req = "GET https://httpbin.org/anything HTTP/1.1\r\nHost: httpbin.org\r\nUser-Agent: FTC-CAPTURE/1.0\r\nConnection: close\r\n\r\n"
                out.write(req.toByteArray(Charsets.ISO_8859_1))
                out.flush()
                sock.getInputStream().readBytes()
            }
        } catch (_: Exception) {
        }
    }

    private fun sendTcpUdpPipelineTestProbe() {
        val prevOnline = onlineTarget
        val prevMatch = matchTarget
        var tempTcpSrv: ServerSocket? = null
        var tempUdpSrv: DatagramSocket? = null
        try {
            tempUdpSrv = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            tempUdpSrv.soTimeout = 3000
            val udpEchoPort = tempUdpSrv.localPort

            val sampleProtoBody = buildSampleMatchProto("127.0.0.1:$udpEchoPort")
            val matchFrame = ByteArray(5 + sampleProtoBody.size)
            matchFrame[0] = 0x03
            matchFrame[1] = 0x00
            matchFrame[2] = ((sampleProtoBody.size ushr 16) and 0xFF).toByte()
            matchFrame[3] = ((sampleProtoBody.size ushr 8) and 0xFF).toByte()
            matchFrame[4] = (sampleProtoBody.size and 0xFF).toByte()
            System.arraycopy(sampleProtoBody, 0, matchFrame, 5, sampleProtoBody.size)

            tempTcpSrv = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
            tempTcpSrv.soTimeout = 3000
            val tcpEchoPort = tempTcpSrv.localPort
            onlineTarget = "127.0.0.1" to tcpEchoPort

            val tcpJob = serviceScope.launch {
                runCatching {
                    tempTcpSrv.accept().use { s ->
                        val buf = ByteArray(1024)
                        s.getInputStream().read(buf)
                        s.getOutputStream().write(matchFrame)
                        s.getOutputStream().flush()
                    }
                }
            }

            Socket("127.0.0.1", TCP_ONLINE_PORT).use { client ->
                client.soTimeout = 3000
                client.getOutputStream().write(byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x04, 0x08, 0x01, 0x10, 0x02))
                client.getOutputStream().flush()
                val resp = ByteArray(1024)
                client.getInputStream().read(resp)
            }
            runCatching { tcpJob.cancel() }

            val udpJob = serviceScope.launch {
                runCatching {
                    val pkt = DatagramPacket(ByteArray(1024), 1024)
                    tempUdpSrv.receive(pkt)
                    tempUdpSrv.send(DatagramPacket(pkt.data, pkt.length, pkt.address, pkt.port))
                }
            }

            // Build valid unencrypted cmd=3 PING UDP packet
            val pingPkt = byteArrayOf(
                0x00, 0x00,
                0x02, // sendOption
                0x03, 0x00, // cmd = 3 (PING)
                0x01, 0x00, // orderId = 1
                0x00, // flags = 0 (plain)
                0x04, 0x00, // length = 4
                0x08, 0x01, 0x10, 0x02
            )
            pingPkt[1] = (PacketDecoder.crc7(pingPkt, 2) and 0x7F).toByte()
            DatagramSocket().use { clientUdp ->
                clientUdp.soTimeout = 2500
                clientUdp.send(DatagramPacket(pingPkt, pingPkt.size, InetAddress.getByName("127.0.0.1"), UDP_MATCH_PORT))
                val reply = DatagramPacket(ByteArray(1024), 1024)
                runCatching { clientUdp.receive(reply) }
            }
            Thread.sleep(150)
            runCatching { udpJob.cancel() }
        } catch (_: Exception) {
        } finally {
            runCatching { tempTcpSrv?.close() }
            runCatching { tempUdpSrv?.close() }
            if (prevOnline != null) onlineTarget = prevOnline
            if (prevMatch != null) updateMatchTarget(prevMatch.first, prevMatch.second)
        }
    }

    private fun buildSampleMatchProto(serverAddr: String): ByteArray {
        val out = ByteArrayOutputStream()
        val ipBytes = serverAddr.toByteArray(Charsets.UTF_8)
        out.write(0x08); out.write(0x01)
        out.write(0x12); out.write(ipBytes.size); out.write(ipBytes)
        return out.toByteArray()
    }

    private fun runHttpProxyServer() {
        try {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress("0.0.0.0", HTTP_PORT))
            httpServerSocket = server

            while (isRunning.get() && !server.isClosed) {
                val client = server.accept()
                serviceScope.launch { handleHttpClient(client) }
            }
        } catch (_: Exception) {
        }
    }

    private suspend fun handleHttpClient(client: Socket) {
        client.use { sock ->
            try {
                sock.soTimeout = 20000
                val input = BufferedInputStream(sock.getInputStream())
                val output = sock.getOutputStream()

                val requestLine = readLineAscii(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val rawTarget = parts[1]

                val headers = linkedMapOf<String, String>()
                val rawHeaderList = ArrayList<Pair<String, String>>()
                var contentLength = 0
                var isChunkedReq = false
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val k = line.substring(0, idx).trim()
                        val v = line.substring(idx + 1).trim()
                        headers[k] = v
                        rawHeaderList.add(k to v)
                        if (k.equals("Content-Length", ignoreCase = true)) {
                            contentLength = v.toIntOrNull() ?: 0
                        } else if (k.equals("Transfer-Encoding", ignoreCase = true) && v.contains("chunked", ignoreCase = true)) {
                            isChunkedReq = true
                        }
                    }
                }

                if (method == "CONNECT") {
                    handleHttpConnectTunnel(rawTarget, input, output)
                    return
                }

                val reqBody = when {
                    isChunkedReq -> readChunkedBody(input)
                    contentLength in 1..16_777_216 -> {
                        val buf = ByteArray(contentLength)
                        var readTotal = 0
                        while (readTotal < contentLength) {
                            val r = input.read(buf, readTotal, contentLength - readTotal)
                            if (r <= 0) break
                            readTotal += r
                        }
                        buf.copyOf(readTotal)
                    }
                    else -> ByteArray(0)
                }

                val pathOnly = runCatching { URI(rawTarget).path ?: "/" }.getOrDefault(rawTarget.substringBefore("?"))
                val urlHost = runCatching { URI(rawTarget).host }.getOrNull()
                val headerHost = headers.entries.firstOrNull { it.key.equals("Host", true) }?.value?.substringBefore(":")
                val targetHost = resolveHttpHost(pathOnly, urlHost, headerHost)

                val relPath = if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")) {
                    val u = URI(rawTarget)
                    val q = u.rawQuery?.let { "?$it" } ?: ""
                    (u.rawPath.ifEmpty { "/" }) + q
                } else rawTarget

                val t0 = System.currentTimeMillis()
                val fwd = forwardHttpRequest(method, targetHost, relPath, rawHeaderList, reqBody)
                val status = fwd.statusCode
                val respHeaders = fwd.headersList
                val respBody = fwd.body
                val durationMs = System.currentTimeMillis() - t0
                val contentEncoding = respHeaders.firstOrNull { it.first.equals("Content-Encoding", true) }?.second
                val decBody = PacketDecoder.decompress(respBody, contentEncoding)

                if (pathOnly.endsWith("/MajorLogin") && status == 200) {
                    val keys = PacketDecoder.extractMajorLoginKeys(decBody, contentEncoding)
                        ?: PacketDecoder.extractMajorLoginKeys(respBody, null)
                    if (keys != null) {
                        PacketDecoder.sessionKey = keys.first
                        PacketDecoder.sessionIv = keys.second
                        saveSessionKey(keys.first, keys.second, "MajorLogin")
                    }
                }

                var sendWireBody = respBody
                var stripEncoding = false
                val vpnActive = CaptureBus.stats.value.isVpnActive
                if (pathOnly.endsWith("/GetLoginData") && status == 200 && !vpnActive && (isTcpCaptureEnabled() || isUdpCaptureEnabled())) {
                    val rw = PacketDecoder.rewriteGetLoginData(respBody, contentEncoding, TCP_ONLINE_PORT, TCP_CHAT_PORT)
                    if (rw.rewritten && rw.onlineTarget != null) {
                        onlineTarget = rw.onlineTarget
                        CaptureBus.updateStats { s ->
                            s.copy(
                                activeOnlineTarget = "${rw.onlineTarget.first}:${rw.onlineTarget.second}",
                                activeChatTarget = rw.chatTarget?.let { "${it.first}:${it.second}" } ?: s.activeChatTarget
                            )
                        }
                        if (rw.chatTarget != null) {
                            chatTarget = rw.chatTarget
                        }
                        sendWireBody = rw.wireBytes
                        stripEncoding = true
                    }
                }

                // Write HTTP response back to local client preserving exact status line and multi-headers
                val respHeaderBuf = StringBuilder(fwd.statusLine).append("\r\n")
                respHeaders.forEach { (k, v) ->
                    if (!k.equals("Transfer-Encoding", true) &&
                        !k.equals("Connection", true) &&
                        !k.equals("Keep-Alive", true) &&
                        !k.equals("Content-Length", true) &&
                        !(stripEncoding && k.equals("Content-Encoding", true))
                    ) {
                        respHeaderBuf.append("$k: $v\r\n")
                    }
                }
                respHeaderBuf.append("Content-Length: ${sendWireBody.size}\r\n")
                respHeaderBuf.append("Connection: close\r\n\r\n")
                output.write(respHeaderBuf.toString().toByteArray(Charsets.ISO_8859_1))
                if (method != "HEAD" && sendWireBody.isNotEmpty()) {
                    output.write(sendWireBody)
                }
                output.flush()

                if (isHttpCaptureEnabled()) {
                    val seq = httpSeq.incrementAndGet()
                    // Persist to Https.json (with headers, full 16KB hex, AES-decrypted / protobuf / JSON text) and emit live event
                    val reqContentEncoding = headers.entries.firstOrNull { it.key.equals("Content-Encoding", true) }?.value
                    val reqDec = PacketDecoder.tryDecryptHttpPayload(reqBody, reqContentEncoding)
                    val respDec = PacketDecoder.tryDecryptHttpPayload(respBody, contentEncoding)

                    val respHeaderMap = LinkedHashMap<String, String>()
                    for ((hk, hv) in respHeaders) {
                        val prev = respHeaderMap[hk]
                        respHeaderMap[hk] = if (prev == null) hv else "$prev, $hv"
                    }

                    val nowMs = System.currentTimeMillis()
                    val jsonEntry = JSONObject().apply {
                        put("seq", seq)
                        put("type", "http")
                        put("timestamp", formatIso(nowMs))
                        put("request", JSONObject().apply {
                            put("method", method)
                            put("path", rawTarget)
                            put("path_only", pathOnly)
                            put("host", targetHost)
                            put("headers", JSONObject(headers))
                            put("body_len", reqBody.size)
                            put("body_hex", reqBody.toHexPreview(16384))
                            if (reqDec.method != null) {
                                put("decrypted_method", reqDec.method)
                                put("plain_hex", reqDec.plainBytes.toHexPreview(16384))
                                if (!reqDec.plainText.isNullOrBlank()) {
                                    put("plain_text", reqDec.plainText)
                                }
                                if (reqDec.tree.isNotEmpty()) {
                                    put("protobuf_tree", PacketDecoder.protobufTreeToJson(reqDec.tree))
                                }
                            }
                        })
                        put("response", JSONObject().apply {
                            put("status", status)
                            put("duration_ms", durationMs)
                            put("rewritten_tcp", stripEncoding)
                            put("headers", JSONObject(respHeaderMap))
                            put("body_len", sendWireBody.size)
                            put("body_hex", sendWireBody.toHexPreview(16384))
                            if (respDec.method != null) {
                                put("decrypted_method", respDec.method)
                                put("plain_hex", respDec.plainBytes.toHexPreview(16384))
                                if (!respDec.plainText.isNullOrBlank()) {
                                    put("plain_text", respDec.plainText)
                                }
                                if (respDec.tree.isNotEmpty()) {
                                    put("protobuf_tree", PacketDecoder.protobufTreeToJson(respDec.tree))
                                }
                            }
                        })
                    }
                    logStorage.appendEntry(LogStorage.HTTP_FILE, jsonEntry)

                    val decodedTree = respDec.tree.ifEmpty { reqDec.tree }
                    val decodedLabel = respDec.method ?: reqDec.method ?: "HTTP/1.1"
                    val previewBytes = if (respDec.method != null) respDec.plainBytes else decBody
                    val asciiText = respDec.plainText?.take(240)
                        ?: reqDec.plainText?.take(240)
                        ?: toAsciiPreview(previewBytes)

                    val totalLen = reqBody.size + sendWireBody.size
                    val summarySuffix = if (stripEncoding) " [→ TCP 7090/7080]" else ""
                    CaptureBus.updateStats { it.copy(httpCount = seq, totalBytes = it.totalBytes + totalLen) }
                    val ev = CaptureEvent(
                        id = eventIdGen.incrementAndGet(),
                        seq = seq,
                        timestamp = formatTime(nowMs),
                        protocol = ProtocolType.HTTP,
                        direction = Direction.REQ,
                        endpoint = "$targetHost$pathOnly",
                        summary = "$method $pathOnly → $status (${durationMs}ms)$summarySuffix",
                        lengthBytes = totalLen,
                        statusCode = status,
                        durationMs = durationMs,
                        hexPreview = sendWireBody.toHexPreview(160),
                        wireHex = sendWireBody.toHexPreview(4096),
                        decryptedHex = if (respDec.method != null) respDec.plainBytes.toHexPreview(4096) else "",
                        asciiPreview = asciiText,
                        decodedMethod = decodedLabel,
                        actionCategory = "HTTP",
                        actionTag = "HTTP_API",
                        captureSource = "PROXY",
                        protobufTree = decodedTree,
                        rawJson = jsonEntry.toString(2).take(6000)
                    )
                    logStorage.appendCategoryEvent(ev)
                    CaptureBus.emitEvent(ev)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun handleHttpConnectTunnel(target: String, clientIn: InputStream, clientOut: OutputStream) {
        val host = target.substringBefore(":")
        val port = target.substringAfter(":", "443").toIntOrNull() ?: 443
        try {
            val resolvedIp = GARENA_DNS_MAP[host] ?: host
            val upstream = Socket()
            upstream.connect(InetSocketAddress(resolvedIp, port), 10000)
            clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            clientOut.flush()

            if (isHttpCaptureEnabled()) {
                val seq = httpSeq.incrementAndGet()
                val nowMs = System.currentTimeMillis()
                val entry = JSONObject().apply {
                    put("seq", seq)
                    put("type", "http_connect")
                    put("timestamp", formatIso(nowMs))
                    put("target", target)
                }
                logStorage.appendEntry(LogStorage.HTTP_FILE, entry)
                CaptureBus.updateStats { it.copy(httpCount = seq) }
                CaptureBus.emitEvent(
                    CaptureEvent(
                        id = eventIdGen.incrementAndGet(),
                        seq = seq,
                        timestamp = formatTime(nowMs),
                        protocol = ProtocolType.HTTP,
                        direction = Direction.REQ,
                        endpoint = target,
                        summary = "CONNECT $target",
                        lengthBytes = 0,
                        statusCode = 200,
                        decodedMethod = "TUNNEL",
                        rawJson = entry.toString(2)
                    )
                )
            }

            val t1 = serviceScope.launch { pipeStream(clientIn, upstream.getOutputStream()) }
            val t2 = serviceScope.launch { pipeStream(upstream.getInputStream(), clientOut) }
            t1.join()
            t2.join()
            upstream.close()
        } catch (_: Throwable) {
            runCatching { clientOut.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray()) }
        }
    }

    private class HttpForwardResult(
        val statusCode: Int,
        val statusLine: String,
        val headersList: List<Pair<String, String>>,
        val body: ByteArray
    )

    private fun forwardHttpRequest(
        method: String,
        host: String,
        relPath: String,
        reqHeaders: List<Pair<String, String>>,
        body: ByteArray
    ): HttpForwardResult {
        val candidates = mutableListOf(host)
        GARENA_DNS_MAP[host]?.let { if (it != host) candidates.add(it) }

        val skipHopHeaders = setOf(
            "host", "content-length", "connection", "keep-alive",
            "proxy-connection", "proxy-authenticate", "proxy-authorization",
            "te", "trailers", "transfer-encoding", "upgrade", "expect"
        )
        val isIpLiteral = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$").matches(host)

        for (connectHost in candidates) {
            var rawSock: Socket? = null
            var sslSock: SSLSocket? = null
            try {
                rawSock = Socket().apply {
                    tcpNoDelay = true
                    soTimeout = 20000
                }
                rawSock.connect(InetSocketAddress(connectHost, 443), 12000)

                sslSock = (trustAllSslCtx.socketFactory.createSocket(rawSock, host, 443, true) as SSLSocket).apply {
                    if (!isIpLiteral) {
                        val params = sslParameters
                        params.serverNames = listOf(SNIHostName(host))
                        sslParameters = params
                    }
                    soTimeout = 20000
                    startHandshake()
                }

                val out = sslSock.outputStream
                val reqBuf = StringBuilder()
                reqBuf.append("$method $relPath HTTP/1.1\r\n")
                reqBuf.append("Host: $host\r\n")
                for ((k, v) in reqHeaders) {
                    if (k.lowercase(Locale.US) !in skipHopHeaders) {
                        reqBuf.append("$k: $v\r\n")
                    }
                }
                if (body.isNotEmpty() || method == "POST" || method == "PUT" || method == "PATCH") {
                    reqBuf.append("Content-Length: ${body.size}\r\n")
                }
                reqBuf.append("Connection: close\r\n\r\n")
                out.write(reqBuf.toString().toByteArray(Charsets.ISO_8859_1))
                if (body.isNotEmpty()) {
                    out.write(body)
                }
                out.flush()

                val inp = BufferedInputStream(sslSock.inputStream, 16384)
                val statusLine = readLineAscii(inp) ?: "HTTP/1.1 502 Bad Gateway"
                val statusCode = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 502
                val outHeaders = ArrayList<Pair<String, String>>()
                var respContentLen = -1
                var isChunkedResp = false
                while (true) {
                    val line = readLineAscii(inp) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val k = line.substring(0, idx).trim()
                        val v = line.substring(idx + 1).trim()
                        outHeaders.add(k to v)
                        if (k.equals("Content-Length", ignoreCase = true)) {
                            respContentLen = v.toIntOrNull() ?: -1
                        } else if (k.equals("Transfer-Encoding", ignoreCase = true) && v.contains("chunked", ignoreCase = true)) {
                            isChunkedResp = true
                        }
                    }
                }

                val respBytes = when {
                    method == "HEAD" || statusCode == 204 || statusCode == 304 -> ByteArray(0)
                    isChunkedResp -> readChunkedBody(inp)
                    respContentLen in 1..16_777_216 -> {
                        val b = ByteArray(respContentLen)
                        var total = 0
                        while (total < respContentLen) {
                            val r = inp.read(b, total, respContentLen - total)
                            if (r <= 0) break
                            total += r
                        }
                        b.copyOf(total)
                    }
                    respContentLen == 0 -> ByteArray(0)
                    else -> readBoundedBytes(inp, 16_777_216)
                }
                return HttpForwardResult(statusCode, statusLine, outHeaders, respBytes)
            } catch (_: Throwable) {
                // Try DNS fallback IP on next iteration
            } finally {
                runCatching { sslSock?.close() }
                runCatching { rawSock?.close() }
            }
        }
        return HttpForwardResult(502, "HTTP/1.1 502 Bad Gateway", emptyList(), ByteArray(0))
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0
        while (total < maxBytes) {
            val r = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (r <= 0) break
            out.write(buf, 0, r)
            total += r
        }
        return out.toByteArray()
    }

    private fun runTcpServer(port: Int, label: String) {
        try {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress("0.0.0.0", port))
            if (port == TCP_ONLINE_PORT) tcpOnlineServer = server else tcpChatServer = server

            while (isRunning.get() && !server.isClosed) {
                val client = server.accept()
                serviceScope.launch { handleTcpConnection(client, label) }
            }
        } catch (_: Throwable) {
        }
    }

    private suspend fun handleTcpConnection(client: Socket, label: String) {
        var target: Pair<String, Int>? = null
        for (attempt in 0 until 20) {
            target = if (label == "online") onlineTarget else chatTarget
            if (target != null || !isRunning.get()) break
            kotlinx.coroutines.delay(500)
        }
        if (target == null) {
            runCatching { client.close() }
            return
        }
        try {
            runCatching {
                client.tcpNoDelay = true
                client.receiveBufferSize = 262_144
                client.sendBufferSize = 262_144
            }
            val upstream = Socket()
            upstream.connect(InetSocketAddress(target.first, target.second), 10000)
            runCatching {
                upstream.tcpNoDelay = true
                upstream.receiveBufferSize = 262_144
                upstream.sendBufferSize = 262_144
            }
            val cIn = client.getInputStream()
            val cOut = client.getOutputStream()
            val uIn = upstream.getInputStream()
            val uOut = upstream.getOutputStream()

            val t1 = serviceScope.launch { relayTcpStream(cIn, uOut, label, Direction.C2S) }
            val t2 = serviceScope.launch { relayTcpStream(uIn, cOut, label, Direction.S2C) }
            t1.join()
            t2.join()
            upstream.close()
        } catch (_: Throwable) {
        } finally {
            runCatching { client.close() }
        }
    }

    private class TcpLogAssembler(
        private val label: String,
        private val dir: Direction,
        private val emit: (String, Direction, String, ByteArray) -> Unit
    ) {
        private val buf = ByteArrayOutputStream()

        fun feed(chunk: ByteArray) {
            if (chunk.isEmpty()) return
            buf.write(chunk)
            val data = buf.toByteArray()
            var off = 0
            while (off < data.size) {
                val rem = data.size - off
                if (rem < 5) {
                    val b0 = data[off].toInt() and 0xFF
                    if (b0 in 1..15) {
                        // Wait for remaining bytes of 5-byte frame header unless buffer grows stale
                        break
                    }
                    val tail = data.copyOfRange(off, data.size)
                    val ft = if (tail.size >= 2) tail.copyOfRange(0, 2).toHexString() else "??"
                    if (tail.size >= 2 && ft !in PacketDecoder.SKIP_PACKET_TYPES) {
                        emit(label, dir, ft, tail)
                    }
                    off = data.size
                    break
                }
                val b0 = data[off].toInt() and 0xFF
                val b1 = data[off + 1].toInt() and 0xFF
                val declared = ((data[off + 2].toInt() and 0xFF) shl 16) or
                    ((data[off + 3].toInt() and 0xFF) shl 8) or
                    (data[off + 4].toInt() and 0xFF)
                if (b0 in 1..15 && b1 in 0..31 && declared in 1..0x100000) {
                    val frameLen = 5 + declared
                    if (rem < frameLen) {
                        // Incomplete split TCP segment: hold in log buffer until next read completes it
                        if (rem > 262_144) {
                            val ft = data.copyOfRange(off, off + 2).toHexString()
                            emit(label, dir, ft, data.copyOfRange(off, data.size))
                            off = data.size
                        }
                        break
                    }
                    val ftype = data.copyOfRange(off, off + 2).toHexString()
                    val frame = data.copyOfRange(off, off + frameLen)
                    if (ftype !in PacketDecoder.SKIP_PACKET_TYPES) {
                        emit(label, dir, ftype, frame)
                    }
                    off += frameLen
                } else {
                    val ft = data.copyOfRange(off, off + 2).toHexString()
                    val rawChunk = data.copyOfRange(off, data.size)
                    if (ft !in PacketDecoder.SKIP_PACKET_TYPES) {
                        emit(label, dir, ft, rawChunk)
                    }
                    off = data.size
                    break
                }
            }
            buf.reset()
            if (off < data.size) {
                buf.write(data, off, data.size - off)
            }
        }

        fun flushRemaining() {
            val rem = buf.toByteArray()
            buf.reset()
            if (rem.size >= 2) {
                val ft = rem.copyOfRange(0, 2).toHexString()
                if (ft !in PacketDecoder.SKIP_PACKET_TYPES) {
                    emit(label, dir, ft, rem)
                }
            }
        }
    }

    private fun relayTcpStream(input: InputStream, output: OutputStream, label: String, dir: Direction) {
        val buf = ByteArray(65536)
        val pending = ByteArrayOutputStream()
        val maxBuffer = 200_000
        val logAssembler = TcpLogAssembler(label, dir) { lbl, d, ft, frame ->
            enqueueTcpLog(lbl, d, ft, frame)
        }
        try {
            while (isRunning.get()) {
                val n = input.read(buf)
                if (n <= 0) break
                pending.write(buf, 0, n)

                val cur = pending.toByteArray()
                var consumed = 0
                while (cur.size - consumed >= 2) {
                    val ftype = cur.copyOfRange(consumed, consumed + 2).toHexString()
                    if (ftype !in PacketDecoder.MATCH_FRAME_TYPES) {
                        val chunk = cur.copyOfRange(consumed, cur.size)
                        consumed = cur.size
                        // Zero-stall forward first, then reassemble cleanly in background logger
                        output.write(chunk)
                        output.flush()
                        logAssembler.feed(chunk)
                        break
                    }

                    if (cur.size - consumed < 5) break
                    val declared = ((cur[consumed + 2].toInt() and 0xFF) shl 16) or
                        ((cur[consumed + 3].toInt() and 0xFF) shl 8) or
                        (cur[consumed + 4].toInt() and 0xFF)

                    if (declared > 0x100000 || (cur.size - consumed) > maxBuffer) {
                        val chunk = cur.copyOfRange(consumed, cur.size)
                        consumed = cur.size
                        output.write(chunk)
                        output.flush()
                        logAssembler.feed(chunk)
                        break
                    }
                    val frameLen = 5 + declared
                    if (cur.size - consumed < frameLen) break

                    var frame = cur.copyOfRange(consumed, consumed + frameLen)
                    consumed += frameLen

                    if (label == "online" && dir == Direction.S2C) {
                        frame = handleMatchFrameRewrite(frame, ftype) ?: frame
                    }

                    output.write(frame)
                    output.flush()
                    if (ftype !in PacketDecoder.SKIP_PACKET_TYPES) {
                        enqueueTcpLog(label, dir, ftype, frame)
                    }
                }

                pending.reset()
                if (consumed < cur.size) {
                    pending.write(cur, consumed, cur.size - consumed)
                }
            }
        } catch (_: Exception) {
        } finally {
            val leftover = pending.toByteArray()
            if (leftover.isNotEmpty()) {
                runCatching {
                    output.write(leftover)
                    output.flush()
                }
                logAssembler.feed(leftover)
            }
            logAssembler.flushRemaining()
        }
    }

    private fun handleMatchFrameRewrite(frame: ByteArray, ftype: String): ByteArray? {
        if (!isUdpCaptureEnabled() || frame.size <= 5) return null
        val body = frame.copyOfRange(5, frame.size)
        val info = PacketDecoder.extractAllUdpInfoFromMatchFrame(body)
        if (info.keys.isNotEmpty() || info.masks.isNotEmpty()) {
            PacketDecoder.setUdpSessionKeys(info.keys, info.masks)
            val maskLabel = info.masks.joinToString(",").ifEmpty { "auto" }
            for (k in info.keys) {
                saveUdpKey(k, maskLabel, info.server ?: "?", "$ftype frame")
            }
        }

        val rw = PacketDecoder.rewriteIpPortDeep(body, "127.0.0.1:$UDP_MATCH_PORT".toByteArray(Charsets.UTF_8))
        if (rw != null) {
            val (rewrittenBody, oldAddr) = rw
            parseHostPort(oldAddr)?.let { updateMatchTarget(it.first, it.second) }
            if (rewrittenBody.size <= 0xFFFFFF && PacketDecoder.looksLikeProto(rewrittenBody)) {
                val newFrame = ByteArray(5 + rewrittenBody.size)
                newFrame[0] = frame[0]
                newFrame[1] = frame[1]
                newFrame[2] = ((rewrittenBody.size ushr 16) and 0xFF).toByte()
                newFrame[3] = ((rewrittenBody.size ushr 8) and 0xFF).toByte()
                newFrame[4] = (rewrittenBody.size and 0xFF).toByte()
                System.arraycopy(rewrittenBody, 0, newFrame, 5, rewrittenBody.size)
                return newFrame
            }
        } else {
            parseHostPort(info.server)?.let { updateMatchTarget(it.first, it.second) }
        }
        return null
    }

    private fun enqueueTcpLog(label: String, dir: Direction, ptype: String, data: ByteArray) {
        if (!isTcpCaptureEnabled()) return
        val seq = tcpSeq.incrementAndGet()
        tcpLogQueue.offer(TcpLogItem(seq, System.currentTimeMillis(), label, dir, ptype, data))
    }

    private fun enqueueUdpLog(dir: Direction, fromAddr: String, toAddr: String, data: ByteArray) {
        if (!isUdpCaptureEnabled()) return
        val seq = udpSeq.incrementAndGet()
        udpLogQueue.offer(UdpLogItem(seq, System.currentTimeMillis(), dir, fromAddr, toAddr, data))
    }

    private fun startLogWorker() {
        logWorkerThread = Thread(Runnable {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            val eventsBatch = ArrayList<CaptureEvent>(64)
            try {
                while (isRunning.get() || udpLogQueue.isNotEmpty() || tcpLogQueue.isNotEmpty()) {
                    eventsBatch.clear()
                    var bytesDelta = 0L
                    var latestTcp = 0
                    var latestUdp = 0
                    var udpDecodedDelta = 0

                    // Wait up to 100ms for the next queued item if both queues are empty
                    if (udpLogQueue.isEmpty() && tcpLogQueue.isEmpty()) {
                        val firstUdp = udpLogQueue.poll(100, TimeUnit.MILLISECONDS)
                        if (firstUdp != null) {
                            val decoded = processUdpLogItem(firstUdp, eventsBatch)
                            bytesDelta += firstUdp.data.size
                            if (firstUdp.seq > latestUdp) latestUdp = firstUdp.seq
                            if (decoded) udpDecodedDelta++
                        }
                    }

                    // Drain up to 64 TCP items
                    var count = 0
                    while (count < 64) {
                        val item = tcpLogQueue.poll() ?: break
                        runCatching {
                            processTcpLogItem(item, eventsBatch)
                            bytesDelta += item.data.size
                            if (item.seq > latestTcp) latestTcp = item.seq
                        }
                        count++
                    }

                    // Drain up to 64 UDP items
                    count = 0
                    while (count < 64) {
                        val item = udpLogQueue.poll() ?: break
                        runCatching {
                            val decoded = processUdpLogItem(item, eventsBatch)
                            bytesDelta += item.data.size
                            if (item.seq > latestUdp) latestUdp = item.seq
                            if (decoded) udpDecodedDelta++
                        }
                        count++
                    }

                    if (bytesDelta > 0L || latestTcp > 0 || latestUdp > 0 || udpDecodedDelta > 0) {
                        CaptureBus.updateStats { st ->
                            st.copy(
                                tcpCount = if (latestTcp > st.tcpCount) latestTcp else st.tcpCount,
                                udpCount = if (latestUdp > st.udpCount) latestUdp else st.udpCount,
                                udpDecodedCount = st.udpDecodedCount + udpDecodedDelta,
                                totalBytes = st.totalBytes + bytesDelta
                            )
                        }
                    }

                    if (eventsBatch.isNotEmpty()) {
                        CaptureBus.emitEventsBatch(eventsBatch)
                    }

                    logStorage.flushPending(force = false)
                }
            } catch (_: InterruptedException) {
            } catch (_: Throwable) {
            } finally {
                logStorage.flushAll()
            }
        }, "FTC-LogWorker").apply {
            isDaemon = true
            start()
        }
    }

    private fun processTcpLogItem(item: TcpLogItem, outEvents: MutableList<CaptureEvent>) {
        val dec = PacketDecoder.decodeTcpFrame(item.data)
        val entry = JSONObject().apply {
            put("seq", item.seq)
            put("timestamp", formatIso(item.timestampMs))
            put("channel", item.label)
            put("direction", item.dir.name)
            put("type", item.ptype)
            put("length", item.data.size)
            put("decode", dec.method ?: JSONObject.NULL)
            put("packet_hex", item.data.toHexPreview(4096))
            if (dec.plainBytes != null) {
                put("plain_hex", dec.plainBytes.toHexPreview(4096))
            }
            if (!dec.plainText.isNullOrBlank()) {
                put("plain_text", dec.plainText)
            }
            if (dec.tree.isNotEmpty()) {
                put("protobuf_tree", PacketDecoder.protobufTreeToJson(dec.tree))
            }
        }
        logStorage.appendEntry(LogStorage.TCP_FILE, entry)
        if (dec.tree.isNotEmpty() || !dec.plainText.isNullOrBlank() || dec.plainBytes != null) {
            logStorage.appendEntry(LogStorage.TCP_DECODED_FILE, entry)
        }
        val ev = CaptureEvent(
            id = eventIdGen.incrementAndGet(),
            seq = item.seq,
            timestamp = formatTime(item.timestampMs),
            protocol = ProtocolType.TCP,
            direction = item.dir,
            endpoint = "${item.label.uppercase(Locale.US)} · 0x${item.ptype}",
            summary = "${item.label.uppercase(Locale.US)} ${item.dir} type=${item.ptype} (${item.data.size}B)",
            lengthBytes = item.data.size,
            hexPreview = item.data.toHexPreview(160),
            wireHex = item.data.toHexPreview(4096),
            decryptedHex = dec.plainBytes?.toHexPreview(4096) ?: "",
            asciiPreview = dec.plainText?.take(240) ?: toAsciiPreview(dec.plainBytes ?: item.data),
            decodedMethod = dec.method,
            actionCategory = "LOBBY",
            actionTag = if (dec.tree.isNotEmpty()) "LOBBY_PROTO" else "LOBBY_FRAME",
            captureSource = "PROXY",
            protobufTree = dec.tree,
            rawJson = entry.toString(2).take(4000)
        )
        logStorage.appendCategoryEvent(ev)
        outEvents.add(ev)
    }

    private fun processUdpLogItem(item: UdpLogItem, outEvents: MutableList<CaptureEvent>): Boolean {
        val decoded = PacketDecoder.decodeUdpPacket(item.data)
        val pins = PinManager.ensureLoaded(this)
        val pinTag = decoded.cmd?.let { pins[it] }
        val action = PacketDecoder.classifyUdpAction(decoded, item.dir.name, item.data.size, pinTag)
        val isoTs = formatIso(item.timestampMs)
        val pktHex = item.data.toHexPreview(2048)
        val rawEntry = JSONObject().apply {
            put("seq", item.seq)
            put("timestamp", isoTs)
            put("channel", "udp")
            put("direction", item.dir.name)
            put("from", item.fromAddr)
            put("to", item.toAddr)
            put("length", item.data.size)
            put("packet_hex", pktHex)
        }
        logStorage.appendEntry(LogStorage.UDP_FILE, rawEntry)

        var detailJsonStr: String? = null
        if (decoded.decoded) {
            val decEntry = JSONObject().apply {
                put("seq", item.seq)
                put("timestamp", isoTs)
                put("channel", "udp")
                put("direction", item.dir.name)
                put("from", item.fromAddr)
                put("to", item.toAddr)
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
                if (decoded.plainBytes != null) {
                    put("plain_hex", decoded.plainBytes.toHexPreview(2048))
                }
                if (!decoded.plainText.isNullOrBlank()) {
                    put("plain_text", decoded.plainText)
                }
                if (decoded.tree.isNotEmpty()) {
                    put("protobuf", PacketDecoder.protobufTreeToJson(decoded.tree))
                }
            }
            logStorage.appendEntry(LogStorage.UDP_DECODED_FILE, decEntry)
            detailJsonStr = decEntry.toString(2)
        }

        val orderSuffix = decoded.orderId?.let { " #$it" } ?: ""
        val ev = CaptureEvent(
            id = eventIdGen.incrementAndGet(),
            seq = item.seq,
            timestamp = formatTime(item.timestampMs),
            protocol = ProtocolType.UDP,
            direction = item.dir,
            endpoint = "${item.fromAddr} → ${item.toAddr}",
            summary = if (decoded.decoded) {
                "UDP ${item.dir} [${action.tag}] ${decoded.cmdName}$orderSuffix (${item.data.size}B)"
            } else {
                "UDP ${item.dir} raw (${item.data.size}B)"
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
            captureSource = "PROXY",
            crc7Ok = decoded.crc7Ok,
            protobufTree = decoded.tree,
            rawJson = (detailJsonStr ?: rawEntry.toString(2)).take(4000)
        )
        logStorage.appendCategoryEvent(ev)
        outEvents.add(ev)
        return decoded.decoded
    }

    private fun runUdpRelayServer() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        try {
            val srv = DatagramSocket(null).apply {
                reuseAddress = true
                receiveBufferSize = 524_288
                sendBufferSize = 524_288
                runCatching { trafficClass = 0x10 }
                bind(InetSocketAddress("0.0.0.0", UDP_MATCH_PORT))
            }
            udpSocket = srv
            val recvBuf = ByteArray(65536)
            val pkt = DatagramPacket(recvBuf, recvBuf.size)

            while (isRunning.get() && !srv.isClosed) {
                try {
                    pkt.length = recvBuf.size
                    srv.receive(pkt)
                    val len = pkt.length
                    if (len <= 0) continue

                    val real = matchTarget ?: continue
                    if (real.first == "127.0.0.1" && real.second == UDP_MATCH_PORT) continue

                    val data = recvBuf.copyOf(len)
                    val clientAddr = InetSocketAddress(pkt.address, pkt.port)

                    val existing = udpClients[clientAddr]
                    val session = if (existing == null || existing.target != real || existing.sock.isClosed) {
                        existing?.let { old -> runCatching { old.sock.close() } }
                        val upSock = DatagramSocket().apply {
                            soTimeout = 120_000
                            receiveBufferSize = 524_288
                            sendBufferSize = 524_288
                            runCatching { trafficClass = 0x10 }
                        }
                        val created = UdpUpstreamSession(upSock, real)
                        udpClients[clientAddr] = created
                        startUdpS2CReader(srv, clientAddr, created)
                        created
                    } else {
                        existing
                    }

                    val destIp = matchInetAddress
                        ?: runCatching { InetAddress.getByName(real.first) }.getOrNull()?.also { matchInetAddress = it }
                        ?: continue

                    // Wire-first forwarding: send upstream before any logging work
                    try {
                        session.sock.send(DatagramPacket(data, data.size, destIp, real.second))
                    } catch (_: Exception) {
                        udpClients.remove(clientAddr, session)
                        runCatching { session.sock.close() }
                        continue
                    }

                    enqueueUdpLog(
                        Direction.C2S,
                        "${clientAddr.hostString}:${clientAddr.port}",
                        "${real.first}:${real.second}",
                        data
                    )
                } catch (_: Exception) {
                    if (!isRunning.get() || srv.isClosed) break
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun startUdpS2CReader(
        srv: DatagramSocket,
        clientAddr: InetSocketAddress,
        session: UdpUpstreamSession
    ) {
        Thread(Runnable {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            val uBuf = ByteArray(65536)
            val uPkt = DatagramPacket(uBuf, uBuf.size)
            try {
                while (isRunning.get() && !session.sock.isClosed && !srv.isClosed) {
                    uPkt.length = uBuf.size
                    session.sock.receive(uPkt)
                    val rLen = uPkt.length
                    if (rLen <= 0) continue

                    val respData = uBuf.copyOf(rLen)
                    // Wire-first forwarding back to game client
                    srv.send(DatagramPacket(respData, respData.size, clientAddr))

                    enqueueUdpLog(
                        Direction.S2C,
                        "${uPkt.address?.hostAddress ?: "0.0.0.0"}:${uPkt.port}",
                        "${clientAddr.hostString}:${clientAddr.port}",
                        respData
                    )
                }
            } catch (_: Exception) {
            } finally {
                udpClients.remove(clientAddr, session)
                runCatching { session.sock.close() }
            }
        }, "FTC-UdpS2C-${clientAddr.port}").apply {
            isDaemon = true
            start()
        }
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

    private fun saveSessionKey(key: ByteArray, iv: ByteArray, source: String) {
        val keyHex = key.toHexString().uppercase(Locale.US)
        val obj = JSONObject().apply {
            put("timestamp", formatIso(System.currentTimeMillis()))
            put("source", source)
            put("key_hex", keyHex)
            put("iv_hex", iv.toHexString().uppercase(Locale.US))
        }
        logStorage.appendEntry(LogStorage.SESSION_KEYS_FILE, obj)
        CaptureBus.updateStats { it.copy(keysCount = it.keysCount + 1, activeSessionKeyHex = keyHex) }
    }

    private fun saveUdpKey(key: ByteArray, mask: String, server: String, source: String) {
        val keyHex = key.toHexString().uppercase(Locale.US)
        val obj = JSONObject().apply {
            put("timestamp", formatIso(System.currentTimeMillis()))
            put("source", source)
            put("key_hex", keyHex)
            put("mask", mask)
            put("server", server)
        }
        logStorage.appendEntry(LogStorage.UDP_KEYS_FILE, obj)
        CaptureBus.updateStats { it.copy(activeUdpKeyHex = keyHex, activeUdpMask = mask) }
    }

    private fun resolveHttpHost(pathOnly: String, urlHost: String?, headerHost: String?): String {
        ROUTE_BY_PATH[pathOnly]?.let { return it }
        ROUTE_BY_PATH.entries.firstOrNull { pathOnly.startsWith(it.key) }?.let { return it.value }
        if (!urlHost.isNullOrBlank() && urlHost !in setOf("127.0.0.1", "localhost", "0.0.0.0")) return urlHost
        if (!headerHost.isNullOrBlank() && headerHost !in setOf("127.0.0.1", "localhost", "0.0.0.0")) return headerHost
        return REAL_CLIENT_HOST
    }

    private fun parseHostPort(raw: String?): Pair<String, Int>? {
        if (raw.isNullOrBlank() || !raw.contains(":")) return null
        val ip = raw.substringBeforeLast(":").trim()
        val port = raw.substringAfterLast(":").trim().toIntOrNull() ?: return null
        return ip to port
    }

    private fun readLineAscii(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.ISO_8859_1)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLineAscii(input) ?: break
            val hexLen = sizeLine.substringBefore(";").trim()
            val chunkLen = hexLen.toIntOrNull(16) ?: break
            if (chunkLen <= 0 || chunkLen > 16_777_216) {
                while (true) {
                    val trailer = readLineAscii(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            val buf = ByteArray(chunkLen)
            var readTotal = 0
            while (readTotal < chunkLen) {
                val r = input.read(buf, readTotal, chunkLen - readTotal)
                if (r <= 0) break
                readTotal += r
            }
            out.write(buf, 0, readTotal)
            readLineAscii(input)
        }
        return out.toByteArray()
    }

    private fun pipeStream(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(32768)
        try {
            while (isRunning.get()) {
                val r = src.read(buf)
                if (r <= 0) break
                dst.write(buf, 0, r)
                dst.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FTC CAPTURE Engine",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FTC CAPTURE Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
