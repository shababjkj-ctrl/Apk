package com.nettrace.vpncapture.http

import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.storage.CaptureStore
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object LocalHttpProxyServer {

    @Volatile
    private var loginHost = "loginbp.ppmainecoonghj.com"

    @Volatile
    private var clientHost = "clientbp.ppmainecoonghj.com"

    @Volatile
    var standaloneActive = false
        private set

    fun setServerHosts(login: String, client: String) {
        loginHost = login.ifBlank { "loginbp.ppmainecoonghj.com" }
        clientHost = client.ifBlank { "clientbp.ppmainecoonghj.com" }
    }

    private val LOGIN_PATHS = setOf(
        "/MajorLogin",
        "/MajorRegister",
        "/GenerateNickname",
        "/ChooseNewbieChoice"
    )

    private val CDN_EXTENSIONS = setOf(
        ".zip", ".obb", ".bundle", ".unity3d", ".dat", ".pak", ".bin", ".png", ".jpg", ".mp3", ".wem"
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

    private val HOP_BY_HOP_REQ_HEADERS = setOf(
        "connection",
        "keep-alive",
        "proxy-authenticate",
        "proxy-authorization",
        "te",
        "trailers",
        "transfer-encoding",
        "upgrade",
        "content-length",
        "expect",
        "host"
    )

    private val HOP_BY_HOP_RESP_HEADERS = setOf(
        "connection",
        "keep-alive",
        "proxy-authenticate",
        "proxy-authorization",
        "te",
        "trailers",
        "transfer-encoding",
        "upgrade",
        "content-length"
    )

    private val trustAllSslContext: SSLContext by lazy {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        SSLContext.getInstance("TLS").apply {
            init(null, tm, SecureRandom())
        }
    }

    @Volatile
    private var running = false

    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private var acceptThread: Thread? = null
    private val httpSeq = AtomicInteger(0)

    fun isRunning(): Boolean = running

    fun startStandalone(port: Int = LocalConfigManager.HTTP_PORT): Boolean {
        standaloneActive = true
        return start(port)
    }

    @Synchronized
    fun start(port: Int = LocalConfigManager.HTTP_PORT): Boolean {
        if (running) return true
        return try {
            val srv = ServerSocket().apply {
                reuseAddress = true
            }
            var bound = false
            val addrs = listOf<InetSocketAddress>(
                InetSocketAddress(port), // Wildcard dual-stack :: / 0.0.0.0
                InetSocketAddress(InetAddress.getByName("0.0.0.0"), port),
                InetSocketAddress(InetAddress.getByName("127.0.0.1"), port)
            )
            var lastEx: Exception? = null
            for (addr in addrs) {
                try {
                    srv.bind(addr, 128)
                    bound = true
                    break
                } catch (e: Exception) {
                    lastEx = e
                }
            }
            if (!bound) {
                try { srv.close() } catch (_: Exception) {}
                throw (lastEx ?: IllegalStateException("Bind failed on :$port"))
            }

            serverSocket = srv
            executor = Executors.newCachedThreadPool()
            running = true
            acceptThread = Thread({
                while (running) {
                    val client = try {
                        srv.accept()
                    } catch (_: Exception) {
                        break
                    }
                    executor?.execute {
                        handleClient(client)
                    }
                }
            }, "NetTrace-HttpProxy").apply {
                isDaemon = true
                start()
            }
            true
        } catch (e: Exception) {
            standaloneActive = false
            CaptureStore.localConfigStatus.value = "HTTP proxy bind failed on :$port (${e.message})"
            false
        }
    }

    @Synchronized
    fun stop(fromVpnStop: Boolean = false) {
        if (fromVpnStop && standaloneActive) {
            return
        }
        standaloneActive = false
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        try {
            executor?.shutdownNow()
        } catch (_: Exception) {
        }
        executor = null
        acceptThread = null
    }

    fun runSelfTest(port: Int = LocalConfigManager.HTTP_PORT): Pair<Boolean, String> {
        val started = start(port)
        if (!started) {
            return false to "Could not bind HTTP proxy on port $port"
        }
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", port), 4_000)
                s.soTimeout = 10_000
                val out = s.getOutputStream()
                out.write(
                    "GET /ver.php HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nUser-Agent: NetTrace-SelfTest/1.0\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.ISO_8859_1)
                )
                out.flush()
                val inp = BufferedInputStream(s.getInputStream(), 8192)
                val headBytes = readHeaderBlock(inp) ?: return false to "Empty response from proxy"
                val statusLine = String(headBytes, Charsets.ISO_8859_1)
                    .replace("\r\n", "\n")
                    .split('\n')
                    .firstOrNull()
                    .orEmpty()
                true to "OK ($statusLine) · Check HTTP tab & Https.json!"
            }
        } catch (e: Exception) {
            false to "Self-test error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            try {
                sock.soTimeout = 35_000
                sock.tcpNoDelay = true
                val inp = BufferedInputStream(sock.getInputStream(), 16384)
                val out = sock.getOutputStream()

                while (running) {
                    val headerBlock = readHeaderBlock(inp) ?: return
                    val headerText = String(headerBlock, Charsets.ISO_8859_1).replace("\r\n", "\n")
                    val rawLines = headerText.split('\n')
                    val lines = rawLines.dropWhile { it.isBlank() }
                    if (lines.isEmpty()) continue
                    val requestLine = lines[0].trim()
                    val parts = requestLine.split(" ", limit = 3)
                    if (parts.size < 2) return

                    val method = parts[0].uppercase(Locale.US)
                    val rawTarget = parts[1]

                    val reqHeaderList = ArrayList<Pair<String, String>>(lines.size)
                    val reqHeadersMap = LinkedHashMap<String, String>()
                    for (i in 1 until lines.size) {
                        val line = lines[i]
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            val name = line.substring(0, colon).trim()
                            val value = line.substring(colon + 1).trim()
                            reqHeaderList.add(name to value)
                            reqHeadersMap[name] = value
                        }
                    }

                    if (method == "CONNECT") {
                        handleConnectTunnel(sock, rawTarget, inp, out)
                        return
                    }

                    // Immediately satisfy Expect: 100-continue so libcurl / UnityWebRequest never stalls 25s
                    val expectVal = reqHeaderList.firstOrNull { it.first.equals("expect", ignoreCase = true) }?.second.orEmpty()
                    if (expectVal.contains("100-continue", ignoreCase = true)) {
                        try {
                            out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                        } catch (_: Exception) {
                            return
                        }
                    }

                    val reqBody = try {
                        readHttpBody(inp, reqHeaderList)
                    } catch (_: Exception) {
                        ByteArray(0)
                    }
                    val t0 = System.currentTimeMillis()

                    var urlHost: String? = null
                    val pathOnly: String
                    val relPath: String
                    if (rawTarget.startsWith("http://", ignoreCase = true) || rawTarget.startsWith("https://", ignoreCase = true)) {
                        val uri = try {
                            URI(rawTarget)
                        } catch (_: Exception) {
                            null
                        }
                        urlHost = uri?.host
                        val p = uri?.rawPath?.ifEmpty { "/" } ?: "/"
                        pathOnly = p
                        relPath = if (!uri?.rawQuery.isNullOrEmpty()) "$p?${uri?.rawQuery}" else p
                    } else {
                        val qIdx = rawTarget.indexOf('?')
                        pathOnly = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
                        relPath = rawTarget.ifEmpty { "/" }
                    }

                    val hostHeaderVal = reqHeaderList.firstOrNull { it.first.equals("host", ignoreCase = true) }?.second
                    val resolvedHost = resolveHost(pathOnly, urlHost, hostHeaderVal)
                    val fullUrl = "https://$resolvedHost$relPath"

                    val upstream = forwardHttps(
                        method = method,
                        host = resolvedHost,
                        relPath = relPath,
                        reqHeaders = reqHeaderList,
                        reqBody = reqBody
                    )

                    val durMs = System.currentTimeMillis() - t0
                    val clientConn = reqHeaderList.firstOrNull { it.first.equals("connection", ignoreCase = true) }?.second.orEmpty()
                    val closeAfter = clientConn.contains("close", ignoreCase = true)

                    val statusLine = "HTTP/1.1 ${upstream.statusCode} ${upstream.reason}\r\n"
                    val respHeadSb = StringBuilder(statusLine)
                    var contentEncoding = ""
                    val respHeadersMap = LinkedHashMap<String, String>()
                    for ((k, v) in upstream.headers) {
                        val kl = k.lowercase(Locale.US)
                        if (kl == "content-encoding") contentEncoding = v
                        respHeadersMap[k] = v
                        if (kl in HOP_BY_HOP_RESP_HEADERS) continue
                        respHeadSb.append(k).append(": ").append(v).append("\r\n")
                    }
                    if (upstream.statusCode != 204 && upstream.statusCode != 304) {
                        respHeadSb.append("Content-Length: ").append(upstream.wireBody.size).append("\r\n")
                    }
                    respHeadSb.append("Connection: ").append(if (closeAfter) "close" else "keep-alive").append("\r\n\r\n")

                    // Record exchange BEFORE writing to client so early client disconnects never drop logs
                    val seq = CaptureStore.nextSeq()
                    val localSeq = httpSeq.incrementAndGet()
                    val clientIp = sock.inetAddress?.hostAddress ?: "127.0.0.1"
                    val clientPort = sock.port

                    val (decodedPkt, httpsJson) = ProtocolDecoder.decodeLocalHttpExchange(
                        seq = seq,
                        httpSeq = localSeq,
                        timestampMs = System.currentTimeMillis(),
                        method = method,
                        fullUrl = fullUrl,
                        resolvedHost = resolvedHost,
                        rawPath = relPath,
                        pathOnly = pathOnly,
                        reqHeaders = reqHeadersMap,
                        reqBody = reqBody,
                        statusCode = upstream.statusCode,
                        respHeaders = respHeadersMap,
                        wireRespBody = upstream.wireBody,
                        contentEncoding = contentEncoding,
                        durationMs = durMs,
                        clientIp = clientIp,
                        clientPort = clientPort,
                        localPort = LocalConfigManager.HTTP_PORT
                    )
                    CaptureStore.addHttpExchange(decodedPkt, httpsJson)

                    try {
                        out.write(respHeadSb.toString().toByteArray(Charsets.ISO_8859_1))
                        if (method != "HEAD" && upstream.statusCode != 204 && upstream.statusCode != 304 && upstream.wireBody.isNotEmpty()) {
                            out.write(upstream.wireBody)
                        }
                        out.flush()
                    } catch (_: Exception) {
                        return
                    }

                    if (closeAfter) return
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun handleConnectTunnel(
        clientSock: Socket,
        target: String,
        clientRemainingInp: BufferedInputStream,
        clientOut: OutputStream
    ) {
        val parts = target.split(":", limit = 2)
        val host = parts[0]
        val port = parts.getOrNull(1)?.toIntOrNull() ?: 443
        val upstream = try {
            val addr = resolveInetWithFallback(host)
            Socket().apply {
                connect(InetSocketAddress(addr, port), 10_000)
                soTimeout = 30_000
            }
        } catch (_: Exception) {
            try {
                clientOut.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                clientOut.flush()
            } catch (_: Exception) {
            }
            return
        }

        upstream.use { up ->
            clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            clientOut.flush()
            val upOut = up.getOutputStream()
            val upIn = up.getInputStream()

            val t1 = Thread {
                pumpStream(clientRemainingInp, upOut)
                try { up.shutdownOutput() } catch (_: Exception) {}
            }
            val t2 = Thread {
                pumpStream(upIn, clientOut)
                try { clientSock.shutdownOutput() } catch (_: Exception) {}
            }
            t1.start()
            t2.start()
            t1.join()
            t2.join()
        }
    }

    private fun pumpStream(inp: InputStream, out: OutputStream) {
        val buf = ByteArray(32768)
        try {
            while (running) {
                val n = inp.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveHost(pathOnly: String, urlHost: String?, hdrHost: String?): String {
        val pLower = pathOnly.lowercase(Locale.US)
        if (pLower == "/ver.php" || pLower.startsWith("/ver.php")) {
            return "version.ggwhitehawk.com"
        }
        if (pathOnly in LOGIN_PATHS || LOGIN_PATHS.any { pathOnly.startsWith(it) }) {
            return loginHost
        }
        if (!urlHost.isNullOrBlank() && urlHost !in setOf("127.0.0.1", "localhost", "0.0.0.0")) {
            return urlHost
        }
        val cleanHdrHost = hdrHost?.substringBefore(':')?.trim()
        if (!cleanHdrHost.isNullOrBlank() && cleanHdrHost !in setOf("127.0.0.1", "localhost", "0.0.0.0")) {
            return cleanHdrHost
        }
        if (CDN_EXTENSIONS.any { pLower.endsWith(it) } ||
            pLower.startsWith("/live/") ||
            pLower.startsWith("/dl/") ||
            pLower.startsWith("/cdn/")
        ) {
            return "dl.dir.freefiremobile.com"
        }
        return clientHost
    }

    private fun isIpv4Literal(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
    }

    private fun resolveInetWithFallback(host: String): InetAddress {
        return try {
            val all = InetAddress.getAllByName(host)
            all.firstOrNull { it is Inet4Address } ?: all.first()
        } catch (e: Exception) {
            val fallback = DNS_FALLBACK_MAP[host]
            if (fallback != null) InetAddress.getByName(fallback) else throw e
        }
    }

    private data class UpstreamResponse(
        val statusCode: Int,
        val reason: String,
        val headers: List<Pair<String, String>>,
        val wireBody: ByteArray
    )

    private fun forwardHttps(
        method: String,
        host: String,
        relPath: String,
        reqHeaders: List<Pair<String, String>>,
        reqBody: ByteArray
    ): UpstreamResponse {
        return try {
            val addr = resolveInetWithFallback(host)
            val rawSock = Socket().apply {
                connect(InetSocketAddress(addr, 443), 12_000)
                soTimeout = 20_000
                tcpNoDelay = true
            }
            val sslSock = (trustAllSslContext.socketFactory.createSocket(rawSock, host, 443, true) as SSLSocket).apply {
                if (!isIpv4Literal(host)) {
                    val params = sslParameters
                    params.serverNames = listOf(SNIHostName(host))
                    sslParameters = params
                }
                startHandshake()
            }
            sslSock.use { s ->
                val out = s.getOutputStream()
                val sb = StringBuilder()
                sb.append(method).append(' ').append(relPath).append(" HTTP/1.1\r\n")
                sb.append("Host: ").append(host).append("\r\n")
                for ((k, v) in reqHeaders) {
                    if (k.lowercase(Locale.US) in HOP_BY_HOP_REQ_HEADERS) continue
                    sb.append(k).append(": ").append(v).append("\r\n")
                }
                if (reqBody.isNotEmpty() || method in setOf("POST", "PUT", "PATCH")) {
                    sb.append("Content-Length: ").append(reqBody.size).append("\r\n")
                }
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                if (reqBody.isNotEmpty()) {
                    out.write(reqBody)
                }
                out.flush()

                val inp = BufferedInputStream(s.getInputStream(), 16384)
                val respHead = readHeaderBlock(inp) ?: return UpstreamResponse(502, "Bad Gateway", emptyList(), ByteArray(0))
                val respText = String(respHead, Charsets.ISO_8859_1).replace("\r\n", "\n")
                val respLines = respText.split('\n')
                val statusParts = respLines.firstOrNull()?.split(" ", limit = 3)
                val code = statusParts?.getOrNull(1)?.toIntOrNull() ?: 502
                val reason = statusParts?.getOrNull(2)?.ifBlank { "OK" } ?: "OK"

                val respHeaders = ArrayList<Pair<String, String>>(respLines.size)
                for (i in 1 until respLines.size) {
                    val line = respLines[i]
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val k = line.substring(0, colon).trim()
                        val v = line.substring(colon + 1).trim()
                        respHeaders.add(k to v)
                    }
                }
                val body = if (method == "HEAD" || code == 204 || code == 304) {
                    ByteArray(0)
                } else {
                    readResponseBody(inp, respHeaders)
                }
                UpstreamResponse(code, reason, respHeaders, body)
            }
        } catch (e: Exception) {
            val msg = (e.message ?: "Upstream error").toByteArray(Charsets.UTF_8)
            UpstreamResponse(502, "Bad Gateway", listOf("Content-Type" to "text/plain"), msg)
        }
    }

    private fun readHeaderBlock(inp: BufferedInputStream): ByteArray? {
        val baos = ByteArrayOutputStream(1024)
        var last1 = 0
        var last2 = 0
        var last3 = 0
        while (baos.size() < 65536) {
            val b = inp.read()
            if (b == -1) return null
            baos.write(b)
            if (last3 == '\r'.code && last2 == '\n'.code && last1 == '\r'.code && b == '\n'.code) {
                return baos.toByteArray()
            }
            if (last1 == '\n'.code && b == '\n'.code) {
                return baos.toByteArray()
            }
            last3 = last2
            last2 = last1
            last1 = b
        }
        return null
    }

    private fun readLineAscii(inp: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(64)
        while (true) {
            val b = inp.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("ISO-8859-1")
            if (b == '\n'.code) {
                val arr = baos.toByteArray()
                val end = if (arr.isNotEmpty() && arr[arr.size - 1] == '\r'.code.toByte()) arr.size - 1 else arr.size
                return String(arr, 0, end, Charsets.ISO_8859_1)
            }
            baos.write(b)
        }
    }

    private fun readExact(inp: BufferedInputStream, len: Int): ByteArray {
        val out = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = inp.read(out, off, len - off)
            if (n < 0) throw EOFException("Unexpected EOF")
            off += n
        }
        return out
    }

    private fun readChunkedBody(inp: BufferedInputStream): ByteArray {
        val baos = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLineAscii(inp) ?: break
            val cleanHex = sizeLine.substringBefore(';').trim()
            if (cleanHex.isEmpty()) continue
            val chunkSize = cleanHex.toIntOrNull(16) ?: break
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readLineAscii(inp) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            baos.write(readExact(inp, chunkSize))
            readLineAscii(inp)
        }
        return baos.toByteArray()
    }

    private fun readHttpBody(inp: BufferedInputStream, headers: List<Pair<String, String>>): ByteArray {
        val te = headers.firstOrNull { it.first.equals("transfer-encoding", ignoreCase = true) }?.second.orEmpty()
        if (te.contains("chunked", ignoreCase = true)) {
            return readChunkedBody(inp)
        }
        val cl = headers.firstOrNull { it.first.equals("content-length", ignoreCase = true) }?.second?.toIntOrNull() ?: 0
        return if (cl > 0) readExact(inp, cl) else ByteArray(0)
    }

    private fun readResponseBody(inp: BufferedInputStream, headers: List<Pair<String, String>>): ByteArray {
        val te = headers.firstOrNull { it.first.equals("transfer-encoding", ignoreCase = true) }?.second.orEmpty()
        if (te.contains("chunked", ignoreCase = true)) {
            return readChunkedBody(inp)
        }
        val cl = headers.firstOrNull { it.first.equals("content-length", ignoreCase = true) }?.second?.toIntOrNull()
        if (cl != null) {
            return if (cl > 0) readExact(inp, cl) else ByteArray(0)
        }
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        while (true) {
            val n = inp.read(buf)
            if (n <= 0) break
            baos.write(buf, 0, n)
        }
        return baos.toByteArray()
    }
}
