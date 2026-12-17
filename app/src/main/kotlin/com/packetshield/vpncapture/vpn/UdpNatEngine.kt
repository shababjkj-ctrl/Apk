package com.packetshield.vpncapture.vpn

import android.net.VpnService
import com.packetshield.vpncapture.CaptureConfig
import com.packetshield.vpncapture.decoder.ProtocolDecoder
import com.packetshield.vpncapture.storage.CaptureLogger
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class UdpNatEngine(
    private val vpnService: VpnService,
    private val writeTun: (ByteArray) -> Unit,
    private val logger: CaptureLogger
) {
    private data class SessionKey(val srcPort: Int, val dstIp: String, val dstPort: Int)
    private data class UdpSession(
        val key: SessionKey,
        val srcIp: ByteArray,
        val srcIpStr: String,
        val dstIp: ByteArray,
        val channel: DatagramChannel,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis()
    )

    private val sessions = ConcurrentHashMap<SessionKey, UdpSession>()
    private val selector: Selector = Selector.open()
    private val selectorExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "UdpSelector").apply { priority = Thread.NORM_PRIORITY + 2 }
    }
    @Volatile private var running = true

    init {
        startSelectorLoop()
    }

    fun handleOutbound(pkt: ParsedIpPacket) {
        if (!running || pkt.payload.isEmpty()) return
        val key = SessionKey(pkt.srcPort, pkt.dstIpStr, pkt.dstPort)
        var session = sessions[key]
        if (session == null) {
            try {
                val ch = DatagramChannel.open()
                vpnService.protect(ch.socket())
                ch.configureBlocking(false)
                ch.connect(InetSocketAddress(pkt.dstIpStr, pkt.dstPort))
                val created = UdpSession(key, pkt.srcIp, pkt.srcIpStr, pkt.dstIp, ch)
                val existing = sessions.putIfAbsent(key, created)
                if (existing != null) {
                    try { ch.close() } catch (_: Exception) {}
                    session = existing
                } else {
                    session = created
                    synchronized(selector) {
                        selector.wakeup()
                        ch.register(selector, SelectionKey.OP_READ, created)
                    }
                }
            } catch (_: Exception) {
                return
            }
        }
        session.lastActiveMs = System.currentTimeMillis()
        try {
            session.channel.write(ByteBuffer.wrap(pkt.payload))
            if (CaptureConfig.CAPTURE_UDP && pkt.dstPort != 53 && pkt.srcPort != 53) {
                val payloadCopy = pkt.payload.copyOf()
                logger.submitAnalyze {
                    val decoded = ProtocolDecoder.decodeUdp(payloadCopy)
                    val cls = ProtocolDecoder.classifyUdp("C2S", decoded, payloadCopy.size)
                    logger.logUdp("C2S", pkt.srcIpStr, pkt.srcPort, pkt.dstIpStr, pkt.dstPort, payloadCopy, decoded, cls)
                }
            }
        } catch (_: Exception) {
            closeSession(key)
        }
    }

    private fun startSelectorLoop() {
        selectorExec.execute {
            val buf = ByteBuffer.allocate(65535)
            var lastSweepMs = System.currentTimeMillis()
            while (running) {
                try {
                    val ready = selector.select(1000)
                    if (ready > 0) {
                        val iter = selector.selectedKeys().iterator()
                        while (iter.hasNext()) {
                            val sk = iter.next()
                            iter.remove()
                            if (!sk.isValid || !sk.isReadable) continue
                            val session = sk.attachment() as? UdpSession ?: continue
                            try {
                                while (true) {
                                    buf.clear()
                                    val n = session.channel.read(buf)
                                    if (n <= 0) break
                                    session.lastActiveMs = System.currentTimeMillis()
                                    val data = ByteArray(n)
                                    buf.flip()
                                    buf.get(data)
                                    val replyPkt = IpPacketParser.buildUdpPacket(
                                        session.dstIp, session.key.dstPort,
                                        session.srcIp, session.key.srcPort,
                                        data
                                    )
                                    writeTun(replyPkt)
                                    if (CaptureConfig.CAPTURE_UDP && session.key.dstPort != 53 && session.key.srcPort != 53) {
                                        logger.submitAnalyze {
                                            val decoded = ProtocolDecoder.decodeUdp(data)
                                            val cls = ProtocolDecoder.classifyUdp("S2C", decoded, data.size)
                                            logger.logUdp("S2C", session.key.dstIp, session.key.dstPort, session.srcIpStr, session.key.srcPort, data, decoded, cls)
                                        }
                                    }
                                }
                            } catch (_: Exception) {
                                closeSession(session.key)
                            }
                        }
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastSweepMs > 15000) {
                        lastSweepMs = now
                        val cutoff = now - 45000
                        for ((k, s) in sessions) {
                            if (s.lastActiveMs < cutoff) closeSession(k)
                        }
                    }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }
    }

    private fun closeSession(key: SessionKey) {
        sessions.remove(key)?.let {
            try { it.channel.close() } catch (_: Exception) {}
        }
    }

    fun shutdown() {
        running = false
        try { selector.wakeup() } catch (_: Exception) {}
        sessions.keys.toList().forEach { closeSession(it) }
        try { selector.close() } catch (_: Exception) {}
        selectorExec.shutdownNow()
    }
}
