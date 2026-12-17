package com.packetshield.vpncapture.vpn

import java.nio.ByteBuffer

data class ParsedIpPacket(
    val version: Int,
    val headerLen: Int,
    val protocol: Int,
    val srcIp: ByteArray,
    val dstIp: ByteArray,
    val srcIpStr: String,
    val dstIpStr: String,
    val srcPort: Int,
    val dstPort: Int,
    val tcpFlags: Int,
    val seqNum: Long,
    val ackNum: Long,
    val payloadOffset: Int,
    val payload: ByteArray
) {
    val isTcp: Boolean get() = protocol == 6
    val isUdp: Boolean get() = protocol == 17
}

object IpPacketParser {
    const val PROTO_TCP = 6
    const val PROTO_UDP = 17

    const val TCP_FIN = 0x01
    const val TCP_SYN = 0x02
    const val TCP_RST = 0x04
    const val TCP_PSH = 0x08
    const val TCP_ACK = 0x10

    fun parse(raw: ByteArray, length: Int): ParsedIpPacket? {
        if (length < 20) return null
        val version = (raw[0].toInt() ushr 4) and 0x0F
        if (version != 4) return null
        val ihl = (raw[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl) return null

        val totalLen = ((raw[2].toInt() and 0xFF) shl 8) or (raw[3].toInt() and 0xFF)
        val effectiveLen = minOf(length, totalLen)
        val proto = raw[9].toInt() and 0xFF
        val srcIp = raw.copyOfRange(12, 16)
        val dstIp = raw.copyOfRange(16, 20)

        if (proto == PROTO_UDP) {
            if (effectiveLen < ihl + 8) return null
            val srcPort = ((raw[ihl].toInt() and 0xFF) shl 8) or (raw[ihl + 1].toInt() and 0xFF)
            val dstPort = ((raw[ihl + 2].toInt() and 0xFF) shl 8) or (raw[ihl + 3].toInt() and 0xFF)
            val payloadOff = ihl + 8
            val payload = if (effectiveLen > payloadOff) raw.copyOfRange(payloadOff, effectiveLen) else ByteArray(0)
            return ParsedIpPacket(
                version, ihl, proto, srcIp, dstIp,
                ipStr(srcIp), ipStr(dstIp), srcPort, dstPort,
                0, 0L, 0L, payloadOff, payload
            )
        }

        if (proto == PROTO_TCP) {
            if (effectiveLen < ihl + 20) return null
            val srcPort = ((raw[ihl].toInt() and 0xFF) shl 8) or (raw[ihl + 1].toInt() and 0xFF)
            val dstPort = ((raw[ihl + 2].toInt() and 0xFF) shl 8) or (raw[ihl + 3].toInt() and 0xFF)
            val seq = readU32(raw, ihl + 4)
            val ack = readU32(raw, ihl + 8)
            val dataOff = ((raw[ihl + 12].toInt() ushr 4) and 0x0F) * 4
            if (dataOff < 20 || effectiveLen < ihl + dataOff) return null
            val flags = raw[ihl + 13].toInt() and 0x3F
            val payloadOff = ihl + dataOff
            val payload = if (effectiveLen > payloadOff) raw.copyOfRange(payloadOff, effectiveLen) else ByteArray(0)
            return ParsedIpPacket(
                version, ihl, proto, srcIp, dstIp,
                ipStr(srcIp), ipStr(dstIp), srcPort, dstPort,
                flags, seq, ack, payloadOff, payload
            )
        }
        return null
    }

    fun buildUdpPacket(
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
        payload: ByteArray
    ): ByteArray {
        val totalLen = 20 + 8 + payload.size
        val pkt = ByteArray(totalLen)
        val bb = ByteBuffer.wrap(pkt)
        // IPv4 header
        bb.put(0x45.toByte())
        bb.put(0x00.toByte())
        bb.putShort(totalLen.toShort())
        bb.putShort(0)
        bb.putShort(0x4000.toShort()) // DF
        bb.put(64.toByte())
        bb.put(PROTO_UDP.toByte())
        bb.putShort(0)
        bb.put(srcIp)
        bb.put(dstIp)
        // UDP header
        bb.putShort(srcPort.toShort())
        bb.putShort(dstPort.toShort())
        bb.putShort((8 + payload.size).toShort())
        bb.putShort(0)
        bb.put(payload)

        writeChecksum(pkt, 0, 20, 10)
        val udpSum = transportChecksum(srcIp, dstIp, PROTO_UDP, pkt, 20, 8 + payload.size)
        pkt[26] = ((udpSum ushr 8) and 0xFF).toByte()
        pkt[27] = (udpSum and 0xFF).toByte()
        return pkt
    }

    fun buildTcpPacket(
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
        seq: Long,
        ack: Long,
        flags: Int,
        window: Int,
        payload: ByteArray = ByteArray(0),
        mssOption: Int = 0
    ): ByteArray {
        val tcpHdrLen = if (mssOption > 0) 24 else 20
        val totalLen = 20 + tcpHdrLen + payload.size
        val pkt = ByteArray(totalLen)
        val bb = ByteBuffer.wrap(pkt)
        bb.put(0x45.toByte())
        bb.put(0x00.toByte())
        bb.putShort(totalLen.toShort())
        bb.putShort(0)
        bb.putShort(0x4000.toShort())
        bb.put(64.toByte())
        bb.put(PROTO_TCP.toByte())
        bb.putShort(0)
        bb.put(srcIp)
        bb.put(dstIp)
        // TCP header
        bb.putShort(srcPort.toShort())
        bb.putShort(dstPort.toShort())
        bb.putInt(seq.toInt())
        bb.putInt(ack.toInt())
        bb.put((if (mssOption > 0) 0x60 else 0x50).toByte())
        bb.put(flags.toByte())
        bb.putShort(window.toShort())
        bb.putShort(0)
        bb.putShort(0)
        if (mssOption > 0) {
            bb.put(0x02.toByte())
            bb.put(0x04.toByte())
            bb.putShort(mssOption.toShort())
        }
        if (payload.isNotEmpty()) bb.put(payload)

        writeChecksum(pkt, 0, 20, 10)
        val tcpSum = transportChecksum(srcIp, dstIp, PROTO_TCP, pkt, 20, tcpHdrLen + payload.size)
        pkt[36] = ((tcpSum ushr 8) and 0xFF).toByte()
        pkt[37] = (tcpSum and 0xFF).toByte()
        return pkt
    }

    private fun writeChecksum(buf: ByteArray, start: Int, len: Int, csOffset: Int) {
        buf[csOffset] = 0
        buf[csOffset + 1] = 0
        var sum = 0L
        var i = start
        while (i < start + len - 1) {
            sum += ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (len % 2 != 0) sum += (buf[start + len - 1].toInt() and 0xFF) shl 8
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        val cs = (sum.inv() and 0xFFFF).toInt()
        buf[csOffset] = ((cs ushr 8) and 0xFF).toByte()
        buf[csOffset + 1] = (cs and 0xFF).toByte()
    }

    private fun transportChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        proto: Int,
        buf: ByteArray,
        offset: Int,
        len: Int
    ): Int {
        var sum = 0L
        for (i in 0 until 4 step 2) {
            sum += ((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF)
            sum += ((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF)
        }
        sum += proto.toLong()
        sum += len.toLong()
        var i = offset
        val end = offset + len
        while (i < end - 1) {
            sum += ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (len % 2 != 0) sum += (buf[end - 1].toInt() and 0xFF) shl 8
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun readU32(b: ByteArray, off: Int): Long {
        return ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)
    }

    fun ipStr(b: ByteArray): String =
        "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}.${b[3].toInt() and 0xFF}"
}
