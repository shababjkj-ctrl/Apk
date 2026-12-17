package com.packetshield.vpncapture.proxy

import com.packetshield.vpncapture.CaptureConfig
import com.packetshield.vpncapture.decoder.ProtocolDecoder
import com.packetshield.vpncapture.storage.CaptureLogger
import com.packetshield.vpncapture.storage.HttpCaptureRecord
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class LocalHttpProxyServer(private val logger: CaptureLogger) {
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null

    fun start() {
        if (!CaptureConfig.ENABLE_LOCAL_PROXY || running) return
        running = true
        pool.execute {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("127.0.0.1", CaptureConfig.LOCAL_HTTP_PORT))
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            val inp = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            val headerBytes = readUntilDoubleCrlf(inp) ?: return
            val headerStr = String(headerBytes, Charsets.ISO_8859_1)
            val lines = headerStr.split("\r\n")
            if (lines.isEmpty()) return
            val reqParts = lines[0].split(" ")
            if (reqParts.size < 2) return
            val method = reqParts[0].uppercase()
            val rawPath = reqParts[1]

            if (method == "CONNECT") {
                val hp = rawPath.split(":")
                val host = hp[0]
                val port = hp.getOrNull(1)?.toIntOrNull() ?: 443
                val up = Socket(host, port)
                out.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
                out.flush()
                val t1 = Thread { pipe(inp, up.getOutputStream()) }
                val t2 = Thread { pipe(up.getInputStream(), out) }
                t1.start(); t2.start(); t1.join(); t2.join()
                up.close()
                return
            }

            val hdrMap = linkedMapOf<String, String>()
            var contentLen = 0
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    val k = lines[i].substring(0, idx).trim()
                    val v = lines[i].substring(idx + 1).trim()
                    hdrMap[k] = v
                    if (k.equals("Content-Length", ignoreCase = true)) {
                        contentLen = v.toIntOrNull() ?: 0
                    }
                }
            }
            val body = if (contentLen > 0) readExact(inp, contentLen) else ByteArray(0)
            val pathOnly = rawPath.substringBefore('?')
            val host = resolveHost(pathOnly, hdrMap["Host"])
            val url = if (rawPath.startsWith("http")) rawPath else "https://$host$rawPath"

            val conn = (URL(url).openConnection() as HttpsURLConnection).apply {
                requestMethod = method
                connectTimeout = 15000
                readTimeout = 20000
                sslSocketFactory = permissiveSslFactory()
                setHostnameVerifier { _, _ -> true }
                for ((k, v) in hdrMap) {
                    if (!k.equals("Content-Length", true) && !k.equals("Host", true)) {
                        setRequestProperty(k, v)
                    }
                }
                setRequestProperty("Host", host)
                if (body.isNotEmpty()) {
                    doOutput = true
                    outputStream.use { it.write(body) }
                }
            }

            val status = conn.responseCode
            val wireBytes = try {
                (if (status < 400) conn.inputStream else conn.errorStream)?.readBytes() ?: ByteArray(0)
            } catch (_: Exception) { ByteArray(0) }
            val contentEncoding = conn.contentEncoding ?: conn.getHeaderField("Content-Encoding") ?: ""
            val decRespBody = ProtocolDecoder.decompressHttpBody(wireBytes, contentEncoding)

            if (pathOnly.endsWith("/MajorLogin") && status == 200) {
                ProtocolDecoder.tryExtractMajorLoginKeys(decRespBody)
                if (ProtocolDecoder.sessionAesKey == null && decRespBody !== wireBytes) {
                    ProtocolDecoder.tryExtractMajorLoginKeys(wireBytes)
                }
            }

            val respHdr = "HTTP/1.1 $status OK\r\nContent-Length: ${decRespBody.size}\r\nConnection: close\r\n\r\n"
            out.write(respHdr.toByteArray())
            if (decRespBody.isNotEmpty()) out.write(decRespBody)
            out.flush()

            val cls = ProtocolDecoder.classifyHttp(method, pathOnly)
            val reqDec = ProtocolDecoder.decodeHttpPayload(body, true, pathOnly)
            val respDec = ProtocolDecoder.decodeHttpPayload(decRespBody, false, pathOnly)
            logger.logHttp(
                HttpCaptureRecord(
                    method = method,
                    url = url,
                    pathOnly = pathOnly,
                    status = status,
                    reqHex = ProtocolDecoder.toHex(body),
                    respHex = ProtocolDecoder.toHex(decRespBody),
                    reqDecoded = reqDec,
                    respDecoded = respDec,
                    classification = cls
                )
            )
        }
    }

    private fun resolveHost(pathOnly: String, hostHeader: String?): String {
        return when {
            pathOnly.startsWith("/ver.php") -> "version.ggwhitehawk.com"
            pathOnly.startsWith("/MajorLogin") || pathOnly.startsWith("/MajorRegister") -> "loginbp.ppmainecoonghj.com"
            !hostHeader.isNullOrBlank() && !hostHeader.startsWith("127.0.0.1") -> hostHeader.substringBefore(':')
            else -> "clientbp.ppmainecoonghj.com"
        }
    }

    private fun readUntilDoubleCrlf(inp: InputStream): ByteArray? {
        val baos = ByteArrayOutputStream()
        var state = 0
        while (true) {
            val b = inp.read()
            if (b < 0) return if (baos.size() == 0) null else baos.toByteArray()
            baos.write(b)
            state = when (state) {
                0 -> if (b == 13) 1 else 0
                1 -> if (b == 10) 2 else 0
                2 -> if (b == 13) 3 else 0
                3 -> if (b == 10) return baos.toByteArray() else 0
                else -> 0
            }
        }
    }

    private fun readExact(inp: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) break
            off += r
        }
        return if (off == n) buf else buf.copyOf(off)
    }

    private fun pipe(inp: InputStream, out: java.io.OutputStream) {
        val buf = ByteArray(16384)
        try {
            while (true) {
                val r = inp.read(buf)
                if (r < 0) break
                out.write(buf, 0, r)
                out.flush()
            }
        } catch (_: Exception) {}
    }

    private fun permissiveSslFactory() = SSLContext.getInstance("TLS").apply {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
            override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        init(null, tm, SecureRandom())
    }.socketFactory

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }
}
