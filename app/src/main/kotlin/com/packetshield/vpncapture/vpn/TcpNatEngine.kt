package com.packetshield.vpncapture.vpn

import android.net.VpnService
import com.packetshield.vpncapture.CaptureConfig
import com.packetshield.vpncapture.decoder.ProtocolDecoder
import com.packetshield.vpncapture.storage.CaptureLogger
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class TcpNatEngine(
    private val vpnService: VpnService,
    private val writeTun: (ByteArray) -> Unit,
    private val logger: CaptureLogger
) {
    private data class ConnKey(val srcPort: Int, val dstIp: String, val dstPort: Int)

    private inner class TcpSession(
        val key: ConnKey,
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        var clientNextSeq: Long,
        var serverSeq: Long,
        val channel: SocketChannel
    ) {
        @Volatile var open = true
        @Volatile var clientFinAcked = false
        var isHttpStream = false
        var isTlsBypass = false
        var tlsChecked = false
        var lastHttpPath = "/"
        var lastHttpMethod = "POST"
        val c2sBuf = ByteArrayOutputStream()
        val s2cBuf = ByteArrayOutputStream()
        val ooo = TreeMap<Long, ByteArray>()
    }

    private val sessions = ConcurrentHashMap<ConnKey, TcpSession>()
    private val connectingKeys = ConcurrentHashMap.newKeySet<ConnKey>()
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "TcpWorker").apply { priority = Thread.NORM_PRIORITY + 1 }
    }
    @Volatile private var running = true

    private fun seqDiff(a: Long, b: Long): Long {
        val d = (a - b) and 0xFFFFFFFFL
        return if (d >= 0x80000000L) d - 0x100000000L else d
    }

    fun handleOutbound(pkt: ParsedIpPacket) {
        if (!running) return
        val key = ConnKey(pkt.srcPort, pkt.dstIpStr, pkt.dstPort)
        val flags = pkt.tcpFlags

        if ((flags and IpPacketParser.TCP_RST) != 0) {
            connectingKeys.remove(key)
            closeSession(key)
            return
        }

        if ((flags and IpPacketParser.TCP_SYN) != 0 && (flags and IpPacketParser.TCP_ACK) == 0) {
            if (sessions.containsKey(key) || !connectingKeys.add(key)) return
            pool.execute { connectSession(key, pkt) }
            return
        }

        val session = sessions[key] ?: return
        var newlyOrdered: ByteArray? = null

        synchronized(session) {
            if (!session.open) return
            if (pkt.payload.isNotEmpty()) {
                val diff = seqDiff(pkt.seqNum, session.clientNextSeq)
                val dataToWrite: ByteArray? = when {
                    diff == 0L -> pkt.payload
                    diff < 0L -> {
                        val overlap = (-diff).toInt()
                        if (overlap < pkt.payload.size) pkt.payload.copyOfRange(overlap, pkt.payload.size) else null
                    }
                    diff in 1L..65536L -> {
                        if (session.ooo.size < 32) session.ooo[pkt.seqNum] = pkt.payload
                        null
                    }
                    else -> null
                }

                if (dataToWrite != null && dataToWrite.isNotEmpty()) {
                    val assembled = ByteArrayOutputStream()
                    try {
                        writeFully(session.channel, dataToWrite)
                        assembled.write(dataToWrite)
                        session.clientNextSeq = (session.clientNextSeq + dataToWrite.size.toLong()) and 0xFFFFFFFFL

                        while (session.ooo.isNotEmpty()) {
                            val firstKey = session.ooo.firstKey()
                            val d = seqDiff(firstKey, session.clientNextSeq)
                            if (d > 0L) break
                            val seg = session.ooo.remove(firstKey) ?: break
                            val trim = if (d < 0L) (-d).toInt() else 0
                            if (trim < seg.size) {
                                val slice = if (trim == 0) seg else seg.copyOfRange(trim, seg.size)
                                writeFully(session.channel, slice)
                                assembled.write(slice)
                                session.clientNextSeq = (session.clientNextSeq + slice.size.toLong()) and 0xFFFFFFFFL
                            }
                        }
                        newlyOrdered = assembled.toByteArray()
                    } catch (_: Exception) {
                        closeSession(key)
                        return
                    }
                }

                writeTun(
                    IpPacketParser.buildTcpPacket(
                        session.dstIp, key.dstPort, session.srcIp, key.srcPort,
                        session.serverSeq, session.clientNextSeq,
                        IpPacketParser.TCP_ACK, 65535
                    )
                )
            }

            if ((flags and IpPacketParser.TCP_FIN) != 0 && !session.clientFinAcked) {
                session.clientFinAcked = true
                val endSeq = (pkt.seqNum + pkt.payload.size.toLong() + 1L) and 0xFFFFFFFFL
                if (seqDiff(endSeq, session.clientNextSeq) > 0L) {
                    session.clientNextSeq = endSeq
                }
                writeTun(
                    IpPacketParser.buildTcpPacket(
                        session.dstIp, key.dstPort, session.srcIp, key.srcPort,
                        session.serverSeq, session.clientNextSeq,
                        IpPacketParser.TCP_ACK, 65535
                    )
                )
                try { session.channel.shutdownOutput() } catch (_: Exception) {}
            }
        }

        val ordered = newlyOrdered
        if (ordered != null && ordered.isNotEmpty()) {
            logger.submitAnalyze { inspectStream(session, "C2S", ordered, session.c2sBuf) }
        }
    }

    private fun writeFully(ch: SocketChannel, data: ByteArray) {
        val bb = ByteBuffer.wrap(data)
        while (bb.hasRemaining()) {
            val w = ch.write(bb)
            if (w <= 0) Thread.sleep(1)
        }
    }

    private fun connectSession(key: ConnKey, synPkt: ParsedIpPacket) {
        var ch: SocketChannel? = null
        var session: TcpSession? = null
        try {
            ch = SocketChannel.open()
            vpnService.protect(ch.socket())
            ch.socket().tcpNoDelay = true
            ch.socket().keepAlive = true
            ch.socket().connect(InetSocketAddress(key.dstIp, key.dstPort), 12000)
            ch.socket().soTimeout = 0

            val serverIsn = (System.nanoTime() and 0x7FFFFFFFL)
            val created = TcpSession(
                key = key,
                srcIp = synPkt.srcIp,
                dstIp = synPkt.dstIp,
                clientNextSeq = (synPkt.seqNum + 1L) and 0xFFFFFFFFL,
                serverSeq = serverIsn,
                channel = ch
            )
            session = created
            sessions[key] = created
            connectingKeys.remove(key)

            writeTun(
                IpPacketParser.buildTcpPacket(
                    synPkt.dstIp, key.dstPort, synPkt.srcIp, key.srcPort,
                    serverIsn, created.clientNextSeq,
                    IpPacketParser.TCP_SYN or IpPacketParser.TCP_ACK, 65535,
                    mssOption = 1400
                )
            )
            synchronized(created) {
                created.serverSeq = (serverIsn + 1L) and 0xFFFFFFFFL
            }

            val buf = ByteBuffer.allocate(32768)
            while (running && created.open && ch.isOpen) {
                buf.clear()
                val n = ch.read(buf)
                if (n < 0) {
                    synchronized(created) {
                        if (created.open) {
                            writeTun(
                                IpPacketParser.buildTcpPacket(
                                    created.dstIp, key.dstPort, created.srcIp, key.srcPort,
                                    created.serverSeq, created.clientNextSeq,
                                    IpPacketParser.TCP_FIN or IpPacketParser.TCP_ACK, 65535
                                )
                            )
                            created.serverSeq = (created.serverSeq + 1L) and 0xFFFFFFFFL
                        }
                    }
                    break
                }
                if (n == 0) continue
                val data = ByteArray(n)
                buf.flip()
                buf.get(data)
                var offset = 0
                while (offset < data.size && created.open) {
                    val chunkLen = minOf(1360, data.size - offset)
                    val chunk = data.copyOfRange(offset, offset + chunkLen)
                    var sent = false
                    synchronized(created) {
                        if (created.open) {
                            writeTun(
                                IpPacketParser.buildTcpPacket(
                                    created.dstIp, key.dstPort, created.srcIp, key.srcPort,
                                    created.serverSeq, created.clientNextSeq,
                                    IpPacketParser.TCP_PSH or IpPacketParser.TCP_ACK, 65535, chunk
                                )
                            )
                            created.serverSeq = (created.serverSeq + chunkLen.toLong()) and 0xFFFFFFFFL
                            sent = true
                        }
                    }
                    if (!sent) break
                    offset += chunkLen
                }
                logger.submitAnalyze { inspectStream(created, "S2C", data, created.s2cBuf) }
            }
        } catch (_: Exception) {
            if (session == null) {
                writeTun(
                    IpPacketParser.buildTcpPacket(
                        synPkt.dstIp, key.dstPort, synPkt.srcIp, key.srcPort,
                        0L, (synPkt.seqNum + 1L) and 0xFFFFFFFFL,
                        IpPacketParser.TCP_RST or IpPacketParser.TCP_ACK, 0
                    )
                )
            }
        } finally {
            connectingKeys.remove(key)
            if (session == null) {
                try { ch?.close() } catch (_: Exception) {}
            } else {
                closeSession(key)
            }
        }
    }

    private fun inspectStream(session: TcpSession, direction: String, data: ByteArray, buf: ByteArrayOutputStream) {
        val key = session.key
        if (session.isTlsBypass) return

        // 1. TLS ClientHello SNI inspection once, then bypass CDN/HTTPS payload buffering to keep RAM flat
        if (!session.tlsChecked && direction == "C2S") {
            session.tlsChecked = true
            val isTls = key.dstPort == 443 || (data.size >= 3 && (data[0] == 0x16.toByte() || data[0] == 0x17.toByte()) && data[1] == 0x03.toByte())
            if (isTls) {
                session.isTlsBypass = true
                if (data.size > 40 && data[0] == 0x16.toByte()) {
                    val sni = ProtocolDecoder.extractTlsSni(data)
                    if (sni != null) logger.logTlsSni(key.dstIp, key.dstPort, sni)
                }
                return
            }
        }

        // 2. Full HTTP/1.1 stream reassembly & AES/Protobuf/Gzip decoding
        if (CaptureConfig.CAPTURE_HTTP && (session.isHttpStream || ProtocolDecoder.looksLikeHttp(data))) {
            session.isHttpStream = true
            synchronized(buf) {
                if (buf.size() > 524288) buf.reset()
                buf.write(data)
                val httpMessages = ProtocolDecoder.drainHttpMessages(buf)
                for (msg in httpMessages) {
                    if (direction == "C2S") {
                        session.lastHttpPath = msg.pathOnly
                        session.lastHttpMethod = msg.method
                        val dec = ProtocolDecoder.decodeHttpPayload(msg.body, true, msg.pathOnly)
                        val cls = ProtocolDecoder.classifyHttp(msg.method, msg.pathOnly)
                        logger.logHttp(
                            com.packetshield.vpncapture.storage.HttpCaptureRecord(
                                method = msg.method,
                                url = "http://${msg.host.ifEmpty { key.dstIp }}:${key.dstPort}${msg.rawTarget}",
                                pathOnly = msg.pathOnly,
                                status = 0,
                                reqHex = ProtocolDecoder.toHex(msg.body),
                                respHex = "",
                                reqDecoded = dec,
                                respDecoded = null,
                                classification = cls
                            )
                        )
                    } else {
                        val path = session.lastHttpPath
                        if (path.endsWith("/MajorLogin") && msg.status == 200) {
                            ProtocolDecoder.tryExtractMajorLoginKeys(msg.body)
                        }
                        val dec = ProtocolDecoder.decodeHttpPayload(msg.body, false, path)
                        val cls = ProtocolDecoder.classifyHttp(session.lastHttpMethod, path)
                        logger.logHttp(
                            com.packetshield.vpncapture.storage.HttpCaptureRecord(
                                method = "RESP",
                                url = "http://${key.dstIp}:${key.dstPort}$path",
                                pathOnly = path,
                                status = msg.status,
                                reqHex = "",
                                respHex = ProtocolDecoder.toHex(msg.body),
                                reqDecoded = null,
                                respDecoded = dec,
                                classification = cls
                            )
                        )
                    }
                }
            }
            return
        }

        if (!CaptureConfig.CAPTURE_TCP) return

        // 3. Reassemble framed TCP messages (0x19 C2S / 5B S2C)
        synchronized(buf) {
            if (buf.size() > 524288) buf.reset()
            buf.write(data)
            val frames = ProtocolDecoder.drainTcpFrames(direction, buf)
            for (frame in frames) {
                val dec = ProtocolDecoder.decodeTcpFrame(direction, frame)
                val channel = if (key.dstPort == 7080 || key.dstPort == 39698) "chat" else "online"
                val cls = ProtocolDecoder.classifyTcp(channel, direction, frame, dec)
                logger.logTcp(channel, direction, key.dstIp, key.dstPort, frame, dec, cls)
            }
        }
    }

    private fun closeSession(key: ConnKey) {
        sessions.remove(key)?.let { s ->
            s.open = false
            try { s.channel.close() } catch (_: Exception) {}
        }
    }

    fun shutdown() {
        running = false
        connectingKeys.clear()
        sessions.keys.toList().forEach { closeSession(it) }
        pool.shutdownNow()
    }
}
