package com.nettrace.vpncapture.decoder

import android.util.Base64
import com.nettrace.vpncapture.model.*
import com.nettrace.vpncapture.storage.CaptureStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

object ProtocolDecoder {

    private val CRC7_TABLE = intArrayOf(
        0,9,18,27,36,45,54,63,72,65,90,83,108,101,126,119,25,16,11,2,61,52,47,38,
        81,88,67,74,117,124,103,110,50,59,32,41,22,31,4,13,122,115,104,97,94,87,76,69,
        43,34,57,48,15,6,29,20,99,106,113,120,71,78,85,92,100,109,118,127,64,73,82,91,
        44,37,62,55,8,1,26,19,125,116,111,102,89,80,75,66,53,60,39,46,17,24,3,10,
        86,95,68,77,114,123,96,105,30,23,12,5,58,51,40,33,79,70,93,84,107,98,121,112,
        7,14,21,28,35,42,49,56,65,72,83,90,101,108,119,126,9,0,27,18,45,36,63,54,
        88,81,74,67,124,117,110,103,16,25,2,11,52,61,38,47,115,122,97,104,87,94,69,76,
        59,50,41,32,31,22,13,4,106,99,120,113,78,71,92,85,34,43,48,57,6,15,20,29,
        37,44,55,62,1,8,19,26,109,100,127,118,73,64,91,82,60,53,46,39,24,17,10,3,
        116,125,102,111,80,89,66,75,23,30,5,12,51,58,33,40,95,86,77,68,123,114,105,96,
        14,7,28,21,42,35,56,49,70,79,84,93,98,107,112,121
    )

    private const val TEA_DELTA = 0x9E3779B9L
    private const val TEA_ROUNDS = 16
    private const val TEA_MASK = 0xFFFFFFFFL

    private val FIELD_SIZES = intArrayOf(1, 2, 2, 1, 2)
    private val AES_OFFSETS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 8, 12, 16)
    private val MATCH_FRAME_PREFIXES = setOf(0x0300, 0x0E00)
    private const val MAJOR_LOGIN_OFFSET = 64
    private const val MAX_TCP_STREAM_BYTES = 256 * 1024
    private const val MAX_TCP_FLOWS = 48

    // Known static Free Fire Login/Lobby AES-128-CBC key & IV
    private val STATIC_AES_KEY = "Yg&tc%DEuh6%Zc^8".toByteArray(Charsets.US_ASCII)
    private val STATIC_AES_IV = "6oyZDr22E3ychjM%".toByteArray(Charsets.US_ASCII)

    // Confirmed non-skill CMDs that must never be classified or saved under SKILL
    val NON_SKILL_CMDS = setOf(
        4, 7, 8, 9,
        817, 818, 1025, 1079,
        1577, 1594, 1793, 2049, 2305,
        4353, 5633, 5889, 8193,
        14083, 14085, 53763, 55046
    )

    private val SKIP_TCP_TYPES = setOf(0x0214, 0x0215)
    private val AUTH_FRAME_HEADERS = mapOf(
        0x84 to 22,
        0x80 to 18,
        0x72 to 22,
        0x88 to 18,
        0x6D to 22,
        0x7D to 18
    )

    private val CMD_NAMES = mapOf(
        1 to "HELLO",
        2 to "ACK",
        3 to "PING",
        100 to "MATCH_INIT",
        101 to "ZONE_STATE",
        447 to "MATCH_PROCESS",
        448 to "MATCH_LOADING",
        849 to "WORLD_SYNC",
        2000 to "SYNC_TICK",
        2001 to "STATE_UPDATE"
    )

    private val RUDP_LAYOUTS: List<Pair<String, IntArray>> by lazy {
        val out = mutableListOf<Pair<String, IntArray>>()
        permute(intArrayOf(0, 1, 2, 3, 4), 0) { perm ->
            out.add("RUDP" to perm.copyOf())
        }
        permute(intArrayOf(0, 1, 3, 4), 0) { perm ->
            out.add("nonRUDP" to perm.copyOf())
        }
        out
    }

    @Volatile
    private var config = DecoderConfig()

    @Volatile
    private var discoveredTeaKey: ByteArray? = null

    @Volatile
    private var discoveredMask: String? = null

    @Volatile
    private var discoveredSessionKey: ByteArray? = null

    @Volatile
    private var discoveredSessionIv: ByteArray? = null

    @Volatile
    private var confirmedBruteKey: Pair<Int, String>? = null

    @Volatile
    private var cachedBruteMatch: Triple<Int, String, IntArray>? = null
    private val bruteVotes = HashMap<Pair<Int, String>, Int>()

    private fun clearBruteCache() {
        confirmedBruteKey = null
        cachedBruteMatch = null
        synchronized(bruteVotes) { bruteVotes.clear() }
    }

    private data class TcpFlowBuffer(
        var bytes: ByteArray = ByteArray(0),
        var updatedAtMs: Long = 0L
    )

    private val tcpFlows = ConcurrentHashMap<String, TcpFlowBuffer>()

    private data class CmdCadence(
        var count: Int = 0,
        var lastTsMs: Long = 0L,
        var emaIntervalMs: Double = 0.0,
        var avgLen: Double = 0.0
    )

    private val cadenceMap = ConcurrentHashMap<String, CmdCadence>()

    @Volatile
    private var lastC2sActionMs: Long = 0L

    @Volatile
    private var lastC2sSkillMs: Long = 0L

    fun updateConfig(newConfig: DecoderConfig) {
        val teaChanged = newConfig.teaKeyHex != config.teaKeyHex || newConfig.udpMask != config.udpMask
        config = newConfig
        if (teaChanged) clearBruteCache()
        if (newConfig.teaKeyHex.isNotBlank()) {
            CaptureStore.recordUdpKey(
                keyHex = newConfig.teaKeyHex,
                mask = newConfig.udpMask.ifBlank { "auto" },
                source = "user_config"
            )
        }
        if (newConfig.aesKeyHex.isNotBlank() || newConfig.aesIvHex.isNotBlank()) {
            CaptureStore.recordSessionKey(
                keyHex = newConfig.aesKeyHex,
                ivHex = newConfig.aesIvHex,
                source = "user_config"
            )
        }
    }

    fun getConfig(): DecoderConfig = config

    fun resetSessionHints() {
        discoveredTeaKey = null
        discoveredMask = null
        discoveredSessionKey = null
        discoveredSessionIv = null
        clearBruteCache()
        lastC2sActionMs = 0L
        lastC2sSkillMs = 0L
        cadenceMap.clear()
        tcpFlows.clear()
    }

    fun decodeBatch(seqProvider: () -> Long, event: RawPacketEvent): List<DecodedPacket> {
        if (event.protocol == ProtocolType.UDP) {
            if (event.payload.isEmpty()) return emptyList()
            return listOf(decodeUdp(seqProvider(), event, event.payload.toHex(limit = 512)))
        }
        if (event.protocol != ProtocolType.TCP) {
            return listOf(decode(seqProvider(), event))
        }

        val flowKey = "${event.direction.name}:${event.srcIp}:${event.srcPort}->${event.dstIp}:${event.dstPort}"
        if (event.payload.isEmpty()) {
            val remainder = flushTcpFlow(flowKey) ?: return emptyList()
            if (remainder.size >= 2) {
                val ptype = ((remainder[0].toInt() and 0xFF) shl 8) or (remainder[1].toInt() and 0xFF)
                if (ptype in SKIP_TCP_TYPES) return emptyList()
            }
            return listOf(decodeSingleTcp(seqProvider(), event, remainder, isReassembled = false))
        }

        val data = event.payload
        if (!tcpFlows.containsKey(flowKey) && looksLikeTlsRecord(data)) {
            CaptureStore.recordTlsSeen()
            return listOf(buildTlsPacket(seqProvider(), event, data, data.toHex(limit = 512)))
        }

        val frames = extractOrderedTcpFrames(flowKey, event.direction, data, event.timestampMs)
        if (frames.isEmpty()) return emptyList()

        val out = ArrayList<DecodedPacket>(frames.size)
        for (item in frames) {
            val rawFrame = item.frameBytes
            if (rawFrame != null) {
                if (rawFrame.size >= 2) {
                    val ptype = ((rawFrame[0].toInt() and 0xFF) shl 8) or (rawFrame[1].toInt() and 0xFF)
                    if (ptype in SKIP_TCP_TYPES) continue
                }
                out.add(
                    decodeSingleTcp(
                        seq = seqProvider(),
                        event = event,
                        data = rawFrame,
                        isReassembled = item.fromMultiChunk,
                        forcedHttp = null
                    )
                )
            } else if (item.httpMessage != null) {
                out.add(
                    decodeSingleTcp(
                        seq = seqProvider(),
                        event = event,
                        data = data,
                        isReassembled = true,
                        forcedHttp = item.httpMessage
                    )
                )
            }
        }
        return out
    }

    fun clearTcpFlow(flowKey: String) {
        tcpFlows.remove(flowKey)
    }

    fun decode(seq: Long, event: RawPacketEvent): DecodedPacket {
        val hex = event.payload.toHex(limit = 512)
        if (event.payload.isEmpty()) {
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = event.protocol,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = event.dstIp,
                dstPort = event.dstPort,
                payloadLength = 0,
                payloadHex = "",
                ipPacket = event.ipPacket,
                decoded = false,
                decodeMethod = "EMPTY",
                summary = "Empty payload"
            )
        }

        return if (event.protocol == ProtocolType.UDP) {
            decodeUdp(seq, event, hex)
        } else {
            decodeSingleTcp(seq, event, event.payload, isReassembled = false)
        }
    }

    fun redecodeCapturedPacket(pkt: DecodedPacket): DecodedPacket {
        if (pkt.decoded || pkt.ipPacket.isEmpty()) return pkt
        val parsedIp = com.nettrace.vpncapture.vpn.IpPacketCodec.parse(pkt.ipPacket, pkt.ipPacket.size) ?: return pkt
        if (parsedIp.payloadLength <= 0 || parsedIp.payloadOffset + parsedIp.payloadLength > pkt.ipPacket.size) {
            return pkt
        }
        val payload = pkt.ipPacket.copyOfRange(parsedIp.payloadOffset, parsedIp.payloadOffset + parsedIp.payloadLength)
        val hex = payload.toHex(limit = 512)

        if (pkt.protocol == ProtocolType.UDP) {
            val event = RawPacketEvent(
                timestampMs = pkt.timestampMs,
                protocol = pkt.protocol,
                direction = pkt.direction,
                srcIp = pkt.srcIp,
                srcPort = pkt.srcPort,
                dstIp = pkt.dstIp,
                dstPort = pkt.dstPort,
                ipPacket = pkt.ipPacket,
                payload = payload
            )
            return decodeUdp(pkt.seq, event, hex)
        }

        if (looksLikeTlsRecord(payload)) return pkt
        val event = RawPacketEvent(
            timestampMs = pkt.timestampMs,
            protocol = pkt.protocol,
            direction = pkt.direction,
            srcIp = pkt.srcIp,
            srcPort = pkt.srcPort,
            dstIp = pkt.dstIp,
            dstPort = pkt.dstPort,
            ipPacket = pkt.ipPacket,
            payload = payload
        )

        val retried = decodeSingleTcp(pkt.seq, event, payload, isReassembled = false)
        return if (retried.decoded) retried else pkt
    }

    private fun buildTlsPacket(seq: Long, event: RawPacketEvent, data: ByteArray, hex: String): DecodedPacket {
        return DecodedPacket(
            seq = seq,
            timestampMs = event.timestampMs,
            protocol = event.protocol,
            direction = event.direction,
            srcIp = event.srcIp,
            srcPort = event.srcPort,
            dstIp = event.dstIp,
            dstPort = event.dstPort,
            payloadLength = data.size,
            payloadHex = hex,
            ipPacket = event.ipPacket,
            decoded = false,
            decodeMethod = "TLS_HTTPS",
            summary = "TLS HTTPS encrypted (${data.size}B) · SSL protects /MajorLogin",
            actionTag = "TLS_HTTPS",
            actionDetail = "TLS/SSL encrypted HTTPS (passive VPN cannot decrypt SSL)",
            category = CaptureStore.resolveCategory("TLS_HTTPS"),
            labelSource = "known_cmd",
            error = "HTTPS uses TLS encryption; passive capture cannot read SSL without plain HTTP or manual keys."
        )
    }

    private fun decodeJwtClaims(token: String): JSONObject? {
        val parts = token.split('.')
        if (parts.size < 2) return null
        return try {
            val raw = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            JSONObject(String(raw, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeSingleTcp(
        seq: Long,
        event: RawPacketEvent,
        data: ByteArray,
        isReassembled: Boolean,
        forcedHttp: ParsedHttpPacket? = null
    ): DecodedPacket {
        val hex = data.toHex(limit = 512)
        if (forcedHttp == null && looksLikeTlsRecord(data)) {
            CaptureStore.recordTlsSeen()
            return buildTlsPacket(seq, event, data, hex)
        }

        val activeSessionKey = parseHexBytes(config.aesKeyHex, 16) ?: discoveredSessionKey
        val activeSessionIv = parseHexBytes(config.aesIvHex, 16) ?: discoveredSessionIv

        // 0. Check 2-byte 0x0219 TCP Keepalive
        if (forcedHttp == null && data.size == 2 && (data[0].toInt() and 0xFF) == 0x02 && (data[1].toInt() and 0xFF) == 0x19) {
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = event.protocol,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = event.dstIp,
                dstPort = event.dstPort,
                payloadLength = 2,
                payloadHex = hex,
                ipPacket = event.ipPacket,
                decoded = true,
                decodeMethod = "KEEPALIVE",
                summary = "TCP 0219 keepalive (2B)",
                actionTag = "TCP_PING",
                actionDetail = "TCP 0x0219 session keepalive",
                category = CaptureStore.resolveCategory("TCP_PING"),
                labelSource = "known_cmd"
            )
        }

        // 1. Check C2S Auth JWT frames (0x8419, 0x8019, 0x7219, 0x8819, 0x6D19, 0x7D19)
        if (forcedHttp == null && event.direction == Direction.C2S && data.size >= 18 && (data[1].toInt() and 0xFF) == 0x19) {
            val msg = data[0].toInt() and 0xFF
            val hdrLen = AUTH_FRAME_HEADERS[msg]
            if (hdrLen != null && data.size >= hdrLen) {
                val uid = ByteBuffer.wrap(data, 2, 8).order(ByteOrder.BIG_ENDIAN).long
                val ts = ByteBuffer.wrap(data, 10, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val ct = data.copyOfRange(hdrLen, data.size)
                var plainHex: String? = null
                var jwtSummary: String? = null
                var decodedAuth = false
                if (activeSessionKey != null && activeSessionIv != null && ct.size >= 16 && ct.size % 16 == 0) {
                    val pt = aesDecryptCbc(ct, activeSessionKey, activeSessionIv)
                    val txt = if (pt != null) tryDecodePrintableUtf8(pt) else null
                    if (pt != null && txt != null) {
                        decodedAuth = true
                        plainHex = pt.toHex()
                        if (txt.startsWith("eyJ")) {
                            val claims = decodeJwtClaims(txt)
                            jwtSummary = claims?.toString() ?: txt.take(160)
                        } else {
                            jwtSummary = txt.take(160)
                        }
                    }
                }
                return DecodedPacket(
                    seq = seq,
                    timestampMs = event.timestampMs,
                    protocol = event.protocol,
                    direction = event.direction,
                    srcIp = event.srcIp,
                    srcPort = event.srcPort,
                    dstIp = event.dstIp,
                    dstPort = event.dstPort,
                    payloadLength = data.size,
                    payloadHex = hex,
                    ipPacket = event.ipPacket,
                    decoded = decodedAuth,
                    decodeMethod = if (decodedAuth) "AUTH_SESSION@$hdrLen" else "AUTH_FRAME@$hdrLen",
                    summary = buildString {
                        append("Auth %02x19 · UID=%d".format(Locale.US, msg, uid))
                        if (decodedAuth) append(" · JWT decrypted")
                        else append(" · auth frame (${ct.size}B)")
                    },
                    actionTag = "TCP_AUTH",
                    actionDetail = jwtSummary ?: "C2S Auth %02x19 (UID=$uid, ts=$ts)".format(Locale.US, msg),
                    category = CaptureStore.resolveCategory("TCP_AUTH"),
                    labelSource = "known_cmd",
                    plainHex = plainHex,
                    capturedUid = uid.toString()
                )
            }
        }

        // 2. Check S2C [1B type][4B big-endian length][body] frames (0x0300, 0x0e00, 0x1d00, 0x0500, etc.)
        if (forcedHttp == null && event.direction == Direction.S2C && data.size >= 5) {
            val declared = readU32BE(data, 1)
            val body = data.copyOfRange(5, data.size)
            if (declared == body.size && body.isNotEmpty()) {
                val frameTypeHex = "%02X%02X".format(Locale.US, data[0].toInt() and 0xFF, data[1].toInt() and 0xFF)
                val prefix = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                val reasmSuffix = if (isReassembled) " · reassembled ${data.size}B" else ""
                if (isValidProtobuf(body)) {
                    val tree = decodeProtobufRecursive(body)
                    val gotSessionKey = tryExtractSessionKeys(body, "", "tcp_${frameTypeHex.lowercase(Locale.US)}")
                    if (tree.isNotEmpty()) {
                        if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
                        val (tag, detail, src) = if (gotSessionKey) {
                            Classification("SESSION_KEY", "Captured TCP Session Key + IV ($frameTypeHex)", "known_cmd")
                        } else {
                            classifyTcp(prefix, data.size, tree, false)
                        }
                        val (uidStr, nickStr) = extractPlayerIdentities(tree)
                        return DecodedPacket(
                            seq = seq,
                            timestampMs = event.timestampMs,
                            protocol = event.protocol,
                            direction = event.direction,
                            srcIp = event.srcIp,
                            srcPort = event.srcPort,
                            dstIp = event.dstIp,
                            dstPort = event.dstPort,
                            payloadLength = data.size,
                            payloadHex = hex,
                            ipPacket = event.ipPacket,
                            decoded = true,
                            decodeMethod = "PLAIN_0x%02X".format(Locale.US, data[0].toInt() and 0xFF),
                            summary = "Frame $frameTypeHex · Protobuf (${tree.size} fields)$reasmSuffix",
                            actionTag = tag,
                            actionDetail = detail,
                            category = CaptureStore.resolveCategory(tag),
                            labelSource = src,
                            plainHex = body.toHex(),
                            protobufTree = tree,
                            capturedUid = uidStr,
                            capturedNickname = nickStr
                        )
                    }
                }
                val text = tryDecodePrintableUtf8(body)
                if (text != null) {
                    val (uidStr, nickStr) = extractPlayerIdentities(null, text)
                    return DecodedPacket(
                        seq = seq,
                        timestampMs = event.timestampMs,
                        protocol = event.protocol,
                        direction = event.direction,
                        srcIp = event.srcIp,
                        srcPort = event.srcPort,
                        dstIp = event.dstIp,
                        dstPort = event.dstPort,
                        payloadLength = data.size,
                        payloadHex = hex,
                        ipPacket = event.ipPacket,
                        decoded = true,
                        decodeMethod = "TEXT_0x%02X".format(Locale.US, data[0].toInt() and 0xFF),
                        summary = "Text $frameTypeHex (${body.size}B)$reasmSuffix: ${text.take(64)}",
                        actionTag = "LOBBY_FRAME",
                        actionDetail = text.take(160),
                        category = CaptureStore.resolveCategory("LOBBY_FRAME"),
                        labelSource = "known_cmd",
                        plainHex = body.toHex(),
                        capturedUid = uidStr,
                        capturedNickname = nickStr
                    )
                }
                if (body.size >= 16 && body.size % 16 == 0) {
                    val keyPairs = buildList {
                        if (activeSessionKey != null && activeSessionIv != null) {
                            add(Triple("S2C_SESSION@5", activeSessionKey, activeSessionIv))
                        }
                        add(Triple("S2C_STATIC@5", STATIC_AES_KEY, STATIC_AES_IV))
                    }
                    for ((methodLabel, k, v) in keyPairs) {
                        val pt = aesDecryptCbc(body, k, v) ?: continue
                        if (!isValidProtobuf(pt)) continue
                        val tree = decodeProtobufRecursive(pt)
                        if (tree.isEmpty()) continue
                        val keyFound = tryExtractSessionKeys(pt, "", methodLabel.lowercase(Locale.US))
                        if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
                        val (tag, detail, src) = if (keyFound) {
                            Classification("SESSION_KEY", "Captured Session Key + IV via $methodLabel", "known_cmd")
                        } else {
                            classifyTcp(prefix, data.size, tree, false)
                        }
                        val (uidStr, nickStr) = extractPlayerIdentities(tree)
                        return DecodedPacket(
                            seq = seq,
                            timestampMs = event.timestampMs,
                            protocol = event.protocol,
                            direction = event.direction,
                            srcIp = event.srcIp,
                            srcPort = event.srcPort,
                            dstIp = event.dstIp,
                            dstPort = event.dstPort,
                            payloadLength = data.size,
                            payloadHex = hex,
                            ipPacket = event.ipPacket,
                            decoded = true,
                            decodeMethod = methodLabel,
                            summary = "$methodLabel · Frame $frameTypeHex · Protobuf (${tree.size} fields)$reasmSuffix",
                            actionTag = tag,
                            actionDetail = detail,
                            category = CaptureStore.resolveCategory(tag),
                            labelSource = src,
                            plainHex = pt.toHex(),
                            protobufTree = tree,
                            capturedUid = uidStr,
                            capturedNickname = nickStr
                        )
                    }
                }
            }
        }

        // 3. Check C2S 0x19 framed AES-128-CBC + Protobuf ([1B msg][0x19][4B len][ct])
        if (forcedHttp == null && event.direction == Direction.C2S && data.size >= 22 && (data[1].toInt() and 0xFF) == 0x19) {
            val ct = data.copyOfRange(6, data.size)
            if (ct.size >= 16 && ct.size % 16 == 0) {
                val keyPairs = buildList {
                    if (activeSessionKey != null && activeSessionIv != null) {
                        add(Triple("SESSION@6", activeSessionKey, activeSessionIv))
                    }
                    add(Triple("STATIC@6", STATIC_AES_KEY, STATIC_AES_IV))
                }
                for ((methodLabel, k, v) in keyPairs) {
                    val pt = aesDecryptCbc(ct, k, v) ?: continue
                    if (!isValidProtobuf(pt)) continue
                    val tree = decodeProtobufRecursive(pt)
                    if (tree.isEmpty()) continue
                    val keyFound = tryExtractSessionKeys(pt, "", methodLabel.lowercase(Locale.US))
                    if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
                    val (tag, detail, src) = if (keyFound) {
                        Classification("SESSION_KEY", "Captured Session Key + IV via $methodLabel", "known_cmd")
                    } else {
                        classifyTcp(null, data.size, tree, false)
                    }
                    val (uidStr, nickStr) = extractPlayerIdentities(tree)
                    return DecodedPacket(
                        seq = seq,
                        timestampMs = event.timestampMs,
                        protocol = event.protocol,
                        direction = event.direction,
                        srcIp = event.srcIp,
                        srcPort = event.srcPort,
                        dstIp = event.dstIp,
                        dstPort = event.dstPort,
                        payloadLength = data.size,
                        payloadHex = hex,
                        ipPacket = event.ipPacket,
                        decoded = true,
                        decodeMethod = methodLabel,
                        summary = "$methodLabel · Protobuf (${tree.size} fields)",
                        actionTag = tag,
                        actionDetail = detail,
                        category = CaptureStore.resolveCategory(tag),
                        labelSource = src,
                        plainHex = pt.toHex(),
                        protobufTree = tree,
                        capturedUid = uidStr,
                        capturedNickname = nickStr
                    )
                }
            }
        }

        // 4. Check HTTP plaintext (reassembled full HTTP body or immediate HTTP packet)
        val httpMsg = forcedHttp ?: parseSingleHttpPacket(data)
        if (httpMsg != null) {
            val decompressedBody = if (httpMsg.body.isNotEmpty()) {
                decompressHttpBody(httpMsg.body, httpMsg.contentEncoding)
            } else ByteArray(0)
            val keyFound = tryExtractSessionKeys(
                raw = decompressedBody,
                contentEncoding = httpMsg.contentEncoding,
                sourcePrefix = "http:${httpMsg.firstLine.take(40)}"
            ) || (decompressedBody !== httpMsg.body && tryExtractSessionKeys(
                raw = httpMsg.body,
                contentEncoding = "",
                sourcePrefix = "http_raw:${httpMsg.firstLine.take(40)}"
            ))

            val bodyTree = if (decompressedBody.isNotEmpty() && isValidProtobuf(decompressedBody)) {
                decodeProtobufRecursive(decompressedBody)
            } else emptyList()
            if (bodyTree.isNotEmpty() && config.autoDetectRudp) {
                passivelyInspectMatchFrame(bodyTree)
            }

            val httpUtf8 = if (decompressedBody.isNotEmpty() && bodyTree.isEmpty()) {
                tryDecodePrintableUtf8(decompressedBody)
            } else null
            val (uidStr, nickStr) = extractPlayerIdentities(bodyTree.takeIf { it.isNotEmpty() }, httpUtf8)
            val tag = if (keyFound) "SESSION_KEY" else "HTTP_API"
            val detail = when {
                keyFound -> "Captured Session Key + IV from ${httpMsg.firstLine.take(48)}"
                httpMsg.body.isNotEmpty() -> "HTTP ${httpMsg.firstLine.take(48)} (body ${decompressedBody.size}B)"
                else -> "Lobby / Login HTTP: ${httpMsg.firstLine.take(56)}"
            }
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = event.protocol,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = event.dstIp,
                dstPort = event.dstPort,
                payloadLength = data.size,
                payloadHex = hex,
                ipPacket = event.ipPacket,
                decoded = true,
                decodeMethod = if (keyFound) "HTTP_KEY" else "HTTP",
                summary = if (keyFound) "SESSION KEY + IV EXTRACTED · ${httpMsg.firstLine.take(60)}" else httpMsg.firstLine.take(96),
                actionTag = tag,
                actionDetail = detail,
                category = CaptureStore.resolveCategory(tag),
                labelSource = "known_cmd",
                plainHex = if (decompressedBody.isNotEmpty()) decompressedBody.toHex() else data.toHex(),
                protobufTree = bodyTree.takeIf { it.isNotEmpty() },
                capturedUid = uidStr,
                capturedNickname = nickStr
            )
        }

        // 5. Check raw Protobuf (strict full-buffer validation)
        if (looksLikeProto(data) && isValidProtobuf(data)) {
            val tree = decodeProtobufRecursive(data)
            if (tree.isNotEmpty()) {
                val keyFound = tryExtractSessionKeys(data, "", "tcp_raw_proto")
                if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
                val (tag, detail, src) = if (keyFound) {
                    Classification("SESSION_KEY", "Captured TCP Session Key + IV from raw Protobuf", "known_cmd")
                } else {
                    classifyTcp(null, data.size, tree, false)
                }
                val (uidStr, nickStr) = extractPlayerIdentities(tree)
                return DecodedPacket(
                    seq = seq,
                    timestampMs = event.timestampMs,
                    protocol = event.protocol,
                    direction = event.direction,
                    srcIp = event.srcIp,
                    srcPort = event.srcPort,
                    dstIp = event.dstIp,
                    dstPort = event.dstPort,
                    payloadLength = data.size,
                    payloadHex = hex,
                    ipPacket = event.ipPacket,
                    decoded = true,
                    decodeMethod = "RAW_PROTO",
                    summary = "Protobuf (%d fields)".format(tree.size),
                    actionTag = tag,
                    actionDetail = detail,
                    category = CaptureStore.resolveCategory(tag),
                    labelSource = src,
                    plainHex = data.toHex(),
                    protobufTree = tree,
                    capturedUid = uidStr,
                    capturedNickname = nickStr
                )
            }
        }

        // 6. Session AES-128-CBC (user-configured or passively captured)
        if (activeSessionKey != null && activeSessionIv != null) {
            tryDecryptTcpAes(
                seq = seq,
                event = event,
                hex = hex,
                data = data,
                key = activeSessionKey,
                iv = activeSessionIv,
                label = "SESSION_AES"
            )?.let { return it }
        }

        // 7. Static Free Fire Login/Lobby AES-128-CBC
        tryDecryptTcpAes(
            seq = seq,
            event = event,
            hex = hex,
            data = data,
            key = STATIC_AES_KEY,
            iv = STATIC_AES_IV,
            label = "STATIC_AES"
        )?.let { return it }

        // 8. Fallback scan if a split TCP segment contains /MajorLogin key+IV fields
        if (data.size >= 36 && tryExtractSessionKeys(data, "", "tcp_chunk_scan")) {
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = event.protocol,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = event.dstIp,
                dstPort = event.dstPort,
                payloadLength = data.size,
                payloadHex = hex,
                ipPacket = event.ipPacket,
                decoded = true,
                decodeMethod = "KEY_SCAN",
                summary = "Extracted TCP Session Key + IV from TCP segment (${data.size}B)",
                actionTag = "SESSION_KEY",
                actionDetail = "Captured Session Key + IV from TCP payload",
                category = CaptureStore.resolveCategory("SESSION_KEY"),
                labelSource = "known_cmd",
                plainHex = data.toHex()
            )
        }

        val (rawTag, rawDetail, rawSrc) = classifyTcp(null, data.size, null, true)
        return DecodedPacket(
            seq = seq,
            timestampMs = event.timestampMs,
            protocol = event.protocol,
            direction = event.direction,
            srcIp = event.srcIp,
            srcPort = event.srcPort,
            dstIp = event.dstIp,
            dstPort = event.dstPort,
            payloadLength = data.size,
            payloadHex = hex,
            ipPacket = event.ipPacket,
            decoded = false,
            decodeMethod = "RAW_TCP",
            summary = "TCP payload (${data.size}B)",
            actionTag = rawTag,
            actionDetail = rawDetail,
            category = CaptureStore.resolveCategory(rawTag),
            labelSource = rawSrc
        )
    }

    private fun tryDecryptTcpAes(
        seq: Long,
        event: RawPacketEvent,
        hex: String,
        data: ByteArray,
        key: ByteArray,
        iv: ByteArray,
        label: String
    ): DecodedPacket? {
        for (offset in AES_OFFSETS) {
            if (offset >= data.size) continue
            val subLen = data.size - offset
            if (subLen < 16 || subLen % 16 != 0) continue
            val pt = aesDecryptCbc(data.copyOfRange(offset, data.size), key, iv) ?: continue
            if (!looksLikeProto(pt) || !isValidProtobuf(pt)) continue
            val tree = decodeProtobufRecursive(pt)
            if (tree.isEmpty()) continue
            val keyFound = tryExtractSessionKeys(pt, "", "${label.lowercase(Locale.US)}@$offset")
            if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
            val (tag, detail, src) = if (keyFound) {
                Classification("SESSION_KEY", "Captured Session Key + IV via $label@$offset", "known_cmd")
            } else {
                classifyTcp(null, data.size, tree, false)
            }
            val (uidStr, nickStr) = extractPlayerIdentities(tree)
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = event.protocol,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = event.dstIp,
                dstPort = event.dstPort,
                payloadLength = data.size,
                payloadHex = hex,
                ipPacket = event.ipPacket,
                decoded = true,
                decodeMethod = "$label@$offset",
                summary = "$label@$offset · Protobuf (${tree.size} fields)",
                actionTag = tag,
                actionDetail = detail,
                category = CaptureStore.resolveCategory(tag),
                labelSource = src,
                plainHex = pt.toHex(),
                protobufTree = tree,
                capturedUid = uidStr,
                capturedNickname = nickStr
            )
        }
        return null
    }

    private fun decodeUdp(seq: Long, event: RawPacketEvent, hex: String): DecodedPacket {
        val data = event.payload
        if (event.dstPort == 53 || event.srcPort == 53) {
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = event.protocol,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = event.dstIp,
                dstPort = event.dstPort,
                payloadLength = data.size,
                payloadHex = hex,
                ipPacket = event.ipPacket,
                decoded = true,
                decodeMethod = "DNS",
                summary = "DNS ${event.direction} (${data.size}B)",
                actionTag = "DNS",
                actionDetail = "Domain name lookup",
                category = CaptureStore.resolveCategory("DNS"),
                labelSource = "known_cmd"
            )
        }

        if (data.size < 8) {
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = event.protocol,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = event.dstIp,
                dstPort = event.dstPort,
                payloadLength = data.size,
                payloadHex = hex,
                ipPacket = event.ipPacket,
                decoded = false,
                decodeMethod = "UDP_SHORT",
                summary = "Short UDP (${data.size}B)",
                actionTag = "KEEPALIVE",
                actionDetail = "Short control datagram",
                category = CaptureStore.resolveCategory("KEEPALIVE"),
                labelSource = "auto_analysis"
            )
        }

        val crc7Ok = (data[1].toInt() and 0x7F) == crc7(data, 2, data.size)

        // Path 1: User-configured or passively-discovered TEA key + mask
        val activeTeaKey = parseHexBytes(config.teaKeyHex, 16) ?: discoveredTeaKey
        val activeMask = config.udpMask.takeIf { it.length == 5 } ?: discoveredMask

        if (activeTeaKey != null) {
            val xorKey = activeTeaKey[0].toInt() and 0xFF
            val orderedLayouts = buildList {
                if (activeMask != null) {
                    val custom = activeMask.map { it - '0' }.toIntArray()
                    add("RUDP" to custom)
                }
                addAll(RUDP_LAYOUTS)
            }

            for ((modeName, layout) in orderedLayouts) {
                val hdr = parseUdpHeader(data, layout, xorKey) ?: continue
                if (hdr.flags > 7 || hdr.sendOption > 7) continue
                if (hdr.length != data.size - hdr.headerLen) continue
                val body = data.copyOfRange(hdr.headerLen, data.size)
                val encrypted = (hdr.flags and 1) != 0

                val content: ByteArray? = if (encrypted) {
                    if (body.size < 8 || body.size % 8 != 0) null
                    else oicqUnpad(teaCbcDecrypt(body, activeTeaKey))
                } else {
                    body
                }

                if (content != null) {
                    val tree = decodeProtobufRecursive(content)
                    val cmdName = CMD_NAMES[hdr.cmd] ?: "CMD_${hdr.cmd}"
                    val info = UdpHeaderInfo(
                        sendOption = hdr.sendOption,
                        cmd = hdr.cmd,
                        cmdName = cmdName,
                        orderId = hdr.orderId,
                        flags = hdr.flags,
                        length = hdr.length,
                        headerLen = hdr.headerLen,
                        layout = layout.joinToString(""),
                        mode = modeName,
                        crc7Ok = crc7Ok,
                        bruteForced = false
                    )
                    val (tag, detail, src) = classifyUdp(event.timestampMs, event.direction, data.size, info, tree)
                    val (uidStr, nickStr) = extractPlayerIdentities(tree)
                    return DecodedPacket(
                        seq = seq,
                        timestampMs = event.timestampMs,
                        protocol = event.protocol,
                        direction = event.direction,
                        srcIp = event.srcIp,
                        srcPort = event.srcPort,
                        dstIp = event.dstIp,
                        dstPort = event.dstPort,
                        payloadLength = data.size,
                        payloadHex = hex,
                        ipPacket = event.ipPacket,
                        decoded = true,
                        decodeMethod = "TEA_RUDP",
                        summary = "$cmdName (${hdr.cmd}) · ${info.layout} · ${if (crc7Ok) "CRC7 OK" else "CRC7 BAD"} · ${tree.size} proto fields",
                        actionTag = tag,
                        actionDetail = detail,
                        category = CaptureStore.resolveCategory(tag),
                        labelSource = src,
                        udpHeader = info,
                        plainHex = content.toHex(),
                        protobufTree = tree.takeIf { it.isNotEmpty() },
                        capturedUid = uidStr,
                        capturedNickname = nickStr
                    )
                }
            }
        }

        // Path 2: Cached brute-force fast path + full XOR/layout brute force
        if (config.autoDetectRudp) {
            val cachedHit = cachedBruteMatch?.let { (ck, cname, clayout) ->
                val h = parseUdpHeader(data, clayout, ck)
                if (h != null && h.flags <= 7 && h.sendOption <= 7 && h.length == data.size - h.headerLen) {
                    BruteMatch(h, "$cname(cached)", clayout, ck, 100)
                } else null
            }
            val brute = cachedHit ?: bruteForceUdpHeader(data, crc7Ok)?.also {
                cachedBruteMatch = Triple(it.xorByte, it.mode, it.layout)
            }
            if (brute != null) {
                val (hdr, modeName, layout, xorByte) = brute
                val body = data.copyOfRange(hdr.headerLen, data.size)
                val encrypted = (hdr.flags and 1) != 0
                val tree = if (!encrypted && body.size in 2..16384 && isValidProtobuf(body)) {
                    decodeProtobufRecursive(body)
                } else emptyList()
                val cmdName = CMD_NAMES[hdr.cmd] ?: "CMD_${hdr.cmd}"
                val info = UdpHeaderInfo(
                    sendOption = hdr.sendOption,
                    cmd = hdr.cmd,
                    cmdName = cmdName,
                    orderId = hdr.orderId,
                    flags = hdr.flags,
                    length = hdr.length,
                    headerLen = hdr.headerLen,
                    layout = layout.joinToString(""),
                    mode = "$modeName(auto)",
                    crc7Ok = crc7Ok,
                    bruteForced = true,
                    xorByte = xorByte
                )
                val (tag, detail, src) = classifyUdp(event.timestampMs, event.direction, data.size, info, tree)
                val (uidStr, nickStr) = extractPlayerIdentities(tree)
                return DecodedPacket(
                    seq = seq,
                    timestampMs = event.timestampMs,
                    protocol = event.protocol,
                    direction = event.direction,
                    srcIp = event.srcIp,
                    srcPort = event.srcPort,
                    dstIp = event.dstIp,
                    dstPort = event.dstPort,
                    payloadLength = data.size,
                    payloadHex = hex,
                    ipPacket = event.ipPacket,
                    decoded = true,
                    decodeMethod = "RUDP_AUTO",
                    summary = "$cmdName (${hdr.cmd}) · XOR 0x%02X · layout ${info.layout} · ${if (encrypted) "TEA encrypted (add key)" else "plain"}".format(xorByte),
                    actionTag = tag,
                    actionDetail = detail,
                    category = CaptureStore.resolveCategory(tag),
                    labelSource = src,
                    udpHeader = info,
                    plainHex = if (!encrypted) body.toHex() else null,
                    protobufTree = tree.takeIf { it.isNotEmpty() },
                    capturedUid = uidStr,
                    capturedNickname = nickStr,
                    error = if (encrypted) "Header decoded; configure 16-byte TEA key to decrypt payload" else null
                )
            }
        }

        val rawTag = if (event.direction == Direction.C2S) "UDP_C2S" else "UDP_S2C"
        return DecodedPacket(
            seq = seq,
            timestampMs = event.timestampMs,
            protocol = event.protocol,
            direction = event.direction,
            srcIp = event.srcIp,
            srcPort = event.srcPort,
            dstIp = event.dstIp,
            dstPort = event.dstPort,
            payloadLength = data.size,
            payloadHex = hex,
            ipPacket = event.ipPacket,
            decoded = false,
            decodeMethod = "RAW_UDP",
            summary = "UDP payload (${data.size}B) · ${if (crc7Ok) "CRC7 OK" else "raw"}",
            actionTag = rawTag,
            actionDetail = "Unmatched raw UDP datagram",
            category = CaptureStore.resolveCategory(rawTag),
            labelSource = "auto_analysis"
        )
    }

    private fun passivelyInspectMatchFrame(tree: List<ProtoField>) {
        var foundKey: ByteArray? = null
        var foundMask: String? = null

        fun walk(fields: List<ProtoField>) {
            for (f in fields) {
                when (f.wireType) {
                    "STRING" -> {
                        if (f.value.length == 32 && f.value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                            if (foundKey == null) foundKey = parseHexBytes(f.value, 16)
                        } else if (f.value.length == 5 && f.value.toCharArray().sorted().joinToString("") == "01234") {
                            if (foundMask == null) foundMask = f.value
                        }
                    }
                    "BYTES" -> {
                        if (foundKey == null && f.value.length == 32) {
                            foundKey = parseHexBytes(f.value, 16)
                        } else if (foundKey == null && f.value.length == 64) {
                            // 32-byte key blob (matches udpcapture: split 0..16 & 16..32)
                            foundKey = parseHexBytes(f.value.substring(0, 32), 16)
                        }
                    }
                    "MESSAGE" -> f.nested?.let { walk(it) }
                }
            }
        }
        walk(tree)

        val fk = foundKey
        val fm = foundMask
        var updated = false
        if (fk != null) {
            val prevKey = discoveredTeaKey
            val isNewKey = prevKey == null || !prevKey.contentEquals(fk)
            discoveredTeaKey = fk
            if (isNewKey) clearBruteCache()
            updated = true
        }
        if (fm != null) {
            discoveredMask = fm
            updated = true
        }
        val activeKey = fk ?: discoveredTeaKey
        if (updated && activeKey != null) {
            val activeMask = fm ?: discoveredMask ?: confirmedBruteKey?.second ?: "auto"
            CaptureStore.recordUdpKey(
                keyHex = activeKey.toHex(),
                mask = activeMask,
                source = "passive_0300_0e00"
            )
        }
    }

    private data class Classification(
        val tag: String,
        val detail: String,
        val labelSource: String
    )

    private fun classifyTcp(
        prefix: Int?,
        payloadSize: Int,
        tree: List<ProtoField>?,
        isRaw: Boolean
    ): Classification {
        if (isRaw) {
            return if (payloadSize <= 24) Classification("TCP_PING", "Small TCP keepalive/ack", "auto_analysis")
            else Classification("TCP_STREAM", "Encrypted/binary lobby or TLS stream", "auto_analysis")
        }
        if (tree != null) {
            var hasIpPort = false
            var hasKeyOrMask = false
            fun scan(fields: List<ProtoField>) {
                for (f in fields) {
                    if (f.wireType == "STRING") {
                        if (Regex("""^\d{1,3}(\.\d{1,3}){3}:\d{1,5}$""").matches(f.value)) hasIpPort = true
                        if (f.value.length == 32 && f.value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) hasKeyOrMask = true
                        if (f.value.length == 5 && f.value.toCharArray().sorted().joinToString("") == "01234") hasKeyOrMask = true
                    } else if (f.wireType == "MESSAGE" && f.nested != null) {
                        scan(f.nested)
                    }
                }
            }
            scan(tree)
            if (hasIpPort || hasKeyOrMask) {
                return Classification("MATCH_ROUTE", "Match server endpoint & UDP key/mask assignment", "known_cmd")
            }
        }
        return if (prefix != null) {
            Classification("LOBBY_FRAME", "TCP %04x lobby/matchmaking protobuf".format(prefix), "known_cmd")
        } else {
            Classification("LOBBY_PROTO", "Lobby/account protobuf message", "auto_analysis")
        }
    }

    private fun classifyUdp(
        timestampMs: Long,
        direction: Direction,
        payloadLen: Int,
        hdr: UdpHeaderInfo,
        tree: List<ProtoField>
    ): Classification {
        val isNonSkillCmd = hdr.cmd in NON_SKILL_CMDS

        // 1. User-pinned custom label takes highest priority (never allow fake skill CMDs into SKILL)
        CaptureStore.getCmdLabel(hdr.cmd)?.let { pinned ->
            if (!(isNonSkillCmd && CaptureStore.resolveCategory(pinned) == "SKILL")) {
                return Classification(pinned, "Pinned by user (CMD ${hdr.cmd})", "user_pinned")
            }
        }

        // 2. Known Free Fire RUDP control & lifecycle CMDs
        when (hdr.cmd) {
            1 -> return Classification("HANDSHAKE", "RUDP session handshake (HELLO)", "known_cmd")
            2 -> return Classification("ACK", "Reliable UDP acknowledgment", "known_cmd")
            3 -> return Classification("PING", "Match latency heartbeat", "known_cmd")
            101 -> return Classification("ZONE_STATE", "Server zone / match state update (CMD 101)", "known_cmd")
            447 -> return Classification("MATCH_PROC", "Match process/sync command (CMD 447)", "known_cmd")
            448 -> return Classification("MATCH_AUTH", "Match loading/session auth (CMD 448)", "known_cmd")
            849 -> return Classification("WORLD_SYNC", "Bulk world & zone snapshot (CMD 849)", "known_cmd")
        }

        // 3. Real-time per-(direction, cmd) cadence & Protobuf feature analysis
        val cadenceKey = "${direction.name}:${hdr.cmd}"
        val cadence = cadenceMap.computeIfAbsent(cadenceKey) { CmdCadence() }
        val intervalMs: Double
        val count: Int
        val avgLen: Double
        synchronized(cadence) {
            val delta = if (cadence.lastTsMs > 0L && timestampMs >= cadence.lastTsMs) {
                (timestampMs - cadence.lastTsMs).toDouble()
            } else 1000.0
            cadence.lastTsMs = timestampMs
            cadence.count += 1
            cadence.emaIntervalMs = if (cadence.count <= 1) delta else (cadence.emaIntervalMs * 0.65 + delta * 0.35)
            cadence.avgLen = if (cadence.count <= 1) payloadLen.toDouble() else (cadence.avgLen * 0.7 + payloadLen * 0.3)
            intervalMs = cadence.emaIntervalMs
            count = cadence.count
            avgLen = cadence.avgLen
        }

        var fixed32Count = 0
        var floatLikeCount = 0
        var nestedCount = 0
        var hasUidField = false
        var smallCombatVarints = 0
        var skillIdVarints = 0
        fun inspectProto(fields: List<ProtoField>) {
            for (f in fields) {
                when (f.wireType) {
                    "VARINT" -> {
                        val v = f.value.toLongOrNull()
                        if (v != null) {
                            if (v in 10_000_000L..99_999_999_999L) hasUidField = true
                            else if (v in 1000L..999_999L) skillIdVarints++
                            else if (v in 1L..500L) smallCombatVarints++
                        }
                    }
                    "FIXED64" -> {
                        val v = f.value.toLongOrNull()
                        if (v != null && v in 10_000_000L..99_999_999_999L) hasUidField = true
                    }
                    "STRING" -> {
                        val s = f.value.trim()
                        if (s.length in 8..11 && s.all { it in '0'..'9' } && !s.startsWith("0")) {
                            hasUidField = true
                        }
                    }
                    "FIXED32" -> {
                        fixed32Count++
                        val rawBits = f.value.substringBefore(' ').toIntOrNull()
                        if (rawBits != null) {
                            val asFloat = java.lang.Float.intBitsToFloat(rawBits)
                            if (asFloat.isFinite() && abs(asFloat) in 1.0f..4500.0f) {
                                floatLikeCount++
                            }
                        }
                    }
                    "MESSAGE" -> {
                        nestedCount++
                        f.nested?.let { inspectProto(it) }
                    }
                }
            }
        }
        inspectProto(tree)

        val reliable = (hdr.orderId != null && hdr.orderId > 0) || hdr.sendOption >= 2
        val hz = if (intervalMs > 1.0) (1000.0 / intervalMs).roundToInt().coerceAtLeast(1) else 0

        if (direction == Direction.C2S) {
            if (payloadLen <= 22 && intervalMs >= 700.0) {
                return Classification("HEARTBEAT", "Small periodic C2S keepalive", "auto_analysis")
            }
            if (reliable && payloadLen in 20..185) {
                lastC2sActionMs = timestampMs
                val looksLikeSkill = !isNonSkillCmd &&
                    skillIdVarints >= 1 &&
                    intervalMs >= 700.0 &&
                    payloadLen >= 24
                if (looksLikeSkill) {
                    lastC2sSkillMs = timestampMs
                    return Classification("SKILL_ACT?", "Character skill/ability trigger (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
                }
                return Classification("C2S_ACT", "Reliable C2S shot/action (CMD ${hdr.cmd}, order=${hdr.orderId ?: "-"})", "auto_analysis")
            }
            if ((count >= 5 && intervalMs < 200.0 && !reliable && avgLen in 18.0..135.0) ||
                (!reliable && (floatLikeCount >= 2 || fixed32Count >= 2) && payloadLen in 20..140)
            ) {
                return Classification("C2S_MOVE?", "Fast C2S stream (~${hz} pkt/s, CMD ${hdr.cmd})", "auto_analysis")
            }
            if (count >= 5 && intervalMs < 280.0) {
                lastC2sActionMs = timestampMs
                return Classification("C2S_STRM", "Continuous C2S input (~${hz} pkt/s, CMD ${hdr.cmd})", "auto_analysis")
            }
            lastC2sActionMs = timestampMs
            return Classification("C2S_IN", "C2S gameplay packet (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
        } else {
            val withinCombatWindow = (timestampMs - lastC2sActionMs) in 0L..750L
            val withinSkillWindow = (timestampMs - lastC2sSkillMs) in 0L..650L

            if ((floatLikeCount >= 2 && intervalMs >= 950.0 && payloadLen >= 48) ||
                (payloadLen >= 130 && intervalMs >= 1400.0 && !reliable) ||
                (tree.size >= 4 && intervalMs >= 1400.0 && payloadLen >= 110)
            ) {
                return Classification("ZONE_SYNC?", "Periodic S2C zone/world update (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
            }
            if (!isNonSkillCmd &&
                withinSkillWindow &&
                payloadLen in 22..210 &&
                skillIdVarints >= 1
            ) {
                return Classification("SKILL_FX?", "Character skill effect/buff sync (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
            }
            if (payloadLen in 18..220 && (
                    (hasUidField && smallCombatVarints >= 1) ||
                    (nestedCount > 0 && smallCombatVarints >= 2 && intervalMs >= 140.0) ||
                    (withinCombatWindow && (reliable || intervalMs >= 140.0)) ||
                    (reliable && payloadLen in 20..185 && intervalMs in 160.0..2600.0)
                )
            ) {
                val reason = when {
                    hasUidField -> "UID+HP/hit"
                    withinCombatWindow -> "post-shot hit"
                    else -> "reliable combat evt"
                }
                return Classification("DMG_HIT?", "Combat damage/hit feedback ($reason · CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
            }
            if (payloadLen >= 180 || avgLen >= 180.0) {
                return Classification("WORLD_SYNC", "Large S2C world/zone broadcast (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
            }
            if (reliable && payloadLen in 22..175) {
                return Classification("S2C_EVT", "Reliable S2C match event (CMD ${hdr.cmd}, order=${hdr.orderId ?: "-"})", "auto_analysis")
            }
            if (count >= 4 && intervalMs < 250.0) {
                return Classification("S2C_SYNC", "High-rate S2C entity sync (~${hz} pkt/s, CMD ${hdr.cmd})", "auto_analysis")
            }
            if (payloadLen <= 22) {
                return Classification("KEEPALIVE", "Small S2C control packet", "auto_analysis")
            }
            return Classification("S2C_MSG", "S2C match packet (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
        }
    }

    private data class ParsedUdpHeader(
        val sendOption: Int,
        val cmd: Int,
        val orderId: Int?,
        val flags: Int,
        val length: Int,
        val headerLen: Int
    )

    private data class BruteMatch(
        val header: ParsedUdpHeader,
        val mode: String,
        val layout: IntArray,
        val xorByte: Int,
        val score: Int
    )

    private fun parseUdpHeader(data: ByteArray, layout: IntArray, xorKey: Int): ParsedUdpHeader? {
        val v80 = ((xorKey and 0xFF) shl 8) or (xorKey and 0xFF)
        var off = 2
        var sendOption = 0
        var cmd = 0
        var orderId: Int? = null
        var flags = 0
        var length = 0

        for (code in layout) {
            val size = FIELD_SIZES[code]
            if (off + size > data.size) return null
            val v = if (size == 1) {
                (data[off].toInt() and 0xFF) xor xorKey
            } else {
                (((data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)) xor v80) and 0xFFFF
            }
            when (code) {
                0 -> sendOption = v
                1 -> cmd = v
                2 -> orderId = v
                3 -> flags = v
                4 -> length = v
            }
            off += size
        }
        return ParsedUdpHeader(sendOption, cmd, orderId, flags, length, off)
    }

    private fun bruteForceUdpHeader(data: ByteArray, crcOk: Boolean): BruteMatch? {
        confirmedBruteKey?.let { (kHint, layoutStr) ->
            val layout = layoutStr.map { it - '0' }.toIntArray()
            val h = parseUdpHeader(data, layout, kHint)
            if (h != null && h.flags <= 7 && h.sendOption <= 7 && h.length == data.size - h.headerLen) {
                return BruteMatch(h, "RUDP", layout, kHint, 100)
            }
        }

        var best: BruteMatch? = null
        for (k in 0..255) {
            for ((mode, layout) in RUDP_LAYOUTS) {
                val h = parseUdpHeader(data, layout, k) ?: continue
                if (h.flags > 7 || h.sendOption > 7) continue
                if (h.length != data.size - h.headerLen) continue
                val body = data.copyOfRange(h.headerLen, data.size)
                var score = if (crcOk) 5 else 0
                if (h.cmd in CMD_NAMES) score += 30
                val encrypted = (h.flags and 1) != 0
                if (!encrypted && isValidProtobuf(body)) score += 25
                else if (encrypted && body.size % 8 == 0) score += 4

                if (best == null || score > best.score) {
                    best = BruteMatch(h, mode, layout, k, score)
                }
            }
        }

        best?.let {
            val voteKey = it.xorByte to it.layout.joinToString("")
            synchronized(bruteVotes) {
                val count = (bruteVotes[voteKey] ?: 0) + 1
                bruteVotes[voteKey] = count
                if (count >= 3 && confirmedBruteKey == null) {
                    confirmedBruteKey = voteKey
                    com.nettrace.vpncapture.storage.CaptureStore.recordUdpKey(
                        keyHex = "XOR_0x%02X".format(voteKey.first),
                        mask = voteKey.second,
                        source = "rudp_xor_confirmed"
                    )
                }
            }
        }
        return best
    }

    fun crc7(buf: ByteArray, start: Int = 0, end: Int = buf.size): Int {
        var c = 0
        for (i in start until end) {
            val b = buf[i].toInt() and 0xFF
            c = CRC7_TABLE[((2 * c) xor b) and 0xFF] and 0x7F
        }
        return c
    }

    private fun teaDec(v0Init: Long, v1Init: Long, k: LongArray): Pair<Long, Long> {
        var v0 = v0Init
        var v1 = v1Init
        var s = (TEA_DELTA * TEA_ROUNDS) and TEA_MASK
        repeat(TEA_ROUNDS) {
            v1 = (v1 - ((((v0 shl 4) + k[2]) and TEA_MASK) xor ((v0 + s) and TEA_MASK) xor ((v0 ushr 5) + k[3]))) and TEA_MASK
            v0 = (v0 - ((((v1 shl 4) + k[0]) and TEA_MASK) xor ((v1 + s) and TEA_MASK) xor ((v1 ushr 5) + k[1]))) and TEA_MASK
            s = (s - TEA_DELTA) and TEA_MASK
        }
        return v0 to v1
    }

    fun teaCbcDecrypt(body: ByteArray, key: ByteArray): ByteArray {
        val kb = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        val k = longArrayOf(
            kb.int.toLong() and TEA_MASK,
            kb.int.toLong() and TEA_MASK,
            kb.int.toLong() and TEA_MASK,
            kb.int.toLong() and TEA_MASK
        )
        val out = ByteArray(body.size)
        val prevCipher = ByteArray(8)
        val prevInter = ByteArray(8)
        val x = ByteArray(8)

        var i = 0
        while (i + 8 <= body.size) {
            for (j in 0 until 8) x[j] = (body[i + j].toInt() xor prevInter[j].toInt()).toByte()
            val xb = ByteBuffer.wrap(x).order(ByteOrder.LITTLE_ENDIAN)
            val v0 = xb.int.toLong() and TEA_MASK
            val v1 = xb.int.toLong() and TEA_MASK
            val (d0, d1) = teaDec(v0, v1, k)
            val dBytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(d0.toInt()).putInt(d1.toInt()).array()
            for (j in 0 until 8) out[i + j] = (dBytes[j].toInt() xor prevCipher[j].toInt()).toByte()
            System.arraycopy(body, i, prevCipher, 0, 8)
            System.arraycopy(dBytes, 0, prevInter, 0, 8)
            i += 8
        }
        return out
    }

    fun oicqUnpad(padded: ByteArray): ByteArray? {
        if (padded.size < 8) return null
        for (i in 0 until 7) {
            if (padded[padded.size - 1 - i].toInt() != 0) return null
        }
        val padLen = padded[0].toInt() and 0x07
        val start = 3 + padLen
        val end = padded.size - 7
        return if (start in 0..end) padded.copyOfRange(start, end) else null
    }

    private fun aesDecryptCbc(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray? {
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(data)
        } catch (_: Exception) {
            try {
                val cipher = Cipher.getInstance("AES/CBC/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                cipher.doFinal(data)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun decodeProtobufRecursive(data: ByteArray, depth: Int = 0, maxDepth: Int = 8): List<ProtoField> {
        if (depth > maxDepth || data.isEmpty()) return emptyList()
        val fields = mutableListOf<ProtoField>()
        var off = 0
        while (off < data.size) {
            val start = off
            val tagPair = readVarint(data, off) ?: break
            val tag = tagPair.first
            off = tagPair.second
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x07).toInt()
            if (fieldNum <= 0 || fieldNum > 536870911) break

            when (wireType) {
                0 -> {
                    val vp = readVarint(data, off) ?: break
                    off = vp.second
                    fields.add(ProtoField(fieldNum, "VARINT", vp.first.toString()))
                }
                1 -> {
                    if (off + 8 > data.size) break
                    val v = ByteBuffer.wrap(data, off, 8).order(ByteOrder.LITTLE_ENDIAN).long
                    off += 8
                    fields.add(ProtoField(fieldNum, "FIXED64", v.toString()))
                }
                5 -> {
                    if (off + 4 > data.size) break
                    val v = ByteBuffer.wrap(data, off, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    off += 4
                    val f = java.lang.Float.intBitsToFloat(v)
                    val formatted = if (f.isFinite() && abs(f) in 0.01f..10000f) {
                        "$v (float=%.2f)".format(Locale.US, f)
                    } else {
                        v.toString()
                    }
                    fields.add(ProtoField(fieldNum, "FIXED32", formatted))
                }
                2 -> {
                    val lp = readVarint(data, off) ?: break
                    val len = lp.first.toInt()
                    off = lp.second
                    if (len < 0 || off + len > data.size) break
                    val payload = data.copyOfRange(off, off + len)
                    off += len
                    val text = tryDecodePrintableUtf8(payload)
                    if (text != null) {
                        fields.add(ProtoField(fieldNum, "STRING", text))
                    } else {
                        val nested = if (payload.size >= 2 && isValidProtobuf(payload)) {
                            decodeProtobufRecursive(payload, depth + 1, maxDepth)
                        } else emptyList()
                        if (nested.isNotEmpty()) {
                            fields.add(ProtoField(fieldNum, "MESSAGE", "${payload.size}B", nested))
                        } else {
                            fields.add(ProtoField(fieldNum, "BYTES", payload.toHex(128)))
                        }
                    }
                }
                else -> break
            }
            if (off <= start) break
        }
        return fields
    }

    private data class ParsedHttpPacket(
        val firstLine: String,
        val contentEncoding: String,
        val body: ByteArray
    )

    private data class AssembledTcpResult(
        val frameBytes: ByteArray? = null,
        val httpMessage: ParsedHttpPacket? = null,
        val fromMultiChunk: Boolean = false
    )

    private fun readU16BE(buf: ByteArray, off: Int): Int {
        return ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)
    }

    private fun readU32BE(buf: ByteArray, off: Int): Int {
        return ((buf[off].toInt() and 0xFF) shl 24) or
            ((buf[off + 1].toInt() and 0xFF) shl 16) or
            ((buf[off + 2].toInt() and 0xFF) shl 8) or
            (buf[off + 3].toInt() and 0xFF)
    }

    private fun isLikelyS2cFrameHeader(buf: ByteArray): Boolean {
        if (buf.size < 5 || looksLikeTlsRecord(buf) || looksLikeHttp(buf)) return false
        if ((buf[1].toInt() and 0xFF) != 0) return false
        val bodyLen = readU32BE(buf, 1)
        return bodyLen in 1..MAX_TCP_STREAM_BYTES
    }

    private fun looksLikeTlsRecord(data: ByteArray): Boolean {
        if (data.size < 5) return false
        val contentType = data[0].toInt() and 0xFF
        val major = data[1].toInt() and 0xFF
        val minor = data[2].toInt() and 0xFF
        val recLen = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        return contentType in 0x14..0x17 && major == 0x03 && minor in 0x00..0x04 && recLen in 1..16640
    }

    private fun flushTcpFlow(flowKey: String): ByteArray? {
        val state = tcpFlows.remove(flowKey) ?: return null
        synchronized(state) {
            if (state.bytes.isEmpty()) return null
            val rem = state.bytes
            state.bytes = ByteArray(0)
            return rem
        }
    }

    private fun extractOrderedTcpFrames(
        flowKey: String,
        direction: Direction,
        chunk: ByteArray,
        nowMs: Long
    ): List<AssembledTcpResult> {
        if (tcpFlows.size > MAX_TCP_FLOWS) {
            val oldest = tcpFlows.entries.minByOrNull { it.value.updatedAtMs }?.key
            if (oldest != null) tcpFlows.remove(oldest)
        }
        val state = tcpFlows.computeIfAbsent(flowKey) { TcpFlowBuffer() }
        val results = ArrayList<AssembledTcpResult>(2)

        synchronized(state) {
            state.updatedAtMs = nowMs
            val hadBuffered = state.bytes.isNotEmpty()
            val combined = ByteArray(state.bytes.size + chunk.size)
            System.arraycopy(state.bytes, 0, combined, 0, state.bytes.size)
            System.arraycopy(chunk, 0, combined, state.bytes.size, chunk.size)

            state.bytes = if (combined.size > MAX_TCP_STREAM_BYTES) {
                combined.copyOfRange(combined.size - MAX_TCP_STREAM_BYTES, combined.size)
            } else {
                combined
            }

            if (direction == Direction.C2S) {
                if (state.bytes.size >= 2 && (state.bytes[1].toInt() and 0xFF) == 0x19) {
                    while (state.bytes.size >= 2) {
                        val msg = state.bytes[0].toInt() and 0xFF
                        val proto = state.bytes[1].toInt() and 0xFF
                        if (proto != 0x19) {
                            results.add(AssembledTcpResult(frameBytes = state.bytes, fromMultiChunk = hadBuffered))
                            state.bytes = ByteArray(0)
                            break
                        }
                        if (msg == 0x02) {
                            val f = state.bytes.copyOfRange(0, 2)
                            state.bytes = state.bytes.copyOfRange(2, state.bytes.size)
                            results.add(AssembledTcpResult(frameBytes = f, fromMultiChunk = hadBuffered))
                            continue
                        }
                        val authHdrLen = AUTH_FRAME_HEADERS[msg]
                        if (authHdrLen != null) {
                            if (state.bytes.size < authHdrLen) break
                            val bodyLen = if (authHdrLen == 22) {
                                readU32BE(state.bytes, authHdrLen - 4)
                            } else {
                                readU16BE(state.bytes, authHdrLen - 2)
                            }
                            if (bodyLen !in 0..MAX_TCP_STREAM_BYTES) {
                                results.add(AssembledTcpResult(frameBytes = state.bytes, fromMultiChunk = hadBuffered))
                                state.bytes = ByteArray(0)
                                break
                            }
                            val total = authHdrLen + bodyLen
                            if (state.bytes.size < total) break
                            val f = state.bytes.copyOfRange(0, total)
                            state.bytes = state.bytes.copyOfRange(total, state.bytes.size)
                            results.add(AssembledTcpResult(frameBytes = f, fromMultiChunk = hadBuffered || total != chunk.size))
                            continue
                        }
                        if (state.bytes.size < 6) break
                        val bodyLen = readU32BE(state.bytes, 2)
                        if (bodyLen !in 0..MAX_TCP_STREAM_BYTES) {
                            results.add(AssembledTcpResult(frameBytes = state.bytes, fromMultiChunk = hadBuffered))
                            state.bytes = ByteArray(0)
                            break
                        }
                        val total = 6 + bodyLen
                        if (state.bytes.size < total) break
                        val f = state.bytes.copyOfRange(0, total)
                        state.bytes = state.bytes.copyOfRange(total, state.bytes.size)
                        results.add(AssembledTcpResult(frameBytes = f, fromMultiChunk = hadBuffered || total != chunk.size))
                    }
                    return results
                }
            } else {
                // S2C framing: [1B frame_type][4B big-endian length][body]
                if (state.bytes.size in 2..4 && (state.bytes[1].toInt() and 0xFF) == 0 && !looksLikeHttp(state.bytes)) {
                    return results
                }
                if (state.bytes.size >= 5 && isLikelyS2cFrameHeader(state.bytes)) {
                    while (state.bytes.size >= 5 && isLikelyS2cFrameHeader(state.bytes)) {
                        val bodyLen = readU32BE(state.bytes, 1)
                        val total = 5 + bodyLen
                        if (state.bytes.size < total) break
                        val f = state.bytes.copyOfRange(0, total)
                        state.bytes = state.bytes.copyOfRange(total, state.bytes.size)
                        results.add(AssembledTcpResult(frameBytes = f, fromMultiChunk = hadBuffered || total != chunk.size))
                    }
                    return results
                }
            }

            if (looksLikeHttp(state.bytes)) {
                while (looksLikeHttp(state.bytes)) {
                    val parsed = tryPopHttpMessage(state.bytes) ?: break
                    val (msg, consumed) = parsed
                    state.bytes = state.bytes.copyOfRange(consumed, state.bytes.size)
                    results.add(AssembledTcpResult(httpMessage = msg, fromMultiChunk = true))
                }
                return results
            }

            // Unframed raw/binary stream: emit immediately without stalling
            if (state.bytes.isNotEmpty()) {
                val raw = state.bytes
                state.bytes = ByteArray(0)
                results.add(AssembledTcpResult(frameBytes = raw, fromMultiChunk = hadBuffered))
            }
            return results
        }
    }

    private fun parseSingleHttpPacket(data: ByteArray): ParsedHttpPacket? {
        if (!looksLikeHttp(data)) return null
        val split = findHeaderBodySplit(data)
        if (split == null) {
            val preview = String(data, 0, min(data.size, 96), Charsets.UTF_8).replace("\r\n", " ")
            return ParsedHttpPacket(preview, "", ByteArray(0))
        }
        val hdrText = String(data, 0, split.firstHeaderEnd, Charsets.US_ASCII)
        val firstLine = hdrText.lineSequence().firstOrNull()?.trim() ?: "HTTP"
        val enc = extractHeaderValue(hdrText, "content-encoding")
        val body = data.copyOfRange(split.bodyStart, data.size)
        return ParsedHttpPacket(firstLine, enc, body)
    }

    private fun tryPopHttpMessage(buf: ByteArray): Pair<ParsedHttpPacket, Int>? {
        val split = findHeaderBodySplit(buf) ?: return null
        val hdrText = String(buf, 0, split.firstHeaderEnd, Charsets.US_ASCII)
        val firstLine = hdrText.lineSequence().firstOrNull()?.trim() ?: "HTTP"
        val enc = extractHeaderValue(hdrText, "content-encoding")
        val te = extractHeaderValue(hdrText, "transfer-encoding").lowercase(Locale.US)
        val contentLength = extractHeaderValue(hdrText, "content-length").toIntOrNull()

        if ("chunked" in te) {
            val decoded = decodeChunkedHttpBody(buf, split.bodyStart) ?: return null
            return ParsedHttpPacket(firstLine, enc, decoded.first) to decoded.second
        }

        if (contentLength != null && contentLength >= 0) {
            val end = split.bodyStart + contentLength
            if (buf.size < end) return null
            val body = buf.copyOfRange(split.bodyStart, end)
            return ParsedHttpPacket(firstLine, enc, body) to end
        }

        val body = buf.copyOfRange(split.bodyStart, buf.size)
        return ParsedHttpPacket(firstLine, enc, body) to buf.size
    }

    private data class HeaderSplit(val firstHeaderEnd: Int, val bodyStart: Int)

    private fun findHeaderBodySplit(buf: ByteArray): HeaderSplit? {
        val maxSearch = min(buf.size, 8192)
        for (i in 0..maxSearch - 4) {
            if (buf[i] == '\r'.code.toByte() && buf[i + 1] == '\n'.code.toByte() &&
                buf[i + 2] == '\r'.code.toByte() && buf[i + 3] == '\n'.code.toByte()
            ) {
                return HeaderSplit(i, i + 4)
            }
        }
        for (i in 0..maxSearch - 2) {
            if (buf[i] == '\n'.code.toByte() && buf[i + 1] == '\n'.code.toByte()) {
                return HeaderSplit(i, i + 2)
            }
        }
        return null
    }

    private fun extractHeaderValue(hdrText: String, targetLower: String): String {
        for (line in hdrText.lineSequence()) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().lowercase(Locale.US) == targetLower) {
                return line.substring(idx + 1).trim()
            }
        }
        return ""
    }

    private fun decodeChunkedHttpBody(buf: ByteArray, start: Int): Pair<ByteArray, Int>? {
        val out = ByteArrayOutputStream()
        var pos = start
        while (pos < buf.size) {
            var lineEnd = -1
            for (i in pos until buf.size - 1) {
                if (buf[i] == '\r'.code.toByte() && buf[i + 1] == '\n'.code.toByte()) {
                    lineEnd = i
                    break
                }
            }
            if (lineEnd < 0) return null
            val sizeLine = String(buf, pos, lineEnd - pos, Charsets.US_ASCII).substringBefore(';').trim()
            val chunkSize = sizeLine.toIntOrNull(16) ?: return null
            pos = lineEnd + 2
            if (chunkSize == 0) {
                if (pos + 2 > buf.size) return null
                return out.toByteArray() to (pos + 2)
            }
            if (pos + chunkSize + 2 > buf.size) return null
            out.write(buf, pos, chunkSize)
            pos += chunkSize + 2
        }
        return null
    }

    private fun decompressHttpBody(raw: ByteArray, encoding: String): ByteArray {
        if (raw.isEmpty()) return raw
        val enc = encoding.lowercase(Locale.US)
        val hasGzipMagic = raw.size >= 2 && (raw[0].toInt() and 0xFF) == 0x1F && (raw[1].toInt() and 0xFF) == 0x8B
        if ("gzip" in enc || hasGzipMagic) {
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
                    val inf = Inflater(true)
                    return InflaterInputStream(ByteArrayInputStream(raw), inf).use { it.readBytes() }
                } catch (_: Exception) {
                }
            }
        }
        return raw
    }

    private fun encodeProtoTag(field: Int, wire: Int): ByteArray {
        var v = (field shl 3) or wire
        val out = ByteArrayOutputStream(4)
        while (true) {
            val b = v and 0x7F
            v = v ushr 7
            if (v != 0) out.write(b or 0x80) else {
                out.write(b)
                return out.toByteArray()
            }
        }
    }

    private fun scanBlob16(blob: ByteArray, field: Int): ByteArray? {
        if (blob.size < 18) return null
        val tag = encodeProtoTag(field, 2)
        val tl = tag.size
        var last: ByteArray? = null
        var i = 0
        while (i <= blob.size - tl - 17) {
            var matched = true
            for (j in 0 until tl) {
                if (blob[i + j] != tag[j]) {
                    matched = false
                    break
                }
            }
            if (!matched) {
                i++
                continue
            }
            val vp = readVarint(blob, i + tl)
            if (vp != null && vp.first == 16L && vp.second + 16 <= blob.size) {
                last = blob.copyOfRange(vp.second, vp.second + 16)
            }
            i++
        }
        return last
    }

    private fun parseProtoLastBlob16(data: ByteArray, targetField: Int): ByteArray? {
        var off = 0
        var last: ByteArray? = null
        while (off < data.size) {
            val tp = readVarint(data, off) ?: break
            val tag = tp.first
            off = tp.second
            val field = (tag ushr 3).toInt()
            val wire = (tag and 0x07).toInt()
            if (field <= 0) break
            when (wire) {
                0 -> {
                    val vp = readVarint(data, off) ?: break
                    off = vp.second
                }
                1 -> {
                    if (off + 8 > data.size) break
                    off += 8
                }
                5 -> {
                    if (off + 4 > data.size) break
                    off += 4
                }
                2 -> {
                    val lp = readVarint(data, off) ?: break
                    val len = lp.first.toInt()
                    off = lp.second
                    if (len < 0 || off + len > data.size) break
                    if (field == targetField && len == 16) {
                        last = data.copyOfRange(off, off + 16)
                    }
                    off += len
                }
                else -> break
            }
        }
        return last
    }

    private fun tryParseMajorLoginKeys(raw: ByteArray): Triple<ByteArray, ByteArray, String>? {
        if (raw.size < 36) return null
        val p0k = parseProtoLastBlob16(raw, 22)
        val p0v = parseProtoLastBlob16(raw, 23)
        if (p0k != null && p0v != null) return Triple(p0k, p0v, "parse@0")

        val s0k = scanBlob16(raw, 22)
        val s0v = scanBlob16(raw, 23)
        if (s0k != null && s0v != null) return Triple(s0k, s0v, "scan@0")

        if (raw.size > MAJOR_LOGIN_OFFSET + 32) {
            val sub = raw.copyOfRange(MAJOR_LOGIN_OFFSET, raw.size)
            val p64k = parseProtoLastBlob16(sub, 22)
            val p64v = parseProtoLastBlob16(sub, 23)
            if (p64k != null && p64v != null) return Triple(p64k, p64v, "parse@64")

            val s64k = scanBlob16(sub, 22)
            val s64v = scanBlob16(sub, 23)
            if (s64k != null && s64v != null) return Triple(s64k, s64v, "scan@64")
        }
        return null
    }

    private fun tryExtractSessionKeys(raw: ByteArray, contentEncoding: String, sourcePrefix: String): Boolean {
        if (raw.size < 32) return false
        val decompressed = decompressHttpBody(raw, contentEncoding)
        val candidates = if (decompressed !== raw) {
            listOf(decompressed to "+gzip", raw to "")
        } else {
            listOf(raw to "")
        }
        for ((buf, suffix) in candidates) {
            val hit = tryParseMajorLoginKeys(buf) ?: continue
            val (key, iv, method) = hit
            discoveredSessionKey = key
            discoveredSessionIv = iv
            CaptureStore.recordSessionKey(
                keyHex = key.toHex(),
                ivHex = iv.toHex(),
                source = "$sourcePrefix:$method$suffix"
            )
            return true
        }
        return false
    }

    fun isValidProtobuf(data: ByteArray, maxField: Int = 50000): Boolean {
        val n = data.size
        if (n < 2) return false
        var off = 0
        var count = 0
        while (off < n) {
            val tagPair = readVarint(data, off) ?: return false
            val tag = tagPair.first
            off = tagPair.second
            val field = (tag ushr 3).toInt()
            val wire = (tag and 0x07).toInt()
            if (field <= 0 || field > maxField) return false
            when (wire) {
                0 -> {
                    val vp = readVarint(data, off) ?: return false
                    off = vp.second
                }
                1 -> off += 8
                2 -> {
                    val lp = readVarint(data, off) ?: return false
                    off = lp.second
                    if (lp.first < 0L || lp.first > (n - off).toLong()) return false
                    off += lp.first.toInt()
                }
                5 -> off += 4
                else -> return false
            }
            if (off > n) return false
            count++
        }
        return count > 0 && off == n
    }

    private fun protoTreeToJson(fields: List<ProtoField>): JSONArray {
        val arr = JSONArray()
        for (f in fields) {
            val obj = JSONObject()
            obj.put("field", f.fieldNumber)
            obj.put("type", f.wireType)
            obj.put("value", f.value)
            f.nested?.let { obj.put("nested", protoTreeToJson(it)) }
            arr.put(obj)
        }
        return arr
    }

    fun decodeLocalHttpExchange(
        seq: Long,
        httpSeq: Int,
        timestampMs: Long,
        method: String,
        fullUrl: String,
        resolvedHost: String,
        rawPath: String,
        pathOnly: String,
        reqHeaders: Map<String, String>,
        reqBody: ByteArray,
        statusCode: Int,
        respHeaders: Map<String, String>,
        wireRespBody: ByteArray,
        contentEncoding: String,
        durationMs: Long,
        clientIp: String,
        clientPort: Int,
        localPort: Int
    ): Pair<DecodedPacket, JSONObject> {
        val decRespBody = decompressHttpBody(wireRespBody, contentEncoding)

        // 1. Extract /MajorLogin Session Key + IV automatically
        var keyFound = false
        if (pathOnly.endsWith("/MajorLogin") && statusCode == 200) {
            keyFound = tryExtractSessionKeys(
                raw = decRespBody,
                contentEncoding = "",
                sourcePrefix = "localhttp:${pathOnly}"
            ) || (decRespBody !== wireRespBody && tryExtractSessionKeys(
                raw = wireRespBody,
                contentEncoding = "",
                sourcePrefix = "localhttp_wire:${pathOnly}"
            ))
        }

        // 2. Decode request payload (AES-128-CBC + Protobuf)
        var reqEncoding: String? = null
        var reqPlain: ByteArray? = null
        var reqTree: List<ProtoField> = emptyList()
        if (reqBody.isNotEmpty()) {
            val pt = aesDecryptCbc(reqBody, STATIC_AES_KEY, STATIC_AES_IV)
            if (pt != null) {
                reqEncoding = "AES-128-CBC"
                reqPlain = pt
                if (isValidProtobuf(pt)) {
                    reqTree = decodeProtobufRecursive(pt)
                }
            } else if (isValidProtobuf(reqBody)) {
                reqEncoding = "protobuf"
                reqPlain = reqBody
                reqTree = decodeProtobufRecursive(reqBody)
            }
        }

        // 3. Decode response payload (protobuf / MajorLogin@64 / AES-128-CBC+protobuf / UTF-8 text)
        var respEncoding: String? = null
        var respPlain: ByteArray? = null
        var respTree: List<ProtoField> = emptyList()
        var respText: String? = null
        if (decRespBody.isNotEmpty()) {
            val candidate = if (pathOnly.endsWith("/MajorLogin") && decRespBody.size > MAJOR_LOGIN_OFFSET) {
                decRespBody.copyOfRange(MAJOR_LOGIN_OFFSET, decRespBody.size)
            } else {
                decRespBody
            }
            if (isValidProtobuf(candidate)) {
                respEncoding = "protobuf"
                respPlain = candidate
                respTree = decodeProtobufRecursive(candidate)
            } else if (candidate !== decRespBody && isValidProtobuf(decRespBody)) {
                respEncoding = "protobuf"
                respPlain = decRespBody
                respTree = decodeProtobufRecursive(decRespBody)
            } else {
                val pt = aesDecryptCbc(decRespBody, STATIC_AES_KEY, STATIC_AES_IV)
                if (pt != null && isValidProtobuf(pt)) {
                    respEncoding = "AES-128-CBC+protobuf"
                    respPlain = pt
                    respTree = decodeProtobufRecursive(pt)
                } else {
                    respText = tryDecodePrintableUtf8(decRespBody)
                    if (respText != null) {
                        respEncoding = "utf8"
                        respPlain = decRespBody
                    }
                }
            }
        }

        if (respTree.isNotEmpty() && config.autoDetectRudp) {
            passivelyInspectMatchFrame(respTree)
        }
        if (reqTree.isNotEmpty() && config.autoDetectRudp) {
            passivelyInspectMatchFrame(reqTree)
        }

        val combinedTree = when {
            respTree.isNotEmpty() -> respTree
            reqTree.isNotEmpty() -> reqTree
            else -> emptyList()
        }
        val (uidStr, nickStr) = extractPlayerIdentities(combinedTree.takeIf { it.isNotEmpty() }, respText)

        val actionTag = when {
            keyFound -> "SESSION_KEY"
            statusCode >= 400 -> "HTTP_ERR"
            else -> "HTTP_API"
        }
        val actionDetail = when {
            keyFound -> "Captured Session Key + IV from $method $pathOnly ($statusCode)"
            else -> "$method $pathOnly · HTTP $statusCode · ${durationMs}ms (req ${reqBody.size}B / resp ${decRespBody.size}B)"
        }
        val summary = buildString {
            append("$method $pathOnly · $statusCode")
            if (keyFound) append(" · KEY+IV")
            if (respTree.isNotEmpty()) append(" · Proto(${respTree.size})")
            else if (reqTree.isNotEmpty()) append(" · ReqProto(${reqTree.size})")
            else if (respText != null) append(" · ${respText.take(40).replace("\n", " ")}")
            append(" · ${durationMs}ms")
        }

        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US).format(Date(timestampMs))
        val reqDecodedJson = if (reqEncoding != null) {
            JSONObject().apply {
                put("encoding", reqEncoding)
                reqPlain?.let { put("plain_hex", it.toHex(limit = 4096)) }
                if (reqTree.isNotEmpty()) put("protobuf_tree", protoTreeToJson(reqTree))
            }
        } else null

        val respDecodedJson = if (respEncoding != null) {
            JSONObject().apply {
                put("encoding", respEncoding)
                respPlain?.let { put("plain_hex", it.toHex(limit = 4096)) }
                if (respTree.isNotEmpty()) put("protobuf_tree", protoTreeToJson(respTree))
                respText?.let { put("text", it.take(4096)) }
            }
        } else null

        val httpsEntry = JSONObject().apply {
            put("seq", httpSeq)
            put("type", "http")
            put("timestamp", iso)
            put("request", JSONObject().apply {
                put("method", method)
                put("url", fullUrl)
                put("resolved_host", resolvedHost)
                put("path", rawPath)
                put("path_only", pathOnly)
                put("host", reqHeaders.entries.firstOrNull { it.key.equals("host", ignoreCase = true) }?.value ?: "")
                put("headers", JSONObject().apply {
                    for ((k, v) in reqHeaders) put(k, v)
                })
                put("body_hex", reqBody.toHex(limit = 8192))
                reqDecodedJson?.let { put("decoded", it) }
            })
            put("response", JSONObject().apply {
                put("status", statusCode)
                put("headers", JSONObject().apply {
                    for ((k, v) in respHeaders) put(k, v)
                })
                put("body_hex", decRespBody.toHex(limit = 16384))
                put("wire_len", wireRespBody.size)
                respDecodedJson?.let { put("decoded", it) }
                put("duration_ms", durationMs)
            })
        }

        val displayPlainHex = (respPlain ?: reqPlain)?.toHex(limit = 2048)
        val wireHex = (if (decRespBody.isNotEmpty()) decRespBody else reqBody).toHex(limit = 512)

        val pkt = DecodedPacket(
            seq = seq,
            timestampMs = timestampMs,
            protocol = ProtocolType.HTTP,
            direction = if (decRespBody.isNotEmpty()) Direction.S2C else Direction.C2S,
            srcIp = resolvedHost,
            srcPort = 443,
            dstIp = clientIp,
            dstPort = localPort,
            payloadLength = if (decRespBody.isNotEmpty()) decRespBody.size else reqBody.size,
            payloadHex = wireHex,
            ipPacket = ByteArray(0),
            decoded = respEncoding != null || reqEncoding != null || keyFound,
            decodeMethod = when {
                keyFound -> "LOCAL_HTTP_KEY"
                respEncoding != null -> "LOCAL_HTTP_${respEncoding.uppercase(Locale.US)}"
                reqEncoding != null -> "LOCAL_HTTP_REQ"
                else -> "LOCAL_HTTP"
            },
            summary = summary,
            actionTag = actionTag,
            actionDetail = actionDetail,
            category = "HTTP",
            labelSource = "localconfig_proxy",
            plainHex = displayPlainHex,
            protobufTree = combinedTree.takeIf { it.isNotEmpty() },
            capturedUid = uidStr,
            capturedNickname = nickStr,
            httpMethod = method,
            httpUrl = fullUrl,
            httpStatus = statusCode
        )
        return pkt to httpsEntry
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var r = 0L
        var s = 0
        var off = start
        while (off < data.size) {
            val b = data[off++].toInt() and 0xFF
            r = r or ((b and 0x7F).toLong() shl s)
            if ((b and 0x80) == 0) return r to off
            s += 7
            if (s > 63) return null
        }
        return null
    }

    private fun looksLikeProto(data: ByteArray): Boolean {
        if (data.size < 2) return false
        val tag = readVarint(data, 0)?.first ?: return false
        val f = (tag ushr 3).toInt()
        val w = (tag and 0x07).toInt()
        return f in 1..536870911 && w in setOf(0, 1, 2, 5)
    }

    private fun looksLikeHttp(data: ByteArray): Boolean {
        if (data.size < 4) return false
        val head = String(data, 0, min(16, data.size), Charsets.US_ASCII)
        return head.startsWith("GET ") || head.startsWith("POST ") ||
            head.startsWith("PUT ") || head.startsWith("HEAD ") ||
            head.startsWith("HTTP/1.") || head.startsWith("CONNECT ")
    }

    private fun tryDecodePrintableUtf8(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return ""
        val s = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            return null
        }
        var hasNonAscii = false
        var hasLetterOrDigit = false
        var idx = 0
        while (idx < s.length) {
            val cp = s.codePointAt(idx)
            idx += Character.charCount(cp)
            if (cp > 127) hasNonAscii = true
            if (cp == 0xFFFD) return null
            if (cp < 32 && cp != '\r'.code && cp != '\n'.code && cp != '\t'.code) return null
            if (Character.isISOControl(cp) && cp != '\r'.code && cp != '\n'.code && cp != '\t'.code) return null
            if (!Character.isDefined(cp)) return null
            val type = Character.getType(cp)
            if (type == Character.PRIVATE_USE.toInt() || type == Character.SURROGATE.toInt()) return null
            if (Character.isLetterOrDigit(cp)) hasLetterOrDigit = true
        }
        if (hasNonAscii && s.length >= 2 && !hasLetterOrDigit) {
            // Allow short decorative symbol nicknames only if valid symbols, otherwise keep binary as BYTES
            val allSimpleAsciiOrCommonSym = s.codePoints().allMatch { cp ->
                cp in 32..126 || cp in 0x2000..0x2BFF || cp in 0x3000..0x30FF
            }
            if (!allSimpleAsciiOrCommonSym) return null
        }
        return s
    }

    private fun extractPlayerIdentities(
        tree: List<ProtoField>?,
        httpText: String? = null
    ): Pair<String?, String?> {
        val uids = LinkedHashSet<String>()
        val nicknames = LinkedHashSet<String>()

        fun isLikelyUid(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.length !in 8..11) return null
            if (!trimmed.all { it in '0'..'9' }) return null
            if (trimmed.startsWith("0")) return null
            val num = trimmed.toLongOrNull() ?: return null
            if (num !in 10_000_000L..99_999_999_999L) return null
            return trimmed
        }

        fun isLikelyNickname(raw: String): String? {
            val s = raw.trim()
            if (s.length !in 2..28) return null
            if (s.any { it == '\n' || it == '\r' || it == '\t' }) return null
            val lower = s.lowercase(Locale.US)
            if (s.startsWith("http://", true) || s.startsWith("https://", true) ||
                s.startsWith("/") || s.startsWith("{") || s.startsWith("[") ||
                "://" in lower || ".com" in lower || ".net" in lower || ".io" in lower ||
                ".garena" in lower || ".freefire" in lower || ".json" in lower ||
                "bearer " in lower || "mozilla/" in lower || "application/" in lower ||
                lower == "gzip" || lower == "utf-8" || lower == "android" || lower == "unity"
            ) {
                return null
            }
            if (Regex("""^\d{1,3}(\.\d{1,3}){3}(:\d{1,5})?$""").matches(s)) return null
            if (Regex("""^[0-9a-fA-F]{16,}$""").matches(s)) return null
            if (Regex("""^[0-4]{5}$""").matches(s)) return null
            if (Regex("""^\d+$""").matches(s)) return null
            if (Regex("""^\d+\.\d+(\.\d+)*$""").matches(s)) return null
            if (Regex("""^\d{4}-\d{2}-\d{2}.*""").matches(s)) return null
            if (s.length >= 20 && !s.contains(' ') && (s.endsWith("=") || s.contains('/'))) return null
            val hasLetter = s.codePoints().anyMatch { Character.isLetter(it) }
            if (!hasLetter) return null
            return s
        }

        fun walk(fields: List<ProtoField>) {
            for (f in fields) {
                when (f.wireType) {
                    "VARINT", "FIXED64" -> isLikelyUid(f.value)?.let { if (uids.size < 2) uids.add(it) }
                    "STRING" -> {
                        val uidHit = isLikelyUid(f.value)
                        if (uidHit != null) {
                            if (uids.size < 2) uids.add(uidHit)
                        } else {
                            isLikelyNickname(f.value)?.let { if (nicknames.size < 2) nicknames.add(it) }
                        }
                    }
                    "MESSAGE" -> f.nested?.let { walk(it) }
                }
            }
        }

        if (tree != null) walk(tree)

        if (!httpText.isNullOrBlank()) {
            val uidRegex = Regex(""""(?:uid|account_id|player_id|user_id)"\s*:\s*"?([1-9]\d{7,10})"?""")
            for (m in uidRegex.findAll(httpText)) {
                isLikelyUid(m.groupValues[1])?.let { if (uids.size < 2) uids.add(it) }
            }
            val nickRegex = Regex(""""(?:nickname|nick_name|player_name|name)"\s*:\s*"([^"\r\n]{2,28})"""")
            for (m in nickRegex.findAll(httpText)) {
                isLikelyNickname(m.groupValues[1])?.let { if (nicknames.size < 2) nicknames.add(it) }
            }
        }

        val uidOut = if (uids.isNotEmpty()) uids.joinToString(", ") else null
        val nickOut = if (nicknames.isNotEmpty()) nicknames.joinToString(", ") else null
        return uidOut to nickOut
    }

    private fun parseHexBytes(hexOrB64: String, expectedBytes: Int): ByteArray? {
        val trimmed = hexOrB64.trim()
        if (trimmed.isEmpty()) return null
        val cleanHex = trimmed.replace(" ", "").replace(":", "").replace("-", "")
        if (cleanHex.length == expectedBytes * 2 && cleanHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return try {
                ByteArray(expectedBytes) { i ->
                    cleanHex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
            } catch (_: Exception) {
                null
            }
        }
        return try {
            val decoded = Base64.decode(trimmed, Base64.DEFAULT)
            if (decoded.size == expectedBytes) decoded else null
        } catch (_: Exception) {
            null
        }
    }

    private fun permute(arr: IntArray, index: Int, onResult: (IntArray) -> Unit) {
        if (index == arr.size) {
            onResult(arr)
            return
        }
        for (i in index until arr.size) {
            val tmp = arr[index]
            arr[index] = arr[i]
            arr[i] = tmp
            permute(arr, index + 1, onResult)
            arr[i] = arr[index]
            arr[index] = tmp
        }
    }

    fun ByteArray.toHex(limit: Int = size): String {
        val n = min(size, limit)
        val sb = StringBuilder(n * 2)
        for (i in 0 until n) {
            val v = this[i].toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private const val HEX_CHARS = "0123456789ABCDEF"
}
