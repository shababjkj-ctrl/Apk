package com.nettrace.vpncapture.vpn

import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

object IpPacketCodec {
    const val PROTO_TCP = 6
    const val PROTO_UDP = 17

    const val TCP_FIN = 0x01
    const val TCP_SYN = 0x02
    const val TCP_RST = 0x04
    const val TCP_PSH = 0x08
    const val TCP_ACK = 0x10

    private val udpIpIdGen = AtomicInteger(1)

    data class ParsedIpPacket(
        val version: Int,
        val ihl: Int,
        val totalLength: Int,
        val protocol: Int,
        val srcIpBytes: ByteArray,
        val dstIpBytes: ByteArray,
        val srcIp: String,
        val dstIp: String,
        val srcPort: Int,
        val dstPort: Int,
        val tcpFlags: Int,
        val tcpSeq: Long,
        val tcpAck: Long,
        val tcpWindow: Int,
        val payloadOffset: Int,
        val payloadLength: Int
    )

    fun parse(packet: ByteArray, length: Int): ParsedIpPacket? {
        if (length < 20) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) return null
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl) return null

        val totalLen = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        val effectiveLen = minOf(length, totalLen)
        val protocol = packet[9].toInt() and 0xFF
        if (protocol != PROTO_TCP && protocol != PROTO_UDP) return null

        val srcBytes = packet.copyOfRange(12, 16)
        val dstBytes = packet.copyOfRange(16, 20)
        val srcIp = InetAddress.getByAddress(srcBytes).hostAddress ?: "0.0.0.0"
        val dstIp = InetAddress.getByAddress(dstBytes).hostAddress ?: "0.0.0.0"

        if (protocol == PROTO_UDP) {
            if (effectiveLen < ihl + 8) return null
            val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
            val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
            val payloadOffset = ihl + 8
            val payloadLength = (effectiveLen - payloadOffset).coerceAtLeast(0)
            return ParsedIpPacket(
                version = 4,
                ihl = ihl,
                totalLength = effectiveLen,
                protocol = PROTO_UDP,
                srcIpBytes = srcBytes,
                dstIpBytes = dstBytes,
                srcIp = srcIp,
                dstIp = dstIp,
                srcPort = srcPort,
                dstPort = dstPort,
                tcpFlags = 0,
                tcpSeq = 0L,
                tcpAck = 0L,
                tcpWindow = 0,
                payloadOffset = payloadOffset,
                payloadLength = payloadLength
            )
        } else {
            if (effectiveLen < ihl + 20) return null
            val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
            val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
            val tcpSeq = readUInt32(packet, ihl + 4)
            val tcpAck = readUInt32(packet, ihl + 8)
            val dataOffset = ((packet[ihl + 12].toInt() ushr 4) and 0x0F) * 4
            if (dataOffset < 20 || effectiveLen < ihl + dataOffset) return null
            val tcpFlags = packet[ihl + 13].toInt() and 0x3F
            val tcpWindow = ((packet[ihl + 14].toInt() and 0xFF) shl 8) or (packet[ihl + 15].toInt() and 0xFF)
            val payloadOffset = ihl + dataOffset
            val payloadLength = (effectiveLen - payloadOffset).coerceAtLeast(0)
            return ParsedIpPacket(
                version = 4,
                ihl = ihl,
                totalLength = effectiveLen,
                protocol = PROTO_TCP,
                srcIpBytes = srcBytes,
                dstIpBytes = dstBytes,
                srcIp = srcIp,
                dstIp = dstIp,
                srcPort = srcPort,
                dstPort = dstPort,
                tcpFlags = tcpFlags,
                tcpSeq = tcpSeq,
                tcpAck = tcpAck,
                tcpWindow = tcpWindow,
                payloadOffset = payloadOffset,
                payloadLength = payloadLength
            )
        }
    }

    fun buildUdpPacket(
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
        payload: ByteArray,
        payloadLen: Int = payload.size
    ): ByteArray {
        val totalLen = 20 + 8 + payloadLen
        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)

        // IPv4 Header (DF cleared for UDP compatibility across mobile MTUs)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort((udpIpIdGen.getAndIncrement() and 0xFFFF).toShort())
        buf.putShort(0)
        buf.put(64.toByte())           // TTL
        buf.put(PROTO_UDP.toByte())
        buf.putShort(0)                // IP checksum placeholder
        buf.put(srcIp, 0, 4)
        buf.put(dstIp, 0, 4)

        // UDP Header
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putShort((8 + payloadLen).toShort())
        buf.putShort(0)                // UDP checksum placeholder
        buf.put(payload, 0, payloadLen)

        val arr = buf.array()
        val ipCsum = checksum(arr, 0, 20)
        arr[10] = ((ipCsum ushr 8) and 0xFF).toByte()
        arr[11] = (ipCsum and 0xFF).toByte()

        val udpCsum = transportChecksum(srcIp, dstIp, PROTO_UDP, arr, 20, 8 + payloadLen)
        arr[26] = ((udpCsum ushr 8) and 0xFF).toByte()
        arr[27] = (udpCsum and 0xFF).toByte()
        return arr
    }

    fun buildUdpPackets(
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
        payload: ByteArray,
        payloadLen: Int = payload.size,
        maxIpPayloadPerFrag: Int = 1480
    ): List<ByteArray> {
        val udpTotalLen = 8 + payloadLen
        if (udpTotalLen <= maxIpPayloadPerFrag) {
            return listOf(buildUdpPacket(srcIp, srcPort, dstIp, dstPort, payload, payloadLen))
        }

        val fullUdp = ByteArray(udpTotalLen)
        fullUdp[0] = ((srcPort ushr 8) and 0xFF).toByte()
        fullUdp[1] = (srcPort and 0xFF).toByte()
        fullUdp[2] = ((dstPort ushr 8) and 0xFF).toByte()
        fullUdp[3] = (dstPort and 0xFF).toByte()
        fullUdp[4] = ((udpTotalLen ushr 8) and 0xFF).toByte()
        fullUdp[5] = (udpTotalLen and 0xFF).toByte()
        fullUdp[6] = 0
        fullUdp[7] = 0
        System.arraycopy(payload, 0, fullUdp, 8, payloadLen)
        val udpCsum = transportChecksum(srcIp, dstIp, PROTO_UDP, fullUdp, 0, udpTotalLen)
        fullUdp[6] = ((udpCsum ushr 8) and 0xFF).toByte()
        fullUdp[7] = (udpCsum and 0xFF).toByte()

        val alignedStep = ((maxIpPayloadPerFrag / 8).coerceAtLeast(1)) * 8
        val ipId = udpIpIdGen.getAndIncrement() and 0xFFFF
        val out = ArrayList<ByteArray>((udpTotalLen + alignedStep - 1) / alignedStep)
        var offset = 0
        while (offset < udpTotalLen) {
            val fragPayloadLen = minOf(alignedStep, udpTotalLen - offset)
            val moreFrags = (offset + fragPayloadLen) < udpTotalLen
            val flagsAndOffset = ((offset / 8) and 0x1FFF) or (if (moreFrags) 0x2000 else 0)
            val totalLen = 20 + fragPayloadLen

            val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)
            buf.put(0x45.toByte())
            buf.put(0x00.toByte())
            buf.putShort(totalLen.toShort())
            buf.putShort(ipId.toShort())
            buf.putShort(flagsAndOffset.toShort())
            buf.put(64.toByte())
            buf.put(PROTO_UDP.toByte())
            buf.putShort(0)
            buf.put(srcIp, 0, 4)
            buf.put(dstIp, 0, 4)
            buf.put(fullUdp, offset, fragPayloadLen)

            val arr = buf.array()
            val ipCsum = checksum(arr, 0, 20)
            arr[10] = ((ipCsum ushr 8) and 0xFF).toByte()
            arr[11] = (ipCsum and 0xFF).toByte()
            out.add(arr)
            offset += fragPayloadLen
        }
        return out
    }

    fun buildTcpPacket(
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
        seqNum: Long,
        ackNum: Long,
        flags: Int,
        window: Int = 65535,
        payload: ByteArray = ByteArray(0),
        payloadLen: Int = payload.size
    ): ByteArray {
        val isSyn = (flags and TCP_SYN) != 0
        val tcpHeaderLen = if (isSyn) 24 else 20
        val totalLen = 20 + tcpHeaderLen + payloadLen
        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)

        // IPv4 Header
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort(0)
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(PROTO_TCP.toByte())
        buf.putShort(0)
        buf.put(srcIp, 0, 4)
        buf.put(dstIp, 0, 4)

        // TCP Header
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putInt(seqNum.toInt())
        buf.putInt(ackNum.toInt())
        buf.put(((tcpHeaderLen / 4) shl 4).toByte())
        buf.put((flags and 0x3F).toByte())
        buf.putShort(window.coerceIn(0, 65535).toShort())
        buf.putShort(0) // Checksum placeholder
        buf.putShort(0) // Urgent pointer

        if (isSyn) {
            // MSS = 1360 option (Kind=2, Len=4, MSS=1360)
            buf.put(0x02.toByte())
            buf.put(0x04.toByte())
            buf.putShort(1360.toShort())
        }

        if (payloadLen > 0) {
            buf.put(payload, 0, payloadLen)
        }

        val arr = buf.array()
        val ipCsum = checksum(arr, 0, 20)
        arr[10] = ((ipCsum ushr 8) and 0xFF).toByte()
        arr[11] = (ipCsum and 0xFF).toByte()

        val tcpCsum = transportChecksum(srcIp, dstIp, PROTO_TCP, arr, 20, tcpHeaderLen + payloadLen)
        arr[36] = ((tcpCsum ushr 8) and 0xFF).toByte()
        arr[37] = (tcpCsum and 0xFF).toByte()
        return arr
    }

    private fun readUInt32(b: ByteArray, offset: Int): Long {
        return ((b[offset].toLong() and 0xFF) shl 24) or
            ((b[offset + 1].toLong() and 0xFF) shl 16) or
            ((b[offset + 2].toLong() and 0xFF) shl 8) or
            (b[offset + 3].toLong() and 0xFF)
    }

    private fun checksum(buf: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            val word = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (buf[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun transportChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        protocol: Int,
        buf: ByteArray,
        offset: Int,
        length: Int
    ): Int {
        var sum = 0L
        sum += ((srcIp[0].toInt() and 0xFF) shl 8) or (srcIp[1].toInt() and 0xFF)
        sum += ((srcIp[2].toInt() and 0xFF) shl 8) or (srcIp[3].toInt() and 0xFF)
        sum += ((dstIp[0].toInt() and 0xFF) shl 8) or (dstIp[1].toInt() and 0xFF)
        sum += ((dstIp[2].toInt() and 0xFF) shl 8) or (dstIp[3].toInt() and 0xFF)
        sum += protocol.toLong()
        sum += length.toLong()

        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            val word = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (buf[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val res = (sum.inv() and 0xFFFF).toInt()
        return if (protocol == PROTO_UDP && res == 0) 0xFFFF else res
    }
}
