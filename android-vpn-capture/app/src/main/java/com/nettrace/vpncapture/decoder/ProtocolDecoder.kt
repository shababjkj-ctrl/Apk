package com.nettrace.vpncapture.decoder

import android.util.Base64
import com.nettrace.vpncapture.model.*
import com.nettrace.vpncapture.storage.CaptureStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.util.Collections
import java.util.Locale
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

    // Known static Free Fire Login/Lobby/TCP AES-128-CBC keys & IVs
    private val STATIC_AES_KEY = "Yg&tc%DEuh6%Zc^8".toByteArray(Charsets.US_ASCII)
    private val STATIC_AES_IV = "6oyZDr22E3ychjM%".toByteArray(Charsets.US_ASCII)
    // Alternate / newer Login/HTTP/TCP AES-128-CBC key & IV: "&l87h*%W9j45j$ya" / "Jh7%$ga$yei*tap#"
    private val ALT_STATIC_AES_KEY = hexLiteral("266C3837682A2557396A34356A247961")
    private val ALT_STATIC_AES_IV = hexLiteral("4A683725246761247965692A74617023")
    // Newer OB5x Login/HTTP/TCP AES-128-CBC key & IV: "4>!?DMF*4U+:T$.4" / "tru1*eN!tIC.b}j~"
    private val OB56_STATIC_AES_KEY = hexLiteral("343E213F444D462A34552B3A54242E34")
    private val OB56_STATIC_AES_IV = hexLiteral("747275312A654E217449432E627D6A7E")
    // Static UDP Auth AES-128-CBC key & IV
    private val UDP_AUTH_AES_KEY = hexLiteral("1947B974D973F37F4206013842001030")
    private val UDP_AUTH_AES_IV = hexLiteral("287FCA7AF967F37A6502011040400030")
    private val UDP_AES_OFFSETS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 8, 12, 16, 18, 20, 22, 24)

    private fun hexLiteral(hex: String): ByteArray {
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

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
        1900 to "MOVE_SYNC",
        2000 to "SYNC_TICK",
        2001 to "STATE_UPDATE",
        20000 to "SYNC_TICK",
        20001 to "STATE_UPDATE",
        20010 to "ENTITY_DELTA",
        20011 to "STREAM_EVENT",
        20012 to "WORLD_STREAM"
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

    private val endpointTeaKeys = ConcurrentHashMap<String, Pair<ByteArray, String?>>()
    private val httpFlowRequestPath = ConcurrentHashMap<String, String>()
    private val resolvedHostByIp = ConcurrentHashMap<String, String>()

    fun registerHostIp(ip: String, host: String) {
        val cleanIp = ip.trim()
        val cleanHost = host.trim().lowercase(Locale.US)
        if (cleanIp.isBlank() || cleanHost.isBlank() || cleanHost == cleanIp) return
        if (resolvedHostByIp.size > 512) resolvedHostByIp.clear()
        resolvedHostByIp[cleanIp] = cleanHost
    }

    fun lookupHost(ip: String): String? = resolvedHostByIp[ip]

    fun parseTlsClientHelloSni(buf: ByteArray): String? {
        if (buf.size < 43) return null
        if ((buf[0].toInt() and 0xFF) != 0x16 || (buf[1].toInt() and 0xFF) != 0x03 || (buf[5].toInt() and 0xFF) != 0x01) {
            return null
        }
        val end = buf.size
        var pos = 5 + 4 + 2 + 32
        if (pos + 1 > end) return null
        val sidLen = buf[pos].toInt() and 0xFF
        pos += 1 + sidLen
        if (pos + 2 > end) return null
        val csLen = readU16BE(buf, pos)
        pos += 2 + csLen
        if (pos + 1 > end) return null
        val cmLen = buf[pos].toInt() and 0xFF
        pos += 1 + cmLen
        if (pos + 2 > end) return null
        val extLen = readU16BE(buf, pos)
        pos += 2
        val extEnd = min(end, pos + extLen)
        while (pos + 4 <= extEnd) {
            val extType = readU16BE(buf, pos)
            val len = readU16BE(buf, pos + 2)
            pos += 4
            if (pos + len > extEnd) break
            if (extType == 0x0000 && len >= 5) {
                val nameType = buf[pos + 2].toInt() and 0xFF
                val nameLen = readU16BE(buf, pos + 3)
                if (nameType == 0 && nameLen > 0 && pos + 5 + nameLen <= extEnd) {
                    return String(buf, pos + 5, nameLen, Charsets.US_ASCII)
                }
            }
            pos += len
        }
        return null
    }

    fun recordDnsResponse(dnsPayload: ByteArray) {
        if (dnsPayload.size < 12) return
        val qdCount = readU16BE(dnsPayload, 4)
        val anCount = readU16BE(dnsPayload, 6)
        if (anCount <= 0 || qdCount <= 0 || qdCount > 8 || anCount > 32) return
        fun readName(startOff: Int): Pair<String, Int>? {
            val sb = StringBuilder()
            var off = startOff
            var jumped = false
            var nextOff = startOff
            var hops = 0
            while (off < dnsPayload.size && hops++ < 64) {
                val len = dnsPayload[off].toInt() and 0xFF
                if (len == 0) {
                    if (!jumped) nextOff = off + 1
                    return sb.toString() to nextOff
                }
                if ((len and 0xC0) == 0xC0) {
                    if (off + 1 >= dnsPayload.size) return null
                    val ptr = ((len and 0x3F) shl 8) or (dnsPayload[off + 1].toInt() and 0xFF)
                    if (!jumped) nextOff = off + 2
                    jumped = true
                    off = ptr
                    continue
                }
                off++
                if (off + len > dnsPayload.size) return null
                if (sb.isNotEmpty()) sb.append('.')
                sb.append(String(dnsPayload, off, len, Charsets.US_ASCII))
                off += len
            }
            return null
        }

        var pos = 12
        var queryName: String? = null
        for (i in 0 until qdCount) {
            val res = readName(pos) ?: return
            if (i == 0) queryName = res.first
            pos = res.second + 4
            if (pos > dnsPayload.size) return
        }
        for (i in 0 until anCount) {
            if (pos >= dnsPayload.size) break
            val nameRes = readName(pos) ?: break
            pos = nameRes.second
            if (pos + 10 > dnsPayload.size) break
            val rrType = readU16BE(dnsPayload, pos)
            val rdLen = readU16BE(dnsPayload, pos + 8)
            pos += 10
            if (pos + rdLen > dnsPayload.size) break
            if (rrType == 1 && rdLen == 4) {
                val ipStr = "${dnsPayload[pos].toInt() and 0xFF}.${dnsPayload[pos + 1].toInt() and 0xFF}.${dnsPayload[pos + 2].toInt() and 0xFF}.${dnsPayload[pos + 3].toInt() and 0xFF}"
                val dom = queryName?.takeIf { it.isNotBlank() } ?: nameRes.first
                if (dom.isNotBlank()) registerHostIp(ipStr, dom)
            }
            pos += rdLen
        }
    }

    private data class EndpointBruteState(
        var locked: Triple<Int, String, IntArray>? = null,
        var consecutiveMisses: Int = 0,
        var crcPacketsSeen: Int = 0,
        val candidateScores: MutableMap<String, Int> = HashMap(),
        var survivingCandidates: MutableSet<String>? = null
    )

    private val endpointBruteMap = ConcurrentHashMap<String, EndpointBruteState>()
    private val recordedEndpointKeys = Collections.synchronizedSet(HashSet<String>())

    private fun clearBruteCache() {
        endpointBruteMap.clear()
        recordedEndpointKeys.clear()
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

    fun injectDiscoveredSessionKeys(keyBytes: ByteArray, ivBytes: ByteArray, source: String) {
        if (keyBytes.size != 16 || ivBytes.size != 16) return
        val same = discoveredSessionKey?.contentEquals(keyBytes) == true &&
            discoveredSessionIv?.contentEquals(ivBytes) == true
        discoveredSessionKey = keyBytes.copyOf()
        discoveredSessionIv = ivBytes.copyOf()
        if (!same) {
            CaptureStore.recordSessionKey(
                keyHex = keyBytes.joinToString("") { "%02X".format(it) },
                ivHex = ivBytes.joinToString("") { "%02X".format(it) },
                source = source
            )
        }
    }

    fun injectDiscoveredUdpKey(keyBytes: ByteArray, mask: String, source: String) {
        if (keyBytes.size != 16) return
        val cleanMask = mask.trim()
        val same = discoveredTeaKey?.contentEquals(keyBytes) == true && discoveredMask == cleanMask
        discoveredTeaKey = keyBytes.copyOf()
        discoveredMask = cleanMask.ifBlank { null }
        if (!same) {
            clearBruteCache()
            CaptureStore.recordUdpKey(
                keyHex = keyBytes.joinToString("") { "%02X".format(it) },
                mask = cleanMask.ifBlank { "auto" },
                source = source
            )
        }
    }

    fun resetSessionHints() {
        discoveredTeaKey = null
        discoveredMask = null
        discoveredSessionKey = null
        discoveredSessionIv = null
        endpointTeaKeys.clear()
        httpFlowRequestPath.clear()
        resolvedHostByIp.clear()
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

        val flowKey = "${event.direction.name}:${event.srcIp}:${event.srcPort}->${event.dstIp}:${event.dstPort}"
        if (event.payload.isEmpty()) {
            val remainder = flushTcpFlow(flowKey) ?: return emptyList()
            if (remainder.size >= 2) {
                val ptype = ((remainder[0].toInt() and 0xFF) shl 8) or (remainder[1].toInt() and 0xFF)
                if (ptype in SKIP_TCP_TYPES) return emptyList()
            }
            val trimmedRemainder = trimLeadingCrLf(remainder)
            if (looksLikeHttp(trimmedRemainder)) {
                val out = ArrayList<DecodedPacket>(2)
                var rest = trimmedRemainder
                while (looksLikeHttp(rest)) {
                    val popped = tryPopHttpMessage(rest) ?: break
                    val (msg, consumed) = popped
                    out.add(
                        decodeSingleTcp(
                            seq = seqProvider(),
                            event = event,
                            data = if (msg.rawWireBytes.isNotEmpty()) msg.rawWireBytes else rest,
                            isReassembled = true,
                            forcedHttp = msg
                        )
                    )
                    rest = trimLeadingCrLf(rest.copyOfRange(consumed, rest.size))
                }
                if (rest.isNotEmpty()) {
                    out.add(decodeSingleTcp(seqProvider(), event, rest, isReassembled = true))
                }
                return out
            }
            return listOf(decodeSingleTcp(seqProvider(), event, remainder, isReassembled = true))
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
                val msg = item.httpMessage
                out.add(
                    decodeSingleTcp(
                        seq = seqProvider(),
                        event = event,
                        data = if (msg.rawWireBytes.isNotEmpty()) msg.rawWireBytes else data,
                        isReassembled = true,
                        forcedHttp = msg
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
        if (pkt.protocol == ProtocolType.HTTP && pkt.protobufTree == null && pkt.decodedText == null && !pkt.plainHex.isNullOrBlank()) {
            val bodyBytes = hexToBytesOrNull(pkt.plainHex)
            if (bodyBytes != null && bodyBytes.isNotEmpty()) {
                val res = decodeHttpBodyPayload(
                    rawBody = bodyBytes,
                    contentEncoding = "",
                    firstLine = pkt.summary,
                    allowSessionKeyScan = isLoginHttpTarget(pkt.summary)
                )
                if (res.tree.isNotEmpty() || !res.text.isNullOrBlank() || res.keyFound) {
                    val tag = if (res.keyFound) "SESSION_KEY" else pkt.actionTag
                    return pkt.copy(
                        decoded = true,
                        decodeMethod = res.methodTag,
                        actionTag = tag,
                        actionDetail = res.detailLine ?: pkt.actionDetail,
                        category = CaptureStore.resolveCategory(tag),
                        plainHex = res.plainBytes.toHex(),
                        protobufTree = res.tree.takeIf { it.isNotEmpty() },
                        decodedText = res.text,
                        capturedUid = res.uid ?: pkt.capturedUid,
                        capturedNickname = res.nick ?: pkt.capturedNickname
                    )
                }
            }
            return pkt
        }

        if ((pkt.decoded && pkt.error == null) || pkt.ipPacket.isEmpty()) return pkt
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

    private data class HttpBodyDecodeResult(
        val plainBytes: ByteArray,
        val tree: List<ProtoField>,
        val text: String?,
        val keyFound: Boolean,
        val methodTag: String,
        val uid: String?,
        val nick: String?,
        val detailLine: String?
    )

    private fun prettyPrintJsonIfValid(rawText: String): String {
        val trimmed = rawText.trim()
        return try {
            when {
                trimmed.startsWith("{") -> JSONObject(trimmed).toString(2)
                trimmed.startsWith("[") -> org.json.JSONArray(trimmed).toString(2)
                else -> rawText
            }
        } catch (_: Exception) {
            rawText
        }
    }

    private fun isLoginHttpTarget(line: String?): Boolean {
        if (line.isNullOrBlank()) return false
        val l = line.lowercase(Locale.US).substringBefore('?')
        return "/majorlogin" in l ||
            "/getlogindata" in l ||
            l.endsWith("/login") ||
            "/oauth/login" in l ||
            "/account/login" in l
    }

    private fun httpSocketKey(direction: Direction, srcIp: String, srcPort: Int, dstIp: String, dstPort: Int): String {
        return if (direction == Direction.C2S) {
            "$srcIp:$srcPort->$dstIp:$dstPort"
        } else {
            "$dstIp:$dstPort->$srcIp:$srcPort"
        }
    }

    private fun decodeHttpBodyPayload(
        rawBody: ByteArray,
        contentEncoding: String,
        firstLine: String,
        defaultMethod: String = "HTTP_VPN",
        allowSessionKeyScan: Boolean = isLoginHttpTarget(firstLine)
    ): HttpBodyDecodeResult {
        if (rawBody.isEmpty()) {
            return HttpBodyDecodeResult(ByteArray(0), emptyList(), null, false, defaultMethod, null, null, null)
        }

        val decompressed = decompressHttpBody(rawBody, contentEncoding)
        var keyFound = if (allowSessionKeyScan) {
            tryExtractSessionKeys(
                raw = decompressed,
                contentEncoding = contentEncoding,
                sourcePrefix = "http:${firstLine.take(40)}",
                allowScanFallback = true
            ) || (decompressed !== rawBody && tryExtractSessionKeys(
                raw = rawBody,
                contentEncoding = "",
                sourcePrefix = "http_raw:${firstLine.take(40)}",
                allowScanFallback = true
            ))
        } else false

        if (decompressed.size >= 4 &&
            (decompressed[0].toInt() and 0xFF) == 0xAB &&
            (decompressed[1].toInt() and 0xFF) == 0x4B &&
            (decompressed[2].toInt() and 0xFF) == 0x54 &&
            (decompressed[3].toInt() and 0xFF) == 0x58
        ) {
            return HttpBodyDecodeResult(
                plainBytes = decompressed,
                tree = emptyList(),
                text = null,
                keyFound = false,
                methodTag = "HTTP_KTX",
                uid = null,
                nick = null,
                detailLine = "KTX GPU texture asset (${decompressed.size}B)"
            )
        }

        // 1. Direct Protobuf (4-byte length prefix or 64-byte /MajorLogin prefix)
        val protoCandidates = buildList {
            add(decompressed)
            if (decompressed.size > 6) {
                val beLen = readU32BE(decompressed, 0)
                val leLen = (decompressed[0].toInt() and 0xFF) or
                    ((decompressed[1].toInt() and 0xFF) shl 8) or
                    ((decompressed[2].toInt() and 0xFF) shl 16) or
                    ((decompressed[3].toInt() and 0xFF) shl 24)
                if (beLen == decompressed.size - 4 || leLen == decompressed.size - 4) {
                    add(decompressed.copyOfRange(4, decompressed.size))
                }
            }
            if (decompressed.size > MAJOR_LOGIN_OFFSET + 4) {
                add(decompressed.copyOfRange(MAJOR_LOGIN_OFFSET, decompressed.size))
            }
        }
        for (protoBuf in protoCandidates) {
            if (looksLikeProto(protoBuf) && isValidProtobuf(protoBuf)) {
                val tree = decodeProtobufRecursive(protoBuf)
                if (tree.isNotEmpty()) {
                    if (allowSessionKeyScan) {
                        keyFound = tryExtractSessionKeys(protoBuf, "", "http_proto", allowScanFallback = true) || keyFound
                    }
                    if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
                    val (uid, nick) = extractPlayerIdentities(tree, null)
                    val method = if (keyFound) "HTTP_KEY" else "${defaultMethod}_PROTO"
                    return HttpBodyDecodeResult(
                        plainBytes = protoBuf,
                        tree = tree,
                        text = null,
                        keyFound = keyFound,
                        methodTag = method,
                        uid = uid,
                        nick = nick,
                        detailLine = "HTTP Protobuf (${tree.size} fields · ${protoBuf.size}B)"
                    )
                }
            }
        }

        // 2. AES-128-CBC Decryption (Session Key or Static Free Fire Login Key) on binary body
        val activeSessionKey = parseHexBytes(config.aesKeyHex, 16) ?: discoveredSessionKey
        val activeSessionIv = parseHexBytes(config.aesIvHex, 16) ?: discoveredSessionIv
        val keyPairs = buildList {
            if (activeSessionKey != null && activeSessionIv != null) {
                add(Triple("HTTP_SESSION_AES", activeSessionKey, activeSessionIv))
            }
            add(Triple("HTTP_STATIC_AES", STATIC_AES_KEY, STATIC_AES_IV))
            add(Triple("HTTP_ALT_AES", ALT_STATIC_AES_KEY, ALT_STATIC_AES_IV))
            add(Triple("HTTP_OB56_AES", OB56_STATIC_AES_KEY, OB56_STATIC_AES_IV))
            add(Triple("HTTP_UDP_AUTH_AES", UDP_AUTH_AES_KEY, UDP_AUTH_AES_IV))
        }

        for ((aesLabel, k, iv) in keyPairs) {
            for (offset in AES_OFFSETS) {
                if (offset >= decompressed.size) continue
                val subLen = decompressed.size - offset
                if (subLen < 16 || subLen % 16 != 0) continue
                val rawPt = aesDecryptCbc(decompressed.copyOfRange(offset, decompressed.size), k, iv) ?: continue
                val pt = decompressHttpBody(rawPt, "")
                if (looksLikeProto(pt) && isValidProtobuf(pt)) {
                    val tree = decodeProtobufRecursive(pt)
                    if (tree.isNotEmpty()) {
                        if (allowSessionKeyScan) {
                            keyFound = tryExtractSessionKeys(pt, "", "${aesLabel.lowercase(Locale.US)}@$offset", allowScanFallback = true) || keyFound
                        }
                        if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
                        val (uid, nick) = extractPlayerIdentities(tree, null)
                        return HttpBodyDecodeResult(
                            plainBytes = pt,
                            tree = tree,
                            text = null,
                            keyFound = keyFound,
                            methodTag = if (keyFound) "HTTP_KEY" else "$aesLabel@$offset",
                            uid = uid,
                            nick = nick,
                            detailLine = "Decrypted HTTP ($aesLabel@$offset · ${tree.size} proto fields)"
                        )
                    }
                }
                val decTxt = tryDecodePrintableUtf8(pt)
                if (decTxt != null && decTxt.isNotBlank() && decTxt.any { it.isLetterOrDigit() }) {
                    val pretty = prettyPrintJsonIfValid(decTxt)
                    val (uid, nick) = extractPlayerIdentities(null, pretty)
                    return HttpBodyDecodeResult(
                        plainBytes = pt,
                        tree = emptyList(),
                        text = pretty,
                        keyFound = keyFound,
                        methodTag = "$aesLabel@$offset",
                        uid = uid,
                        nick = nick,
                        detailLine = "Decrypted HTTP text ($aesLabel@$offset): ${pretty.replace('\n', ' ').take(96)}"
                    )
                }
            }
        }

        // 3. Printable UTF-8 / JSON / Form-Encoded / Base64 / Hex-wrapped binary
        val utf8 = tryDecodePrintableUtf8(decompressed)
        if (utf8 != null) {
            val trimmed = utf8.trim()
            val encodedBlob: ByteArray? = when {
                trimmed.length >= 16 && trimmed.length % 2 == 0 &&
                    trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } -> {
                    hexToBytesOrNull(trimmed)
                }
                trimmed.length >= 24 && trimmed.length % 4 == 0 &&
                    trimmed.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '=' || it == '-' || it == '_' } -> {
                    try {
                        Base64.decode(trimmed, if ('-' in trimmed || '_' in trimmed) Base64.URL_SAFE else Base64.DEFAULT)
                    } catch (_: Exception) {
                        null
                    }
                }
                else -> null
            }

            if (encodedBlob != null && encodedBlob.size >= 4) {
                val blob = decompressHttpBody(encodedBlob, "")
                if (looksLikeProto(blob) && isValidProtobuf(blob)) {
                    val tree = decodeProtobufRecursive(blob)
                    if (tree.isNotEmpty()) {
                        if (allowSessionKeyScan) {
                            keyFound = tryExtractSessionKeys(blob, "", "http_b64", allowScanFallback = true) || keyFound
                        }
                        if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
                        val (uid, nick) = extractPlayerIdentities(tree, null)
                        return HttpBodyDecodeResult(
                            plainBytes = blob,
                            tree = tree,
                            text = utf8,
                            keyFound = keyFound,
                            methodTag = if (keyFound) "HTTP_KEY" else "${defaultMethod}_B64_PROTO",
                            uid = uid,
                            nick = nick,
                            detailLine = "Encoded HTTP Protobuf (${tree.size} fields)"
                        )
                    }
                }
                for ((aesLabel, k, iv) in keyPairs) {
                    if (blob.size >= 16 && blob.size % 16 == 0) {
                        val rawPt = aesDecryptCbc(blob, k, iv) ?: continue
                        val pt = decompressHttpBody(rawPt, "")
                        if (looksLikeProto(pt) && isValidProtobuf(pt)) {
                            val tree = decodeProtobufRecursive(pt)
                            if (tree.isNotEmpty()) {
                                if (allowSessionKeyScan) {
                                    keyFound = tryExtractSessionKeys(pt, "", "http_b64_aes", allowScanFallback = true) || keyFound
                                }
                                if (config.autoDetectRudp) passivelyInspectMatchFrame(tree)
                                val (uid, nick) = extractPlayerIdentities(tree, null)
                                return HttpBodyDecodeResult(
                                    plainBytes = pt,
                                    tree = tree,
                                    text = null,
                                    keyFound = keyFound,
                                    methodTag = if (keyFound) "HTTP_KEY" else "${aesLabel}_B64",
                                    uid = uid,
                                    nick = nick,
                                    detailLine = "Decrypted Encoded HTTP ($aesLabel · ${tree.size} proto fields)"
                                )
                            }
                        }
                        val ptTxt = tryDecodePrintableUtf8(pt)
                        if (ptTxt != null && ptTxt.isNotBlank() && ptTxt.any { it.isLetterOrDigit() }) {
                            val pretty = prettyPrintJsonIfValid(ptTxt)
                            val (uid, nick) = extractPlayerIdentities(null, pretty)
                            return HttpBodyDecodeResult(
                                plainBytes = pt,
                                tree = emptyList(),
                                text = pretty,
                                keyFound = keyFound,
                                methodTag = "${aesLabel}_B64",
                                uid = uid,
                                nick = nick,
                                detailLine = "Decrypted Encoded HTTP text ($aesLabel): ${pretty.replace('\n', ' ').take(96)}"
                            )
                        }
                    }
                }
            }

            val pretty = if (trimmed.startsWith("eyJ") && trimmed.count { it == '.' } == 2) {
                decodeJwtClaims(trimmed)?.toString(2) ?: prettyPrintJsonIfValid(utf8)
            } else {
                prettyPrintJsonIfValid(utf8)
            }
            val (uid, nick) = extractPlayerIdentities(null, pretty)
            return HttpBodyDecodeResult(
                plainBytes = decompressed,
                tree = emptyList(),
                text = pretty,
                keyFound = keyFound,
                methodTag = if (keyFound) "HTTP_KEY" else "${defaultMethod}_TEXT",
                uid = uid,
                nick = nick,
                detailLine = if (pretty.isNotBlank()) "${firstLine.take(48)} · ${pretty.replace('\n', ' ').take(96)}" else null
            )
        }

        // 4. Fallback: decompressed binary body (still keeps hex + size)
        return HttpBodyDecodeResult(
            plainBytes = decompressed,
            tree = emptyList(),
            text = null,
            keyFound = keyFound,
            methodTag = if (keyFound) "HTTP_KEY" else defaultMethod,
            uid = null,
            nick = null,
            detailLine = "HTTP binary body (${decompressed.size}B)"
        )
    }

    fun decodeHttpPacket(
        seq: Long,
        timestampMs: Long,
        direction: Direction,
        srcIp: String,
        srcPort: Int,
        dstIp: String,
        dstPort: Int,
        firstLine: String,
        headersText: String,
        body: ByteArray,
        rawBytes: ByteArray,
        contentEncodingOverride: String = ""
    ): DecodedPacket {
        val sockKey = httpSocketKey(direction, srcIp, srcPort, dstIp, dstPort)
        val pairedPath = if (direction == Direction.C2S) {
            val reqTarget = firstLine.split(' ').getOrNull(1)?.take(80) ?: firstLine.take(80)
            if (httpFlowRequestPath.size > 256) httpFlowRequestPath.clear()
            httpFlowRequestPath[sockKey] = reqTarget
            reqTarget
        } else {
            httpFlowRequestPath[sockKey]
        }
        val allowKeyScan = isLoginHttpTarget(firstLine) || isLoginHttpTarget(pairedPath)
        val enc = contentEncodingOverride.ifBlank { extractHeaderValue(headersText, "content-encoding") }
        val res = decodeHttpBodyPayload(body, enc, firstLine, defaultMethod = "HTTP_VPN", allowSessionKeyScan = allowKeyScan)

        val tag = if (res.keyFound) "SESSION_KEY" else "HTTP_API"
        val displayFirst = if (direction == Direction.S2C && !pairedPath.isNullOrBlank() && firstLine.startsWith("HTTP/")) {
            "${firstLine.take(36)} ← ${pairedPath.take(54)}"
        } else {
            firstLine.take(96)
        }
        val detail = when {
            res.keyFound -> "Captured Session Key + IV from ${pairedPath ?: firstLine.take(48)}"
            !res.detailLine.isNullOrBlank() -> if (direction == Direction.S2C && !pairedPath.isNullOrBlank()) {
                "${pairedPath.take(42)} · ${res.detailLine}"
            } else res.detailLine
            else -> "VPN HTTP: ${displayFirst.take(56)}"
        }
        val cleanHeaders = headersText.trim().take(2048).ifBlank { null }
        val plain = when {
            res.plainBytes.isNotEmpty() -> res.plainBytes.toHex()
            rawBytes.isNotEmpty() -> rawBytes.toHex()
            else -> null
        }
        return DecodedPacket(
            seq = seq,
            timestampMs = timestampMs,
            protocol = ProtocolType.HTTP,
            direction = direction,
            srcIp = srcIp,
            srcPort = srcPort,
            dstIp = dstIp,
            dstPort = dstPort,
            payloadLength = rawBytes.size.coerceAtLeast(body.size),
            payloadHex = rawBytes.toHex(limit = 512),
            ipPacket = ByteArray(0),
            decoded = true,
            decodeMethod = res.methodTag,
            summary = if (res.keyFound) "SESSION KEY + IV EXTRACTED · ${displayFirst.take(60)}" else displayFirst.take(96),
            actionTag = tag,
            actionDetail = detail,
            category = CaptureStore.resolveCategory(tag),
            labelSource = "known_cmd",
            plainHex = plain,
            protobufTree = res.tree.takeIf { it.isNotEmpty() },
            capturedUid = res.uid,
            capturedNickname = res.nick,
            httpHeaders = cleanHeaders,
            decodedText = res.text?.take(8192)
        )
    }

    private fun buildTlsPacket(seq: Long, event: RawPacketEvent, data: ByteArray, hex: String): DecodedPacket {
        val sni = parseTlsClientHelloSni(data)
        if (!sni.isNullOrBlank()) {
            registerHostIp(event.dstIp, sni)
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = ProtocolType.HTTP,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = sni,
                dstPort = event.dstPort,
                payloadLength = data.size,
                payloadHex = hex,
                ipPacket = ByteArray(0),
                decoded = true,
                decodeMethod = "TLS_SNI",
                summary = "HTTPS SNI · https://$sni:${event.dstPort} (${event.dstIp})",
                actionTag = "TLS_SNI",
                actionDetail = "HTTPS domain $sni (SSL-pinned / Non-Root Android 7+ blocks CA body decryption)",
                category = CaptureStore.resolveCategory("TLS_SNI"),
                labelSource = "known_cmd",
                decodedText = "URL: https://$sni:${event.dstPort}/\nServer IP: ${event.dstIp}:${event.dstPort}\nStatus: TLS ClientHello captured (app rejected User CA / uses SSL Pinning, so encrypted body is protected on Non-Root Android 7+)"
            )
        }
        val knownHost = lookupHost(if (event.direction == Direction.C2S) event.dstIp else event.srcIp)
        val hostTag = knownHost ?: "TLS"
        return DecodedPacket(
            seq = seq,
            timestampMs = event.timestampMs,
            protocol = ProtocolType.HTTP,
            direction = event.direction,
            srcIp = event.srcIp,
            srcPort = event.srcPort,
            dstIp = knownHost ?: event.dstIp,
            dstPort = event.dstPort,
            payloadLength = data.size,
            payloadHex = hex,
            ipPacket = ByteArray(0),
            decoded = false,
            decodeMethod = "TLS_HTTPS",
            summary = if (knownHost != null) "TLS HTTPS [$knownHost:${event.dstPort}] (${data.size}B)" else "TLS HTTPS (${event.dstIp}:${event.dstPort} · ${data.size}B)",
            actionTag = "TLS_HTTPS",
            actionDetail = "TLS/SSL encrypted HTTPS ($hostTag · encrypted body requires System CA / unpinned client)",
            category = CaptureStore.resolveCategory("TLS_HTTPS"),
            labelSource = "known_cmd",
            error = "HTTPS uses TLS; app rejected User CA or SSL pinning prevented body inspection."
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

    private fun extractDecodedTextFromProtoTree(tree: List<ProtoField>): Pair<String?, String?> {
        val lines = ArrayList<String>()
        var foundUid: String? = null

        fun summarizeSubTree(fields: List<ProtoField>, prefix: String = "") {
            for (f in fields) {
                when (f.wireType) {
                    "VARINT", "FIXED64" -> {
                        val v = f.value.trim()
                        if (foundUid == null && v.length in 8..11 && v.all { it in '0'..'9' } && !v.startsWith("0")) {
                            foundUid = v
                            lines.add("${prefix}f${f.fieldNumber} (UID): $v")
                        }
                    }
                    "STRING" -> {
                        val v = f.value.trim()
                        if (v.length in 2..120) {
                            if (foundUid == null && v.length in 8..11 && v.all { it in '0'..'9' } && !v.startsWith("0")) {
                                foundUid = v
                            }
                            lines.add("${prefix}f${f.fieldNumber}: $v")
                        }
                    }
                    "MESSAGE" -> f.nested?.let { summarizeSubTree(it, "$prefix${f.fieldNumber}.") }
                }
            }
        }

        fun walk(fields: List<ProtoField>) {
            for (f in fields) {
                when (f.wireType) {
                    "STRING" -> {
                        val s = f.value.trim()
                        if (s.startsWith("eyJ") && s.count { it == '.' } >= 1) {
                            val claims = decodeJwtClaims(s)
                            if (claims != null) {
                                lines.add("JWT Claims:\n${claims.toString(2)}")
                                val mpi = claims.optString("MatchPrepareInfo", "")
                                if (mpi.isNotBlank()) {
                                    try {
                                        val mpiBytes = Base64.decode(mpi, Base64.DEFAULT)
                                        if (mpiBytes.isNotEmpty() && looksLikeProto(mpiBytes)) {
                                            val mpiTree = decodeProtobufRecursive(mpiBytes)
                                            if (mpiTree.isNotEmpty()) {
                                                lines.add("MatchPrepareInfo Protobuf (${mpiTree.size} fields):")
                                                summarizeSubTree(mpiTree, "  ")
                                            }
                                        }
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                        }
                    }
                    "BYTES" -> {
                        val rawBytes = hexToBytesOrNull(f.value)
                        if (rawBytes != null && rawBytes.size >= 16) {
                            val ascii = String(rawBytes, Charsets.ISO_8859_1)
                            val b64Match = Regex("""eyJ[A-Za-z0-9+/_-]{12,}={0,2}""").find(ascii)
                            if (b64Match != null) {
                                try {
                                    val token = b64Match.value
                                    val decoded = if ('.' in token) {
                                        decodeJwtClaims(token)?.toString(2)
                                    } else {
                                        val b = Base64.decode(token, if ('-' in token || '_' in token) Base64.URL_SAFE else Base64.DEFAULT)
                                        tryDecodePrintableUtf8(b)?.let { prettyPrintJsonIfValid(it) }
                                    }
                                    if (!decoded.isNullOrBlank()) {
                                        lines.add("Embedded JSON/JWT (f${f.fieldNumber}):\n$decoded")
                                    }
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                    "MESSAGE" -> f.nested?.let { walk(it) }
                }
            }
        }

        walk(tree)
        val out = if (lines.isNotEmpty()) lines.joinToString("\n").take(8192) else null
        return out to foundUid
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

        // 0.2 Check 10-byte 0xXX19 C2S ping frames ([1B msg][0x19][00 00 00 04][4B token]) & 6B23A0E7 handshake
        if (forcedHttp == null && event.direction == Direction.C2S && data.size == 10 &&
            (data[1].toInt() and 0xFF) == 0x19 && readU32BE(data, 2) == 4
        ) {
            val msg = data[0].toInt() and 0xFF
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
                decodeMethod = "LOBBY_PING",
                summary = "TCP %02X19 heartbeat (10B · token=%s)".format(Locale.US, msg, data.copyOfRange(6, 10).toHex()),
                actionTag = "TCP_PING",
                actionDetail = "Lobby TCP %02X19 4-byte ping".format(Locale.US, msg),
                category = CaptureStore.resolveCategory("TCP_PING"),
                labelSource = "known_cmd",
                plainHex = data.copyOfRange(6, 10).toHex()
            )
        }
        if (forcedHttp == null && data.size >= 16 &&
            (data[0].toInt() and 0xFF) == 0x6B &&
            (data[1].toInt() and 0xFF) == 0x23 &&
            (data[2].toInt() and 0xFF) == 0xA0 &&
            (data[3].toInt() and 0xFF) == 0xE7
        ) {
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
                decodeMethod = "LOBBY_HANDSHAKE",
                summary = "Lobby TCP Session Handshake (${data.size}B)",
                actionTag = "LOBBY_FRAME",
                actionDetail = "Encrypted C2S lobby key-exchange / session init (0x6B23A0E7, ${data.size}B)",
                category = CaptureStore.resolveCategory("LOBBY_FRAME"),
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
                var decodeLabel = if (activeSessionKey != null && activeSessionIv != null) {
                    "AUTH_SESSION@$hdrLen"
                } else {
                    "AUTH_FRAME@$hdrLen"
                }
                val authKeys = buildList {
                    if (activeSessionKey != null && activeSessionIv != null) {
                        add(Triple("AUTH_SESSION@$hdrLen", activeSessionKey, activeSessionIv))
                    }
                    add(Triple("AUTH_STATIC@$hdrLen", STATIC_AES_KEY, STATIC_AES_IV))
                    add(Triple("AUTH_ALT@$hdrLen", ALT_STATIC_AES_KEY, ALT_STATIC_AES_IV))
                    add(Triple("AUTH_OB56@$hdrLen", OB56_STATIC_AES_KEY, OB56_STATIC_AES_IV))
                    add(Triple("AUTH_UDP@$hdrLen", UDP_AUTH_AES_KEY, UDP_AUTH_AES_IV))
                }
                if (ct.size >= 16 && ct.size % 16 == 0) {
                    for ((label, k, iv) in authKeys) {
                        val isSession = label.startsWith("AUTH_SESSION")
                        val pt = aesDecryptCbcStrict(ct, k, iv) ?: if (isSession) aesDecryptCbc(ct, k, iv) else null
                        val txt = if (pt != null) tryDecodePrintableUtf8(pt) else null
                        if (pt != null && txt != null && (isSession || txt.startsWith("eyJ") || txt.trimStart().startsWith("{"))) {
                            decodedAuth = true
                            decodeLabel = label
                            plainHex = pt.toHex()
                            if (txt.startsWith("eyJ")) {
                                val claims = decodeJwtClaims(txt)
                                jwtSummary = claims?.toString() ?: txt.take(160)
                            } else {
                                jwtSummary = txt.take(160)
                            }
                            break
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
                    decodeMethod = decodeLabel,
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
                    val gotSessionKey = tryExtractSessionKeys(body, "", "tcp_${frameTypeHex.lowercase(Locale.US)}", allowScanFallback = false)
                    if (tree.isNotEmpty()) {
                        if (config.autoDetectRudp) passivelyInspectMatchFrame(tree, prefix)
                        val (tag, detail, src) = if (gotSessionKey) {
                            Classification("SESSION_KEY", "Captured TCP Session Key + IV ($frameTypeHex)", "known_cmd")
                        } else {
                            classifyTcp(prefix, data.size, tree, false)
                        }
                        val (uidStr, nickStr) = extractPlayerIdentities(tree)
                        val (extraText, extraUid) = extractDecodedTextFromProtoTree(tree)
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
                            capturedUid = uidStr ?: extraUid,
                            capturedNickname = nickStr,
                            decodedText = extraText
                        )
                    }
                }
                val text = tryDecodePrintableUtf8(body)
                if (text != null) {
                    val firstByte = data[0].toInt() and 0xFF
                    if (firstByte >= 0x80 && body.size <= 16) {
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
                            decodeMethod = "LOBBY_PONG",
                            summary = "Lobby %s pong (%dB: %s)$reasmSuffix".format(Locale.US, frameTypeHex, body.size, text.take(24)),
                            actionTag = "TCP_PING",
                            actionDetail = "Server lobby heartbeat pong ($frameTypeHex, ${body.size}B: ${text.take(24)})",
                            category = CaptureStore.resolveCategory("TCP_PING"),
                            labelSource = "known_cmd",
                            plainHex = body.toHex(),
                            decodedText = text.take(256)
                        )
                    }
                    val (uidStr, nickStr) = extractPlayerIdentities(null, text)
                    val pretty = prettyPrintJsonIfValid(text)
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
                        decodeMethod = "TEXT_0x%02X".format(Locale.US, firstByte),
                        summary = "Text $frameTypeHex (${body.size}B)$reasmSuffix: ${text.take(64)}",
                        actionTag = "LOBBY_FRAME",
                        actionDetail = text.take(160),
                        category = CaptureStore.resolveCategory("LOBBY_FRAME"),
                        labelSource = "known_cmd",
                        plainHex = body.toHex(),
                        capturedUid = uidStr,
                        capturedNickname = nickStr,
                        decodedText = pretty.take(8192)
                    )
                }
                if (body.size >= 16 && body.size % 16 == 0) {
                    val keyPairs = buildList {
                        if (activeSessionKey != null && activeSessionIv != null) {
                            add(Triple("S2C_SESSION@5", activeSessionKey, activeSessionIv))
                        }
                        add(Triple("S2C_STATIC@5", STATIC_AES_KEY, STATIC_AES_IV))
                        add(Triple("S2C_ALT@5", ALT_STATIC_AES_KEY, ALT_STATIC_AES_IV))
                        add(Triple("S2C_OB56@5", OB56_STATIC_AES_KEY, OB56_STATIC_AES_IV))
                        add(Triple("S2C_UDP_AUTH@5", UDP_AUTH_AES_KEY, UDP_AUTH_AES_IV))
                    }
                    for ((methodLabel, k, v) in keyPairs) {
                        val rawPt = aesDecryptCbc(body, k, v) ?: continue
                        val pt = if (looksLikeProto(rawPt) && isValidProtobuf(rawPt)) rawPt else decompressHttpBody(rawPt, "")
                        if (!isValidProtobuf(pt)) continue
                        val tree = decodeProtobufRecursive(pt)
                        if (tree.isEmpty()) continue
                        val keyFound = tryExtractSessionKeys(pt, "", methodLabel.lowercase(Locale.US), allowScanFallback = false)
                        if (config.autoDetectRudp) passivelyInspectMatchFrame(tree, prefix)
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

        // 2.2 Check Free Fire Realtime Relay 0x01 / 0x04 [4B BE length] frames (C2S & S2C match/voice relay)
        if (forcedHttp == null && data.size == 7 &&
            (data[0].toInt() and 0xFF) == 0x04 &&
            (data[1].toInt() and 0xFF) == 0x00 &&
            readU32BE(data, 1) == 2
        ) {
            val peerHex = data.copyOfRange(5, 7).toHex()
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
                decodeMethod = "FF_RELAY_0x04",
                summary = "Relay 0x04 keepalive/ack (peer=$peerHex)",
                actionTag = "TCP_PING",
                actionDetail = "Free Fire Realtime TCP Relay 0x04 keepalive (peer=0x$peerHex)",
                category = CaptureStore.resolveCategory("TCP_PING"),
                labelSource = "known_cmd",
                plainHex = peerHex
            )
        }
        if (forcedHttp == null && data.size >= 10 &&
            (data[0].toInt() and 0xFF) == 0x01 &&
            (data[1].toInt() and 0xFF) == 0x00
        ) {
            val beLen = readU32BE(data, 1)
            val relayCmd = data[5].toInt() and 0xFF
            val hasZeroSeqHi = (data[6].toInt() and 0xFF) == 0x00
            val isExactTotal = beLen == data.size && hasZeroSeqHi
            val isLegacyS2c = event.direction == Direction.S2C &&
                beLen == data.size - 5 &&
                relayCmd in setOf(0x01, 0x03, 0x04, 0x07, 0x08, 0x0C) &&
                hasZeroSeqHi
            if ((isExactTotal && relayCmd in setOf(0x01, 0x03, 0x04, 0x07, 0x08, 0x0C)) ||
                (isExactTotal && data.size in 10..32) ||
                isLegacyS2c
            ) {
                val hdrOff = if (hasZeroSeqHi) 10 else 6
                val relaySeq = if (hasZeroSeqHi && data.size >= 10) readU32BE(data, 6) else null
                val uidMatch = if (data.size > hdrOff) {
                    Regex("""[1-9]\d{7,11}""").find(
                        String(data, hdrOff, min(data.size - hdrOff, 220), Charsets.ISO_8859_1)
                    )?.value
                } else null
                val asciiStrings = if (data.size > hdrOff) {
                    Regex("""[A-Za-z0-9#_|./:-]{4,}""").findAll(
                        String(data, hdrOff, min(data.size - hdrOff, 1024), Charsets.ISO_8859_1)
                    ).map { it.value }.filterNot { it == uidMatch }.distinct().take(10).toList()
                } else emptyList()
                val tokenEnd = min(data.size, hdrOff + 16)
                val tokenPreview = if (tokenEnd > hdrOff) data.copyOfRange(hdrOff, tokenEnd).toHex() else ""
                val resolvedHost = lookupHost(if (event.direction == Direction.C2S) event.dstIp else event.srcIp)
                val hostPart = resolvedHost?.let { " [$it]" } ?: ""
                val reasmSuffix = if (isReassembled) " · reassembled" else ""
                val cmdLabel = when (relayCmd) {
                    0x01 -> "DATA"
                    0x03 -> "JOIN"
                    0x04 -> "SYNC_04"
                    0x07 -> "HELLO"
                    0x08 -> "ACK"
                    0x0C -> "EVENT_0C"
                    else -> "CMD_%02X".format(Locale.US, relayCmd)
                }
                val tree = run {
                    var bestTree: List<ProtoField> = emptyList()
                    for (probeOff in intArrayOf(hdrOff, hdrOff + 16, 44, 52, 64, 72)) {
                        if (probeOff + 4 < data.size) {
                            val sub = data.copyOfRange(probeOff, data.size)
                            if (looksLikeProto(sub) && isValidProtobuf(sub)) {
                                val t = decodeProtobufRecursive(sub)
                                if (t.isNotEmpty()) {
                                    bestTree = t
                                    break
                                }
                            }
                        }
                    }
                    bestTree
                }
                val summary = buildString {
                    append("Relay 0x01/$cmdLabel")
                    if (relaySeq != null) append(" #$relaySeq")
                    if (!uidMatch.isNullOrBlank()) append(" · UID=$uidMatch")
                    append("$hostPart (${data.size}B)$reasmSuffix")
                }
                val detail = buildString {
                    append("Free Fire Realtime TCP Relay ($cmdLabel)")
                    if (relaySeq != null) append(" · seq=$relaySeq")
                    if (!uidMatch.isNullOrBlank()) append(" · UID=$uidMatch")
                    if (tokenPreview.isNotBlank()) append(" · sid=${tokenPreview.take(16)}")
                    if (tree.isNotEmpty()) append(" · ${tree.size} proto fields")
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
                    decodeMethod = "FF_RELAY_0x01",
                    summary = summary,
                    actionTag = "MATCH_RELAY",
                    actionDetail = detail,
                    category = CaptureStore.resolveCategory("MATCH_RELAY"),
                    labelSource = "known_cmd",
                    plainHex = if (data.size > 10) data.copyOfRange(5, data.size).toHex() else null,
                    protobufTree = tree.takeIf { it.isNotEmpty() },
                    capturedUid = uidMatch,
                    decodedText = buildString {
                        appendLine("Frame: 0x01/$cmdLabel (beLen=$beLen)")
                        if (relaySeq != null) appendLine("Sequence: $relaySeq (0x%04X)".format(Locale.US, relaySeq))
                        if (!uidMatch.isNullOrBlank()) appendLine("Player UID: $uidMatch")
                        if (tokenPreview.isNotBlank()) appendLine("Session Token: $tokenPreview")
                        if (!resolvedHost.isNullOrBlank()) appendLine("Server Host: $resolvedHost")
                        if (asciiStrings.isNotEmpty()) appendLine("Strings: ${asciiStrings.joinToString(" | ")}")
                    }.trim()
                )
            }
        }

        // 2.5 Check [4B BE length][raw protobuf] (GVoice routing / lobby server endpoints)
        if (forcedHttp == null && data.size >= 6) {
            val declared4 = readU32BE(data, 0)
            if (declared4 == data.size - 4) {
                val body4 = data.copyOfRange(4, data.size)
                if (looksLikeProto(body4) && isValidProtobuf(body4)) {
                    val tree = decodeProtobufRecursive(body4)
                    if (tree.isNotEmpty()) {
                        if (config.autoDetectRudp) passivelyInspectMatchFrame(tree, null)
                        val (tag, detail, src) = classifyTcp(null, data.size, tree, false)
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
                            decodeMethod = "LEN4_PROTO",
                            summary = "Len-Prefixed Protobuf (${tree.size} fields · ${body4.size}B)",
                            actionTag = tag,
                            actionDetail = detail,
                            category = CaptureStore.resolveCategory(tag),
                            labelSource = src,
                            plainHex = body4.toHex(),
                            protobufTree = tree,
                            capturedUid = uidStr,
                            capturedNickname = nickStr
                        )
                    }
                }
            }
        }

        // 2.6 Check GVoice room/media framing (0xFEFFFF7F ...)
        if (forcedHttp == null && data.size >= 8 &&
            (data[0].toInt() and 0xFF) == 0xFE &&
            (data[1].toInt() and 0xFF) == 0xFF &&
            (data[2].toInt() and 0xFF) == 0xFF &&
            (data[3].toInt() and 0xFF) == 0x7F
        ) {
            val asciiPreview = String(data, 4, min(data.size - 4, 96), Charsets.US_ASCII)
                .filter { it in ' '..'~' }
                .trim()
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
                decodeMethod = "GVOICE",
                summary = if (asciiPreview.isNotEmpty()) "GVoice frame (${data.size}B) · ${asciiPreview.take(48)}" else "GVoice voice/control (${data.size}B)",
                actionTag = "VOICE_FRAME",
                actionDetail = if (asciiPreview.isNotEmpty()) "GVoice: ${asciiPreview.take(96)}" else "GVoice room/media packet",
                category = CaptureStore.resolveCategory("VOICE_FRAME"),
                labelSource = "known_cmd",
                decodedText = asciiPreview.takeIf { it.isNotEmpty() }
            )
        }

        // 3. Check C2S 0x19 framed AES-128-CBC + Protobuf ([1B msg][0x19][4B len][ct])
        if (forcedHttp == null && event.direction == Direction.C2S && data.size >= 22 && (data[1].toInt() and 0xFF) == 0x19) {
            val msgByte = data[0].toInt() and 0xFF
            val declaredLen = readU32BE(data, 2)
            val ct = data.copyOfRange(6, data.size)
            if (ct.size >= 16 && ct.size % 16 == 0) {
                val keyPairs = buildList {
                    if (activeSessionKey != null && activeSessionIv != null) {
                        add(Triple("SESSION@6", activeSessionKey, activeSessionIv))
                    }
                    add(Triple("STATIC@6", STATIC_AES_KEY, STATIC_AES_IV))
                    add(Triple("ALT@6", ALT_STATIC_AES_KEY, ALT_STATIC_AES_IV))
                    add(Triple("OB56@6", OB56_STATIC_AES_KEY, OB56_STATIC_AES_IV))
                    add(Triple("UDP_AUTH@6", UDP_AUTH_AES_KEY, UDP_AUTH_AES_IV))
                }
                for ((methodLabel, k, v) in keyPairs) {
                    val pt = aesDecryptCbc(ct, k, v) ?: continue
                    if (!isValidProtobuf(pt)) continue
                    val tree = decodeProtobufRecursive(pt)
                    if (tree.isEmpty()) continue
                    val keyFound = tryExtractSessionKeys(pt, "", methodLabel.lowercase(Locale.US), allowScanFallback = false)
                    if (config.autoDetectRudp) passivelyInspectMatchFrame(tree, null)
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
                if (declaredLen == ct.size) {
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
                        decodeMethod = "LOBBY_0x%02X19".format(Locale.US, msgByte),
                        summary = "Encrypted C2S %02X19 lobby frame (${ct.size}B) · needs Session Key".format(Locale.US, msgByte),
                        actionTag = "LOBBY_FRAME",
                        actionDetail = "Encrypted C2S %02X19 frame · requires /MajorLogin Session Key + IV".format(Locale.US, msgByte),
                        category = CaptureStore.resolveCategory("LOBBY_FRAME"),
                        labelSource = "known_cmd",
                        error = "Encrypted with /MajorLogin Session Key (capture login or paste AES key/IV)"
                    )
                }
            }
        }

        // 4. Check HTTP plaintext (reassembled full HTTP body or immediate HTTP packet)
        val httpMsg = forcedHttp ?: parseSingleHttpPacket(data)
        if (httpMsg != null) {
            val sockKey = httpSocketKey(event.direction, event.srcIp, event.srcPort, event.dstIp, event.dstPort)
            val pairedPath = if (event.direction == Direction.C2S) {
                val reqTarget = httpMsg.firstLine.split(' ').getOrNull(1)?.take(80) ?: httpMsg.firstLine.take(80)
                if (httpFlowRequestPath.size > 256) httpFlowRequestPath.clear()
                httpFlowRequestPath[sockKey] = reqTarget
                reqTarget
            } else {
                httpFlowRequestPath[sockKey]
            }
            val allowKeyScan = isLoginHttpTarget(httpMsg.firstLine) || isLoginHttpTarget(pairedPath)
            val res = decodeHttpBodyPayload(httpMsg.body, httpMsg.contentEncoding, httpMsg.firstLine, defaultMethod = "HTTP_VPN", allowSessionKeyScan = allowKeyScan)
            val tag = if (res.keyFound) "SESSION_KEY" else "HTTP_API"
            val displayFirst = if (event.direction == Direction.S2C && !pairedPath.isNullOrBlank() && httpMsg.firstLine.startsWith("HTTP/")) {
                "${httpMsg.firstLine.take(36)} ← ${pairedPath.take(54)}"
            } else {
                httpMsg.firstLine.take(96)
            }
            val detail = when {
                res.keyFound -> "Captured Session Key + IV from ${pairedPath ?: httpMsg.firstLine.take(48)}"
                !res.detailLine.isNullOrBlank() -> if (event.direction == Direction.S2C && !pairedPath.isNullOrBlank()) {
                    "${pairedPath.take(42)} · ${res.detailLine}"
                } else res.detailLine
                else -> "VPN HTTP: ${displayFirst.take(56)}"
            }
            val splitHdr = httpMsg.headersText.trim().take(2048).ifBlank {
                findHeaderBodySplit(data)?.let {
                    String(data, 0, it.firstHeaderEnd, Charsets.US_ASCII).trim().take(2048)
                }
            }
            return DecodedPacket(
                seq = seq,
                timestampMs = event.timestampMs,
                protocol = ProtocolType.HTTP,
                direction = event.direction,
                srcIp = event.srcIp,
                srcPort = event.srcPort,
                dstIp = event.dstIp,
                dstPort = event.dstPort,
                payloadLength = data.size,
                payloadHex = hex,
                ipPacket = event.ipPacket,
                decoded = true,
                decodeMethod = res.methodTag,
                summary = if (res.keyFound) "SESSION KEY + IV EXTRACTED · ${displayFirst.take(60)}" else displayFirst.take(96),
                actionTag = tag,
                actionDetail = detail,
                category = CaptureStore.resolveCategory(tag),
                labelSource = "known_cmd",
                plainHex = if (res.plainBytes.isNotEmpty()) res.plainBytes.toHex() else data.toHex(),
                protobufTree = res.tree.takeIf { it.isNotEmpty() },
                capturedUid = res.uid,
                capturedNickname = res.nick,
                httpHeaders = splitHdr,
                decodedText = res.text?.take(8192)
            )
        }

        // 5. Check raw Protobuf (strict full-buffer validation)
        if (looksLikeProto(data) && isValidProtobuf(data)) {
            val tree = decodeProtobufRecursive(data)
            if (tree.isNotEmpty()) {
                val keyFound = tryExtractSessionKeys(data, "", "tcp_raw_proto", allowScanFallback = false)
                if (config.autoDetectRudp) passivelyInspectMatchFrame(tree, null)
                val (tag, detail, src) = if (keyFound) {
                    Classification("SESSION_KEY", "Captured TCP Session Key + IV from raw Protobuf", "known_cmd")
                } else {
                    classifyTcp(null, data.size, tree, false)
                }
                val (uidStr, nickStr) = extractPlayerIdentities(tree)
                val (extraText, extraUid) = extractDecodedTextFromProtoTree(tree)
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
                    capturedUid = uidStr ?: extraUid,
                    capturedNickname = nickStr,
                    decodedText = extraText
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

        // 7. Static Free Fire Login/Lobby/Alternate AES-128-CBC (strict PKCS5 pass first, then fallback)
        val staticTcpKeys = listOf(
            Triple("STATIC_AES", STATIC_AES_KEY, STATIC_AES_IV),
            Triple("ALT_AES", ALT_STATIC_AES_KEY, ALT_STATIC_AES_IV),
            Triple("OB56_AES", OB56_STATIC_AES_KEY, OB56_STATIC_AES_IV),
            Triple("UDP_AUTH_AES", UDP_AUTH_AES_KEY, UDP_AUTH_AES_IV)
        )
        for ((lbl, k, v) in staticTcpKeys) {
            tryDecryptTcpAes(seq, event, hex, data, k, v, lbl, strictOnly = true)?.let { return it }
        }
        for ((lbl, k, v) in staticTcpKeys) {
            tryDecryptTcpAes(seq, event, hex, data, k, v, lbl, strictOnly = false)?.let { return it }
        }

        // 8. Fallback scan if a split TCP segment contains strict /MajorLogin protobuf key+IV fields
        if (data.size >= 36 && tryExtractSessionKeys(data, "", "tcp_chunk_scan", allowScanFallback = false)) {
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
        label: String,
        strictOnly: Boolean = false
    ): DecodedPacket? {
        for (offset in AES_OFFSETS) {
            if (offset >= data.size) continue
            val subLen = data.size - offset
            if (subLen < 16 || subLen % 16 != 0) continue
            val slice = data.copyOfRange(offset, data.size)
            val rawPt = if (strictOnly) aesDecryptCbcStrict(slice, key, iv) else aesDecryptCbc(slice, key, iv)
            if (rawPt == null) continue
            val pt = if (looksLikeProto(rawPt) && isValidProtobuf(rawPt)) rawPt else decompressHttpBody(rawPt, "")
            if (looksLikeProto(pt) && isValidProtobuf(pt)) {
                val tree = decodeProtobufRecursive(pt)
                if (tree.isEmpty()) continue
                val keyFound = tryExtractSessionKeys(pt, "", "${label.lowercase(Locale.US)}@$offset", allowScanFallback = false)
                if (config.autoDetectRudp) passivelyInspectMatchFrame(tree, null)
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
            val strictPt = aesDecryptCbcStrict(data.copyOfRange(offset, data.size), key, iv) ?: continue
            val strictDecomp = decompressHttpBody(strictPt, "")
            val decTxt = tryDecodePrintableUtf8(strictDecomp)
            if (decTxt != null && (decTxt.trimStart().startsWith("{") || decTxt.trimStart().startsWith("[") || decTxt.startsWith("eyJ"))) {
                val pretty = prettyPrintJsonIfValid(decTxt)
                val (uidStr, nickStr) = extractPlayerIdentities(null, pretty)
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
                    decodeMethod = "${label}_TXT@$offset",
                    summary = "$label@$offset · ${pretty.replace('\n', ' ').take(64)}",
                    actionTag = "LOBBY_FRAME",
                    actionDetail = pretty.take(160),
                    category = CaptureStore.resolveCategory("LOBBY_FRAME"),
                    labelSource = "known_cmd",
                    plainHex = strictDecomp.toHex(),
                    decodedText = pretty.take(8192),
                    capturedUid = uidStr,
                    capturedNickname = nickStr
                )
            }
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

        if (data.size in 12..32) {
            val tailBytes = data.size - 4
            var maxFreq = 0
            val counts = IntArray(256)
            for (i in 4 until data.size) {
                val c = ++counts[data[i].toInt() and 0xFF]
                if (c > maxFreq) maxFreq = c
            }
            if (tailBytes >= 8 && maxFreq >= (tailBytes * 3) / 4) {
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
                    decodeMethod = "UDP_KEEPALIVE",
                    summary = "Relay NAT/GVoice keepalive (${data.size}B)",
                    actionTag = "KEEPALIVE",
                    actionDetail = "Fixed-pad UDP keepalive/NAT hole-punch (${event.dstIp}:${event.dstPort})",
                    category = CaptureStore.resolveCategory("KEEPALIVE"),
                    labelSource = "known_cmd"
                )
            }
        }

        val crc7Ok = (data[1].toInt() and 0x7F) == crc7(data, 2, data.size)
        val endpointKey = if (event.direction == Direction.C2S) {
            "${event.dstIp}:${event.dstPort}"
        } else {
            "${event.srcIp}:${event.srcPort}"
        }

        // Path 1: User-configured, per-endpoint, or passively-discovered TEA key + mask
        val epPair = endpointTeaKeys[endpointKey]
        val activeTeaKey = parseHexBytes(config.teaKeyHex, 16) ?: epPair?.first ?: discoveredTeaKey
        val activeMask = config.udpMask.takeIf { it.length == 5 } ?: epPair?.second ?: discoveredMask
        val activeSessionKey = parseHexBytes(config.aesKeyHex, 16) ?: discoveredSessionKey
        val activeSessionIv = parseHexBytes(config.aesIvHex, 16) ?: discoveredSessionIv

        if (activeTeaKey != null) {
            val xorKey = activeTeaKey[0].toInt() and 0xFF
            val orderedLayouts = buildList {
                if (activeMask != null) {
                    val custom = activeMask.map { it - '0' }.toIntArray()
                    add(Triple("RUDP", custom, true))
                    val nonRudp = custom.filter { it != 2 }.toIntArray()
                    if (nonRudp.size == 4) {
                        add(Triple("nonRUDP", nonRudp, true))
                    }
                }
                for ((mode, layout) in RUDP_LAYOUTS) {
                    add(Triple(mode, layout, false))
                }
            }

            var bestHeaderOnly: Pair<ParsedUdpHeader, Triple<String, IntArray, Int>>? = null

            for ((modeName, layout, isActiveMask) in orderedLayouts) {
                val hdr = parseUdpHeader(data, layout, xorKey) ?: continue
                if (!isValidUdpFlags(hdr.flags) || hdr.sendOption > 7) continue
                if (hdr.length != data.size - hdr.headerLen) continue
                val body = data.copyOfRange(hdr.headerLen, data.size)
                val encrypted = (hdr.flags and 1) != 0

                if (encrypted) {
                    val content = if (body.size >= 8 && body.size % 8 == 0) {
                        oicqUnpad(teaCbcDecrypt(body, activeTeaKey))
                    } else null

                    if (content != null) {
                        val tree = if (content.size >= 2 && isValidProtobuf(content)) decodeProtobufRecursive(content) else emptyList()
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
                            mode = if (hdr.extId != null) "$modeName+ext" else modeName,
                            crc7Ok = crc7Ok,
                            bruteForced = false,
                            xorByte = xorKey,
                            extId = hdr.extId,
                            extHex = hdr.extHex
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
                            category = CaptureStore.resolveCategory(tag, hdr.cmd),
                            labelSource = src,
                            udpHeader = info,
                            plainHex = content.toHex(),
                            protobufTree = tree.takeIf { it.isNotEmpty() },
                            capturedUid = uidStr,
                            capturedNickname = nickStr
                        )
                    }

                    // Keep best verified RUDP header (prevents Path 2 from overwriting true mask/CMD on OB5x non-OICQ gameplay payloads)
                    if (crc7Ok || isActiveMask) {
                        var hScore = if (isActiveMask) 50 else 0
                        if (crc7Ok) hScore += 15
                        if ((hdr.sendOption >= 2 && modeName == "RUDP") || (hdr.sendOption == 0 && modeName == "nonRUDP")) hScore += 30
                        if (hdr.cmd in CMD_NAMES) hScore += 25
                        else if (hdr.cmd in 1..4095) hScore += 12
                        else if (hdr.cmd == 0) hScore -= 25
                        if (hdr.extId == null) hScore += 8
                        val prevScore = bestHeaderOnly?.second?.third ?: Int.MIN_VALUE
                        if (hScore > prevScore) {
                            bestHeaderOnly = hdr to Triple(modeName, layout, hScore)
                        }
                    }
                    continue
                }

                // Plain / Stream UDP packet ((hdr.flags and 1) == 0, e.g., flags 0x00, 0x04, 0x10, 0x14)
                val activeMatchedAlready = bestHeaderOnly != null && activeMask != null && !isActiveMask
                val validPlainCandidate = !activeMatchedAlready && (
                    isActiveMask ||
                    hdr.cmd in CMD_NAMES ||
                    (hdr.cmd in 1..25000 && ((hdr.sendOption >= 2 && modeName == "RUDP") || (hdr.sendOption == 0 && modeName == "nonRUDP")))
                )
                if (!validPlainCandidate) {
                    continue
                }
                val isStreamFrame = (hdr.flags and 0x10) != 0 && body.size >= 4
                val subSeq = if (isStreamFrame) {
                    (body[0].toInt() and 0xFF) or ((body[1].toInt() and 0xFF) shl 8)
                } else null
                val streamTag = if (isStreamFrame) {
                    ((body[2].toInt() and 0xFF) shl 8) or (body[3].toInt() and 0xFF)
                } else null
                val content = if (isStreamFrame && body.size > 4) body.copyOfRange(4, body.size) else body
                val tree = if (content.size >= 2 && isValidProtobuf(content)) decodeProtobufRecursive(content) else emptyList()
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
                    mode = buildString {
                        append(modeName)
                        if (isStreamFrame) append("+stream")
                        if (hdr.extId != null) append("+ext")
                    },
                    crc7Ok = crc7Ok,
                    bruteForced = false,
                    xorByte = xorKey,
                    extId = hdr.extId,
                    extHex = hdr.extHex
                )
                val (tag, detail, src) = classifyUdp(event.timestampMs, event.direction, data.size, info, tree)
                val (uidStr, nickStr) = extractPlayerIdentities(tree)
                val streamSuffix = if (isStreamFrame) {
                    " · subSeq=$subSeq tag=0x%04X".format(Locale.US, streamTag ?: 0)
                } else ""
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
                    decodeMethod = if (isStreamFrame) "TEA_RUDP_STREAM" else "TEA_RUDP_PLAIN",
                    summary = "$cmdName (${hdr.cmd}) · ${info.layout} · fl=0x%02X$streamSuffix · ${if (tree.isNotEmpty()) "${tree.size} proto fields" else "${content.size}B"}".format(Locale.US, hdr.flags),
                    actionTag = tag,
                    actionDetail = if (isStreamFrame) "$detail (subSeq=$subSeq, streamTag=0x%04X)".format(Locale.US, streamTag ?: 0) else detail,
                    category = CaptureStore.resolveCategory(tag, hdr.cmd),
                    labelSource = src,
                    udpHeader = info,
                    plainHex = body.toHex(),
                    protobufTree = tree.takeIf { it.isNotEmpty() },
                    capturedUid = uidStr,
                    capturedNickname = nickStr
                )
            }

            if (bestHeaderOnly != null) {
                val (hdr, meta) = bestHeaderOnly
                val (modeName, layout, _) = meta
                val body = data.copyOfRange(hdr.headerLen, data.size)
                val aesBodyHit = if (body.size >= 16 && body.size % 16 == 0) {
                    decryptUdpAesBlock(body, activeSessionKey, activeSessionIv)
                } else null
                val tree = aesBodyHit?.tree ?: emptyList()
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
                    mode = if (hdr.extId != null) "$modeName+ext" else modeName,
                    crc7Ok = crc7Ok,
                    bruteForced = false,
                    xorByte = xorKey,
                    extId = hdr.extId,
                    extHex = hdr.extHex
                )
                val (tag, detail, src) = if (aesBodyHit?.keyFound == true) {
                    Classification("SESSION_KEY", "Extracted Key + IV from ${aesBodyHit.label} RUDP body", "known_cmd")
                } else {
                    classifyUdp(event.timestampMs, event.direction, data.size, info, tree)
                }
                val (uidStr, nickStr) = extractPlayerIdentities(tree, aesBodyHit?.text)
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
                    decodeMethod = if (aesBodyHit != null) "RUDP_${aesBodyHit.label}" else "TEA_RUDP_HDR",
                    summary = if (aesBodyHit != null) {
                        "$cmdName (${hdr.cmd}) · ${aesBodyHit.label} · ${tree.size} proto fields"
                    } else {
                        "$cmdName (${hdr.cmd}) · ${info.layout} · fl=0x%02X · ${if (crc7Ok) "CRC7 OK" else "CRC7 BAD"} · header decoded (${body.size}B enc)".format(Locale.US, hdr.flags)
                    },
                    actionTag = tag,
                    actionDetail = detail,
                    category = CaptureStore.resolveCategory(tag, hdr.cmd),
                    labelSource = src,
                    udpHeader = info,
                    plainHex = aesBodyHit?.plainBytes?.toHex(),
                    protobufTree = tree.takeIf { it.isNotEmpty() },
                    capturedUid = uidStr,
                    capturedNickname = nickStr,
                    decodedText = aesBodyHit?.text?.take(8192)
                )
            }
        }

        // Path 1.5: UDP Auth / Encrypted Login datagrams via static_udp_auth_aes, ALT AES, STATIC AES, or Session AES
        tryDecryptUdpAes(
            seq = seq,
            event = event,
            hex = hex,
            data = data,
            crc7Ok = crc7Ok,
            sessionKey = activeSessionKey,
            sessionIv = activeSessionIv
        )?.let { return it }

        // Path 2: Per-endpoint multi-packet XOR/layout confirmation (prevents wrong CMD scrambling)
        if (config.autoDetectRudp) {
            val brute = decodeUdpHeaderWithEndpoint(endpointKey, data, crc7Ok)
            if (brute != null) {
                val (hdr, modeName, layout, xorByte) = brute
                val body = data.copyOfRange(hdr.headerLen, data.size)
                val encrypted = (hdr.flags and 1) != 0
                val aesBodyHit = if (encrypted && body.size >= 16 && body.size % 16 == 0) {
                    decryptUdpAesBlock(body, activeSessionKey, activeSessionIv)
                } else null
                val tree = when {
                    aesBodyHit != null -> aesBodyHit.tree
                    !encrypted && body.size in 2..16384 && isValidProtobuf(body) -> decodeProtobufRecursive(body)
                    else -> emptyList()
                }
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
                    mode = if (hdr.extId != null) "$modeName+ext(auto)" else "$modeName(auto)",
                    crc7Ok = crc7Ok,
                    bruteForced = true,
                    xorByte = xorByte,
                    extId = hdr.extId,
                    extHex = hdr.extHex
                )
                val (tag, detail, src) = if (aesBodyHit?.keyFound == true) {
                    Classification("SESSION_KEY", "Extracted Key + IV from ${aesBodyHit.label} RUDP body", "known_cmd")
                } else {
                    classifyUdp(event.timestampMs, event.direction, data.size, info, tree)
                }
                val (uidStr, nickStr) = extractPlayerIdentities(tree, aesBodyHit?.text)
                val stillEncrypted = encrypted && aesBodyHit == null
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
                    decodeMethod = if (aesBodyHit != null) "RUDP_${aesBodyHit.label}" else "RUDP_AUTO",
                    summary = when {
                        aesBodyHit != null -> "$cmdName (${hdr.cmd}) · ${aesBodyHit.label} · ${tree.size} proto fields"
                        stillEncrypted -> "$cmdName (${hdr.cmd}) · XOR 0x%02X · layout ${info.layout} · TEA encrypted (add key)".format(xorByte)
                        else -> "$cmdName (${hdr.cmd}) · XOR 0x%02X · layout ${info.layout} · plain".format(xorByte)
                    },
                    actionTag = tag,
                    actionDetail = detail,
                    category = CaptureStore.resolveCategory(tag, hdr.cmd),
                    labelSource = src,
                    udpHeader = info,
                    plainHex = aesBodyHit?.plainBytes?.toHex() ?: if (!encrypted) body.toHex() else null,
                    protobufTree = tree.takeIf { it.isNotEmpty() },
                    capturedUid = uidStr,
                    capturedNickname = nickStr,
                    decodedText = aesBodyHit?.text?.take(8192),
                    error = if (stillEncrypted) "Header decoded; configure 16-byte TEA key to decrypt payload" else null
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

    private data class UdpAesHit(
        val label: String,
        val plainBytes: ByteArray,
        val tree: List<ProtoField>,
        val text: String?,
        val keyFound: Boolean
    )

    private fun decryptUdpAesBlock(
        block: ByteArray,
        sessionKey: ByteArray?,
        sessionIv: ByteArray?
    ): UdpAesHit? {
        if (block.size < 16 || block.size % 16 != 0) return null
        val keyPairs = buildList {
            add(Triple("UDP_AUTH_AES", UDP_AUTH_AES_KEY, UDP_AUTH_AES_IV))
            add(Triple("UDP_ALT_AES", ALT_STATIC_AES_KEY, ALT_STATIC_AES_IV))
            add(Triple("UDP_OB56_AES", OB56_STATIC_AES_KEY, OB56_STATIC_AES_IV))
            add(Triple("UDP_STATIC_AES", STATIC_AES_KEY, STATIC_AES_IV))
            if (sessionKey != null && sessionIv != null) {
                add(Triple("UDP_SESSION_AES", sessionKey, sessionIv))
            }
        }
        for ((label, k, iv) in keyPairs) {
            val rawPt = aesDecryptCbcStrict(block, k, iv) ?: continue
            val pt = if (looksLikeProto(rawPt) && isValidProtobuf(rawPt)) rawPt else decompressHttpBody(rawPt, "")
            if (looksLikeProto(pt) && isValidProtobuf(pt)) {
                val tree = decodeProtobufRecursive(pt)
                if (tree.isNotEmpty()) {
                    val keyFound = tryExtractSessionKeys(pt, "", label.lowercase(Locale.US), allowScanFallback = false)
                    if (config.autoDetectRudp) passivelyInspectMatchFrame(tree, null)
                    return UdpAesHit(label, pt, tree, null, keyFound)
                }
            }
            val txt = tryDecodePrintableUtf8(pt)
            if (txt != null && (txt.trimStart().startsWith("{") || txt.trimStart().startsWith("[") || txt.startsWith("eyJ"))) {
                val pretty = prettyPrintJsonIfValid(txt)
                val keyFound = tryExtractSessionKeys(pt, "", "${label.lowercase(Locale.US)}_txt", allowScanFallback = false)
                return UdpAesHit(label, pt, emptyList(), pretty, keyFound)
            }
        }
        return null
    }

    private fun tryDecryptUdpAes(
        seq: Long,
        event: RawPacketEvent,
        hex: String,
        data: ByteArray,
        crc7Ok: Boolean,
        sessionKey: ByteArray?,
        sessionIv: ByteArray?
    ): DecodedPacket? {
        if (data.size < 16) return null
        for (offset in UDP_AES_OFFSETS) {
            if (offset >= data.size) continue
            val subLen = data.size - offset
            if (subLen < 16 || subLen % 16 != 0) continue
            val hit = decryptUdpAesBlock(data.copyOfRange(offset, data.size), sessionKey, sessionIv) ?: continue
            val (uidStr, nickStr) = extractPlayerIdentities(hit.tree, hit.text)
            val tag = if (hit.keyFound) "SESSION_KEY" else "MATCH_AUTH"
            val detail = when {
                hit.keyFound -> "Extracted Key + IV via ${hit.label}@$offset"
                hit.tree.isNotEmpty() -> "Decrypted UDP Auth (${hit.label}@$offset · ${hit.tree.size} proto fields)"
                else -> "Decrypted UDP Auth (${hit.label}@$offset): ${hit.text?.replace('\n', ' ')?.take(96).orEmpty()}"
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
                decodeMethod = "${hit.label}@$offset",
                summary = buildString {
                    append("${hit.label}@$offset · ")
                    if (hit.tree.isNotEmpty()) append("Protobuf (${hit.tree.size} fields)")
                    else append(hit.text?.replace('\n', ' ')?.take(48) ?: "UDP Auth")
                    if (crc7Ok) append(" · CRC7 OK")
                },
                actionTag = tag,
                actionDetail = detail,
                category = CaptureStore.resolveCategory(tag),
                labelSource = "known_cmd",
                plainHex = hit.plainBytes.toHex(),
                protobufTree = hit.tree.takeIf { it.isNotEmpty() },
                capturedUid = uidStr,
                capturedNickname = nickStr,
                decodedText = hit.text?.take(8192)
            )
        }
        return null
    }

    private fun isPlausibleCryptoKey(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val distinct = HashSet<Byte>(16)
        var printableAscii = 0
        var zeroCount = 0
        for (b in bytes) {
            distinct.add(b)
            val v = b.toInt() and 0xFF
            if (v == 0) zeroCount++
            if (v in 0x20..0x7E) printableAscii++
        }
        if (distinct.size < 6 || zeroCount > 6) return false
        val asciiAll = String(bytes, Charsets.US_ASCII).lowercase(Locale.US)
        if ("http" in asciiAll || "://" in asciiAll || "ff_" in asciiAll || "brand" in asciiAll ||
            "garena" in asciiAll || "freefire" in asciiAll || ".com" in asciiAll || ".png" in asciiAll ||
            ".json" in asciiAll || "unity" in asciiAll || "desc" in asciiAll || "t_3" in asciiAll
        ) {
            return false
        }
        // Reject plain-ASCII / struct strings misread as 16-byte binary keys (real 16-byte TEA/AES keys are high-entropy)
        if (printableAscii >= 11) return false
        return true
    }

    private fun passivelyInspectMatchFrame(tree: List<ProtoField>, prefix: Int? = null) {
        var foundIpPort: String? = null
        var foundHexStringKey: ByteArray? = null
        var foundBytesKey: ByteArray? = null
        var foundMask: String? = null
        val ipPortRegex = Regex("""^\d{1,3}(\.\d{1,3}){3}:\d{1,5}$""")

        fun walk(fields: List<ProtoField>) {
            for (f in fields) {
                when (f.wireType) {
                    "STRING" -> {
                        if (ipPortRegex.matches(f.value)) {
                            if (foundIpPort == null) foundIpPort = f.value
                        } else if (f.value.length == 32 && f.value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                            val parsed = parseHexBytes(f.value, 16)
                            if (foundHexStringKey == null && parsed != null && isPlausibleCryptoKey(parsed)) {
                                foundHexStringKey = parsed
                            }
                        } else if (f.value.length == 5 && f.value.toCharArray().sorted().joinToString("") == "01234") {
                            if (foundMask == null) foundMask = f.value
                        }
                    }
                    "BYTES" -> {
                        if (foundBytesKey == null && f.value.length == 32) {
                            val parsed = parseHexBytes(f.value, 16)
                            if (parsed != null && isPlausibleCryptoKey(parsed)) foundBytesKey = parsed
                        } else if (foundBytesKey == null && f.value.length == 64) {
                            // 32-byte key blob (matches udpcapture: split 0..16 & 16..32)
                            val parsed = parseHexBytes(f.value.substring(0, 32), 16)
                            if (parsed != null && isPlausibleCryptoKey(parsed)) foundBytesKey = parsed
                        }
                    }
                    "MESSAGE" -> f.nested?.let { walk(it) }
                }
            }
        }
        walk(tree)

        val isMatchFrame = (prefix != null && prefix in MATCH_FRAME_PREFIXES) || foundIpPort != null
        if (!isMatchFrame) return

        val fk = foundHexStringKey ?: foundBytesKey
        val fm = foundMask
        if (fk == null && fm == null) return

        val ipPort = foundIpPort
        if (ipPort != null && fk != null) {
            endpointTeaKeys[ipPort] = fk to (fm ?: discoveredMask)
        }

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
            val activeMask = fm ?: discoveredMask ?: "auto"
            CaptureStore.recordUdpKey(
                keyHex = activeKey.toHex(),
                mask = activeMask,
                source = if (ipPort != null) "passive_0300_$ipPort" else "passive_0300_0e00"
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

        // 1. User-pinned custom label takes highest priority (never allow non-skill CMDs into SKILL)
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
            100 -> return Classification("MATCH_PROC", "Match session init (CMD 100)", "known_cmd")
            101 -> return Classification("ZONE_STATE", "Server zone / match state update (CMD 101)", "known_cmd")
            447 -> return Classification("MATCH_PROC", "Match process/sync command (CMD 447)", "known_cmd")
            448 -> return Classification("MATCH_AUTH", "Match loading/session auth (CMD 448)", "known_cmd")
            849 -> return Classification("WORLD_SYNC", "Bulk world & zone snapshot (CMD 849)", "known_cmd")
            1900 -> return Classification("S2C_SYNC", "High-rate S2C entity movement sync (CMD 1900)", "known_cmd")
            2000 -> return Classification("S2C_SYNC", "Match sync tick (CMD 2000)", "known_cmd")
            2001 -> return Classification("S2C_SYNC", "Entity state update (CMD 2001)", "known_cmd")
            20000 -> return Classification("S2C_SYNC", "Stream sync tick (CMD 20000)", "known_cmd")
            20001 -> return Classification("S2C_SYNC", "Stream state update (CMD 20001)", "known_cmd")
            20010 -> return Classification("S2C_SYNC", "Stream entity delta (CMD 20010)", "known_cmd")
            20011 -> return Classification("S2C_EVT", "Stream gameplay event (CMD 20011)", "known_cmd")
            20012 -> return Classification("S2C_SYNC", "Stream world state broadcast (CMD 20012)", "known_cmd")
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

        if (tree.isEmpty()) {
            return if (direction == Direction.C2S) {
                when {
                    payloadLen <= 22 && !reliable -> Classification("KEEPALIVE", "Small C2S control packet (CMD ${hdr.cmd})", "auto_analysis")
                    reliable -> Classification("C2S_ACT", "Reliable C2S event (CMD ${hdr.cmd}, order=${hdr.orderId ?: "-"})", "auto_analysis")
                    count >= 5 && intervalMs < 220.0 -> Classification("C2S_STRM", "Continuous C2S stream (~${hz} pkt/s, CMD ${hdr.cmd})", "auto_analysis")
                    else -> Classification("C2S_IN", "C2S gameplay packet (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
                }
            } else {
                when {
                    payloadLen <= 22 && !reliable -> Classification("KEEPALIVE", "Small S2C control packet (CMD ${hdr.cmd})", "auto_analysis")
                    count >= 4 && intervalMs < 250.0 -> Classification("S2C_SYNC", "High-rate S2C sync (~${hz} pkt/s, CMD ${hdr.cmd})", "auto_analysis")
                    payloadLen >= 180 -> Classification("WORLD_SYNC", "Large S2C world/zone packet (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
                    reliable -> Classification("S2C_EVT", "Reliable S2C match event (CMD ${hdr.cmd}, order=${hdr.orderId ?: "-"})", "auto_analysis")
                    else -> Classification("S2C_MSG", "S2C match packet (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
                }
            }
        }

        if (direction == Direction.C2S) {
            if (payloadLen <= 22 && intervalMs >= 700.0) {
                return Classification("HEARTBEAT", "Small periodic C2S keepalive", "auto_analysis")
            }
            // High-rate continuous C2S stream (>= ~6.5 pkt/s) or coordinate float stream is movement, even if sequenced
            if ((count >= 5 && intervalMs < 155.0 && avgLen in 18.0..185.0) ||
                ((!reliable || intervalMs < 200.0) && (floatLikeCount >= 2 || fixed32Count >= 2) && payloadLen in 20..185)
            ) {
                return Classification("C2S_MOVE?", "Fast C2S stream (~${hz} pkt/s, CMD ${hdr.cmd})", "auto_analysis")
            }
            if (reliable && payloadLen in 20..185) {
                lastC2sActionMs = timestampMs
                val looksLikeSkill = !isNonSkillCmd &&
                    skillIdVarints >= 1 &&
                    intervalMs >= 850.0 &&
                    payloadLen in 24..165 &&
                    !hasUidField &&
                    smallCombatVarints <= 3
                if (looksLikeSkill) {
                    lastC2sSkillMs = timestampMs
                    return Classification("SKILL_ACT?", "Character skill/ability trigger (CMD ${hdr.cmd}, ${payloadLen}B)", "auto_analysis")
                }
                return Classification("C2S_ACT", "Reliable C2S shot/action (CMD ${hdr.cmd}, order=${hdr.orderId ?: "-"})", "auto_analysis")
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
                reliable &&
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
        val headerLen: Int,
        val extId: Int? = null,
        val extHex: String? = null
    )

    private data class BruteMatch(
        val header: ParsedUdpHeader,
        val mode: String,
        val layout: IntArray,
        val xorByte: Int,
        val score: Int
    )

    private fun isValidUdpFlags(flags: Int): Boolean = (flags and 0xE8) == 0

    private fun parseUdpHeader(data: ByteArray, layout: IntArray, xorKey: Int): ParsedUdpHeader? {
        val k = xorKey and 0xFF
        val v80 = (k shl 8) or k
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
                (data[off].toInt() and 0xFF) xor k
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
        if (!isValidUdpFlags(flags) || sendOption > 7) return null
        val rem = data.size - off
        if (length == rem) {
            return ParsedUdpHeader(sendOption, cmd, orderId, flags, length, off, null, null)
        }
        // Extended RUDP header when flags bit 2 (0x04) or sendOption bit 2 (0x04) is set: [2B ext_id][1B ext_count][ext_count bytes]
        if (((flags and 4) != 0 || (sendOption and 4) != 0) && rem >= 3) {
            val extId = (((data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)) xor v80) and 0xFFFF
            val extCnt = (data[off + 2].toInt() and 0xFF) xor k
            val extTotal = 3 + extCnt
            if (extCnt in 0..32 && rem == extTotal + length) {
                val extBytes = ByteArray(extCnt) { idx ->
                    ((data[off + 3 + idx].toInt() and 0xFF) xor k).toByte()
                }
                return ParsedUdpHeader(
                    sendOption = sendOption,
                    cmd = cmd,
                    orderId = orderId,
                    flags = flags,
                    length = length,
                    headerLen = off + extTotal,
                    extId = extId,
                    extHex = extBytes.toHex()
                )
            }
        }
        return null
    }

    private fun decodeUdpHeaderWithEndpoint(
        endpointKey: String,
        data: ByteArray,
        crcOk: Boolean
    ): BruteMatch? {
        val state = endpointBruteMap.computeIfAbsent(endpointKey) { EndpointBruteState() }

        synchronized(state) {
            state.locked?.let { (lkXor, lkMode, lkLayout) ->
                val rudpLayout = if (lkLayout.size == 5) lkLayout else null
                val nonRudpLayout = if (lkLayout.size == 4) lkLayout else lkLayout.filter { it != 2 }.toIntArray()

                val rudpHit = rudpLayout?.let { parseUdpHeader(data, it, lkXor) }?.takeIf { h ->
                    val bodyLen = data.size - h.headerLen
                    val plausibleEnc = (h.flags and 1) == 0 || bodyLen == 0 || bodyLen % 8 == 0
                    isValidUdpFlags(h.flags) && h.sendOption in 1..7 && h.length == bodyLen && plausibleEnc && h.cmd != 0
                }
                val nonRudpHit = parseUdpHeader(data, nonRudpLayout, lkXor)?.takeIf { h ->
                    val bodyLen = data.size - h.headerLen
                    val plausibleEnc = (h.flags and 1) == 0 || bodyLen == 0 || bodyLen % 8 == 0
                    isValidUdpFlags(h.flags) && h.sendOption == 0 && h.length == bodyLen && plausibleEnc && h.cmd != 0
                }

                // Prefer exact sendOption alignment (nonRUDP for sendOption==0 like fl=0x10 / PING / ACK; RUDP for sendOption>=1)
                val matched = when {
                    nonRudpHit != null && rudpHit != null -> if (nonRudpHit.cmd in CMD_NAMES || (nonRudpHit.flags and 0x10) != 0) Triple(nonRudpHit, "nonRUDP", nonRudpLayout) else Triple(rudpHit, "RUDP", rudpLayout!!)
                    rudpHit != null -> Triple(rudpHit, lkMode.removeSuffix("(locked)"), rudpLayout!!)
                    nonRudpHit != null -> Triple(nonRudpHit, "nonRUDP", nonRudpLayout)
                    else -> null
                }
                if (matched != null) {
                    state.consecutiveMisses = 0
                    return BruteMatch(matched.first, "${matched.second}(locked)", matched.third, lkXor, 100)
                }

                if (crcOk) {
                    state.consecutiveMisses++
                    if (state.consecutiveMisses < 8) return null
                    // Session rotated (new match on same port): reset and re-discover clean XOR/layout
                    state.locked = null
                    state.consecutiveMisses = 0
                    state.crcPacketsSeen = 0
                    state.candidateScores.clear()
                    state.survivingCandidates = null
                } else {
                    return null
                }
            }
        }

        val candidates = ArrayList<Pair<String, BruteMatch>>()
        for (k in 0..255) {
            for ((mode, layout) in RUDP_LAYOUTS) {
                val h = parseUdpHeader(data, layout, k) ?: continue
                if (!isValidUdpFlags(h.flags) || h.sendOption > 7) continue
                val bodyLen = data.size - h.headerLen
                if (h.length != bodyLen) continue

                val body = data.copyOfRange(h.headerLen, data.size)
                val encrypted = (h.flags and 1) != 0
                if (encrypted && body.isNotEmpty() && body.size % 8 != 0) continue

                var score = if (crcOk) 15 else 0
                if ((h.sendOption >= 1 && mode == "RUDP") || (h.sendOption == 0 && mode == "nonRUDP")) score += 24
                else if (mode == "RUDP") score += 6
                if (h.extId == null) score += 8
                score += when {
                    h.cmd in CMD_NAMES -> 42
                    h.cmd in 1..4095 -> 16
                    h.cmd == 0 -> -60
                    h.cmd > 25000 -> -15
                    else -> 2
                }
                score += if (h.sendOption in 0..5) 8 else -4
                score += if (h.flags in 0..5 || h.flags in 0x10..0x14) 8 else -4
                if (!encrypted) {
                    val hasStreamMarker = (h.flags and 0x10) != 0 && body.size >= 4 && (
                        ((body[2].toInt() and 0xFF) == 0xBE && (body[3].toInt() and 0xFF) == 0xBF) ||
                        ((body[2].toInt() and 0xFF) == 0x1B && (body[3].toInt() and 0xFF) == 0x33) ||
                        h.cmd in 20000..20012
                    )
                    score += when {
                        hasStreamMarker -> 28
                        body.size >= 2 && isValidProtobuf(body) -> 28
                        body.isNotEmpty() -> -12
                        else -> 4
                    }
                } else if (body.size >= 8) {
                    score += 10
                }

                val m = BruteMatch(h, mode, layout, k, score)
                val candId = "$k|$mode|${layout.joinToString("")}"
                candidates.add(candId to m)
            }
        }

        if (candidates.isEmpty()) return null
        candidates.sortByDescending { it.second.score }
        val topMatch = candidates.first().second

        if (!crcOk) {
            // Never lock or poison endpoint state from non-CRC7 packets (QUIC/Voice/Auth/Noise)
            return if (topMatch.score >= 25) topMatch else null
        }

        synchronized(state) {
            state.crcPacketsSeen++
            val plausibleIds = candidates.filter { it.second.score >= 15 }.mapTo(HashSet()) { it.first }
            val activeIds = if (plausibleIds.isNotEmpty()) plausibleIds else candidates.mapTo(HashSet()) { it.first }

            for ((id, m) in candidates) {
                if (id in activeIds) {
                    state.candidateScores[id] = (state.candidateScores[id] ?: 0) + m.score
                }
            }

            val prevSurviving = state.survivingCandidates
            val surviving = if (prevSurviving == null) {
                activeIds.toMutableSet()
            } else {
                prevSurviving.retainAll(activeIds)
                if (prevSurviving.isEmpty() && state.crcPacketsSeen <= 4) {
                    activeIds.toMutableSet()
                } else {
                    prevSurviving
                }
            }
            state.survivingCandidates = surviving

            val readyToLock = (surviving.size == 1 && state.crcPacketsSeen >= 2 && topMatch.score >= 40) ||
                (surviving.isNotEmpty() && state.crcPacketsSeen >= 3 && topMatch.score >= 25)

            if (readyToLock) {
                val winnerId = surviving.maxByOrNull { state.candidateScores[it] ?: 0 }
                val winner = candidates.firstOrNull { it.first == winnerId }?.second
                if (winner != null && winner.header.cmd != 0) {
                    state.locked = Triple(winner.xorByte, winner.mode, winner.layout)
                    val recordTag = "$endpointKey:${winner.xorByte}:${winner.layout.joinToString("")}"
                    if (recordedEndpointKeys.add(recordTag)) {
                        com.nettrace.vpncapture.storage.CaptureStore.recordUdpKey(
                            keyHex = "XOR_0x%02X".format(winner.xorByte),
                            mask = winner.layout.joinToString(""),
                            source = "rudp_confirmed_$endpointKey"
                        )
                    }
                    return winner
                }
            }
        }

        return topMatch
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

    private fun aesDecryptCbcStrict(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray? {
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(data)
        } catch (_: Exception) {
            null
        }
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
                        val nested = if (payload.size >= 2 && looksLikeProto(payload)) {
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
        val headersText: String,
        val contentEncoding: String,
        val body: ByteArray,
        val rawWireBytes: ByteArray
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
        // 0x01 relay frames use total=beLen (not 5+bodyLen) and are handled cleanly by the relay loop below
        if ((buf[0].toInt() and 0xFF) == 0x01 && buf.size >= 6 &&
            (buf[5].toInt() and 0xFF) in setOf(0x01, 0x03, 0x04, 0x07, 0x08, 0x0C)
        ) {
            return false
        }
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

            // Wait cleanly if a partial 0x01 relay header arrived (< 10 bytes) so S2C fallback never mis-slices it
            if (state.bytes.size in 2..9 &&
                (state.bytes[0].toInt() and 0xFF) == 0x01 &&
                (state.bytes[1].toInt() and 0xFF) == 0x00 &&
                readU32BE(state.bytes, 1) in 10..MAX_TCP_STREAM_BYTES
            ) {
                return results
            }

            // Free Fire Realtime TCP Relay 0x01 [4B BE totalLen] + 0x04 keepalive (both C2S & S2C)
            val isRelayStart = (state.bytes.size >= 10 &&
                (state.bytes[0].toInt() and 0xFF) == 0x01 &&
                (state.bytes[1].toInt() and 0xFF) == 0x00 &&
                readU32BE(state.bytes, 1) in 10..MAX_TCP_STREAM_BYTES &&
                (state.bytes[5].toInt() and 0xFF) in setOf(0x01, 0x03, 0x04, 0x07, 0x08, 0x0C) &&
                (state.bytes[6].toInt() and 0xFF) == 0x00) ||
                (state.bytes.size >= 5 &&
                    (state.bytes[0].toInt() and 0xFF) == 0x04 &&
                    (state.bytes[1].toInt() and 0xFF) == 0x00 &&
                    readU32BE(state.bytes, 1) == 2)
            if (isRelayStart) {
                while (state.bytes.size >= 5) {
                    val b0 = state.bytes[0].toInt() and 0xFF
                    val b1 = state.bytes[1].toInt() and 0xFF
                    if (b0 == 0x04 && b1 == 0x00) {
                        val bLen = readU32BE(state.bytes, 1)
                        if (bLen !in 1..16) break
                        val total = 5 + bLen
                        if (state.bytes.size < total) break
                        val f = state.bytes.copyOfRange(0, total)
                        state.bytes = state.bytes.copyOfRange(total, state.bytes.size)
                        results.add(AssembledTcpResult(frameBytes = f, fromMultiChunk = hadBuffered || total != chunk.size))
                        continue
                    }
                    if (b0 == 0x01 && b1 == 0x00 && state.bytes.size >= 10) {
                        val total = readU32BE(state.bytes, 1)
                        if (total !in 10..MAX_TCP_STREAM_BYTES) break
                        if (state.bytes.size < total) break
                        val f = state.bytes.copyOfRange(0, total)
                        state.bytes = state.bytes.copyOfRange(total, state.bytes.size)
                        results.add(AssembledTcpResult(frameBytes = f, fromMultiChunk = hadBuffered || total != chunk.size))
                        continue
                    }
                    break
                }
                if (results.isNotEmpty() || state.bytes.size <= MAX_TCP_STREAM_BYTES) {
                    return results
                }
            }

            // 4-byte [00 00 XX XX] length-prefixed Protobuf / GVoice frames (C2S & S2C)
            if (state.bytes.size >= 4 &&
                (state.bytes[0].toInt() and 0xFF) == 0x00 &&
                (state.bytes[1].toInt() and 0xFF) == 0x00 &&
                readU32BE(state.bytes, 0) in 8..MAX_TCP_STREAM_BYTES &&
                (state.bytes.size == 4 || (state.bytes.size >= 5 && (state.bytes[4].toInt() and 0xFF) != 0x00))
            ) {
                while (state.bytes.size >= 4 &&
                    (state.bytes[0].toInt() and 0xFF) == 0x00 &&
                    (state.bytes[1].toInt() and 0xFF) == 0x00
                ) {
                    val bodyLen = readU32BE(state.bytes, 0)
                    if (bodyLen !in 8..MAX_TCP_STREAM_BYTES) break
                    val total = 4 + bodyLen
                    if (state.bytes.size < total) break
                    val f = state.bytes.copyOfRange(0, total)
                    state.bytes = state.bytes.copyOfRange(total, state.bytes.size)
                    results.add(AssembledTcpResult(frameBytes = f, fromMultiChunk = hadBuffered || total != chunk.size))
                }
                return results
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
                // Skip 3-byte 0x00001D relay keepalive prefix before 0x01 S2C frame if concatenated
                while (state.bytes.size >= 8 &&
                    (state.bytes[0].toInt() and 0xFF) == 0x00 &&
                    (state.bytes[1].toInt() and 0xFF) == 0x00 &&
                    (state.bytes[2].toInt() and 0xFF) == 0x1D &&
                    (state.bytes[3].toInt() and 0xFF) == 0x01 &&
                    (state.bytes[4].toInt() and 0xFF) == 0x00
                ) {
                    state.bytes = state.bytes.copyOfRange(3, state.bytes.size)
                }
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

            if (looksLikeHttp(trimLeadingCrLf(state.bytes))) {
                state.bytes = trimLeadingCrLf(state.bytes)
                while (looksLikeHttp(state.bytes)) {
                    val parsed = tryPopHttpMessage(state.bytes) ?: break
                    val (msg, consumed) = parsed
                    state.bytes = trimLeadingCrLf(state.bytes.copyOfRange(consumed, state.bytes.size))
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

    private fun trimLeadingCrLf(buf: ByteArray): ByteArray {
        var idx = 0
        while (idx < buf.size && (buf[idx] == '\r'.code.toByte() || buf[idx] == '\n'.code.toByte())) {
            idx++
        }
        return if (idx == 0) buf else buf.copyOfRange(idx, buf.size)
    }

    private fun parseSingleHttpPacket(data: ByteArray): ParsedHttpPacket? {
        val clean = trimLeadingCrLf(data)
        if (!looksLikeHttp(clean)) return null
        val split = findHeaderBodySplit(clean)
        if (split == null) {
            val preview = String(clean, 0, min(clean.size, 96), Charsets.UTF_8).replace("\r\n", " ")
            return ParsedHttpPacket(preview, preview, "", ByteArray(0), clean)
        }
        val hdrText = String(clean, 0, split.firstHeaderEnd, Charsets.US_ASCII)
        val firstLine = hdrText.lineSequence().firstOrNull()?.trim() ?: "HTTP"
        val enc = extractHeaderValue(hdrText, "content-encoding")
        val te = extractHeaderValue(hdrText, "transfer-encoding").lowercase(Locale.US)
        val rawBody = clean.copyOfRange(split.bodyStart, clean.size)
        val finalBody = if ("chunked" in te) {
            decodeChunkedHttpBody(clean, split.bodyStart)?.first
                ?: decodeChunkedHttpBodyLenient(clean, split.bodyStart)
                ?: rawBody
        } else {
            rawBody
        }
        return ParsedHttpPacket(firstLine, hdrText, enc, finalBody, clean)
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
            val wire = buf.copyOfRange(0, decoded.second)
            return ParsedHttpPacket(firstLine, hdrText, enc, decoded.first, wire) to decoded.second
        }

        if (contentLength != null && contentLength >= 0) {
            val end = split.bodyStart + contentLength
            if (buf.size < end) return null
            val body = buf.copyOfRange(split.bodyStart, end)
            val wire = buf.copyOfRange(0, end)
            return ParsedHttpPacket(firstLine, hdrText, enc, body, wire) to end
        }

        val upperFirst = firstLine.uppercase(Locale.US)
        val statusCode = if (upperFirst.startsWith("HTTP/")) {
            upperFirst.substringAfter(' ', "").trimStart().substringBefore(' ').toIntOrNull()
        } else null
        val isRequestWithoutBodyHeaders = !upperFirst.startsWith("HTTP/") && contentLength == null && "chunked" !in te
        val isBodylessMessage = upperFirst.startsWith("GET ") ||
            upperFirst.startsWith("HEAD ") ||
            upperFirst.startsWith("DELETE ") ||
            upperFirst.startsWith("OPTIONS ") ||
            isRequestWithoutBodyHeaders ||
            statusCode == 204 ||
            statusCode == 304 ||
            (statusCode != null && statusCode in 100..199)
        if (isBodylessMessage) {
            val wire = buf.copyOfRange(0, split.bodyStart)
            return ParsedHttpPacket(firstLine, hdrText, enc, ByteArray(0), wire) to split.bodyStart
        }

        // Responses without Content-Length flush when TCP FIN arrives (or buffer hits limit)
        if (buf.size < MAX_TCP_STREAM_BYTES - 4096) {
            return null
        }

        val body = buf.copyOfRange(split.bodyStart, buf.size)
        return ParsedHttpPacket(firstLine, hdrText, enc, body, buf) to buf.size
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
                if (pos + 2 > buf.size) return out.toByteArray() to buf.size
                return out.toByteArray() to (pos + 2)
            }
            if (pos + chunkSize + 2 > buf.size) return null
            out.write(buf, pos, chunkSize)
            pos += chunkSize + 2
        }
        return null
    }

    private fun decodeChunkedHttpBodyLenient(buf: ByteArray, start: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        var pos = start
        var parsedAnyChunk = false
        while (pos < buf.size) {
            var lineEnd = -1
            for (i in pos until buf.size - 1) {
                if (buf[i] == '\r'.code.toByte() && buf[i + 1] == '\n'.code.toByte()) {
                    lineEnd = i
                    break
                }
            }
            if (lineEnd < 0) break
            val sizeLine = String(buf, pos, lineEnd - pos, Charsets.US_ASCII).substringBefore(';').trim()
            val chunkSize = sizeLine.toIntOrNull(16) ?: break
            pos = lineEnd + 2
            parsedAnyChunk = true
            if (chunkSize == 0) break
            val avail = min(chunkSize, buf.size - pos)
            if (avail > 0) out.write(buf, pos, avail)
            if (pos + chunkSize + 2 > buf.size) break
            pos += chunkSize + 2
        }
        return if (parsedAnyChunk && out.size() > 0) out.toByteArray() else null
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

    private fun tryParseMajorLoginKeys(raw: ByteArray, allowScanFallback: Boolean): Triple<ByteArray, ByteArray, String>? {
        if (raw.size < 36) return null
        val p0k = parseProtoLastBlob16(raw, 22)
        val p0v = parseProtoLastBlob16(raw, 23)
        if (p0k != null && p0v != null && isPlausibleCryptoKey(p0k) && isPlausibleCryptoKey(p0v)) {
            return Triple(p0k, p0v, "parse@0")
        }

        if (allowScanFallback) {
            val s0k = scanBlob16(raw, 22)
            val s0v = scanBlob16(raw, 23)
            if (s0k != null && s0v != null && isPlausibleCryptoKey(s0k) && isPlausibleCryptoKey(s0v)) {
                return Triple(s0k, s0v, "scan@0")
            }
        }

        if (raw.size > MAJOR_LOGIN_OFFSET + 32) {
            val sub = raw.copyOfRange(MAJOR_LOGIN_OFFSET, raw.size)
            val p64k = parseProtoLastBlob16(sub, 22)
            val p64v = parseProtoLastBlob16(sub, 23)
            if (p64k != null && p64v != null && isPlausibleCryptoKey(p64k) && isPlausibleCryptoKey(p64v)) {
                return Triple(p64k, p64v, "parse@64")
            }

            if (allowScanFallback) {
                val s64k = scanBlob16(sub, 22)
                val s64v = scanBlob16(sub, 23)
                if (s64k != null && s64v != null && isPlausibleCryptoKey(s64k) && isPlausibleCryptoKey(s64v)) {
                    return Triple(s64k, s64v, "scan@64")
                }
            }
        }
        return null
    }

    private fun tryExtractSessionKeys(
        raw: ByteArray,
        contentEncoding: String,
        sourcePrefix: String,
        allowScanFallback: Boolean = false
    ): Boolean {
        if (raw.size < 32) return false
        val decompressed = decompressHttpBody(raw, contentEncoding)
        val candidates = if (decompressed !== raw) {
            listOf(decompressed to "+gzip", raw to "")
        } else {
            listOf(raw to "")
        }
        for ((buf, suffix) in candidates) {
            val hit = tryParseMajorLoginKeys(buf, allowScanFallback) ?: continue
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
            head.startsWith("DELETE ") || head.startsWith("OPTIONS ") ||
            head.startsWith("PATCH ") || head.startsWith("HTTP/1.") ||
            head.startsWith("CONNECT ")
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
        val b64 = try {
            val decoded = Base64.decode(trimmed, Base64.DEFAULT)
            if (decoded.size == expectedBytes) decoded else null
        } catch (_: Exception) {
            null
        }
        if (b64 != null) return b64
        val rawUtf8 = trimmed.toByteArray(Charsets.UTF_8)
        if (rawUtf8.size == expectedBytes) return rawUtf8
        val unTrimmedUtf8 = hexOrB64.toByteArray(Charsets.UTF_8)
        return if (unTrimmedUtf8.size == expectedBytes) unTrimmedUtf8 else null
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

    private fun hexToBytesOrNull(hex: String): ByteArray? {
        if (hex.length % 2 != 0 || hex.isEmpty()) return null
        return try {
            ByteArray(hex.length / 2) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } catch (_: Exception) {
            null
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
