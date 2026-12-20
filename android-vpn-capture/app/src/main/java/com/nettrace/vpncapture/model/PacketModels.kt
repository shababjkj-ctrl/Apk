package com.nettrace.vpncapture.model

enum class ProtocolType { TCP, UDP, HTTP }
enum class Direction { C2S, S2C }

data class RawPacketEvent(
    val timestampMs: Long,
    val protocol: ProtocolType,
    val direction: Direction,
    val srcIp: String,
    val srcPort: Int,
    val dstIp: String,
    val dstPort: Int,
    val ipPacket: ByteArray,
    val payload: ByteArray
)

data class ProtoField(
    val fieldNumber: Int,
    val wireType: String,
    val value: String,
    val nested: List<ProtoField>? = null
)

data class UdpHeaderInfo(
    val sendOption: Int,
    val cmd: Int,
    val cmdName: String,
    val orderId: Int?,
    val flags: Int,
    val length: Int,
    val headerLen: Int,
    val layout: String,
    val mode: String,
    val crc7Ok: Boolean,
    val bruteForced: Boolean,
    val xorByte: Int? = null,
    val extId: Int? = null,
    val extHex: String? = null
)

data class DecodedPacket(
    val seq: Long,
    val timestampMs: Long,
    val protocol: ProtocolType,
    val direction: Direction,
    val srcIp: String,
    val srcPort: Int,
    val dstIp: String,
    val dstPort: Int,
    val payloadLength: Int,
    val payloadHex: String,
    val ipPacket: ByteArray,
    val decoded: Boolean,
    val decodeMethod: String,
    val summary: String,
    val actionTag: String = "RAW",
    val actionDetail: String = "",
    val category: String = "GAME_EVENT",
    val labelSource: String = "auto_analysis",
    val udpHeader: UdpHeaderInfo? = null,
    val plainHex: String? = null,
    val protobufTree: List<ProtoField>? = null,
    val capturedUid: String? = null,
    val capturedNickname: String? = null,
    val httpHeaders: String? = null,
    val decodedText: String? = null,
    val error: String? = null
)

data class DecoderConfig(
    val teaKeyHex: String = "",
    val udpMask: String = "",
    val aesKeyHex: String = "",
    val aesIvHex: String = "",
    val autoDetectRudp: Boolean = true
)
