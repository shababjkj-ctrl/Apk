package com.nettrace.vpncapture.proxy

import android.content.Context
import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.model.Direction
import com.nettrace.vpncapture.storage.CaptureStore
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

object LocalHttpProxyServer {

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    @Volatile
    private var activePort = LocalConfigManager.DEFAULT_PROXY_PORT

    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null

    fun isRunning(): Boolean = running

    fun getPort(): Int = activePort

    @Synchronized
    fun start(context: Context, port: Int = LocalConfigManager.getProxyPort(context)): Boolean {
        val appCtx = context.applicationContext
        if (running && serverSocket != null && activePort == port) {
            CaptureStore.isHttpProxyRunning.value = true
            return true
        }
        stop()

        return try {
            val ss = ServerSocket(port, 64, InetAddress.getByName(LocalConfigManager.PROXY_HOST)).apply {
                reuseAddress = true
            }
            serverSocket = ss
            activePort = port
            running = true
            CaptureStore.isHttpProxyRunning.value = true
            val pool = Executors.newCachedThreadPool()
            workerPool = pool

            acceptThread = Thread({
                while (running) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    pool.execute {
                        handleClient(appCtx, client)
                    }
                }
            }, "NetTrace-LocalHttpProxy").apply {
                isDaemon = true
                start()
            }
            true
        } catch (e: Exception) {
            running = false
            CaptureStore.isHttpProxyRunning.value = false
            CaptureStore.lastError.value = "Local HTTP Proxy (127.0.0.1:$port) failed: ${e.message}"
            false
        }
    }

    @Synchronized
    fun stop() {
        running = false
        CaptureStore.isHttpProxyRunning.value = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        try {
            acceptThread?.interrupt()
        } catch (_: Exception) {
        }
        acceptThread = null
        try {
            workerPool?.shutdownNow()
        } catch (_: Exception) {
        }
        workerPool = null
    }

    private data class ParsedHttpRequest(
        val method: String,
        val rawTarget: String,
        val version: String,
        val headers: List<Pair<String, String>>,
        val headerText: String,
        val body: ByteArray,
        val rawWireBytes: ByteArray
    )

    private data class UpstreamTarget(
        val url: String,
        val explicitScheme: Boolean
    )

    private fun openUpstreamConnection(targetUrl: URL, req: ParsedHttpRequest): HttpURLConnection {
        val conn = (targetUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = req.method
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 15_000
            readTimeout = 25_000
        }
        if (conn is HttpsURLConnection) {
            conn.instanceFollowRedirects = false
        }

        var sentAcceptEncoding = false
        for ((k, v) in req.headers) {
            val low = k.lowercase(Locale.US)
            if (low in setOf("host", "connection", "proxy-connection", "content-length", "transfer-encoding", "keep-alive", "x-target-host")) {
                continue
            }
            if (low == "accept-encoding") sentAcceptEncoding = true
            try {
                conn.addRequestProperty(k, v)
            } catch (_: Exception) {
            }
        }
        if (!sentAcceptEncoding) {
            conn.setRequestProperty("Accept-Encoding", "gzip")
        }

        if (req.body.isNotEmpty() || req.method in setOf("POST", "PUT", "PATCH")) {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(req.body.size)
            conn.outputStream.use { os ->
                if (req.body.isNotEmpty()) os.write(req.body)
                os.flush()
            }
        }
        return conn
    }

    private fun handleClient(context: Context, client: Socket) {
        try {
            client.soTimeout = 25_000
            client.tcpNoDelay = true
            val inp = BufferedInputStream(client.getInputStream())
            val out = client.getOutputStream()

            val req = readHttpRequest(inp) ?: return
            val resolved = resolveUpstreamUrl(context, req)
            var targetUrl = URL(resolved.url)
            var targetHost = targetUrl.host
            var targetPort = if (targetUrl.port > 0) targetUrl.port else targetUrl.defaultPort
            val clientIpLabel = if (CaptureStore.isVpnRunning) "10.8.0.2" else LocalConfigManager.PROXY_HOST

            // Emit C2S HTTP packet immediately to decoder + CaptureStore (Https.json)
            val c2sPkt = ProtocolDecoder.decodeHttpPacket(
                seq = CaptureStore.nextSeq(),
                timestampMs = System.currentTimeMillis(),
                direction = Direction.C2S,
                srcIp = clientIpLabel,
                srcPort = client.port,
                dstIp = targetHost,
                dstPort = targetPort,
                firstLine = "${req.method} ${req.rawTarget} ${req.version}",
                headersText = req.headerText,
                body = req.body,
                rawBytes = req.rawWireBytes
            )
            CaptureStore.addPacket(c2sPkt)

            if (req.method.equals("CONNECT", ignoreCase = true)) {
                val errBody = "CONNECT tunneling unsupported; configure HTTP URL in localconfig.json".toByteArray()
                val hdr = "HTTP/1.1 501 Not Implemented\r\nContent-Length: ${errBody.size}\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                out.write(errBody)
                out.flush()
                return
            }

            // Forward upstream to real Free Fire server (outside Free Fire UID so VPN does not capture it twice)
            var conn: HttpURLConnection
            var respCode: Int
            try {
                conn = openUpstreamConnection(targetUrl, req)
                respCode = conn.responseCode
            } catch (e: Exception) {
                val canFallbackHttp = !resolved.explicitScheme &&
                    targetUrl.protocol.equals("https", ignoreCase = true) &&
                    targetHost != LocalConfigManager.PROXY_HOST &&
                    targetHost != LocalConfigManager.VPN_GATEWAY_IP &&
                    (e is javax.net.ssl.SSLException || e is java.net.ConnectException)
                if (!canFallbackHttp) throw e
                val httpFallbackUrl = URL("http", targetHost, 80, targetUrl.file)
                conn = openUpstreamConnection(httpFallbackUrl, req)
                respCode = conn.responseCode
                targetUrl = httpFallbackUrl
                targetHost = httpFallbackUrl.host
                targetPort = 80
            }

            val respMsg = conn.responseMessage?.takeIf { it.isNotBlank() } ?: defaultReasonPhrase(respCode)
            val respStream: InputStream? = if (respCode >= 400) conn.errorStream ?: safeInputStream(conn) else safeInputStream(conn)
            val respBody = respStream?.use { it.readBytes() } ?: ByteArray(0)

            val respHdrSb = StringBuilder()
            val statusLine = "HTTP/1.1 $respCode $respMsg"
            respHdrSb.append(statusLine).append("\r\n")

            var contentEncoding = ""
            for ((key, vals) in conn.headerFields) {
                if (key == null) continue
                val low = key.lowercase(Locale.US)
                if (low in setOf("transfer-encoding", "connection", "keep-alive", "content-length")) continue
                for (v in vals) {
                    if (low == "content-encoding") contentEncoding = v
                    respHdrSb.append(key).append(": ").append(v).append("\r\n")
                }
            }
            respHdrSb.append("Content-Length: ").append(respBody.size).append("\r\n")
            respHdrSb.append("Connection: close\r\n\r\n")
            conn.disconnect()

            val respHeaderBytes = respHdrSb.toString().toByteArray(Charsets.US_ASCII)
            out.write(respHeaderBytes)
            if (respBody.isNotEmpty()) {
                out.write(respBody)
            }
            out.flush()

            val fullRespBytes = ByteArray(respHeaderBytes.size + respBody.size)
            System.arraycopy(respHeaderBytes, 0, fullRespBytes, 0, respHeaderBytes.size)
            System.arraycopy(respBody, 0, fullRespBytes, respHeaderBytes.size, respBody.size)

            val s2cPkt = ProtocolDecoder.decodeHttpPacket(
                seq = CaptureStore.nextSeq(),
                timestampMs = System.currentTimeMillis(),
                direction = Direction.S2C,
                srcIp = targetHost,
                srcPort = targetPort,
                dstIp = clientIpLabel,
                dstPort = client.port,
                firstLine = "$statusLine · ${req.rawTarget}",
                headersText = respHdrSb.toString(),
                body = respBody,
                rawBytes = fullRespBytes,
                contentEncodingOverride = contentEncoding
            )
            CaptureStore.addPacket(s2cPkt)
        } catch (e: Exception) {
            try {
                val msg = "Proxy upstream error: ${e.message ?: "unknown"}".toByteArray(Charsets.UTF_8)
                val hdr = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n"
                val out = client.getOutputStream()
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                out.write(msg)
                out.flush()
            } catch (_: Exception) {
            }
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun safeInputStream(conn: HttpURLConnection): InputStream? = try {
        conn.inputStream
    } catch (_: Exception) {
        null
    }

    private fun isLocalGatewayHost(hostOnly: String): Boolean {
        return hostOnly == "127.0.0.1" ||
            hostOnly == "localhost" ||
            hostOnly == LocalConfigManager.VPN_GATEWAY_IP
    }

    private fun resolveUpstreamUrl(context: Context, req: ParsedHttpRequest): UpstreamTarget {
        val raw = req.rawTarget.trim()
        val fallbackHost = LocalConfigManager.getUpstreamHost(context)

        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            val u = URL(raw)
            val h = u.host.lowercase(Locale.US)
            return if (isLocalGatewayHost(h)) {
                val pq = if (u.query != null) "${u.path}?${u.query}" else u.path.ifBlank { "/" }
                UpstreamTarget("https://$fallbackHost$pq", explicitScheme = false)
            } else if (u.protocol.equals("http", ignoreCase = true)) {
                val pq = if (u.query != null) "${u.path}?${u.query}" else u.path.ifBlank { "/" }
                UpstreamTarget("https://${u.host}$pq", explicitScheme = false)
            } else {
                UpstreamTarget(raw, explicitScheme = true)
            }
        }

        if (raw.startsWith("/http://", ignoreCase = true) || raw.startsWith("/https://", ignoreCase = true)) {
            val sub = raw.substring(1)
            return UpstreamTarget(sub, explicitScheme = sub.startsWith("https://", ignoreCase = true))
        }

        val xTarget = req.headers.firstOrNull { it.first.equals("x-target-host", ignoreCase = true) }?.second?.trim()
        val hostHdr = req.headers.firstOrNull { it.first.equals("host", ignoreCase = true) }?.second?.trim()
        val hostOnly = hostHdr?.substringBefore(':')?.lowercase(Locale.US).orEmpty()

        val upstreamHost = when {
            !xTarget.isNullOrBlank() -> xTarget.removePrefix("https://").removePrefix("http://").trimEnd('/')
            hostHdr != null && hostOnly.isNotBlank() && !isLocalGatewayHost(hostOnly) -> {
                val portPart = hostHdr.substringAfter(':', "")
                if (portPart == "80" || portPart.isEmpty()) hostOnly else hostHdr
            }
            else -> fallbackHost
        }

        val path = if (raw.startsWith("/")) raw else "/$raw"
        return UpstreamTarget("https://$upstreamHost$path", explicitScheme = false)
    }

    private fun readHttpRequest(inp: BufferedInputStream): ParsedHttpRequest? {
        val hdrBuf = ByteArrayOutputStream(1024)
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        var headerDone = false

        while (hdrBuf.size() < 32 * 1024) {
            val b = inp.read()
            if (b < 0) break
            hdrBuf.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                headerDone = true
                break
            }
            if (prev1 == '\n'.code && b == '\n'.code) {
                headerDone = true
                break
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }

        if (!headerDone || hdrBuf.size() == 0) return null
        val hdrBytes = hdrBuf.toByteArray()
        val hdrText = String(hdrBytes, Charsets.US_ASCII)
        val lines = hdrText.replace("\r\n", "\n").split('\n').filter { it.isNotEmpty() }
        val requestLine = lines.firstOrNull() ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null

        val method = parts[0].trim().uppercase(Locale.US)
        val target = parts[1].trim()
        val version = parts.getOrNull(2)?.trim().orEmpty().ifBlank { "HTTP/1.1" }

        val headers = ArrayList<Pair<String, String>>(lines.size)
        var contentLength = -1
        var isChunked = false
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val k = line.substring(0, colon).trim()
            val v = line.substring(colon + 1).trim()
            headers.add(k to v)
            if (k.equals("content-length", ignoreCase = true)) {
                contentLength = v.toIntOrNull() ?: -1
            } else if (k.equals("transfer-encoding", ignoreCase = true) && "chunked" in v.lowercase(Locale.US)) {
                isChunked = true
            }
        }

        val bodyBytes = when {
            isChunked -> readChunkedStream(inp)
            contentLength > 0 -> readExactBytes(inp, contentLength.coerceAtMost(8 * 1024 * 1024))
            else -> ByteArray(0)
        }

        val fullWire = ByteArray(hdrBytes.size + bodyBytes.size)
        System.arraycopy(hdrBytes, 0, fullWire, 0, hdrBytes.size)
        System.arraycopy(bodyBytes, 0, fullWire, hdrBytes.size, bodyBytes.size)

        return ParsedHttpRequest(
            method = method,
            rawTarget = target,
            version = version,
            headers = headers,
            headerText = hdrText,
            body = bodyBytes,
            rawWireBytes = fullWire
        )
    }

    private fun readExactBytes(inp: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = inp.read(buf, off, count - off)
            if (n <= 0) break
            off += n
        }
        return if (off == count) buf else buf.copyOf(off)
    }

    private fun readChunkedStream(inp: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = readAsciiLine(inp) ?: break
            val sizeHex = line.substringBefore(';').trim()
            val size = sizeHex.toIntOrNull(16) ?: break
            if (size == 0) {
                while (true) {
                    val trailer = readAsciiLine(inp) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            val chunk = readExactBytes(inp, size)
            out.write(chunk)
            readAsciiLine(inp) // trailing CRLF
        }
        return out.toByteArray()
    }

    private fun readAsciiLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = inp.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                val s = sb.toString()
                return s.removeSuffix("\r")
            }
            sb.append(b.toChar())
        }
    }

    private fun defaultReasonPhrase(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        500 -> "Internal Server Error"
        else -> "OK"
    }
}
