package com.nettrace.vpncapture.root

import android.content.Context
import android.os.Build
import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.model.Direction
import com.nettrace.vpncapture.model.ProtocolType
import com.nettrace.vpncapture.model.RawPacketEvent
import com.nettrace.vpncapture.shizuku.ShizukuBridge
import com.nettrace.vpncapture.storage.CaptureStore
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object LocalConfigRelayEngine {

    private const val PREF_HTTP_PORT = 3030
    private const val PREF_TCP_ONLINE_PORT = 7090
    private const val PREF_TCP_CHAT_PORT = 7080
    private const val PREF_UDP_MATCH_PORT = 5080
    private const val MAJOR_LOGIN_OFFSET = 64

    private const val REAL_LOGIN_HOST = "loginbp.ppmainecoonghj.com"
    private const val REAL_CLIENT_HOST = "clientbp.ppmainecoonghj.com"
    private const val DEFAULT_HOST = REAL_CLIENT_HOST

    private val TARGET_PACKAGES = listOf("com.dts.freefireth", "com.dts.freefiremax")

    private val ROUTE_BY_PATH = mapOf(
        "/ver.php" to "version.ggwhitehawk.com",
        "/MajorLogin" to REAL_LOGIN_HOST,
        "/MajorRegister" to REAL_LOGIN_HOST,
        "/GenerateNickname" to REAL_LOGIN_HOST,
        "/ChooseNewbieChoice" to REAL_LOGIN_HOST
    )

    private val DNS_FALLBACK_MAP = mapOf(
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

    private val STATIC_AES_KEY = "Yg&tc%DEuh6%Zc^8".toByteArray(Charsets.US_ASCII)
    private val STATIC_AES_IV = "6oyZDr22E3ychjM%".toByteArray(Charsets.US_ASCII)
    private val ALT_STATIC_AES_KEY = hexLiteral("266C3837682A2557396A34356A247961")
    private val ALT_STATIC_AES_IV = hexLiteral("4A683725246761247965692A74617023")
    private val OB56_STATIC_AES_KEY = hexLiteral("343E213F444D462A34552B3A54242E34")
    private val OB56_STATIC_AES_IV = hexLiteral("747275312A654E217449432E627D6A7E")

    private val IP_PORT_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}:\d{1,5}$""")
    private val HEX32_REGEX = Regex("""^[0-9a-fA-F]{32}$""")
    private val MASK5_REGEX = Regex("""^[0-4]{5}$""")

    private val running = AtomicBoolean(false)
    private var workers: ExecutorService? = null
    private var protectFn: ((Socket) -> Boolean)? = null
    private var protectUdpFn: ((DatagramSocket) -> Boolean)? = null
    private var emitFn: ((RawPacketEvent) -> Unit)? = null

    private var httpServer: ServerSocket? = null
    private var tcpOnlineServer: ServerSocket? = null
    private var tcpChatServer: ServerSocket? = null
    private var udpMatchSocket: DatagramSocket? = null

    @Volatile var httpPort: Int = 0
        private set
    @Volatile var tcpOnlinePort: Int = 0
        private set
    @Volatile var tcpChatPort: Int = 0
        private set
    @Volatile var udpMatchPort: Int = 0
        private set

    @Volatile private var onlineTarget: Pair<String, Int>? = null
    @Volatile private var chatTarget: Pair<String, Int>? = null
    @Volatile private var matchTarget: Pair<String, Int>? = null

    private val udpUpstreamByClientPort = ConcurrentHashMap<Int, Pair<DatagramSocket, InetSocketAddress>>()

    private fun hexLiteral(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    fun isRunning(): Boolean = running.get() && httpPort > 0

    private fun bindServerWithFallback(preferredPort: Int): ServerSocket {
        return try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), preferredPort), 64)
            }
        } catch (_: Exception) {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 64)
            }
        }
    }

    private fun bindDatagramWithFallback(preferredPort: Int): DatagramSocket {
        return try {
            DatagramSocket(null).apply {
                reuseAddress = true
                receiveBufferSize = 1048576
                sendBufferSize = 1048576
                soTimeout = 1000
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), preferredPort))
            }
        } catch (_: Exception) {
            DatagramSocket(null).apply {
                reuseAddress = true
                receiveBufferSize = 1048576
                sendBufferSize = 1048576
                soTimeout = 1000
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            }
        }
    }

    fun start(
        context: Context,
        protectSocketFn: ((Socket) -> Boolean)?,
        emitEventFn: (RawPacketEvent) -> Unit,
        protectDatagramFn: ((DatagramSocket) -> Boolean)? = null
    ): Boolean {
        if (running.get()) return true
        return try {
            protectFn = protectSocketFn
            protectUdpFn = protectDatagramFn
            emitFn = emitEventFn
            onlineTarget = null
            chatTarget = null
            matchTarget = null

            val hs = bindServerWithFallback(PREF_HTTP_PORT)
            val tos = bindServerWithFallback(PREF_TCP_ONLINE_PORT)
            val tcs = bindServerWithFallback(PREF_TCP_CHAT_PORT)
            val ums = bindDatagramWithFallback(PREF_UDP_MATCH_PORT)

            httpServer = hs
            tcpOnlineServer = tos
            tcpChatServer = tcs
            udpMatchSocket = ums

            httpPort = hs.localPort
            tcpOnlinePort = tos.localPort
            tcpChatPort = tcs.localPort
            udpMatchPort = ums.localPort

            workers = ThreadPoolExecutor(
                6,
                36,
                30L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(128)
            ).apply {
                allowCoreThreadTimeOut(true)
            }
            running.set(true)
            CaptureStore.isLocalConfigActive.value = true
            CaptureStore.localConfigSummary.value =
                "HTTP:$httpPort · TCP:$tcpOnlinePort/$tcpChatPort · UDP:$udpMatchPort"

            startAcceptLoop("NetTrace-LC-HTTP", hs) { sock -> handleHttpClient(sock) }
            startAcceptLoop("NetTrace-LC-TCP-Online", tos) { sock -> handleTcpRelayClient(sock, isOnline = true) }
            startAcceptLoop("NetTrace-LC-TCP-Chat", tcs) { sock -> handleTcpRelayClient(sock, isOnline = false) }
            Thread({ runUdpMatchRelayLoop(ums) }, "NetTrace-LC-UDP").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Throwable) {
            stop(context)
            false
        }
    }

    fun stop(context: Context? = null) {
        val wasRunning = running.getAndSet(false)
        httpPort = 0
        tcpOnlinePort = 0
        tcpChatPort = 0
        udpMatchPort = 0
        onlineTarget = null
        chatTarget = null
        matchTarget = null
        CaptureStore.isLocalConfigActive.value = false
        CaptureStore.localConfigSummary.value = ""

        try { httpServer?.close() } catch (_: Exception) {}
        try { tcpOnlineServer?.close() } catch (_: Exception) {}
        try { tcpChatServer?.close() } catch (_: Exception) {}
        try { udpMatchSocket?.close() } catch (_: Exception) {}
        httpServer = null
        tcpOnlineServer = null
        tcpChatServer = null
        udpMatchSocket = null

        udpUpstreamByClientPort.values.forEach { (sock, _) ->
            try { sock.close() } catch (_: Exception) {}
        }
        udpUpstreamByClientPort.clear()

        try { workers?.shutdownNow() } catch (_: Exception) {}
        workers = null

        if (wasRunning && context != null) {
            removeLocalConfigFiles(context)
        }
    }

    data class InstallResult(
        val installedCount: Int,
        val usedRoot: Boolean,
        val usedShizuku: Boolean,
        val detail: String
    )

    private fun buildWriteScript(pkgs: List<String>, json: String, includeDataMedia: Boolean): String {
        val sb = StringBuilder("set +e\nCNT=0\n")
        for (pkg in pkgs) {
            val bases = if (includeDataMedia) {
                """"/storage/emulated/0/Android/data/$pkg/files" "/sdcard/Android/data/$pkg/files" "/data/media/0/Android/data/$pkg/files""""
            } else {
                """"/storage/emulated/0/Android/data/$pkg/files" "/sdcard/Android/data/$pkg/files""""
            }
            sb.append(
                """
                for BASE in $bases; do
                  PARENT=${'$'}(dirname "${'$'}BASE")
                  if [ -d "${'$'}PARENT" ] || [ "${'$'}BASE" = "/storage/emulated/0/Android/data/$pkg/files" ]; then
                    mkdir -p "${'$'}BASE" 2>/dev/null || continue
                    cat > "${'$'}BASE/localconfig.json" << 'EOF_LC'
$json
EOF_LC
                    chmod 0666 "${'$'}BASE/localconfig.json" 2>/dev/null || true
                    if [ -s "${'$'}BASE/localconfig.json" ]; then
                      CNT=${'$'}((CNT + 1))
                      break
                    fi
                  fi
                done
                """.trimIndent()
            ).append('\n')
        }
        sb.append("echo \"LC_OK=${'$'}CNT\"\n")
        return sb.toString()
    }

    fun installLocalConfigFiles(context: Context): InstallResult {
        val port = httpPort.takeIf { it > 0 } ?: PREF_HTTP_PORT
        val url = "http://127.0.0.1:$port/"
        val json = JSONObject().apply {
            put("serverLoginUrl", url)
            put("serverUrl", url)
            put("loginServerUrl", url)
            put("contentServerUrl", url)
            put("serverUrlDebug", url)
            put("url", url)
            put("login_url", url)
            put("server_url", url)
            put("server_login_url", url)
            put("content_server_url", url)
            put("resetGuest", false)
        }.toString(2)

        val pm = context.packageManager
        val installedPkgs = TARGET_PACKAGES.filter { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: Exception) {
                File("/storage/emulated/0/Android/data/$pkg").exists()
            }
        }.ifEmpty { TARGET_PACKAGES }

        var directOk = 0
        val needPrivPkgs = mutableListOf<String>()
        for (pkg in installedPkgs) {
            val file = File("/storage/emulated/0/Android/data/$pkg/files/localconfig.json")
            val wroteDirect = try {
                file.parentFile?.mkdirs()
                file.writeText(json)
                file.exists() && file.readText().contains("127.0.0.1:$port")
            } catch (_: Exception) {
                false
            }
            if (wroteDirect) {
                directOk++
            } else {
                needPrivPkgs.add(pkg)
            }
        }

        if (needPrivPkgs.isEmpty()) {
            return InstallResult(
                installedCount = directOk,
                usedRoot = false,
                usedShizuku = false,
                detail = "LocalConfig active ($directOk app · port $port)"
            )
        }

        // 1. Prefer Shizuku (Non-Root UID 2000 ADB shell) when running & permitted
        var shizukuCnt = 0
        var shizukuErr = ""
        if (ShizukuBridge.isShizukuReady(context)) {
            val shRes = ShizukuBridge.runShellScript(
                context,
                buildWriteScript(needPrivPkgs, json, includeDataMedia = false),
                timeoutSec = 10L
            )
            shizukuCnt = Regex("""LC_OK=(\d+)""").find(shRes.stdout)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            if (shizukuCnt >= needPrivPkgs.size) {
                val total = directOk + shizukuCnt
                return InstallResult(
                    installedCount = total,
                    usedRoot = false,
                    usedShizuku = true,
                    detail = "LocalConfig active via Shizuku ($total app · port $port) — launch Free Fire fresh!"
                )
            }
            shizukuErr = shRes.stderr.ifBlank { shRes.stdout }
        }

        // 2. Fallback to Root (su) for rooted devices or when Shizuku isn't active
        val (rootOk, rootMsg) = RootCaManager.runRootScript(
            buildWriteScript(needPrivPkgs, json, includeDataMedia = true),
            timeoutSec = 8L
        )
        val rootCnt = Regex("""LC_OK=(\d+)""").find(rootMsg)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val bestPrivCnt = maxOf(shizukuCnt, rootCnt)
        val total = directOk + bestPrivCnt
        val usedShizuku = shizukuCnt > 0 && shizukuCnt >= rootCnt
        val usedRoot = !usedShizuku && rootCnt > 0

        val statusDetail = when {
            usedShizuku && total > 0 ->
                "LocalConfig active via Shizuku ($total app · port $port) — launch Free Fire fresh!"
            usedRoot && total > 0 ->
                "LocalConfig active via Root ($total app · port $port) — launch Free Fire fresh!"
            total > 0 ->
                "LocalConfig active ($total app · port $port) — launch Free Fire fresh!"
            ShizukuBridge.isBinderAlive() && !ShizukuBridge.hasPermission() ->
                "Tap SHIZUKU / CA → GRANT SHIZUKU so LocalConfig can write Android/data without Root"
            !ShizukuBridge.isBinderAlive() && !rootOk ->
                "Non-Root needs Shizuku running (start Shizuku app via Wireless Debugging, then tap GRANT SHIZUKU)"
            shizukuErr.isNotBlank() ->
                "Shizuku write failed: $shizukuErr"
            else ->
                "Could not write localconfig.json (${rootMsg.ifBlank { "permission denied" }})"
        }

        return InstallResult(
            installedCount = total,
            usedRoot = usedRoot,
            usedShizuku = usedShizuku,
            detail = statusDetail
        )
    }

    fun removeLocalConfigFiles(context: Context? = null) {
        var needPrivCleanup = false
        for (pkg in TARGET_PACKAGES) {
            val f = File("/storage/emulated/0/Android/data/$pkg/files/localconfig.json")
            try {
                if (f.exists() && !f.delete()) {
                    needPrivCleanup = true
                }
            } catch (_: Exception) {
                needPrivCleanup = true
            }
        }
        if (needPrivCleanup || context != null) {
            val appCtx = context?.applicationContext
            Thread({
                val rmScript = """
                    set +e
                    for PKG in com.dts.freefireth com.dts.freefiremax; do
                      rm -f "/storage/emulated/0/Android/data/${'$'}PKG/files/localconfig.json" 2>/dev/null || true
                      rm -f "/sdcard/Android/data/${'$'}PKG/files/localconfig.json" 2>/dev/null || true
                      rm -f "/data/media/0/Android/data/${'$'}PKG/files/localconfig.json" 2>/dev/null || true
                    done
                    echo "CLEAN_OK"
                """.trimIndent()
                var cleanedViaShizuku = false
                if (appCtx != null && ShizukuBridge.isShizukuReady(appCtx)) {
                    val res = ShizukuBridge.runShellScript(appCtx, rmScript, timeoutSec = 6L)
                    cleanedViaShizuku = res.exitCode == 0 || res.stdout.contains("CLEAN_OK")
                }
                if (!cleanedViaShizuku) {
                    RootCaManager.runRootScript(rmScript, timeoutSec = 6L)
                }
            }, "NetTrace-LC-Clean").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun startAcceptLoop(threadName: String, server: ServerSocket, handler: (Socket) -> Unit) {
        Thread({
            while (running.get() && !server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                val exec = workers
                if (exec == null || exec.isShutdown || !running.get()) {
                    try { client.close() } catch (_: Exception) {}
                    break
                }
                try {
                    exec.submit {
                        try {
                            handler(client)
                        } catch (_: Throwable) {
                            try { client.close() } catch (_: Exception) {}
                        }
                    }
                } catch (_: Throwable) {
                    try { client.close() } catch (_: Exception) {}
                }
            }
        }, threadName).apply {
            isDaemon = true
            start()
        }
    }

    private data class ParsedHttpStream(
        val startLine: String,
        val headers: LinkedHashMap<String, String>,
        val body: ByteArray
    )

    private fun readHttpMessage(input: InputStream, isRequest: Boolean): ParsedHttpStream? {
        val hdrBuf = ByteArrayOutputStream(1024)
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        var count = 0
        while (count < 32768) {
            val b = input.read()
            if (b < 0) return null
            hdrBuf.write(b)
            count++
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
            if (prev1 == '\n'.code && b == '\n'.code) break
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        val hdrText = hdrBuf.toString(Charsets.US_ASCII.name())
        val lines = hdrText.replace("\r\n", "\n").trimEnd('\n').split('\n')
        if (lines.isEmpty()) return null
        val startLine = lines[0].trim()
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val colon = lines[i].indexOf(':')
            if (colon > 0) {
                headers[lines[i].substring(0, colon).trim()] = lines[i].substring(colon + 1).trim()
            }
        }

        val te = headers.entries.firstOrNull { it.key.equals("Transfer-Encoding", true) }?.value?.lowercase(Locale.US).orEmpty()
        val contentLength = headers.entries.firstOrNull { it.key.equals("Content-Length", true) }?.value?.toIntOrNull()

        val body = when {
            "chunked" in te -> readChunkedBody(input)
            contentLength != null && contentLength > 0 -> readExact(input, contentLength)
            !isRequest && contentLength == null -> {
                val statusCode = startLine.substringAfter(' ', "").trimStart().substringBefore(' ').toIntOrNull()
                if (statusCode == 204 || statusCode == 304 || (statusCode != null && statusCode in 100..199)) {
                    ByteArray(0)
                } else {
                    input.readBytes()
                }
            }
            else -> ByteArray(0)
        }
        return ParsedHttpStream(startLine, headers, body)
    }

    private fun readExact(input: InputStream, len: Int): ByteArray {
        val safeLen = len.coerceAtMost(8 * 1024 * 1024)
        val out = ByteArray(safeLen)
        var off = 0
        while (off < safeLen) {
            val n = input.read(out, off, safeLen - off)
            if (n <= 0) return out.copyOf(off)
            off += n
        }
        return out
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = readAsciiLine(input) ?: break
            val sizeHex = line.substringBefore(';').trim()
            val chunkSize = sizeHex.toIntOrNull(16) ?: break
            if (chunkSize == 0) {
                while (true) {
                    val tr = readAsciiLine(input) ?: break
                    if (tr.isEmpty()) break
                }
                break
            }
            val chunk = readExact(input, chunkSize)
            out.write(chunk)
            readAsciiLine(input)
        }
        return out.toByteArray()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(64)
        while (buf.size() < 4096) {
            val b = input.read()
            if (b < 0) return if (buf.size() > 0) buf.toString(Charsets.US_ASCII.name()).trimEnd('\r') else null
            if (b == '\n'.code) return buf.toString(Charsets.US_ASCII.name()).trimEnd('\r')
            buf.write(b)
        }
        return buf.toString(Charsets.US_ASCII.name()).trimEnd('\r')
    }

    private fun resolveHost(pathOnly: String, urlHost: String?, headerHost: String?): String {
        ROUTE_BY_PATH[pathOnly]?.let { return it }
        for ((pfx, host) in ROUTE_BY_PATH) {
            if (pathOnly.startsWith(pfx)) return host
        }
        if (!urlHost.isNullOrBlank() && urlHost !in setOf("127.0.0.1", "localhost", "0.0.0.0")) {
            return urlHost
        }
        val hh = headerHost?.substringBefore(':')?.trim()
        if (!hh.isNullOrBlank() && hh !in setOf("127.0.0.1", "localhost", "0.0.0.0")) {
            return hh
        }
        return DEFAULT_HOST
    }

    private fun openUpstreamSslSocket(host: String): SSLSocket {
        val ipOrHost = try {
            InetAddress.getByName(host).hostAddress ?: host
        } catch (_: Exception) {
            DNS_FALLBACK_MAP[host] ?: host
        }
        val raw = Socket().apply {
            soTimeout = 20_000
            tcpNoDelay = true
        }
        protectFn?.invoke(raw)
        raw.connect(InetSocketAddress(ipOrHost, 443), 12_000)
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val ssl = factory.createSocket(raw, host, 443, true) as SSLSocket
        val params = ssl.sslParameters
        try {
            params.serverNames = listOf(SNIHostName(host))
        } catch (_: Exception) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                params.applicationProtocols = arrayOf("http/1.1")
            } catch (_: Exception) {
            }
        }
        ssl.sslParameters = params
        ssl.soTimeout = 20_000
        ssl.startHandshake()
        return ssl
    }

    private fun handleHttpClient(client: Socket) {
        client.soTimeout = 20_000
        client.tcpNoDelay = true
        val clientIn = client.getInputStream()
        val clientOut = client.getOutputStream()
        val clientSrcPort = client.port

        try {
            val req = readHttpMessage(clientIn, isRequest = true) ?: return
            val parts = req.startLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.US)
            val rawTarget = parts[1]

            if (method == "CONNECT") {
                val host = rawTarget.substringBefore(':')
                val port = rawTarget.substringAfter(':', "443").toIntOrNull() ?: 443
                val up = Socket().apply {
                    soTimeout = 60_000
                    tcpNoDelay = true
                }
                protectFn?.invoke(up)
                up.connect(InetSocketAddress(DNS_FALLBACK_MAP[host] ?: host, port), 10_000)
                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
                clientOut.flush()
                relayRawBiDir(client, up)
                return
            }

            val lowerTarget = rawTarget.lowercase(Locale.US)
            val (urlHost, relPath) = if (lowerTarget.startsWith("http://") || lowerTarget.startsWith("https://")) {
                val withoutScheme = rawTarget.substringAfter("://")
                val slashIdx = withoutScheme.indexOf('/')
                val netloc = if (slashIdx >= 0) withoutScheme.substring(0, slashIdx) else withoutScheme
                val path = if (slashIdx >= 0) withoutScheme.substring(slashIdx) else "/"
                netloc.substringBefore(':') to path
            } else {
                null to rawTarget
            }
            val pathOnly = relPath.substringBefore('?')
            val reqHostHeader = req.headers.entries.firstOrNull { it.key.equals("Host", true) }?.value
            val upstreamHost = resolveHost(pathOnly, urlHost, reqHostHeader)

            if (req.headers.entries.any { it.key.equals("Expect", true) && it.value.contains("100-continue", true) }) {
                try {
                    clientOut.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    clientOut.flush()
                } catch (_: Exception) {
                }
            }

            var statusLine = "HTTP/1.1 502 Bad Gateway"
            var statusCode = 502
            val respHeaders = LinkedHashMap<String, String>()
            var wireResp = ByteArray(0)
            var decResp = ByteArray(0)

            var upSsl: SSLSocket? = null
            try {
                upSsl = openUpstreamSslSocket(upstreamHost)
                val skipReqHeaders = setOf(
                    "connection", "keep-alive", "proxy-connection", "proxy-authenticate",
                    "proxy-authorization", "te", "trailers", "transfer-encoding", "upgrade",
                    "content-length", "host", "expect"
                )
                val reqWire = StringBuilder()
                reqWire.append("$method $relPath HTTP/1.1\r\n")
                reqWire.append("Host: $upstreamHost\r\n")
                for ((k, v) in req.headers) {
                    if (k.lowercase(Locale.US) !in skipReqHeaders) {
                        reqWire.append("$k: $v\r\n")
                    }
                }
                if (req.body.isNotEmpty() || method in setOf("POST", "PUT", "PATCH")) {
                    reqWire.append("Content-Length: ${req.body.size}\r\n")
                }
                reqWire.append("Connection: close\r\n\r\n")

                val upOut = upSsl.outputStream
                upOut.write(reqWire.toString().toByteArray(Charsets.US_ASCII))
                if (req.body.isNotEmpty()) upOut.write(req.body)
                upOut.flush()

                val parsedResp = readHttpMessage(upSsl.inputStream, isRequest = false)
                if (parsedResp != null) {
                    statusLine = parsedResp.startLine
                    statusCode = statusLine.substringAfter(' ', "").trimStart().substringBefore(' ').toIntOrNull() ?: 200
                    respHeaders.putAll(parsedResp.headers)
                    wireResp = parsedResp.body
                    val enc = respHeaders.entries.firstOrNull { it.key.equals("Content-Encoding", true) }?.value.orEmpty()
                    decResp = decompressBody(wireResp, enc)
                }
            } catch (_: Exception) {
                statusLine = "HTTP/1.1 502 Bad Gateway"
                statusCode = 502
            } finally {
                try { upSsl?.close() } catch (_: Exception) {}
            }

            if (pathOnly.endsWith("/MajorLogin") && statusCode == 200) {
                val hit = parseMajorLoginResponse(decResp) ?: parseMajorLoginResponse(wireResp)
                if (hit != null) {
                    ProtocolDecoder.injectDiscoveredSessionKeys(hit.first, hit.second, hit.third)
                }
            }

            var sendBody = wireResp
            var stripEnc = false
            if (pathOnly.endsWith("/GetLoginData") && statusCode == 200) {
                val rw = rewriteGetLoginData(decResp)
                if (rw.onlineTarget != null) {
                    onlineTarget = rw.onlineTarget
                    chatTarget = rw.chatTarget
                    sendBody = rw.rewrittenBytes
                    stripEnc = true
                }
            }

            val clientRespHdr = StringBuilder()
            clientRespHdr.append("$statusLine\r\n")
            for ((k, v) in respHeaders) {
                val kl = k.lowercase(Locale.US)
                if (kl in setOf("content-length", "connection", "transfer-encoding")) continue
                if (stripEnc && kl == "content-encoding") continue
                clientRespHdr.append("$k: $v\r\n")
            }
            clientRespHdr.append("Content-Length: ${sendBody.size}\r\n")
            clientRespHdr.append("Connection: close\r\n\r\n")

            clientOut.write(clientRespHdr.toString().toByteArray(Charsets.US_ASCII))
            if (method != "HEAD" && sendBody.isNotEmpty()) {
                clientOut.write(sendBody)
            }
            clientOut.flush()

            // Emit clean synthetic HTTP/1.1 wire bytes so ProtocolDecoder puts both C2S & S2C in Https.json + HTTP tab
            val c2sWire = buildSyntheticHttpRequest(method, relPath, upstreamHost, req.headers, req.body)
            emitTcpEvent(Direction.C2S, "10.8.0.2", clientSrcPort, upstreamHost, 443, c2sWire)
            emitTcpEvent(Direction.C2S, "10.8.0.2", clientSrcPort, upstreamHost, 443, ByteArray(0))

            val s2cWire = buildSyntheticHttpResponse(statusLine, respHeaders, decResp)
            emitTcpEvent(Direction.S2C, upstreamHost, 443, "10.8.0.2", clientSrcPort, s2cWire)
            emitTcpEvent(Direction.S2C, upstreamHost, 443, "10.8.0.2", clientSrcPort, ByteArray(0))
        } catch (_: Exception) {
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun buildSyntheticHttpRequest(
        method: String,
        relPath: String,
        host: String,
        headers: Map<String, String>,
        body: ByteArray
    ): ByteArray {
        val sb = StringBuilder()
        sb.append("$method $relPath HTTP/1.1\r\n")
        sb.append("Host: $host\r\n")
        for ((k, v) in headers) {
            val kl = k.lowercase(Locale.US)
            if (kl !in setOf("host", "content-length", "transfer-encoding", "connection")) {
                sb.append("$k: $v\r\n")
            }
        }
        if (body.isNotEmpty()) {
            sb.append("Content-Length: ${body.size}\r\n")
        }
        sb.append("\r\n")
        val hdr = sb.toString().toByteArray(Charsets.US_ASCII)
        return if (body.isEmpty()) hdr else hdr + body
    }

    private fun buildSyntheticHttpResponse(
        statusLine: String,
        headers: Map<String, String>,
        decBody: ByteArray
    ): ByteArray {
        val sb = StringBuilder()
        sb.append("$statusLine\r\n")
        for ((k, v) in headers) {
            val kl = k.lowercase(Locale.US)
            if (kl !in setOf("content-length", "transfer-encoding", "content-encoding", "connection")) {
                sb.append("$k: $v\r\n")
            }
        }
        sb.append("Content-Length: ${decBody.size}\r\n\r\n")
        val hdr = sb.toString().toByteArray(Charsets.US_ASCII)
        return if (decBody.isEmpty()) hdr else hdr + decBody
    }

    private fun relayRawBiDir(a: Socket, b: Socket) {
        val t = Thread({
            val buf = ByteArray(16384)
            try {
                val bi = b.getInputStream()
                val ao = a.getOutputStream()
                while (running.get()) {
                    val n = bi.read(buf)
                    if (n <= 0) break
                    ao.write(buf, 0, n)
                    ao.flush()
                }
            } catch (_: Exception) {
            } finally {
                try { a.close() } catch (_: Exception) {}
                try { b.close() } catch (_: Exception) {}
            }
        }, "NetTrace-LC-Connect").apply {
            isDaemon = true
            start()
        }
        val buf = ByteArray(16384)
        try {
            val ai = a.getInputStream()
            val bo = b.getOutputStream()
            while (running.get()) {
                val n = ai.read(buf)
                if (n <= 0) break
                bo.write(buf, 0, n)
                bo.flush()
            }
        } catch (_: Exception) {
        } finally {
            try { b.close() } catch (_: Exception) {}
            try { a.close() } catch (_: Exception) {}
            try { t.join(250) } catch (_: Exception) {}
        }
    }

    private fun handleTcpRelayClient(client: Socket, isOnline: Boolean) {
        client.soTimeout = 90_000
        client.tcpNoDelay = true
        val clientSrcPort = client.port

        var target: Pair<String, Int>? = null
        for (i in 0 until 30) {
            target = if (isOnline) onlineTarget else chatTarget
            if (target != null || !running.get()) break
            Thread.sleep(250)
        }
        val ep = target ?: run {
            try { client.close() } catch (_: Exception) {}
            return
        }

        var remote: Socket? = null
        try {
            remote = Socket().apply {
                soTimeout = 90_000
                tcpNoDelay = true
            }
            protectFn?.invoke(remote)
            remote.connect(InetSocketAddress(ep.first, ep.second), 10_000)

            val cIn = client.getInputStream()
            val cOut = client.getOutputStream()
            val rIn = remote.getInputStream()
            val rOut = remote.getOutputStream()

            val s2cThread = Thread({
                pipeTcpS2C(rIn, cOut, ep.first, ep.second, clientSrcPort, inspectMatch = isOnline)
                try { client.close() } catch (_: Exception) {}
                try { remote.close() } catch (_: Exception) {}
            }, if (isOnline) "NetTrace-LC-Onl-S2C" else "NetTrace-LC-Chat-S2C").apply {
                isDaemon = true
                start()
            }

            val buf = ByteArray(16384)
            try {
                while (running.get()) {
                    val n = cIn.read(buf)
                    if (n <= 0) break
                    val chunk = buf.copyOf(n)
                    rOut.write(chunk)
                    rOut.flush()
                    emitTcpEvent(Direction.C2S, "10.8.0.2", clientSrcPort, ep.first, ep.second, chunk)
                }
            } catch (_: Exception) {
            } finally {
                emitTcpEvent(Direction.C2S, "10.8.0.2", clientSrcPort, ep.first, ep.second, ByteArray(0))
                try { remote.close() } catch (_: Exception) {}
                try { client.close() } catch (_: Exception) {}
                try { s2cThread.join(300) } catch (_: Exception) {}
            }
        } catch (_: Exception) {
            try { remote?.close() } catch (_: Exception) {}
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun pipeTcpS2C(
        rIn: InputStream,
        cOut: OutputStream,
        remoteIp: String,
        remotePort: Int,
        clientSrcPort: Int,
        inspectMatch: Boolean
    ) {
        val buf = ByteArray(16384)
        val pending = ByteArrayOutputStream()
        try {
            while (running.get()) {
                val n = rIn.read(buf)
                if (n <= 0) break
                if (!inspectMatch) {
                    val chunk = buf.copyOf(n)
                    cOut.write(chunk)
                    cOut.flush()
                    emitTcpEvent(Direction.S2C, remoteIp, remotePort, "10.8.0.2", clientSrcPort, chunk)
                    continue
                }

                pending.write(buf, 0, n)
                var data = pending.toByteArray()
                pending.reset()

                while (data.isNotEmpty()) {
                    if (data.size < 2) {
                        pending.write(data)
                        break
                    }
                    val b0 = data[0].toInt() and 0xFF
                    val b1 = data[1].toInt() and 0xFF
                    val isMatchType = (b0 == 0x03 && b1 == 0x00) || (b0 == 0x0E && b1 == 0x00)
                    if (!isMatchType) {
                        cOut.write(data)
                        cOut.flush()
                        emitTcpEvent(Direction.S2C, remoteIp, remotePort, "10.8.0.2", clientSrcPort, data)
                        data = ByteArray(0)
                        break
                    }
                    if (data.size < 5) {
                        pending.write(data)
                        break
                    }
                    val decl = ((data[2].toInt() and 0xFF) shl 16) or
                        ((data[3].toInt() and 0xFF) shl 8) or
                        (data[4].toInt() and 0xFF)
                    if (decl > 0x100000 || data.size > 262144) {
                        cOut.write(data)
                        cOut.flush()
                        emitTcpEvent(Direction.S2C, remoteIp, remotePort, "10.8.0.2", clientSrcPort, data)
                        data = ByteArray(0)
                        break
                    }
                    val total = 5 + decl
                    if (data.size < total) {
                        pending.write(data)
                        break
                    }
                    val origFrame = data.copyOfRange(0, total)
                    data = if (data.size > total) data.copyOfRange(total, data.size) else ByteArray(0)

                    val rewrittenFrame = handleMatchFrame(origFrame)
                    cOut.write(rewrittenFrame ?: origFrame)
                    cOut.flush()
                    emitTcpEvent(Direction.S2C, remoteIp, remotePort, "10.8.0.2", clientSrcPort, origFrame)
                }
            }
            if (pending.size() > 0) {
                val rem = pending.toByteArray()
                cOut.write(rem)
                cOut.flush()
                emitTcpEvent(Direction.S2C, remoteIp, remotePort, "10.8.0.2", clientSrcPort, rem)
            }
        } catch (_: Exception) {
        } finally {
            emitTcpEvent(Direction.S2C, remoteIp, remotePort, "10.8.0.2", clientSrcPort, ByteArray(0))
        }
    }

    private fun runUdpMatchRelayLoop(srv: DatagramSocket) {
        val pktBuf = ByteArray(65536)
        while (running.get() && !srv.isClosed) {
            val dp = DatagramPacket(pktBuf, pktBuf.size)
            try {
                srv.receive(dp)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: Exception) {
                break
            }
            val target = matchTarget ?: continue
            if (target.first == "127.0.0.1" && target.second == udpMatchPort) continue
            val clientPort = dp.port
            val clientAddr = dp.address
            val payload = dp.data.copyOfRange(dp.offset, dp.offset + dp.length)

            var pair = udpUpstreamByClientPort[clientPort]
            if (pair == null || pair.second.port != target.second || pair.second.hostString != target.first) {
                pair?.first?.let { try { it.close() } catch (_: Exception) {} }
                val upSock = DatagramSocket().apply {
                    receiveBufferSize = 1048576
                    sendBufferSize = 1048576
                    soTimeout = 120_000
                }
                protectUdpFn?.invoke(upSock)
                val dest = InetSocketAddress(target.first, target.second)
                pair = upSock to dest
                udpUpstreamByClientPort[clientPort] = pair
                Thread({
                    runUdpUpstreamReader(upSock, srv, clientAddr, clientPort, target)
                }, "NetTrace-LC-UDP-S2C-$clientPort").apply {
                    isDaemon = true
                    start()
                }
            }

            try {
                pair.first.send(DatagramPacket(payload, payload.size, pair.second))
                emitFn?.invoke(
                    RawPacketEvent(
                        timestampMs = System.currentTimeMillis(),
                        protocol = ProtocolType.UDP,
                        direction = Direction.C2S,
                        srcIp = "10.8.0.2",
                        srcPort = clientPort,
                        dstIp = target.first,
                        dstPort = target.second,
                        ipPacket = ByteArray(0),
                        payload = payload
                    )
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun runUdpUpstreamReader(
        upSock: DatagramSocket,
        srv: DatagramSocket,
        clientAddr: InetAddress,
        clientPort: Int,
        target: Pair<String, Int>
    ) {
        val buf = ByteArray(65536)
        try {
            while (running.get() && !upSock.isClosed && !srv.isClosed) {
                val dp = DatagramPacket(buf, buf.size)
                upSock.receive(dp)
                val payload = dp.data.copyOfRange(dp.offset, dp.offset + dp.length)
                srv.send(DatagramPacket(payload, payload.size, clientAddr, clientPort))
                emitFn?.invoke(
                    RawPacketEvent(
                        timestampMs = System.currentTimeMillis(),
                        protocol = ProtocolType.UDP,
                        direction = Direction.S2C,
                        srcIp = target.first,
                        srcPort = target.second,
                        dstIp = "10.8.0.2",
                        dstPort = clientPort,
                        ipPacket = ByteArray(0),
                        payload = payload
                    )
                )
            }
        } catch (_: Exception) {
        } finally {
            udpUpstreamByClientPort.remove(clientPort)
            try { upSock.close() } catch (_: Exception) {}
        }
    }

    private fun emitTcpEvent(
        direction: Direction,
        srcIp: String,
        srcPort: Int,
        dstIp: String,
        dstPort: Int,
        payload: ByteArray
    ) {
        emitFn?.invoke(
            RawPacketEvent(
                timestampMs = System.currentTimeMillis(),
                protocol = ProtocolType.TCP,
                direction = direction,
                srcIp = srcIp,
                srcPort = srcPort,
                dstIp = dstIp,
                dstPort = dstPort,
                ipPacket = ByteArray(0),
                payload = payload
            )
        )
    }

    private fun decompressBody(raw: ByteArray, encoding: String): ByteArray {
        if (raw.isEmpty()) return raw
        val enc = encoding.lowercase(Locale.US)
        val hasGzip = raw.size >= 2 && (raw[0].toInt() and 0xFF) == 0x1F && (raw[1].toInt() and 0xFF) == 0x8B
        if ("gzip" in enc || hasGzip) {
            try {
                return GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
            } catch (_: Exception) {
            }
        }
        if ("deflate" in enc) {
            try {
                return InflaterInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
            } catch (_: Exception) {
                try {
                    return InflaterInputStream(ByteArrayInputStream(raw), Inflater(true)).use { it.readBytes() }
                } catch (_: Exception) {
                }
            }
        }
        return raw
    }

    // ── Protobuf & AES helpers matching udpcapture_pro.py ─────────────────────
    private fun readVarint(d: ByteArray, start: Int): Pair<Long, Int>? {
        var r = 0L
        var s = 0
        var o = start
        while (o < d.size && s <= 63) {
            val b = d[o].toInt() and 0xFF
            o++
            r = r or ((b and 0x7F).toLong() shl s)
            if ((b and 0x80) == 0) return r to o
            s += 7
        }
        return null
    }

    private fun encodeVarint(value: Long): ByteArray {
        var v = value
        val out = ByteArrayOutputStream(8)
        while (true) {
            val b = (v and 0x7FL).toInt()
            v = v ushr 7
            if (v != 0L) {
                out.write(b or 0x80)
            } else {
                out.write(b)
                return out.toByteArray()
            }
        }
    }

    private data class OrderedField(val field: Int, val wire: Int, val raw: ByteArray)

    private fun parseOrdered(data: ByteArray): MutableList<OrderedField>? {
        val out = ArrayList<OrderedField>()
        var off = 0
        val n = data.size
        if (n < 2) return null
        while (off < n) {
            val tv = readVarint(data, off) ?: return null
            val tag = tv.first
            off = tv.second
            val field = (tag ushr 3).toInt()
            val wire = (tag and 0x07L).toInt()
            if (field <= 0 || field > 50000) return null
            when (wire) {
                0 -> {
                    val vv = readVarint(data, off) ?: return null
                    out.add(OrderedField(field, 0, encodeVarint(vv.first)))
                    off = vv.second
                }
                1 -> {
                    if (off + 8 > n) return null
                    out.add(OrderedField(field, 1, data.copyOfRange(off, off + 8)))
                    off += 8
                }
                2 -> {
                    val lv = readVarint(data, off) ?: return null
                    val ln = lv.first.toInt()
                    off = lv.second
                    if (ln < 0 || off + ln > n) return null
                    out.add(OrderedField(field, 2, data.copyOfRange(off, off + ln)))
                    off += ln
                }
                5 -> {
                    if (off + 4 > n) return null
                    out.add(OrderedField(field, 5, data.copyOfRange(off, off + 4)))
                    off += 4
                }
                else -> return null
            }
        }
        return if (out.isEmpty() || off != n) null else out
    }

    private fun encodeOrdered(fields: List<OrderedField>): ByteArray {
        val out = ByteArrayOutputStream()
        for (f in fields) {
            out.write(encodeVarint(((f.field.toLong()) shl 3) or f.wire.toLong()))
            if (f.wire == 2) {
                out.write(encodeVarint(f.raw.size.toLong()))
            }
            out.write(f.raw)
        }
        return out.toByteArray()
    }

    private fun parseFlatLenDelimited(data: ByteArray): Map<Int, ByteArray> {
        val out = LinkedHashMap<Int, ByteArray>()
        var off = 0
        while (off < data.size) {
            val tv = readVarint(data, off) ?: break
            val tag = tv.first
            off = tv.second
            val field = (tag ushr 3).toInt()
            val wire = (tag and 0x07L).toInt()
            if (field <= 0) break
            when (wire) {
                0 -> {
                    val vv = readVarint(data, off) ?: break
                    off = vv.second
                }
                1 -> {
                    if (off + 8 > data.size) break
                    off += 8
                }
                2 -> {
                    val lv = readVarint(data, off) ?: break
                    val ln = lv.first.toInt()
                    off = lv.second
                    if (ln < 0 || off + ln > data.size) break
                    out[field] = data.copyOfRange(off, off + ln)
                    off += ln
                }
                5 -> {
                    if (off + 4 > data.size) break
                    off += 4
                }
                else -> break
            }
        }
        return out
    }

    private fun aesCbcDecrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray? {
        if (data.size < 16 || data.size % 16 != 0) return null
        return try {
            val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            c.doFinal(data)
        } catch (_: Exception) {
            null
        }
    }

    private fun aesCbcEncrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray? {
        return try {
            val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            c.doFinal(data)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseMajorLoginResponse(raw: ByteArray): Triple<ByteArray, ByteArray, String>? {
        if (raw.size < 32) return null
        for (off in intArrayOf(MAJOR_LOGIN_OFFSET, 0)) {
            if (raw.size <= off) continue
            val blob = raw.copyOfRange(off, raw.size)
            val flat = parseFlatLenDelimited(blob)
            val k = flat[22]
            val v = flat[23]
            if (k != null && k.size == 16 && v != null && v.size == 16) {
                return Triple(k, v, "LocalConfig/MajorLogin@$off")
            }
            val k2 = scanBlob16(blob, 22)
            val v2 = scanBlob16(blob, 23)
            if (k2 != null && v2 != null) {
                return Triple(k2, v2, "LocalConfig/MajorLogin-scan@$off")
            }
        }
        return null
    }

    private fun scanBlob16(blob: ByteArray, field: Int): ByteArray? {
        val tag = encodeVarint(((field.toLong()) shl 3) or 2L)
        if (blob.size < tag.size + 17) return null
        var last: ByteArray? = null
        var i = 0
        while (i <= blob.size - tag.size - 17) {
            var match = true
            for (j in tag.indices) {
                if (blob[i + j] != tag[j]) {
                    match = false
                    break
                }
            }
            if (match) {
                val lv = readVarint(blob, i + tag.size)
                if (lv != null && lv.first == 16L && lv.second + 16 <= blob.size) {
                    last = blob.copyOfRange(lv.second, lv.second + 16)
                }
            }
            i++
        }
        return last
    }

    private data class RewriteLoginResult(
        val rewrittenBytes: ByteArray,
        val onlineTarget: Pair<String, Int>?,
        val chatTarget: Pair<String, Int>?
    )

    private fun parseEndpointField(raw: ByteArray?): Pair<String, Int>? {
        if (raw == null || raw.isEmpty()) return null
        val s = String(raw, Charsets.UTF_8).trim()
        val idx = s.lastIndexOf(':')
        if (idx <= 0) return null
        val ip = s.substring(0, idx).trim()
        val port = s.substring(idx + 1).trim().toIntOrNull() ?: return null
        return if (ip.isNotEmpty() && port in 1..65535) ip to port else null
    }

    private fun rewriteGetLoginData(raw: ByteArray): RewriteLoginResult {
        var plain = raw
        var usedKey: Pair<ByteArray, ByteArray>? = null
        var flat = parseFlatLenDelimited(raw)

        fun hasOnlineIp(m: Map<Int, ByteArray>): Boolean {
            val f14 = m[14] ?: return false
            return f14.contains(':'.code.toByte())
        }

        if (!hasOnlineIp(flat)) {
            for ((k, iv) in listOf(
                STATIC_AES_KEY to STATIC_AES_IV,
                ALT_STATIC_AES_KEY to ALT_STATIC_AES_IV,
                OB56_STATIC_AES_KEY to OB56_STATIC_AES_IV
            )) {
                val dec = aesCbcDecrypt(raw, k, iv)
                if (dec != null) {
                    val m2 = parseFlatLenDelimited(dec)
                    if (hasOnlineIp(m2)) {
                        plain = dec
                        flat = m2
                        usedKey = k to iv
                        break
                    }
                }
            }
        }

        val onl = parseEndpointField(flat[14]) ?: return RewriteLoginResult(raw, null, null)
        val cht = parseEndpointField(flat[32])

        val ordered = parseOrdered(plain) ?: return RewriteLoginResult(raw, null, null)
        val onlBytes = "127.0.0.1:$tcpOnlinePort".toByteArray(Charsets.US_ASCII)
        val chtBytes = "127.0.0.1:$tcpChatPort".toByteArray(Charsets.US_ASCII)

        for (idx in ordered.indices) {
            val f = ordered[idx]
            if (f.wire == 2 && f.field == 14) {
                ordered[idx] = OrderedField(14, 2, onlBytes)
            } else if (f.wire == 2 && f.field == 32 && cht != null) {
                ordered[idx] = OrderedField(32, 2, chtBytes)
            }
        }
        val replaced = encodeOrdered(ordered)
        val finalBytes = if (usedKey != null) {
            aesCbcEncrypt(replaced, usedKey.first, usedKey.second) ?: replaced
        } else {
            replaced
        }
        return RewriteLoginResult(finalBytes, onl, cht)
    }

    private fun handleMatchFrame(origFrame: ByteArray): ByteArray? {
        if (origFrame.size < 6 || udpMatchPort <= 0) return null
        val prefix = origFrame.copyOfRange(0, 2)
        val body = origFrame.copyOfRange(5, origFrame.size)

        extractAndRecordMatchUdpInfo(body)
        val (rewrittenBody, oldEp) = rewriteIpPortDeep(body, "127.0.0.1:$udpMatchPort".toByteArray(Charsets.US_ASCII))
        if (rewrittenBody == null || oldEp == null) return null
        if (parseOrdered(rewrittenBody) == null || rewrittenBody.size > 0xFFFFFF) return null

        val ep = parseEndpointField(oldEp) ?: return null
        matchTarget = ep

        val len = rewrittenBody.size
        val out = ByteArray(5 + len)
        out[0] = prefix[0]
        out[1] = prefix[1]
        out[2] = ((len ushr 16) and 0xFF).toByte()
        out[3] = ((len ushr 8) and 0xFF).toByte()
        out[4] = (len and 0xFF).toByte()
        System.arraycopy(rewrittenBody, 0, out, 5, len)
        return out
    }

    private fun extractAndRecordMatchUdpInfo(body: ByteArray) {
        var foundKey: ByteArray? = null
        var foundMask: String? = null

        fun walk(buf: ByteArray, depth: Int) {
            if (depth > 8) return
            val fields = parseOrdered(buf) ?: return
            for (f in fields) {
                if (f.wire != 2 || f.raw.isEmpty()) continue
                val txt = try { String(f.raw, Charsets.UTF_8) } catch (_: Exception) { null }
                if (txt != null) {
                    if (foundKey == null && HEX32_REGEX.matches(txt)) {
                        foundKey = hexLiteral(txt)
                    } else if (foundMask == null && MASK5_REGEX.matches(txt) && txt.toCharArray().sorted().joinToString("") == "01234") {
                        foundMask = txt
                    }
                }
                if (foundKey == null && f.raw.size == 16 && !IP_PORT_REGEX.matches(txt.orEmpty())) {
                    // Could be binary 16-byte TEA key
                    val asciiRatio = f.raw.count { it in 32..126 }
                    if (asciiRatio < 14) {
                        foundKey = f.raw
                    }
                }
                if (f.raw.size >= 4) {
                    walk(f.raw, depth + 1)
                }
            }
        }

        walk(body, 0)
        val k = foundKey
        val m = foundMask
        if (k != null && m != null) {
            ProtocolDecoder.injectDiscoveredUdpKey(k, m, "LocalConfig/0300_frame")
        }
    }

    private fun rewriteIpPortDeep(buf: ByteArray, replacement: ByteArray, depth: Int = 0): Pair<ByteArray?, ByteArray?> {
        if (depth > 8) return null to null
        val fields = parseOrdered(buf) ?: return null to null
        for (i in fields.indices) {
            val f = fields[i]
            if (f.wire != 2 || f.raw.isEmpty()) continue
            val asStr = try { String(f.raw, Charsets.US_ASCII) } catch (_: Exception) { "" }
            if (IP_PORT_REGEX.matches(asStr)) {
                fields[i] = OrderedField(f.field, 2, replacement)
                return encodeOrdered(fields) to f.raw
            }
            if (f.raw.size >= 4) {
                val (inner, old) = rewriteIpPortDeep(f.raw, replacement, depth + 1)
                if (inner != null && old != null) {
                    fields[i] = OrderedField(f.field, 2, inner)
                    return encodeOrdered(fields) to old
                }
            }
        }
        return null to null
    }
}
