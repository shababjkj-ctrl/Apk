package com.nettrace.vpncapture.root

import android.content.Context
import android.os.Build
import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.model.Direction
import com.nettrace.vpncapture.model.ProtocolType
import com.nettrace.vpncapture.model.RawPacketEvent
import com.nettrace.vpncapture.storage.CaptureStore
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object RootTlsMitmProxy {
    data class TargetEndpoint(
        val dstIp: String,
        val dstPort: Int
    )

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workers: ExecutorService? = null
    private var appContext: Context? = null
    private var protectSocketFn: ((Socket) -> Boolean)? = null
    private var emitEventFn: ((RawPacketEvent) -> Unit)? = null

    @Volatile
    private var listenPort: Int = 0

    private val pendingTargets = ConcurrentHashMap<Int, TargetEndpoint>()
    private val pinnedBypassHosts = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val ipPinFailCounts = ConcurrentHashMap<String, Int>()
    private val emittedSniKeys = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    @Volatile
    private var cachedCaInstalled: Boolean = false

    @Volatile
    private var lastCaCheckMs: Long = 0L

    private fun hasInstalledCaCached(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastCaCheckMs >= 3000L) {
            val prev = cachedCaInstalled
            val installed = try {
                RootCaManager.isAnyCaInstalled(ctx)
            } catch (_: Exception) {
                false
            }
            cachedCaInstalled = installed
            lastCaCheckMs = now
            if (!prev && installed) {
                clearPinnedBypass()
            }
        }
        return cachedCaInstalled
    }

    fun isMitmDecryptReady(): Boolean = running.get() && cachedCaInstalled

    // Strict SSL-pinned Auth / Play Services / Social / Telemetry domains: always raw-passthrough immediately
    private val BUILTIN_PINNED_SUFFIXES = listOf(
        "google.com",
        "googleapis.com",
        "gstatic.com",
        "googleusercontent.com",
        "gvt1.com",
        "gvt2.com",
        "android.com",
        "app-measurement.com",
        "crashlytics.com",
        "firebaseio.com",
        "firebasedatabase.app",
        "facebook.com",
        "fbcdn.net",
        "fbsbx.com",
        "instagram.com",
        "twitter.com",
        "x.com",
        "twimg.com",
        "vk.com",
        "vk.ru",
        "userapi.com",
        "apple.com",
        "appsflyer.com",
        "adjust.com",
        "unity3d.com",
        "unity.com",
        "byteoversea.com",
        "tiktokv.com",
        "line.me",
        "naver.com",
        "hicloud.com",
        "sentry.io",
        "doubleclick.net",
        "googlesyndication.com",
        "googletagmanager.com"
    )

    private fun isBuiltinPinnedHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase() ?: return false
        if (h.isEmpty()) return false
        return BUILTIN_PINNED_SUFFIXES.any { suffix -> h == suffix || h.endsWith(".$suffix") }
    }

    fun isRunning(): Boolean = running.get() && listenPort > 0

    fun getPort(): Int = listenPort

    fun registerTarget(localPort: Int, dstIp: String, dstPort: Int) {
        pendingTargets[localPort] = TargetEndpoint(dstIp, dstPort)
    }

    fun isPinnedBypass(hostOrIp: String, port: Int): Boolean {
        return pinnedBypassHosts.contains("${hostOrIp.lowercase()}:$port")
    }

    fun getPinnedBypassList(): List<String> = pinnedBypassHosts.toList().sorted()

    fun clearPinnedBypass() {
        pinnedBypassHosts.clear()
        ipPinFailCounts.clear()
        emittedSniKeys.clear()
        lastCaCheckMs = 0L
        CaptureStore.pinnedBypassHosts.value = emptyList()
    }

    private fun emitTlsSniOnce(target: TargetEndpoint, clientSrcPort: Int, firstPeek: ByteArray, sniHost: String?) {
        if (emittedSniKeys.size > 4096) emittedSniKeys.clear()
        val key = "${clientSrcPort}:${(sniHost ?: target.dstIp).lowercase()}:${target.dstPort}"
        if (!emittedSniKeys.add(key)) return
        emitDecryptedChunk(
            direction = Direction.C2S,
            srcIp = "10.8.0.2",
            srcPort = clientSrcPort,
            dstIp = target.dstIp,
            dstPort = target.dstPort,
            payload = firstPeek
        )
    }

    private fun markPinnedBypass(host: String?, dstIp: String, dstPort: Int) {
        val ctx = appContext ?: return
        if (!RootCaManager.isAutoBypassPinnedEnabled(ctx)) return
        // Only bypass the shared CDN IP after repeated failures on hosts without SNI or 4+ pinned host failures
        val maxIpFails = 4
        var added = false
        if (!host.isNullOrBlank()) {
            added = pinnedBypassHosts.add("${host.lowercase()}:$dstPort") || added
            val ipKey = "$dstIp:$dstPort"
            val fails = (ipPinFailCounts[ipKey] ?: 0) + 1
            ipPinFailCounts[ipKey] = fails
            if (fails >= maxIpFails) {
                added = pinnedBypassHosts.add(ipKey) || added
            }
        } else {
            added = pinnedBypassHosts.add("$dstIp:$dstPort") || added
        }
        if (added) {
            CaptureStore.pinnedBypassHosts.value = pinnedBypassHosts.toList().sorted()
        }
    }

    fun start(
        context: Context,
        protectFn: (Socket) -> Boolean,
        emitFn: (RawPacketEvent) -> Unit
    ): Boolean {
        if (running.get()) return true
        val ctx = context.applicationContext
        return try {
            RootCaManager.ensureCa(ctx)
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 128)
            serverSocket = ss
            listenPort = ss.localPort
            appContext = ctx
            protectSocketFn = protectFn
            emitEventFn = emitFn
            workers = ThreadPoolExecutor(
                4,
                28,
                30L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(128)
            ).apply {
                allowCoreThreadTimeOut(true)
            }
            running.set(true)
            lastCaCheckMs = 0L
            hasInstalledCaCached(ctx)
            CaptureStore.isRootActive.value = true

            acceptThread = Thread({
                while (running.get()) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    try {
                        val exec = workers
                        if (exec == null || exec.isShutdown || !running.get()) {
                            try { client.close() } catch (_: Exception) {}
                            continue
                        }
                        exec.submit {
                            try {
                                handleClient(client)
                            } catch (_: Throwable) {
                                try { client.close() } catch (_: Exception) {}
                            }
                        }
                    } catch (_: Throwable) {
                        try { client.close() } catch (_: Exception) {}
                    }
                }
            }, "NetTrace-RootMITM").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Exception) {
            stop()
            false
        }
    }

    fun stop() {
        running.set(false)
        listenPort = 0
        CaptureStore.isRootActive.value = false
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        try { workers?.shutdownNow() } catch (_: Exception) {}
        workers = null
        acceptThread = null
        pendingTargets.clear()
        ipPinFailCounts.clear()
    }

    private fun awaitTarget(localPort: Int): TargetEndpoint? {
        for (i in 0 until 20) {
            pendingTargets.remove(localPort)?.let { return it }
            if (!running.get()) return null
            Thread.sleep(5)
        }
        return null
    }

    private fun handleClient(clientRaw: Socket) {
        val target = awaitTarget(clientRaw.port)
        if (target == null) {
            try { clientRaw.close() } catch (_: Exception) {}
            return
        }
        clientRaw.soTimeout = 15_000
        clientRaw.tcpNoDelay = true

        val clientIn = clientRaw.getInputStream()
        val clientOut = clientRaw.getOutputStream()

        // Peek initial ClientHello (or non-TLS start)
        val firstPeek = readTlsRecordOrChunk(clientIn)
        if (firstPeek.isEmpty()) {
            try { clientRaw.close() } catch (_: Exception) {}
            return
        }

        val isTls = looksLikeTlsClientHello(firstPeek)
        val sniHost = if (isTls) parseClientHelloSni(firstPeek) else null
        if (!sniHost.isNullOrBlank()) {
            ProtocolDecoder.registerHostIp(target.dstIp, sniHost)
        }
        val hostLabel = sniHost ?: target.dstIp

        // If non-TLS, no CA installed yet, built-in pinned domain, or already learned pinned host -> passthrough + SNI log
        val ctx = appContext
        val hasCa = ctx != null && hasInstalledCaCached(ctx)
        val shouldBypass = !isTls ||
            !hasCa ||
            isBuiltinPinnedHost(sniHost) ||
            isPinnedBypass(target.dstIp, target.dstPort) ||
            (sniHost != null && isPinnedBypass(sniHost, target.dstPort))

        if (shouldBypass) {
            if (isTls) {
                emitTlsSniOnce(target, clientRaw.port, firstPeek, sniHost)
            }
            runRawPassthrough(clientRaw, clientIn, clientOut, target, firstPeek, capturePlain = !isTls)
            return
        }

        // TLS MITM path
        if (ctx == null) {
            try { clientRaw.close() } catch (_: Exception) {}
            return
        }
        var upstreamRaw: Socket? = null
        var upstreamSsl: SSLSocket? = null
        try {
            val connectedUpstreamSsl = try {
                val raw = Socket().apply {
                    soTimeout = 15_000
                    tcpNoDelay = true
                }
                upstreamRaw = raw
                if (protectSocketFn?.invoke(raw) != true) {
                    raw.close()
                    clientRaw.close()
                    return
                }
                raw.connect(InetSocketAddress(target.dstIp, target.dstPort), 10_000)

                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = factory.createSocket(raw, hostLabel, target.dstPort, true) as SSLSocket
                upstreamSsl = ssl
                val upParams = ssl.sslParameters
                if (!sniHost.isNullOrBlank()) {
                    try {
                        upParams.serverNames = listOf(SNIHostName(sniHost))
                    } catch (_: Exception) {
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        upParams.applicationProtocols = arrayOf("http/1.1")
                    } catch (_: Exception) {
                    }
                }
                ssl.sslParameters = upParams
                ssl.soTimeout = 20_000
                ssl.startHandshake()
                ssl
            } catch (_: Exception) {
                // Upstream handshake/connect failed before we replied to client: fall back seamlessly to raw passthrough
                if (isTls) {
                    emitTlsSniOnce(target, clientRaw.port, firstPeek, sniHost)
                }
                try { upstreamSsl?.close() } catch (_: Exception) {}
                try { upstreamRaw?.close() } catch (_: Exception) {}
                runRawPassthrough(clientRaw, clientIn, clientOut, target, firstPeek, capturePlain = false)
                return
            }
            upstreamSsl = connectedUpstreamSsl

            val sslCtx = try {
                RootCaManager.getOrCreateHostSslContext(ctx, sniHost, target.dstIp)
            } catch (_: Exception) {
                emitTlsSniOnce(target, clientRaw.port, firstPeek, sniHost)
                try { upstreamSsl.close() } catch (_: Exception) {}
                runRawPassthrough(clientRaw, clientIn, clientOut, target, firstPeek, capturePlain = false)
                return
            }
            val engine = sslCtx.createSSLEngine().apply {
                useClientMode = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        setHandshakeApplicationProtocolSelector { _, clientProtocols ->
                            if ("http/1.1" in clientProtocols) "http/1.1" else null
                        }
                    } catch (_: Exception) {
                    }
                }
            }

            val clientTls = TlsEngineBridge(engine, clientIn, clientOut, firstPeek)
            try {
                clientTls.doHandshake()
            } catch (sslErr: Exception) {
                // Client rejected our Root CA (SSL pinning or Non-Root Android 7+ NetworkSecurityConfig)
                emitTlsSniOnce(target, clientRaw.port, firstPeek, sniHost)
                markPinnedBypass(sniHost, target.dstIp, target.dstPort)
                try { upstreamSsl.close() } catch (_: Exception) {}
                try { clientRaw.close() } catch (_: Exception) {}
                return
            }

            CaptureStore.mitmDecryptCount.value = CaptureStore.mitmDecryptCount.value + 1L
            clientRaw.soTimeout = 60_000
            upstreamSsl.soTimeout = 60_000

            val upIn = upstreamSsl.inputStream
            val upOut = upstreamSsl.outputStream
            val clientSrcPort = clientRaw.port

            val upToClient = Thread({
                val buf = ByteArray(16 * 1024)
                try {
                    while (running.get()) {
                        val n = upIn.read(buf)
                        if (n <= 0) break
                        val chunk = buf.copyOf(n)
                        clientTls.writeAppData(chunk)
                        emitDecryptedChunk(
                            direction = Direction.S2C,
                            srcIp = hostLabel,
                            srcPort = target.dstPort,
                            dstIp = "10.8.0.2",
                            dstPort = clientSrcPort,
                            payload = chunk
                        )
                    }
                } catch (_: Exception) {
                } finally {
                    emitDecryptedChunk(
                        direction = Direction.S2C,
                        srcIp = hostLabel,
                        srcPort = target.dstPort,
                        dstIp = "10.8.0.2",
                        dstPort = clientSrcPort,
                        payload = ByteArray(0)
                    )
                    clientTls.closeQuietly()
                    try { upstreamSsl.close() } catch (_: Exception) {}
                }
            }, "NetTrace-MITM-S2C").apply {
                isDaemon = true
                start()
            }

            var sentAnyAppData = false
            try {
                while (running.get()) {
                    val plain = clientTls.readAppData() ?: break
                    if (plain.isEmpty()) continue
                    sentAnyAppData = true
                    upOut.write(plain)
                    upOut.flush()
                    emitDecryptedChunk(
                        direction = Direction.C2S,
                        srcIp = "10.8.0.2",
                        srcPort = clientSrcPort,
                        dstIp = hostLabel,
                        dstPort = target.dstPort,
                        payload = plain
                    )
                }
            } catch (_: Exception) {
            } finally {
                if (!sentAnyAppData) {
                    // Client closed immediately after TLS handshake (post-handshake CertificatePinner / User CA rejection)
                    emitTlsSniOnce(target, clientSrcPort, firstPeek, sniHost)
                    markPinnedBypass(sniHost, target.dstIp, target.dstPort)
                }
                emitDecryptedChunk(
                    direction = Direction.C2S,
                    srcIp = "10.8.0.2",
                    srcPort = clientSrcPort,
                    dstIp = hostLabel,
                    dstPort = target.dstPort,
                    payload = ByteArray(0)
                )
                try { upstreamSsl.close() } catch (_: Exception) {}
                clientTls.closeQuietly()
                try { upToClient.join(300) } catch (_: Exception) {}
            }
        } catch (_: Exception) {
            try { upstreamSsl?.close() } catch (_: Exception) {}
            try { upstreamRaw?.close() } catch (_: Exception) {}
            try { clientRaw.close() } catch (_: Exception) {}
        }
    }

    private fun runRawPassthrough(
        clientRaw: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        target: TargetEndpoint,
        firstBytes: ByteArray,
        capturePlain: Boolean
    ) {
        var upstream: Socket? = null
        try {
            upstream = Socket().apply {
                soTimeout = 60_000
                tcpNoDelay = true
            }
            if (protectSocketFn?.invoke(upstream) != true) {
                upstream.close()
                clientRaw.close()
                return
            }
            upstream.connect(InetSocketAddress(target.dstIp, target.dstPort), 10_000)
            val upIn = upstream.getInputStream()
            val upOut = upstream.getOutputStream()
            val clientSrcPort = clientRaw.port

            upOut.write(firstBytes)
            upOut.flush()
            if (capturePlain) {
                emitDecryptedChunk(Direction.C2S, "10.8.0.2", clientSrcPort, target.dstIp, target.dstPort, firstBytes)
            }

            val s2c = Thread({
                val buf = ByteArray(16 * 1024)
                try {
                    while (running.get()) {
                        val n = upIn.read(buf)
                        if (n <= 0) break
                        clientOut.write(buf, 0, n)
                        clientOut.flush()
                        if (capturePlain) {
                            emitDecryptedChunk(Direction.S2C, target.dstIp, target.dstPort, "10.8.0.2", clientSrcPort, buf.copyOf(n))
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    if (capturePlain) {
                        emitDecryptedChunk(Direction.S2C, target.dstIp, target.dstPort, "10.8.0.2", clientSrcPort, ByteArray(0))
                    }
                    try { clientRaw.close() } catch (_: Exception) {}
                    try { upstream.close() } catch (_: Exception) {}
                }
            }, "NetTrace-Pass-S2C").apply {
                isDaemon = true
                start()
            }

            val buf = ByteArray(16 * 1024)
            while (running.get()) {
                val n = clientIn.read(buf)
                if (n <= 0) break
                upOut.write(buf, 0, n)
                upOut.flush()
                if (capturePlain) {
                    emitDecryptedChunk(Direction.C2S, "10.8.0.2", clientSrcPort, target.dstIp, target.dstPort, buf.copyOf(n))
                }
            }
            if (capturePlain) {
                emitDecryptedChunk(Direction.C2S, "10.8.0.2", clientSrcPort, target.dstIp, target.dstPort, ByteArray(0))
            }
            try { upstream.close() } catch (_: Exception) {}
            try { clientRaw.close() } catch (_: Exception) {}
            try { s2c.join(250) } catch (_: Exception) {}
        } catch (_: Exception) {
            try { upstream?.close() } catch (_: Exception) {}
            try { clientRaw.close() } catch (_: Exception) {}
        }
    }

    private fun emitDecryptedChunk(
        direction: Direction,
        srcIp: String,
        srcPort: Int,
        dstIp: String,
        dstPort: Int,
        payload: ByteArray
    ) {
        emitEventFn?.invoke(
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

    private fun readTlsRecordOrChunk(input: InputStream): ByteArray {
        val header = ByteArray(5)
        var got = 0
        while (got < 5) {
            val n = input.read(header, got, 5 - got)
            if (n <= 0) return if (got > 0) header.copyOf(got) else ByteArray(0)
            got += n
            // Non-TLS plaintext starts immediately (e.g. GET / POST) -> don't stall waiting for 5 bytes if unlikely
            if (got >= 2 && (header[0].toInt() and 0xFF) != 0x16) {
                val avail = input.available()
                if (avail <= 0) return header.copyOf(got)
                val extra = ByteArray(minOf(avail, 8192))
                val en = input.read(extra)
                return if (en > 0) header.copyOf(got) + extra.copyOf(en) else header.copyOf(got)
            }
        }
        val contentType = header[0].toInt() and 0xFF
        val major = header[1].toInt() and 0xFF
        if (contentType != 0x16 || major != 0x03) {
            val avail = input.available()
            if (avail <= 0) return header
            val extra = ByteArray(minOf(avail, 8192))
            val en = input.read(extra)
            return if (en > 0) header + extra.copyOf(en) else header
        }
        val recLen = ((header[3].toInt() and 0xFF) shl 8) or (header[4].toInt() and 0xFF)
        if (recLen !in 1..16640) return header
        val out = ByteArray(5 + recLen)
        System.arraycopy(header, 0, out, 0, 5)
        var off = 5
        while (off < out.size) {
            val n = input.read(out, off, out.size - off)
            if (n <= 0) return out.copyOf(off)
            off += n
        }
        return out
    }

    private fun looksLikeTlsClientHello(buf: ByteArray): Boolean {
        return buf.size >= 10 &&
            (buf[0].toInt() and 0xFF) == 0x16 &&
            (buf[1].toInt() and 0xFF) == 0x03 &&
            (buf[5].toInt() and 0xFF) == 0x01
    }

    private fun u16(buf: ByteArray, off: Int): Int {
        return ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)
    }

    private fun parseClientHelloSni(buf: ByteArray): String? {
        if (!looksLikeTlsClientHello(buf)) return null
        val end = buf.size
        var pos = 5 + 4 + 2 + 32 // record(5) + hs(4) + ver(2) + random(32)
        if (pos + 1 > end) return null
        val sidLen = buf[pos].toInt() and 0xFF
        pos += 1 + sidLen
        if (pos + 2 > end) return null
        val csLen = u16(buf, pos)
        pos += 2 + csLen
        if (pos + 1 > end) return null
        val cmLen = buf[pos].toInt() and 0xFF
        pos += 1 + cmLen
        if (pos + 2 > end) return null
        val extLen = u16(buf, pos)
        pos += 2
        val extEnd = minOf(end, pos + extLen)
        while (pos + 4 <= extEnd) {
            val extType = u16(buf, pos)
            val len = u16(buf, pos + 2)
            pos += 4
            if (pos + len > extEnd) break
            if (extType == 0x0000 && len >= 5) {
                val nameType = buf[pos + 2].toInt() and 0xFF
                val nameLen = u16(buf, pos + 3)
                if (nameType == 0 && pos + 5 + nameLen <= extEnd && nameLen > 0) {
                    return String(buf, pos + 5, nameLen, Charsets.US_ASCII)
                }
            }
            pos += len
        }
        return null
    }

    private class TlsEngineBridge(
        private val engine: SSLEngine,
        private val input: InputStream,
        private val output: OutputStream,
        initialBytes: ByteArray
    ) {
        private var netInBuf = ByteBuffer.allocate(maxOf(engine.session.packetBufferSize, 32 * 1024))
        private var netOutBuf = ByteBuffer.allocate(maxOf(engine.session.packetBufferSize, 32 * 1024))
        private var appInBuf = ByteBuffer.allocate(maxOf(engine.session.applicationBufferSize, 32 * 1024))
        private val tmpRead = ByteArray(16 * 1024)
        private val writeLock = Any()

        init {
            netInBuf.clear()
            if (initialBytes.isNotEmpty()) {
                netInBuf.put(initialBytes)
            }
            netInBuf.flip()
            appInBuf.clear()
        }

        private fun growNetOutBuf() {
            val newCap = maxOf(netOutBuf.capacity() * 2, engine.session.packetBufferSize + 4096)
            if (newCap > 512 * 1024) throw SSLException("TLS wrap buffer overflow exceeded limit")
            netOutBuf = ByteBuffer.allocate(newCap)
        }

        private fun growAppInBuf() {
            val newCap = maxOf(appInBuf.capacity() * 2, engine.session.applicationBufferSize + 4096)
            if (newCap > 1024 * 1024) throw SSLException("TLS app buffer overflow exceeded limit")
            appInBuf = ByteBuffer.allocate(newCap)
        }

        private fun growNetInBuf(): Boolean {
            val newCap = netInBuf.capacity() * 2
            if (newCap > 512 * 1024) return false
            val bigger = ByteBuffer.allocate(newCap)
            bigger.put(netInBuf)
            netInBuf = bigger
            return true
        }

        fun doHandshake() {
            engine.beginHandshake()
            val dummyOut = ByteBuffer.allocate(0)
            while (true) {
                when (val hs = engine.handshakeStatus) {
                    SSLEngineResult.HandshakeStatus.FINISHED,
                    SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING -> return

                    SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                        while (true) {
                            val task = engine.delegatedTask ?: break
                            task.run()
                        }
                    }

                    SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                        synchronized(writeLock) {
                            netOutBuf.clear()
                            val res = engine.wrap(dummyOut, netOutBuf)
                            if (res.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                                growNetOutBuf()
                            } else {
                                netOutBuf.flip()
                                if (netOutBuf.hasRemaining()) {
                                    val arr = ByteArray(netOutBuf.remaining())
                                    netOutBuf.get(arr)
                                    output.write(arr)
                                    output.flush()
                                }
                            }
                        }
                    }

                    SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                        appInBuf.clear()
                        val res = engine.unwrap(netInBuf, appInBuf)
                        when (res.status) {
                            SSLEngineResult.Status.OK -> Unit
                            SSLEngineResult.Status.BUFFER_UNDERFLOW -> {
                                if (!fillNetIn()) throw SSLException("EOF during TLS handshake ($hs)")
                            }
                            SSLEngineResult.Status.CLOSED -> throw SSLException("Client closed during TLS handshake")
                            SSLEngineResult.Status.BUFFER_OVERFLOW -> growAppInBuf()
                        }
                    }

                    else -> return
                }
            }
        }

        fun readAppData(): ByteArray? {
            while (true) {
                appInBuf.clear()
                val res = engine.unwrap(netInBuf, appInBuf)
                if (res.bytesProduced() > 0) {
                    appInBuf.flip()
                    val out = ByteArray(appInBuf.remaining())
                    appInBuf.get(out)
                    return out
                }
                when (res.status) {
                    SSLEngineResult.Status.OK -> {
                        when (res.handshakeStatus) {
                            SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                                while (true) {
                                    val t = engine.delegatedTask ?: break
                                    t.run()
                                }
                            }
                            SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                                synchronized(writeLock) {
                                    netOutBuf.clear()
                                    val wres = engine.wrap(ByteBuffer.allocate(0), netOutBuf)
                                    if (wres.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                                        growNetOutBuf()
                                    } else {
                                        netOutBuf.flip()
                                        if (netOutBuf.hasRemaining()) {
                                            val arr = ByteArray(netOutBuf.remaining())
                                            netOutBuf.get(arr)
                                            output.write(arr)
                                            output.flush()
                                        }
                                    }
                                }
                            }
                            else -> {
                                if (!netInBuf.hasRemaining() && !fillNetIn()) return null
                            }
                        }
                    }
                    SSLEngineResult.Status.BUFFER_UNDERFLOW -> {
                        if (!fillNetIn()) return null
                    }
                    SSLEngineResult.Status.CLOSED -> return null
                    SSLEngineResult.Status.BUFFER_OVERFLOW -> growAppInBuf()
                }
            }
        }

        fun writeAppData(data: ByteArray) {
            if (data.isEmpty()) return
            synchronized(writeLock) {
                val src = ByteBuffer.wrap(data)
                var emptyWrapRetries = 0
                while (src.hasRemaining()) {
                    netOutBuf.clear()
                    val res = engine.wrap(src, netOutBuf)
                    when (res.status) {
                        SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                            growNetOutBuf()
                            continue
                        }
                        SSLEngineResult.Status.CLOSED -> break
                        else -> Unit
                    }
                    netOutBuf.flip()
                    if (netOutBuf.hasRemaining()) {
                        val arr = ByteArray(netOutBuf.remaining())
                        netOutBuf.get(arr)
                        output.write(arr)
                        emptyWrapRetries = 0
                    } else if (res.bytesConsumed() == 0) {
                        emptyWrapRetries++
                        if (emptyWrapRetries > 8) break
                    }
                }
                output.flush()
            }
        }

        private fun fillNetIn(): Boolean {
            netInBuf.compact()
            if (netInBuf.remaining() <= 0) {
                netInBuf.flip()
                if (!growNetInBuf()) return false
                netInBuf.compact()
            }
            val space = netInBuf.remaining()
            val n = input.read(tmpRead, 0, minOf(space, tmpRead.size))
            if (n <= 0) {
                netInBuf.flip()
                return false
            }
            netInBuf.put(tmpRead, 0, n)
            netInBuf.flip()
            return true
        }

        fun closeQuietly() {
            try { engine.closeOutbound() } catch (_: Exception) {}
            try { input.close() } catch (_: Exception) {}
            try { output.close() } catch (_: Exception) {}
        }
    }
}
