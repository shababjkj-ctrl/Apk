package com.netpulse.monitor.crypto

import com.netpulse.monitor.model.ProtobufField
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object PacketDecoder {

    val AES_KEY: ByteArray = "Yg&tc%DEuh6%Zc^8".toByteArray(Charsets.UTF_8)
    val AES_IV: ByteArray = "6oyZDr22E3ychjM%".toByteArray(Charsets.UTF_8)
    val AES_OFFSETS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 8, 12, 16)
    val MATCH_FRAME_TYPES = setOf("0300", "0e00")
    val SKIP_PACKET_TYPES = setOf("0214", "0215")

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

    private val UDP_FIELD_SIZES = mapOf(0 to 1, 1 to 2, 2 to 2, 3 to 1, 4 to 2)
    private val UDP_FIELD_NAMES = mapOf(
        0 to "sendOption",
        1 to "cmd",
        2 to "orderId",
        3 to "flags",
        4 to "length"
    )

    val UDP_CMD_NAMES = mapOf(
        0 to "NONE",
        1 to "HELLO",
        2 to "ACK",
        3 to "PING",
        4 to "DISCONNECT",
        5 to "VERIFY_CONNECT",
        101 to "SERVER_STATE",
        102 to "ROOM_SYNC",
        447 to "MATCH_PROCESS",
        448 to "MATCH_LOADING",
        849 to "BULK_STATE"
    )

    private fun buildPermutations(elements: List<Int>): List<IntArray> {
        if (elements.size <= 1) return listOf(elements.toIntArray())
        val result = ArrayList<IntArray>()
        for (i in elements.indices) {
            val head = elements[i]
            val rest = ArrayList<Int>(elements.size - 1)
            for (j in elements.indices) {
                if (i != j) rest.add(elements[j])
            }
            for (sub in buildPermutations(rest)) {
                val arr = IntArray(sub.size + 1)
                arr[0] = head
                System.arraycopy(sub, 0, arr, 1, sub.size)
                result.add(arr)
            }
        }
        return result
    }

    private val ALL_RUDP_LAYOUTS: List<IntArray> = buildPermutations(listOf(0, 1, 2, 3, 4))
    private val ALL_NON_RUDP_LAYOUTS: List<IntArray> = buildPermutations(listOf(0, 1, 3, 4))
    private val COMMON_UDP_LAYOUTS: List<IntArray> = listOf(
        intArrayOf(0, 1, 2, 3, 4),
        intArrayOf(1, 0, 2, 3, 4),
        intArrayOf(0, 2, 1, 3, 4),
        intArrayOf(0, 1, 3, 2, 4),
        intArrayOf(0, 1, 3, 4),
        intArrayOf(1, 0, 3, 4)
    )

    private val ALL_UDP_LAYOUTS: List<IntArray> = ALL_NON_RUDP_LAYOUTS + ALL_RUDP_LAYOUTS
    private val ALL_UDP_MASKS: Array<String> = ALL_UDP_LAYOUTS.map { it.joinToString("") }.toTypedArray()
    private val ALL_UDP_LEN_OFFSETS: IntArray = ALL_UDP_LAYOUTS.map { layout ->
        var off = 2
        for (code in layout) {
            if (code == 4) break
            off += UDP_FIELD_SIZES[code] ?: 0
        }
        off
    }.toIntArray()
    private val ALL_UDP_HDR_LENS: IntArray = ALL_UDP_LAYOUTS.map { if (it.size == 5) 10 else 8 }.toIntArray()

    private val IP_PORT_REGEX = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}:\\d{1,5}$")
    private val HEX_16_REGEX = Regex("^[0-9a-fA-F]{32}$")
    private val MASK_5_REGEX = Regex("^[0-4]{5}$")
    private val MASK_4_REGEX = Regex("^[0134]{4}$")

    @Volatile var sessionKey: ByteArray? = null
    @Volatile var sessionIv: ByteArray? = null
    @Volatile var activeUdpKey: ByteArray? = null
    @Volatile var activeUdpMask: String? = null
    @Volatile var activeUdpKeys: List<ByteArray> = emptyList()
    @Volatile var activeUdpMasks: List<String> = emptyList()
    @Volatile var confirmedBruteKey: Pair<Int, String>? = null
    @Volatile private var cachedMissCounter: Int = 0
    @Volatile private var bruteMissCounter: Int = 0
    private val bruteLock = Any()
    private val bruteVotes = HashMap<Pair<Int, String>, Int>()

    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun ByteArray.toHexString(): String {
        if (isEmpty()) return ""
        val out = CharArray(size * 2)
        var j = 0
        for (b in this) {
            val v = b.toInt() and 0xFF
            out[j++] = HEX_CHARS[v ushr 4]
            out[j++] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    fun ByteArray.toHexPreview(maxBytes: Int = 128): String {
        val len = minOf(size, maxBytes)
        if (len <= 0) return ""
        val out = CharArray(len * 2)
        var j = 0
        for (i in 0 until len) {
            val v = this[i].toInt() and 0xFF
            out[j++] = HEX_CHARS[v ushr 4]
            out[j++] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        val len = clean.length
        val out = ByteArray(len / 2)
        for (i in 0 until len step 2) {
            out[i / 2] = clean.substring(i, i + 2).toInt(16).toByte()
        }
        return out
    }

    fun protobufTreeToJson(tree: List<ProtobufField>): JSONArray {
        val arr = JSONArray()
        for (f in tree) {
            val obj = JSONObject().apply {
                put("field", f.fieldNumber)
                put("wire", f.wireType)
                put("value", f.value)
                if (f.nested.isNotEmpty()) {
                    put("nested", protobufTreeToJson(f.nested))
                }
            }
            arr.put(obj)
        }
        return arr
    }

    fun setUdpSessionKeys(keys: List<ByteArray>, masks: List<String>) {
        if (keys.isNotEmpty()) {
            activeUdpKeys = keys
            activeUdpKey = keys.first()
        }
        if (masks.isNotEmpty()) {
            activeUdpMasks = masks
            activeUdpMask = masks.first()
        }
        synchronized(bruteLock) {
            confirmedBruteKey = null
            bruteMissCounter = 0
            bruteVotes.clear()
        }
    }

    fun aesDecrypt(data: ByteArray, key: ByteArray = AES_KEY, iv: ByteArray = AES_IV): ByteArray? {
        if (data.size < 16 || data.size % 16 != 0) return null
        val pkcs = try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(data)
        } catch (_: Exception) {
            null
        }
        if (pkcs != null && pkcs.isNotEmpty()) return pkcs
        return try {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(data)
        } catch (_: Exception) {
            null
        }
    }

    fun aesEncrypt(data: ByteArray, key: ByteArray = AES_KEY, iv: ByteArray = AES_IV): ByteArray? {
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(data)
        } catch (_: Exception) {
            null
        }
    }

    fun isPrintableUtf8(data: ByteArray, minRatio: Double = 0.90): Boolean {
        if (data.isEmpty()) return false
        val str = try {
            data.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return false
        }
        if (str.isEmpty()) return false
        var ok = 0
        for (ch in str) {
            val c = ch.code
            if ((c in 32..126) || ch == '\r' || ch == '\n' || ch == '\t' || c >= 0xA0) {
                if (ch != '\uFFFD') ok++
            }
        }
        return ok.toDouble() / str.length.toDouble() >= minRatio
    }

    fun looksLikeJson(data: ByteArray): Boolean {
        if (data.size < 2) return false
        var i = 0
        while (i < data.size && (data[i] == 0x20.toByte() || data[i] == 0x09.toByte() || data[i] == 0x0A.toByte() || data[i] == 0x0D.toByte())) {
            i++
        }
        if (i >= data.size) return false
        val first = data[i].toInt().toChar()
        if (first != '{' && first != '[') return false
        if (!isPrintableUtf8(data, 0.95)) return false
        val trimmed = data.toString(Charsets.UTF_8).trim()
        return runCatching {
            if (first == '{') JSONObject(trimmed) else JSONArray(trimmed)
            true
        }.getOrDefault(false)
    }

    fun tryAutoDecompress(data: ByteArray): ByteArray {
        if (data.size < 4) return data
        val b0 = data[0].toInt() and 0xFF
        val b1 = data[1].toInt() and 0xFF
        // GZIP magic: 1F 8B
        if (b0 == 0x1F && b1 == 0x8B) {
            val gz = runCatching {
                GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
            }.getOrNull()
            if (gz != null && gz.isNotEmpty()) return gz
        }
        // ZLIB header: CM=8 (0x78) with FCHECK ((b0*256 + b1) % 31 == 0)
        if ((b0 and 0x0F) == 8 && (b0 ushr 4) <= 7 && ((b0 shl 8) or b1) % 31 == 0) {
            val z = inflateRawOrZlib(data, nowrap = false)
            if (z != null && z.isNotEmpty()) return z
        }
        return data
    }

    private fun inflateRawOrZlib(data: ByteArray, nowrap: Boolean): ByteArray? {
        val inflater = Inflater(nowrap)
        return try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var guard = 0
            while (!inflater.finished() && guard < 256) {
                guard++
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, count)
                }
                if (out.size() > 1024 * 1024) break
            }
            val res = out.toByteArray()
            if (res.isNotEmpty() && inflater.bytesRead > 0) res else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { inflater.end() }
        }
    }

    fun tryAesAt(data: ByteArray, key: ByteArray, iv: ByteArray, offset: Int): ByteArray? {
        if (offset >= data.size) return null
        val payload = data.copyOfRange(offset, data.size)
        if (payload.size < 16 || payload.size % 16 != 0) return null
        val ptRaw = aesDecrypt(payload, key, iv) ?: return null
        val pt = tryAutoDecompress(ptRaw)
        return if (isStrictProto(pt) || looksLikeJson(pt) || isPrintableUtf8(pt, 0.96)) pt else null
    }

    fun decompress(data: ByteArray, encoding: String?): ByteArray {
        if (data.isEmpty()) return data
        val enc = encoding?.lowercase() ?: ""
        if (enc.isNotBlank()) {
            val explicit = try {
                when {
                    enc.contains("gzip") -> GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
                    enc.contains("deflate") -> inflateRawOrZlib(data, false) ?: inflateRawOrZlib(data, true) ?: data
                    else -> data
                }
            } catch (_: Exception) {
                data
            }
            if (explicit !== data && explicit.isNotEmpty()) return explicit
        }
        return tryAutoDecompress(data)
    }

    fun crc7(buf: ByteArray, startIdx: Int = 0): Int {
        var c = 0
        for (i in startIdx until buf.size) {
            val b = buf[i].toInt() and 0xFF
            c = CRC7_TABLE[((2 * c) xor b) and 0xFF] and 0x7F
        }
        return c
    }

    private fun teaDec(v0In: Long, v1In: Long, k: LongArray): Pair<Long, Long> {
        var v0 = v0In and TEA_MASK
        var v1 = v1In and TEA_MASK
        var s = (TEA_DELTA * TEA_ROUNDS) and TEA_MASK
        repeat(TEA_ROUNDS) {
            val t1 = ((((v0 shl 4) + k[2]) and TEA_MASK) xor ((v0 + s) and TEA_MASK) xor ((v0 ushr 5) + k[3])) and TEA_MASK
            v1 = (v1 - t1) and TEA_MASK
            val t0 = ((((v1 shl 4) + k[0]) and TEA_MASK) xor ((v1 + s) and TEA_MASK) xor ((v1 ushr 5) + k[1])) and TEA_MASK
            v0 = (v0 - t0) and TEA_MASK
            s = (s - TEA_DELTA) and TEA_MASK
        }
        return v0 to v1
    }

    fun teaCbcDecrypt(body: ByteArray, key: ByteArray): ByteArray {
        val keyBuf = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        val k = LongArray(4) { keyBuf.int.toLong() and TEA_MASK }
        val out = ByteArray(body.size)
        val prevCipher = ByteArray(8)
        val prevIntermediate = ByteArray(8)

        var i = 0
        while (i + 8 <= body.size) {
            val x = ByteArray(8) { idx ->
                ((body[i + idx].toInt() and 0xFF) xor (prevIntermediate[idx].toInt() and 0xFF)).toByte()
            }
            val xBuf = ByteBuffer.wrap(x).order(ByteOrder.LITTLE_ENDIAN)
            val v0 = xBuf.int.toLong() and TEA_MASK
            val v1 = xBuf.int.toLong() and TEA_MASK
            val (d0, d1) = teaDec(v0, v1, k)
            val d = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(d0.toInt())
                .putInt(d1.toInt())
                .array()

            for (idx in 0 until 8) {
                out[i + idx] = ((d[idx].toInt() and 0xFF) xor (prevCipher[idx].toInt() and 0xFF)).toByte()
                prevCipher[idx] = body[i + idx]
                prevIntermediate[idx] = d[idx]
            }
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
        return if (start < end) padded.copyOfRange(start, end) else ByteArray(0)
    }

    private fun readVarint(data: ByteArray, startOffset: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var off = startOffset
        while (true) {
            if (off >= data.size) return null
            val b = data[off].toInt() and 0xFF
            off++
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
            if (shift > 63) return null
        }
        return result to off
    }

    fun encodeVarint(valueIn: Long): ByteArray {
        var v = valueIn
        val out = ByteArrayOutputStream()
        while (true) {
            val b = (v and 0x7FL).toInt()
            v = v ushr 7
            if (v != 0L) {
                out.write(b or 0x80)
            } else {
                out.write(b)
                break
            }
        }
        return out.toByteArray()
    }

    fun looksLikeProto(data: ByteArray): Boolean {
        if (data.size < 2) return false
        val first = readVarint(data, 0) ?: return false
        val tag = first.first
        val field = (tag ushr 3).toInt()
        val wire = (tag and 0x07).toInt()
        return field in 1..536870911 && (wire == 0 || wire == 1 || wire == 2 || wire == 5)
    }

    fun isStrictProto(data: ByteArray): Boolean {
        if (data.size < 2) return false
        var off = 0
        var fieldCount = 0
        while (off < data.size) {
            val tagPair = readVarint(data, off) ?: return false
            val tag = tagPair.first
            off = tagPair.second
            val fieldNum = (tag ushr 3).toInt()
            val wire = (tag and 0x07).toInt()
            if (fieldNum <= 0 || fieldNum > 100_000) return false
            when (wire) {
                0 -> {
                    val vPair = readVarint(data, off) ?: return false
                    off = vPair.second
                }
                1 -> {
                    if (off + 8 > data.size) return false
                    off += 8
                }
                5 -> {
                    if (off + 4 > data.size) return false
                    off += 4
                }
                2 -> {
                    val lenPair = readVarint(data, off) ?: return false
                    val ln = lenPair.first
                    off = lenPair.second
                    if (ln < 0 || ln > Int.MAX_VALUE || off + ln.toInt() > data.size) return false
                    off += ln.toInt()
                }
                else -> return false
            }
            fieldCount++
            if (fieldCount > 4096) break
        }
        return fieldCount > 0 && off == data.size
    }

    private fun formatFixed32Value(raw: ByteArray): String {
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val intVal = bb.int
        val uintVal = intVal.toLong() and 0xFFFFFFFFL
        val fVal = java.lang.Float.intBitsToFloat(intVal)
        return if (fVal.isFinite() && (fVal == 0.0f || kotlin.math.abs(fVal) in 0.0001f..1_000_000f)) {
            "$uintVal (f32=%.3f)".format(java.util.Locale.US, fVal)
        } else {
            uintVal.toString()
        }
    }

    private fun formatFixed64Value(raw: ByteArray): String {
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val longVal = bb.long
        val dVal = java.lang.Double.longBitsToDouble(longVal)
        return if (dVal.isFinite() && dVal != 0.0 && kotlin.math.abs(dVal) in 0.0001..1_000_000.0) {
            "$longVal (f64=%.4f)".format(java.util.Locale.US, dVal)
        } else {
            longVal.toString()
        }
    }

    fun decodeProtobufRecursive(data: ByteArray, depth: Int = 0, maxDepth: Int = 8): List<ProtobufField> {
        if (depth > maxDepth) return emptyList()
        val fields = mutableListOf<ProtobufField>()
        var off = 0
        while (off < data.size) {
            val start = off
            val tagPair = readVarint(data, off) ?: break
            val tag = tagPair.first
            off = tagPair.second
            val fieldNum = (tag ushr 3).toInt()
            val wire = (tag and 0x07).toInt()
            if (fieldNum <= 0 || fieldNum > 536870911) break

            when (wire) {
                0 -> {
                    val vPair = readVarint(data, off) ?: break
                    off = vPair.second
                    fields.add(ProtobufField(fieldNum, "VARINT", vPair.first.toString()))
                }
                1 -> {
                    if (off + 8 > data.size) break
                    val raw = data.copyOfRange(off, off + 8)
                    off += 8
                    fields.add(ProtobufField(fieldNum, "FIXED64", formatFixed64Value(raw)))
                }
                5 -> {
                    if (off + 4 > data.size) break
                    val raw = data.copyOfRange(off, off + 4)
                    off += 4
                    fields.add(ProtobufField(fieldNum, "FIXED32", formatFixed32Value(raw)))
                }
                2 -> {
                    val lenPair = readVarint(data, off) ?: break
                    val ln = lenPair.first.toInt()
                    off = lenPair.second
                    if (ln < 0 || off + ln > data.size) break
                    val rawPayload = data.copyOfRange(off, off + ln)
                    off += ln

                    val payload = tryAutoDecompress(rawPayload)
                    val isCompressed = payload !== rawPayload
                    val asciiStr = runCatching { payload.toString(Charsets.UTF_8) }.getOrNull()
                    val isReadable = asciiStr != null && payload.isNotEmpty() && asciiStr.all { ch ->
                        val c = ch.code
                        (c in 32..126) || ch == '\r' || ch == '\n' || ch == '\t'
                    }
                    if (isReadable && asciiStr != null) {
                        fields.add(ProtobufField(fieldNum, "STRING", asciiStr))
                    } else if (payload.size >= 2 && isStrictProto(payload)) {
                        val nested = decodeProtobufRecursive(payload, depth + 1, maxDepth)
                        if (nested.isNotEmpty()) {
                            val label = if (isCompressed) "${payload.size}B(zlib)" else "${payload.size}B"
                            fields.add(ProtobufField(fieldNum, "MESSAGE", label, nested))
                        } else {
                            fields.add(ProtobufField(fieldNum, "BYTES", rawPayload.toHexString()))
                        }
                    } else {
                        fields.add(ProtobufField(fieldNum, "BYTES", rawPayload.toHexString()))
                    }
                }
                else -> break
            }
            if (off <= start) break
        }
        return fields
    }

    fun parseProtoFlatStrings(data: ByteArray): Map<Int, ByteArray> {
        val out = mutableMapOf<Int, ByteArray>()
        var off = 0
        while (off < data.size) {
            val tagPair = readVarint(data, off) ?: break
            val tag = tagPair.first
            off = tagPair.second
            val fieldNum = (tag ushr 3).toInt()
            val wire = (tag and 0x07).toInt()
            if (fieldNum <= 0) break
            when (wire) {
                0 -> {
                    val v = readVarint(data, off) ?: break
                    off = v.second
                }
                1 -> {
                    if (off + 8 > data.size) break
                    off += 8
                }
                2 -> {
                    val ln = readVarint(data, off) ?: break
                    val size = ln.first.toInt()
                    off = ln.second
                    if (size < 0 || off + size > data.size) break
                    out[fieldNum] = data.copyOfRange(off, off + size)
                    off += size
                }
                5 -> {
                    if (off + 4 > data.size) break
                    off += 4
                }
                else -> break
            }
        }
        return out
    }

    fun replaceFieldsInProto(data: ByteArray, replacements: Map<Int, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        var off = 0
        while (off < data.size) {
            val start = off
            val tagPair = readVarint(data, off)
            if (tagPair == null) {
                out.write(data, start, data.size - start)
                break
            }
            val tag = tagPair.first
            off = tagPair.second
            val fieldNum = (tag ushr 3).toInt()
            val wire = (tag and 0x07).toInt()
            if (fieldNum <= 0) {
                out.write(data, start, data.size - start)
                break
            }
            var malformed = false
            when (wire) {
                0 -> {
                    val v = readVarint(data, off)
                    if (v == null) malformed = true else off = v.second
                }
                1 -> {
                    if (off + 8 > data.size) malformed = true else off += 8
                }
                2 -> {
                    val ln = readVarint(data, off)
                    if (ln == null || ln.first < 0 || ln.second + ln.first.toInt() > data.size) {
                        malformed = true
                    } else {
                        off = ln.second + ln.first.toInt()
                    }
                }
                5 -> {
                    if (off + 4 > data.size) malformed = true else off += 4
                }
                else -> malformed = true
            }
            if (malformed) {
                out.write(data, start, data.size - start)
                break
            }
            val nv = replacements[fieldNum]
            if (nv != null && wire == 2) {
                out.write(encodeVarint(((fieldNum.toLong() shl 3) or 2L)))
                out.write(encodeVarint(nv.size.toLong()))
                out.write(nv)
            } else {
                out.write(data, start, off - start)
            }
        }
        return out.toByteArray()
    }

    private fun parseOrdered(data: ByteArray): List<Triple<Int, Int, ByteArray>> {
        val out = mutableListOf<Triple<Int, Int, ByteArray>>()
        var off = 0
        while (off < data.size) {
            val tagPair = readVarint(data, off) ?: break
            val tag = tagPair.first
            off = tagPair.second
            val fieldNum = (tag ushr 3).toInt()
            val wire = (tag and 0x07).toInt()
            if (fieldNum <= 0) break
            when (wire) {
                0 -> {
                    val v = readVarint(data, off) ?: break
                    off = v.second
                    out.add(Triple(fieldNum, 0, encodeVarint(v.first)))
                }
                1 -> {
                    if (off + 8 > data.size) break
                    out.add(Triple(fieldNum, 1, data.copyOfRange(off, off + 8)))
                    off += 8
                }
                2 -> {
                    val ln = readVarint(data, off) ?: break
                    val size = ln.first.toInt()
                    off = ln.second
                    if (size < 0 || off + size > data.size) break
                    out.add(Triple(fieldNum, 2, data.copyOfRange(off, off + size)))
                    off += size
                }
                5 -> {
                    if (off + 4 > data.size) break
                    out.add(Triple(fieldNum, 5, data.copyOfRange(off, off + 4)))
                    off += 4
                }
                else -> break
            }
        }
        return out
    }

    private fun rebuildOrdered(fields: List<Triple<Int, Int, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((f, w, raw) in fields) {
            out.write(encodeVarint((f.toLong() shl 3) or w.toLong()))
            if (w == 2) {
                out.write(encodeVarint(raw.size.toLong()))
            }
            out.write(raw)
        }
        return out.toByteArray()
    }

    fun rewriteIpPortDeep(buf: ByteArray, newBytes: ByteArray): Pair<ByteArray, String>? {
        val fields = parseOrdered(buf).toMutableList()
        if (fields.isEmpty()) return null
        for (i in fields.indices) {
            val (f, w, r) = fields[i]
            if (w != 2 || r.isEmpty()) continue
            val asStr = runCatching { r.toString(Charsets.UTF_8) }.getOrNull()
            if (asStr != null && IP_PORT_REGEX.matches(asStr)) {
                fields[i] = Triple(f, 2, newBytes)
                return rebuildOrdered(fields) to asStr
            }
            if (r.size >= 4) {
                val inner = rewriteIpPortDeep(r, newBytes)
                if (inner != null) {
                    fields[i] = Triple(f, 2, inner.first)
                    return rebuildOrdered(fields) to inner.second
                }
            }
        }
        return null
    }

    data class GetLoginDataRewrite(
        val wireBytes: ByteArray,
        val onlineTarget: Pair<String, Int>?,
        val chatTarget: Pair<String, Int>?,
        val rewritten: Boolean
    )

    private fun parseHostPortPair(raw: String?): Pair<String, Int>? {
        if (raw.isNullOrBlank() || !raw.contains(":")) return null
        val ip = raw.substringBeforeLast(":").trim()
        val port = raw.substringAfterLast(":").trim().toIntOrNull() ?: return null
        return if (ip.isNotEmpty() && port in 1..65535) ip to port else null
    }

    fun rewriteGetLoginData(
        raw: ByteArray,
        contentEncoding: String?,
        tcpOnlinePort: Int,
        tcpChatPort: Int
    ): GetLoginDataRewrite {
        val dec = decompress(raw, contentEncoding)
        var plain = dec
        var wasEnc = false
        var parsed = parseProtoFlatStrings(dec)
        var f14 = parsed[14]?.toString(Charsets.UTF_8)
        if (f14 == null || !f14.contains(":")) {
            val aesPlain = aesDecrypt(dec)
            if (aesPlain != null) {
                val p2 = parseProtoFlatStrings(aesPlain)
                val v14 = p2[14]?.toString(Charsets.UTF_8)
                if (v14 != null && v14.contains(":")) {
                    plain = aesPlain
                    wasEnc = true
                    parsed = p2
                    f14 = v14
                }
            }
        }
        val realOnline = parseHostPortPair(f14) ?: return GetLoginDataRewrite(raw, null, null, false)
        val realChat = parseHostPortPair(parsed[32]?.toString(Charsets.UTF_8))

        val replacements = mutableMapOf<Int, ByteArray>(
            14 to "127.0.0.1:$tcpOnlinePort".toByteArray(Charsets.UTF_8)
        )
        if (realChat != null) {
            replacements[32] = "127.0.0.1:$tcpChatPort".toByteArray(Charsets.UTF_8)
        }
        var replaced = replaceFieldsInProto(plain, replacements)
        if (wasEnc) {
            replaced = aesEncrypt(replaced) ?: replaced
        }
        return GetLoginDataRewrite(replaced, realOnline, realChat, true)
    }

    private fun scanBlob16(blob: ByteArray, field: Int): ByteArray? {
        if (blob.size < 18) return null
        val tag = encodeVarint(((field.toLong() shl 3) or 2L))
        var last: ByteArray? = null
        var i = 0
        while (i <= blob.size - tag.size - 17) {
            var match = true
            for (j in tag.indices) {
                if (blob[i + j] != tag[j]) {
                    match = false
                    break
                }
            }
            if (!match) {
                i++
                continue
            }
            val ln = readVarint(blob, i + tag.size)
            if (ln != null && ln.first == 16L && ln.second + 16 <= blob.size) {
                last = blob.copyOfRange(ln.second, ln.second + 16)
            }
            i++
        }
        return last
    }

    fun extractMajorLoginKeys(raw: ByteArray, contentEncoding: String?): Pair<ByteArray, ByteArray>? {
        val dec = decompress(raw, contentEncoding)
        for (candidate in listOf(dec, raw)) {
            val offsets = if (candidate.size > 64) listOf(0, 64) else listOf(0)
            for (off in offsets) {
                val slice = if (off == 0) candidate else candidate.copyOfRange(off, candidate.size)
                val map = parseProtoFlatStrings(slice)
                val k = map[22] ?: scanBlob16(slice, 22)
                val v = map[23] ?: scanBlob16(slice, 23)
                if (k != null && k.size == 16 && v != null && v.size == 16) {
                    return k to v
                }
            }
        }
        return null
    }

    data class HttpDecryptResult(
        val method: String?,
        val plainBytes: ByteArray,
        val tree: List<ProtobufField>,
        val plainText: String? = null
    )

    private fun extractPlainTextIfReadable(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        if (looksLikeJson(bytes) || isPrintableUtf8(bytes, 0.94)) {
            return bytes.toString(Charsets.UTF_8).take(16384)
        }
        return null
    }

    fun tryDecryptHttpPayload(raw: ByteArray, contentEncoding: String?): HttpDecryptResult {
        if (raw.isEmpty()) return HttpDecryptResult(null, raw, emptyList(), null)
        val dec = decompress(raw, contentEncoding)
        if (isStrictProto(dec)) {
            val tree = decodeProtobufRecursive(dec)
            if (tree.isNotEmpty()) {
                return HttpDecryptResult("PLAIN_PROTO", dec, tree, null)
            }
        }
        if (looksLikeJson(dec)) {
            return HttpDecryptResult("PLAIN_JSON", dec, emptyList(), dec.toString(Charsets.UTF_8).take(16384))
        }
        val sk = sessionKey
        val sv = sessionIv
        if (sk != null && sv != null) {
            for (off in AES_OFFSETS) {
                val pt = tryAesAt(dec, sk, sv, off)
                if (pt != null) {
                    val tree = if (isStrictProto(pt)) decodeProtobufRecursive(pt) else emptyList()
                    val txt = if (tree.isEmpty()) extractPlainTextIfReadable(pt) else null
                    val tag = if (tree.isNotEmpty()) "SESSION@$off" else if (looksLikeJson(pt)) "SESSION_JSON@$off" else "SESSION_TEXT@$off"
                    return HttpDecryptResult(tag, pt, tree, txt)
                }
            }
        }
        for (off in AES_OFFSETS) {
            val pt = tryAesAt(dec, AES_KEY, AES_IV, off)
            if (pt != null) {
                val tree = if (isStrictProto(pt)) decodeProtobufRecursive(pt) else emptyList()
                val txt = if (tree.isEmpty()) extractPlainTextIfReadable(pt) else null
                val tag = if (tree.isNotEmpty()) "STATIC@$off" else if (looksLikeJson(pt)) "STATIC_JSON@$off" else "STATIC_TEXT@$off"
                return HttpDecryptResult(tag, pt, tree, txt)
            }
        }
        val plainTxt = extractPlainTextIfReadable(dec)
        if (plainTxt != null) {
            return HttpDecryptResult("PLAIN_TEXT", dec, emptyList(), plainTxt)
        }
        // Fallback loose protobuf scan if strict didn't match
        if (looksLikeProto(dec)) {
            val tree = decodeProtobufRecursive(dec)
            if (tree.isNotEmpty()) {
                return HttpDecryptResult("LOOSE_PROTO", dec, tree, null)
            }
        }
        return HttpDecryptResult(null, dec, emptyList(), null)
    }

    data class UdpMatchInfo(
        val server: String?,
        val keys: List<ByteArray>,
        val masks: List<String>
    )

    private fun isValidUdpMask(s: String): Boolean {
        if (s.length == 5 && MASK_5_REGEX.matches(s)) {
            return s.toCharArray().sorted().joinToString("") == "01234"
        }
        if (s.length == 4 && MASK_4_REGEX.matches(s)) {
            return s.toCharArray().sorted().joinToString("") == "0134"
        }
        return false
    }

    private fun unwrapMatchBody(rawBody: ByteArray): ByteArray {
        val dec = tryAutoDecompress(rawBody)
        if (isStrictProto(dec)) return dec
        val sk = sessionKey
        val sv = sessionIv
        if (sk != null && sv != null) {
            for (off in AES_OFFSETS) {
                val pt = tryAesAt(dec, sk, sv, off)
                if (pt != null && isStrictProto(pt)) return pt
            }
        }
        for (off in AES_OFFSETS) {
            val pt = tryAesAt(dec, AES_KEY, AES_IV, off)
            if (pt != null && isStrictProto(pt)) return pt
        }
        return dec
    }

    fun extractAllUdpInfoFromMatchFrame(body: ByteArray): UdpMatchInfo {
        val unwrapped = unwrapMatchBody(body)
        val tree = decodeProtobufRecursive(unwrapped)
        var server: String? = null
        val keys = ArrayList<ByteArray>()
        val seenKeyHex = HashSet<String>()
        val masks = ArrayList<String>()

        fun addKey(candidate: ByteArray) {
            val k16 = if (candidate.size >= 16) candidate.copyOfRange(0, 16) else return
            val hex = k16.toHexString()
            if (seenKeyHex.add(hex)) {
                keys.add(k16)
            }
        }

        fun addMask(candidate: String) {
            if (isValidUdpMask(candidate) && candidate !in masks) {
                masks.add(candidate)
            }
        }

        fun walk(fields: List<ProtobufField>) {
            for (f in fields) {
                when (f.wireType) {
                    "STRING" -> {
                        if (server == null && IP_PORT_REGEX.matches(f.value)) server = f.value
                        if (HEX_16_REGEX.matches(f.value)) addKey(hexToBytes(f.value))
                        addMask(f.value)
                    }
                    "BYTES" -> {
                        val raw = runCatching { hexToBytes(f.value) }.getOrNull() ?: continue
                        val rawStr = runCatching { raw.toString(Charsets.UTF_8) }.getOrNull()
                        if (server == null && rawStr != null && IP_PORT_REGEX.matches(rawStr)) {
                            server = rawStr
                        } else if (raw.size == 16 || raw.size == 32) {
                            addKey(raw)
                        }
                    }
                    "MESSAGE" -> walk(f.nested)
                }
            }
        }
        walk(tree)
        return UdpMatchInfo(server, keys, masks)
    }

    fun extractUdpInfoFromMatchFrame(body: ByteArray): Triple<String?, ByteArray?, String?> {
        val info = extractAllUdpInfoFromMatchFrame(body)
        return Triple(info.server, info.keys.firstOrNull(), info.masks.firstOrNull())
    }

    data class TcpDecodeResult(
        val method: String?,
        val plainBytes: ByteArray?,
        val tree: List<ProtobufField>,
        val plainText: String? = null
    )

    fun decodeTcpFrame(data: ByteArray): TcpDecodeResult {
        var frameBody: ByteArray? = null
        var ftype = ""
        if (data.size >= 5) {
            ftype = data.copyOfRange(0, 2).toHexString()
            val declared = ((data[2].toInt() and 0xFF) shl 16) or
                ((data[3].toInt() and 0xFF) shl 8) or
                (data[4].toInt() and 0xFF)
            if (declared in 1..0x100000 && declared == data.size - 5) {
                frameBody = tryAutoDecompress(data.copyOfRange(5, data.size))
                if (isStrictProto(frameBody)) {
                    val tree = decodeProtobufRecursive(frameBody)
                    if (tree.isNotEmpty()) {
                        return TcpDecodeResult("PLAIN $ftype@${frameBody.size}B", frameBody, tree, null)
                    }
                }
                if (looksLikeJson(frameBody)) {
                    return TcpDecodeResult("JSON $ftype@${frameBody.size}B", frameBody, emptyList(), frameBody.toString(Charsets.UTF_8).take(16384))
                }
            }
        }

        val rawUnzipped = tryAutoDecompress(data)
        if (isStrictProto(rawUnzipped)) {
            val tree = decodeProtobufRecursive(rawUnzipped)
            if (tree.isNotEmpty()) {
                return TcpDecodeResult("RAW_PROTO", rawUnzipped, tree, null)
            }
        }

        val candidates = ArrayList<Pair<String, ByteArray>>(2)
        if (frameBody != null) candidates.add("$ftype-BODY" to frameBody)
        candidates.add("RAW" to rawUnzipped)

        val sk = sessionKey
        val sv = sessionIv
        for ((tag, target) in candidates) {
            if (sk != null && sv != null) {
                for (off in AES_OFFSETS) {
                    val pt = tryAesAt(target, sk, sv, off)
                    if (pt != null) {
                        val tree = if (isStrictProto(pt)) decodeProtobufRecursive(pt) else emptyList()
                        val txt = if (tree.isEmpty()) extractPlainTextIfReadable(pt) else null
                        if (tree.isNotEmpty() || txt != null) {
                            return TcpDecodeResult("SESSION[$tag]@$off", pt, tree, txt)
                        }
                    }
                }
            }
            for (off in AES_OFFSETS) {
                val pt = tryAesAt(target, AES_KEY, AES_IV, off)
                if (pt != null) {
                    val tree = if (isStrictProto(pt)) decodeProtobufRecursive(pt) else emptyList()
                    val txt = if (tree.isEmpty()) extractPlainTextIfReadable(pt) else null
                    if (tree.isNotEmpty() || txt != null) {
                        return TcpDecodeResult("STATIC[$tag]@$off", pt, tree, txt)
                    }
                }
            }
            // Try TEA-CBC decryption on framed TCP payloads using active UDP session keys
            if (target.size >= 8 && target.size % 8 == 0) {
                val keysToTry = activeUdpKeys.ifEmpty {
                    activeUdpKey?.let { listOf(it) } ?: emptyList()
                }
                for (uKey in keysToTry) {
                    val teaPlain = oicqUnpad(teaCbcDecrypt(target, uKey))?.let { tryAutoDecompress(it) }
                    if (teaPlain != null && teaPlain.isNotEmpty()) {
                        if (isStrictProto(teaPlain)) {
                            val tree = decodeProtobufRecursive(teaPlain)
                            if (tree.isNotEmpty()) {
                                return TcpDecodeResult("TEA[$tag]", teaPlain, tree, null)
                            }
                        }
                        val txt = extractPlainTextIfReadable(teaPlain)
                        if (txt != null) {
                            return TcpDecodeResult("TEA_TXT[$tag]", teaPlain, emptyList(), txt)
                        }
                    }
                }
            }
        }

        // Loose fallback on framed body if it is readable or loosely protobuf
        if (frameBody != null) {
            val txt = extractPlainTextIfReadable(frameBody)
            if (txt != null) {
                return TcpDecodeResult("TXT $ftype@${frameBody.size}B", frameBody, emptyList(), txt)
            }
            if (looksLikeProto(frameBody)) {
                val tree = decodeProtobufRecursive(frameBody)
                if (tree.isNotEmpty()) {
                    return TcpDecodeResult("LOOSE $ftype@${frameBody.size}B", frameBody, tree, null)
                }
            }
        }
        return TcpDecodeResult(null, null, emptyList(), null)
    }

    data class UdpDecodeResult(
        val decoded: Boolean,
        val cmd: Int?,
        val cmdName: String?,
        val layout: String?,
        val sendOption: Int?,
        val orderId: Int?,
        val flags: Int?,
        val encrypted: Boolean,
        val crc7Ok: Boolean,
        val method: String?,
        val plainBytes: ByteArray?,
        val tree: List<ProtobufField>,
        val plainText: String? = null
    )

    private fun parseUdpHeader(data: ByteArray, layout: IntArray, k: Int): Map<String, Int>? {
        val v80 = ((k and 0xFF) shl 8) or (k and 0xFF)
        var off = 2
        val map = HashMap<String, Int>(6)
        for (code in layout) {
            val sz = UDP_FIELD_SIZES[code] ?: return null
            if (off + sz > data.size) return null
            val name = UDP_FIELD_NAMES[code] ?: continue
            if (sz == 1) {
                map[name] = (data[off].toInt() and 0xFF) xor (k and 0xFF)
            } else {
                val raw16 = (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)
                map[name] = (raw16 xor v80) and 0xFFFF
            }
            off += sz
        }
        map["headerLen"] = off
        return map
    }

    private fun decodeUdpBodyContent(body: ByteArray, encrypted: Boolean, key: ByteArray?): ByteArray? {
        val rawContent = if (encrypted) {
            if (key != null && body.size >= 8 && body.size % 8 == 0) {
                oicqUnpad(teaCbcDecrypt(body, key))
            } else null
        } else {
            body
        } ?: return null
        return tryAutoDecompress(rawContent)
    }

    private fun tryDecodeWithKeyAndLayout(
        data: ByteArray,
        layout: IntArray,
        maskStr: String,
        key: ByteArray,
        crcOk: Boolean,
        methodPrefix: String
    ): UdpDecodeResult? {
        val h = parseUdpHeader(data, layout, key[0].toInt() and 0xFF) ?: return null
        val flags = h["flags"] ?: 99
        val sendOpt = h["sendOption"] ?: 99
        val orderId = h["orderId"]
        val hdrLen = h["headerLen"] ?: 0
        val length = h["length"] ?: -1
        if (flags > 31 || sendOpt > 15 || length != data.size - hdrLen) return null

        val body = data.copyOfRange(hdrLen, hdrLen + length)
        val encrypted = (flags and 1) != 0
        val cmd = h["cmd"] ?: 0
        val content = decodeUdpBodyContent(body, encrypted, key)
        val tree = if (content != null && looksLikeProto(content)) decodeProtobufRecursive(content) else emptyList()
        val txt = if (content != null && tree.isEmpty()) extractPlainTextIfReadable(content) else null
        return UdpDecodeResult(
            decoded = true,
            cmd = cmd,
            cmdName = UDP_CMD_NAMES[cmd] ?: "cmd_$cmd",
            layout = maskStr,
            sendOption = sendOpt,
            orderId = orderId,
            flags = flags,
            encrypted = encrypted,
            crc7Ok = crcOk,
            method = "$methodPrefix@${key.toHexPreview(4)}",
            plainBytes = content,
            tree = tree,
            plainText = txt
        )
    }

    private fun scoreBruteCandidate(
        flags: Int,
        sendOpt: Int,
        cmd: Int,
        body: ByteArray,
        encrypted: Boolean,
        crcOk: Boolean
    ): Int {
        var score = 0
        if (crcOk) score += 50
        if (cmd in UDP_CMD_NAMES) score += 35
        else if (cmd in 1..2000) score += 10
        if (sendOpt <= 7) score += 10
        if (flags == 0) score += 15
        else if ((flags and 1) != 0 && body.size >= 8 && body.size % 8 == 0) score += 15
        val content = tryAutoDecompress(body)
        if (!encrypted && isStrictProto(content)) score += 35
        else if (!encrypted && looksLikeProto(content)) score += 20
        return score
    }

    private fun buildUdpResultFromBrute(
        data: ByteArray,
        h: Map<String, Int>,
        maskStr: String,
        crcOk: Boolean,
        method: String
    ): UdpDecodeResult {
        val cmd = h["cmd"] ?: 0
        val flags = h["flags"] ?: 0
        val sendOpt = h["sendOption"]
        val orderId = h["orderId"]
        val encrypted = (flags and 1) != 0
        val hdrLen = h["headerLen"] ?: 0
        val length = h["length"] ?: 0
        val body = data.copyOfRange(hdrLen, hdrLen + length)
        val keysToTry = activeUdpKeys.ifEmpty {
            activeUdpKey?.let { listOf(it) } ?: emptyList()
        }
        var content: ByteArray? = if (!encrypted) tryAutoDecompress(body) else null
        if (encrypted) {
            for (k in keysToTry) {
                val candidate = decodeUdpBodyContent(body, true, k)
                if (candidate != null && (isStrictProto(candidate) || isPrintableUtf8(candidate, 0.92) || content == null)) {
                    content = candidate
                    if (isStrictProto(candidate)) break
                }
            }
        }
        val tree = if (content != null && looksLikeProto(content)) decodeProtobufRecursive(content) else emptyList()
        val txt = if (content != null && tree.isEmpty()) extractPlainTextIfReadable(content) else null
        return UdpDecodeResult(
            decoded = true,
            cmd = cmd,
            cmdName = UDP_CMD_NAMES[cmd] ?: "cmd_$cmd",
            layout = maskStr,
            sendOption = sendOpt,
            orderId = orderId,
            flags = flags,
            encrypted = encrypted,
            crc7Ok = crcOk,
            method = method,
            plainBytes = content,
            tree = tree,
            plainText = txt
        )
    }

    fun decodeUdpPacket(data: ByteArray): UdpDecodeResult {
        if (data.size < 8) {
            return UdpDecodeResult(false, null, null, null, null, null, null, false, false, null, null, emptyList())
        }
        val crcOk = (data[1].toInt() and 0x7F) == crc7(data, 2)
        val primaryKey = activeUdpKey
        val primaryMask = activeUdpMask

        // 1. Fast path: primary active key + primary active mask
        if (primaryKey != null && primaryMask != null && (primaryMask.length == 5 || primaryMask.length == 4)) {
            val layout = primaryMask.map { it - '0' }.toIntArray()
            val fast = tryDecodeWithKeyAndLayout(data, layout, primaryMask, primaryKey, crcOk, "KEY")
            if (fast != null) return fast
        }

        // 2. Fallback: try all extracted session keys & masks, plus nonRUDP 4-field & RUDP 5-field permutations
        val allKeys = activeUdpKeys.ifEmpty {
            if (primaryKey != null) listOf(primaryKey) else emptyList()
        }
        if (allKeys.isNotEmpty()) {
            val triedMasks = HashSet<String>()
            if (primaryMask != null) triedMasks.add(primaryMask)
            for (k in allKeys) {
                for (m in activeUdpMasks) {
                    if (m.length !in 4..5) continue
                    val layout = m.map { it - '0' }.toIntArray()
                    val hit = tryDecodeWithKeyAndLayout(data, layout, m, k, crcOk, "KEY_ALT")
                    if (hit != null) {
                        activeUdpKey = k
                        activeUdpMask = m
                        return hit
                    }
                    triedMasks.add(m)
                }
                for (layout in ALL_NON_RUDP_LAYOUTS) {
                    val m = layout.joinToString("")
                    if (m in triedMasks) continue
                    val hit = tryDecodeWithKeyAndLayout(data, layout, m, k, crcOk, "KEY_NONRUDP")
                    if (hit != null) {
                        activeUdpKey = k
                        activeUdpMask = m
                        return hit
                    }
                }
                for (layout in ALL_RUDP_LAYOUTS) {
                    val m = layout.joinToString("")
                    if (m in triedMasks) continue
                    val hit = tryDecodeWithKeyAndLayout(data, layout, m, k, crcOk, "KEY_RUDP")
                    if (hit != null) {
                        activeUdpKey = k
                        activeUdpMask = m
                        return hit
                    }
                }
            }
        }

        // 3. Cached XOR brute-force key (auto-resets cleanly when a new match rotates the XOR mask)
        val cached = confirmedBruteKey
        if (cached != null) {
            val layout = cached.second.map { it - '0' }.toIntArray()
            val h = parseUdpHeader(data, layout, cached.first)
            if (h != null && (h["flags"] ?: 99) <= 31 && (h["sendOption"] ?: 99) <= 15 && h["length"] == data.size - (h["headerLen"] ?: 0)) {
                cachedMissCounter = 0
                return buildUdpResultFromBrute(data, h, cached.second, crcOk, "CACHED_XOR=0x%02X".format(cached.first))
            }
            val cMiss = cachedMissCounter + 1
            cachedMissCounter = cMiss
            if (cMiss >= 10) {
                synchronized(bruteLock) {
                    confirmedBruteKey = null
                    bruteVotes.clear()
                    cachedMissCounter = 0
                    bruteMissCounter = 0
                }
            }
        }

        // 4. Lossless O(144) inverted-XOR scan across ALL 24 nonRUDP + ALL 120 RUDP layouts (all 256 XOR keys)
        val miss = bruteMissCounter
        if (!crcOk && miss > 24 && (miss and 0x07) != 0) {
            bruteMissCounter = miss + 1
            return UdpDecodeResult(false, null, null, primaryMask, null, null, null, false, false, null, null, emptyList())
        }

        var bestScore = -1
        var bestK = 0
        var bestLayoutIdx = -1
        val minScore = if (crcOk) 35 else 55
        val passingCandidates = ArrayList<Pair<Int, String>>(8)

        for (idx in ALL_UDP_LAYOUTS.indices) {
            val hdrLen = ALL_UDP_HDR_LENS[idx]
            val expectedBodyLen = data.size - hdrLen
            if (expectedBodyLen < 0) continue
            val lenOff = ALL_UDP_LEN_OFFSETS[idx]
            val k = (data[lenOff].toInt() and 0xFF) xor (expectedBodyLen and 0xFF)
            val hiDecoded = (data[lenOff + 1].toInt() and 0xFF) xor k
            if (hiDecoded != ((expectedBodyLen ushr 8) and 0xFF)) continue

            val layout = ALL_UDP_LAYOUTS[idx]
            val v80 = (k shl 8) or k
            var off = 2
            var sendOpt = 99
            var flags = 99
            var cmd = 0
            for (code in layout) {
                when (code) {
                    0 -> {
                        sendOpt = (data[off].toInt() and 0xFF) xor k
                        off += 1
                    }
                    1 -> {
                        val raw16 = (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)
                        cmd = (raw16 xor v80) and 0xFFFF
                        off += 2
                    }
                    2 -> off += 2
                    3 -> {
                        flags = (data[off].toInt() and 0xFF) xor k
                        off += 1
                    }
                    4 -> off += 2
                }
            }
            if (flags > 31 || sendOpt > 15) continue
            val encrypted = (flags and 1) != 0
            if (encrypted && expectedBodyLen in 1..7) continue
            val body = data.copyOfRange(hdrLen, hdrLen + expectedBodyLen)
            val sc = scoreBruteCandidate(flags, sendOpt, cmd, body, encrypted, crcOk)
            if (sc >= minScore) {
                val maskStr = ALL_UDP_MASKS[idx]
                if (passingCandidates.size < 24) {
                    passingCandidates.add(k to maskStr)
                }
                if (sc > bestScore) {
                    bestScore = sc
                    bestK = k
                    bestLayoutIdx = idx
                }
            }
        }

        if (passingCandidates.isNotEmpty() && bestLayoutIdx >= 0) {
            val lockThreshold = if (crcOk) 3 else 5
            var lockedNow: Pair<Int, String>? = null
            synchronized(bruteLock) {
                if (bruteVotes.size > 512) bruteVotes.clear()
                for (cand in passingCandidates) {
                    val votes = (bruteVotes[cand] ?: 0) + 1
                    bruteVotes[cand] = votes
                    if (votes >= lockThreshold && lockedNow == null) {
                        lockedNow = cand
                    }
                }
                if (lockedNow != null) {
                    confirmedBruteKey = lockedNow
                    cachedMissCounter = 0
                }
                bruteMissCounter = 0
            }
            val chosen = lockedNow ?: (bestK to ALL_UDP_MASKS[bestLayoutIdx])
            val chosenLayout = chosen.second.map { it - '0' }.toIntArray()
            val chosenHeader = parseUdpHeader(data, chosenLayout, chosen.first)
            if (chosenHeader != null) {
                val tag = if (lockedNow != null) "AUTO_XOR=0x%02X".format(chosen.first) else "BRUTE_XOR=0x%02X(s=%d)".format(chosen.first, bestScore)
                return buildUdpResultFromBrute(data, chosenHeader, chosen.second, crcOk, tag)
            }
        }

        bruteMissCounter = miss + 1
        return UdpDecodeResult(false, null, null, primaryMask, null, null, null, false, crcOk, null, null, emptyList())
    }

    data class ActionClassification(
        val category: String,
        val tag: String
    )

    fun classifyUdpAction(
        decoded: UdpDecodeResult,
        directionName: String,
        rawLength: Int,
        pinnedTag: String?
    ): ActionClassification {
        if (!pinnedTag.isNullOrBlank()) {
            val cat = when (pinnedTag.uppercase()) {
                "MOVE" -> "MOVE"
                "FIRE" -> "FIRE"
                "DAMAGE" -> "DAMAGE"
                "SAFEZONE", "ZONE" -> "ZONE"
                "LOOT", "EMOTE", "EVENTS" -> "EVENTS"
                "LOBBY" -> "LOBBY"
                "CTRL" -> "CTRL"
                else -> "EVENTS"
            }
            return ActionClassification(cat, pinnedTag.uppercase())
        }

        val cmd = decoded.cmd
        val sendOpt = decoded.sendOption
        val bodyLen = decoded.plainBytes?.size ?: (rawLength - 8).coerceAtLeast(0)

        // Zero fake auto-damage guesses: DAMAGE is strictly via user-pinned CMDs only
        return when {
            cmd == 1 || cmd == 5 -> ActionClassification("CTRL", "HANDSHAKE")
            cmd == 2 -> ActionClassification("CTRL", "ACK")
            cmd == 3 -> ActionClassification("CTRL", "PING")
            cmd == 4 -> ActionClassification("CTRL", "DISCONNECT")
            cmd == 101 -> ActionClassification("ZONE", "ZONE_STATE")
            cmd == 102 -> ActionClassification("ZONE", "ZONE_SYNC?")
            cmd == 849 -> ActionClassification("ZONE", "WORLD_SYNC")
            cmd == 447 || cmd == 448 -> ActionClassification("LOBBY", "MATCH_ROUTE")
            !decoded.decoded && rawLength <= 16 -> ActionClassification("CTRL", "KEEPALIVE")
            !decoded.decoded -> ActionClassification(
                if (directionName == "C2S") "MOVE" else "MOVE",
                if (directionName == "C2S") "C2S_STRM" else "S2C_SYNC"
            )
            bodyLen <= 12 && sendOpt == 0 -> ActionClassification("CTRL", "KEEPALIVE")
            bodyLen <= 16 && sendOpt == 1 -> ActionClassification("CTRL", "HEARTBEAT")
            directionName == "C2S" -> {
                if ((sendOpt != null && sendOpt in 2..7) && (cmd ?: 0) >= 6 && rawLength >= 18) {
                    ActionClassification("FIRE", "C2S_ACT")
                } else if (sendOpt == 0 || sendOpt == 1 || rawLength <= 56) {
                    ActionClassification("MOVE", "C2S_MOVE?")
                } else {
                    ActionClassification("MOVE", "C2S_STRM")
                }
            }
            else -> {
                if ((sendOpt != null && sendOpt in 2..7) && (cmd ?: 0) >= 6 && rawLength >= 18) {
                    ActionClassification("EVENTS", "S2C_EVT")
                } else {
                    ActionClassification("MOVE", "S2C_SYNC")
                }
            }
        }
    }

    /**
     * Strictly passive TLS ClientHello SNI inspection (zero MITM, read-only byte scan).
     */
    fun extractTlsClientHelloSni(data: ByteArray): String? {
        if (data.size < 45) return null
        if ((data[0].toInt() and 0xFF) != 0x16 || (data[1].toInt() and 0xFF) != 0x03) return null
        if ((data[5].toInt() and 0xFF) != 0x01) return null // HandshakeType ClientHello = 1
        var off = 43
        if (off >= data.size) return null
        val sidLen = data[off].toInt() and 0xFF
        off += 1 + sidLen
        if (off + 2 > data.size) return null
        val cipherLen = ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
        off += 2 + cipherLen
        if (off + 1 > data.size) return null
        val compLen = data[off].toInt() and 0xFF
        off += 1 + compLen
        if (off + 2 > data.size) return null
        val extTotalLen = ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
        off += 2
        val extEnd = minOf(data.size, off + extTotalLen)
        while (off + 4 <= extEnd) {
            val extType = ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
            val extLen = ((data[off + 2].toInt() and 0xFF) shl 8) or (data[off + 3].toInt() and 0xFF)
            off += 4
            if (off + extLen > extEnd) break
            if (extType == 0 && extLen >= 5) {
                val listLen = ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
                var sOff = off + 2
                val listEnd = minOf(off + extLen, sOff + listLen)
                while (sOff + 3 <= listEnd) {
                    val nameType = data[sOff].toInt() and 0xFF
                    val nameLen = ((data[sOff + 1].toInt() and 0xFF) shl 8) or (data[sOff + 2].toInt() and 0xFF)
                    sOff += 3
                    if (sOff + nameLen > listEnd) break
                    if (nameType == 0 && nameLen in 1..253) {
                        val sni = runCatching { String(data, sOff, nameLen, Charsets.US_ASCII) }.getOrNull()
                        if (!sni.isNullOrBlank()) return sni
                    }
                    sOff += nameLen
                }
            }
            off += extLen
        }
        return null
    }

    data class TcpHttpParseResult(
        val summary: String,
        val pathOnly: String,
        val contentEncoding: String?,
        val body: ByteArray,
        val majorLoginKeys: Pair<ByteArray, ByteArray>?
    )

    fun tryParseUnencryptedHttpTcp(data: ByteArray): TcpHttpParseResult? {
        if (data.size < 12) return null
        val headCheck = runCatching { String(data, 0, minOf(16, data.size), Charsets.ISO_8859_1) }.getOrNull() ?: return null
        val looksHttp = headCheck.startsWith("GET ") ||
            headCheck.startsWith("POST ") ||
            headCheck.startsWith("PUT ") ||
            headCheck.startsWith("HEAD ") ||
            headCheck.startsWith("HTTP/1.")
        if (!looksHttp) return null

        var sepIdx = -1
        for (i in 0 until minOf(data.size - 3, 8192)) {
            if (data[i] == '\r'.code.toByte() && data[i + 1] == '\n'.code.toByte() &&
                data[i + 2] == '\r'.code.toByte() && data[i + 3] == '\n'.code.toByte()
            ) {
                sepIdx = i
                break
            }
        }
        val headerBytes = if (sepIdx > 0) data.copyOfRange(0, sepIdx) else data.copyOfRange(0, minOf(data.size, 2048))
        val headerStr = headerBytes.toString(Charsets.ISO_8859_1)
        val lines = headerStr.split("\r\n")
        val firstLine = lines.firstOrNull().orEmpty()
        var contentEncoding: String? = null
        var isChunked = false
        for (line in lines.drop(1)) {
            val c = line.indexOf(':')
            if (c > 0) {
                val k = line.substring(0, c).trim()
                val v = line.substring(c + 1).trim()
                if (k.equals("Content-Encoding", true)) contentEncoding = v
                if (k.equals("Transfer-Encoding", true) && v.contains("chunked", true)) isChunked = true
            }
        }

        val rawBody = if (sepIdx > 0 && sepIdx + 4 < data.size) data.copyOfRange(sepIdx + 4, data.size) else ByteArray(0)
        val unchunked = if (isChunked && rawBody.isNotEmpty()) dechunkHttpBytes(rawBody) else rawBody
        val body = decompress(unchunked, contentEncoding)

        val parts = firstLine.split(" ")
        val pathOnly = if (firstLine.startsWith("HTTP/")) "" else parts.getOrNull(1)?.substringBefore("?").orEmpty()
        val keys = if (pathOnly.endsWith("/MajorLogin") || body.size >= 40) {
            extractMajorLoginKeys(body, contentEncoding)
        } else null

        return TcpHttpParseResult(
            summary = firstLine.take(120),
            pathOnly = pathOnly,
            contentEncoding = contentEncoding,
            body = body,
            majorLoginKeys = keys
        )
    }

    private fun dechunkHttpBytes(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var off = 0
        while (off < raw.size) {
            var lineEnd = -1
            var i = off
            while (i + 1 < raw.size) {
                if (raw[i] == '\r'.code.toByte() && raw[i + 1] == '\n'.code.toByte()) {
                    lineEnd = i
                    break
                }
                i++
            }
            if (lineEnd < 0) break
            val sizeStr = String(raw, off, lineEnd - off, Charsets.ISO_8859_1).substringBefore(";").trim()
            val chunkLen = sizeStr.toIntOrNull(16) ?: break
            off = lineEnd + 2
            if (chunkLen <= 0 || off + chunkLen > raw.size) break
            out.write(raw, off, chunkLen)
            off += chunkLen + 2
        }
        return if (out.size() > 0) out.toByteArray() else raw
    }

    fun parseDnsQueryName(udpPayload: ByteArray): String? {
        if (udpPayload.size < 17) return null
        var off = 12
        val parts = ArrayList<String>(4)
        var guard = 0
        while (off < udpPayload.size && guard < 16) {
            guard++
            val len = udpPayload[off].toInt() and 0xFF
            off++
            if (len == 0) break
            if ((len and 0xC0) != 0 || off + len > udpPayload.size) return null
            val label = runCatching { String(udpPayload, off, len, Charsets.US_ASCII) }.getOrNull() ?: return null
            parts.add(label)
            off += len
        }
        return if (parts.isNotEmpty()) parts.joinToString(".") else null
    }

    data class ImportedKeyPair(
        val key: ByteArray,
        val iv: ByteArray?,
        val source: String
    )

    private fun decodeHexOrBase64Key(raw: String?): ByteArray? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim()
        if (s.length in listOf(32, 64) && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return hexToBytes(s)
        }
        return runCatching {
            val decoded = android.util.Base64.decode(s, android.util.Base64.DEFAULT)
            if (decoded.size == 16 || decoded.size == 32) decoded else null
        }.getOrNull()
    }

    fun parseAndApplySessionKeys(rawInput: String): List<ImportedKeyPair> {
        val text = rawInput.trim()
        if (text.isEmpty()) return emptyList()
        val imported = ArrayList<ImportedKeyPair>()

        fun handleObj(obj: JSONObject) {
            val kRaw = listOf("key_hex", "keyHex", "key", "session_key", "key_b64", "aes_key")
                .firstNotNullOfOrNull { k -> obj.optString(k, "").takeIf { it.isNotBlank() } }
            val ivRaw = listOf("iv_hex", "ivHex", "iv", "session_iv", "iv_b64", "aes_iv")
                .firstNotNullOfOrNull { k -> obj.optString(k, "").takeIf { it.isNotBlank() } }
            val kBytes = decodeHexOrBase64Key(kRaw)
            val ivBytes = decodeHexOrBase64Key(ivRaw)
            if (kBytes != null && (kBytes.size == 16 || kBytes.size == 32)) {
                imported.add(ImportedKeyPair(kBytes, ivBytes, obj.optString("source", "ManualImport")))
            }
        }

        when {
            text.startsWith("[") -> runCatching {
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { handleObj(it) }
                }
            }
            text.startsWith("{") -> runCatching {
                val obj = JSONObject(text)
                handleObj(obj)
                obj.optJSONArray("keys")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { handleObj(it) }
                    }
                }
            }
            else -> {
                for (line in text.lines()) {
                    val parts = line.trim().split(Regex("[:\\s,|]+")).filter { it.isNotBlank() }
                    if (parts.isEmpty()) continue
                    val kBytes = decodeHexOrBase64Key(parts[0])
                    val ivBytes = parts.getOrNull(1)?.let { decodeHexOrBase64Key(it) }
                    if (kBytes != null) {
                        imported.add(ImportedKeyPair(kBytes, ivBytes, "LineImport"))
                    }
                }
            }
        }

        if (imported.isNotEmpty()) {
            val aesCandidate = imported.lastOrNull { it.iv != null && it.key.size == 16 && it.iv.size == 16 }
            if (aesCandidate != null) {
                sessionKey = aesCandidate.key
                sessionIv = aesCandidate.iv
            } else {
                val first16 = imported.last().key.let { if (it.size >= 16) it.copyOfRange(0, 16) else it }
                sessionKey = first16
                if (sessionIv == null) sessionIv = AES_IV
            }
            val udpKeyList = imported.map { if (it.key.size >= 16) it.key.copyOfRange(0, 16) else it.key }
            val merged = (activeUdpKeys + udpKeyList).distinctBy { it.toHexString() }
            setUdpSessionKeys(merged, activeUdpMasks.ifEmpty { listOf("01234", "0134") })
        }
        return imported
    }
}
