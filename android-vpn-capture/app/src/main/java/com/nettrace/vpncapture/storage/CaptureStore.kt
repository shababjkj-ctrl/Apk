package com.nettrace.vpncapture.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.model.DecodedPacket
import com.nettrace.vpncapture.model.Direction
import com.nettrace.vpncapture.model.ProtoField
import com.nettrace.vpncapture.model.ProtocolType
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object CaptureStore {
    private const val MAX_MEMORY_PACKETS = 2500
    private const val MAX_RAW_JSON = 1200
    private const val MAX_DECODED_JSON = 1200
    private const val MAX_HTTP_JSON = 800
    private const val MAX_LOAD_FILE_BYTES = 4L * 1024L * 1024L
    private val seqGen = AtomicLong(0)
    private val lock = Any()
    private val packets = ArrayDeque<DecodedPacket>(MAX_MEMORY_PACKETS)

    private val tcpRawJson = JSONArray()
    private val tcpDecodedJson = JSONArray()
    private val udpRawJson = JSONArray()
    private val udpDecodedJson = JSONArray()
    private val httpJson = JSONArray()
    private val udpKeysJson = JSONArray()
    private val sessionKeysJson = JSONArray()

    private val _packetFeed = MutableStateFlow<List<DecodedPacket>>(emptyList())
    val packetFeed: StateFlow<List<DecodedPacket>> = _packetFeed

    private val _stats = MutableStateFlow(CaptureStats())
    val stats: StateFlow<CaptureStats> = _stats

    private val _packetPulseFlow = MutableSharedFlow<PacketPulse>(
        replay = 0,
        extraBufferCapacity = 96,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val packetPulseFlow: SharedFlow<PacketPulse> = _packetPulseFlow

    private val recentPulseWindow = ArrayDeque<Long>(256)
    private val recentBytesWindow = ArrayDeque<Pair<Long, Int>>(256)
    private val _liveRate = MutableStateFlow(LiveRate())
    val liveRate: StateFlow<LiveRate> = _liveRate

    val lastError = MutableStateFlow<String?>(null)
    val isOverlayRunning = MutableStateFlow(false)
    val isRootActive = MutableStateFlow(false)
    val isLocalConfigActive = MutableStateFlow(false)
    val localConfigSummary = MutableStateFlow("")
    val mitmDecryptCount = MutableStateFlow(0L)
    val pinnedBypassHosts = MutableStateFlow<List<String>>(emptyList())
    val vpnRunningState = MutableStateFlow(false)
    val cmdLabelsFlow = MutableStateFlow<Map<Int, String>>(emptyMap())
    val tlsFlowCount = MutableStateFlow(0L)
    val sessionKeyCount = MutableStateFlow(0)
    val udpKeyCount = MutableStateFlow(0)

    private const val PREF_CMD_LABELS = "nettrace_cmd_labels"
    private val cmdLabels = HashMap<Int, String>()

    @Volatile
    var isVpnRunning: Boolean = false
        private set

    fun setVpnRunning(active: Boolean) {
        isVpnRunning = active
        vpnRunningState.value = active
        if (!active) {
            synchronized(lock) {
                recentPulseWindow.clear()
                recentBytesWindow.clear()
                _liveRate.value = LiveRate()
            }
        }
    }

    private var appContext: Context? = null
    private var captureDir: File? = null
    private var ioScope: CoroutineScope? = null
    private var dirty = false
    private var initialized = false
    private var lastFeedEmitMs = 0L
    private var pendingFeedSyncJob: Job? = null

    data class CaptureStats(
        val tcpCount: Long = 0,
        val udpCount: Long = 0,
        val httpCount: Long = 0,
        val decodedCount: Long = 0,
        val totalBytes: Long = 0
    )

    data class PacketPulse(
        val isUdp: Boolean,
        val isC2s: Boolean,
        val length: Int,
        val decoded: Boolean,
        val actionTag: String,
        val timestampMs: Long
    )

    data class LiveRate(
        val pps: Int = 0,
        val kbPerSec: Double = 0.0,
        val lastIsC2s: Boolean = true,
        val lastIsUdp: Boolean = true,
        val lastPulseMs: Long = 0L
    )

    data class CaptureFileEntry(
        val label: String,
        val fileName: String,
        val file: File,
        val itemCount: Int
    )

    fun resolveCategory(actionTag: String, cmd: Int? = null): String {
        val tag = actionTag.uppercase(Locale.US)
        val cat = when {
            tag == "DAMAGE" || tag.startsWith("DMG") -> "DAMAGE"
            tag == "SKILL" || tag.startsWith("SKILL_") || tag == "ABILITY" -> "SKILL"
            tag == "SAFEZONE" || tag == "ZONE" || tag.startsWith("ZONE_") ||
                tag == "WORLD_SYNC" || tag == "SERVER_STATE" || tag == "BULK_SYNC" -> "ZONE"
            tag == "MOVE" || tag == "C2S_MOVE?" || tag == "S2C_SYNC" || tag == "C2S_STRM" -> "MOVE"
            tag == "FIRE" || tag == "C2S_ACT" -> "FIRE"
            tag in setOf("MATCH_ROUTE", "LOBBY_FRAME", "LOBBY_PROTO", "HTTP_API", "TCP_STREAM", "TCP_AUTH", "TLS_HTTPS", "TLS_SNI", "MATCH_RELAY", "SESSION_KEY", "VOICE_FRAME") -> "LOBBY_TCP"
            tag in setOf("HANDSHAKE", "MATCH_PROC", "MATCH_AUTH") -> "MATCH_CONTROL"
            tag in setOf("PING", "ACK", "DNS", "HEARTBEAT", "KEEPALIVE", "TCP_PING") -> "NOISE_CONTROL"
            else -> "GAME_EVENT"
        }
        if (cat == "SKILL" && cmd != null && cmd in ProtocolDecoder.NON_SKILL_CMDS) {
            return "GAME_EVENT"
        }
        return cat
    }

    fun isZoneTag(actionTag: String): Boolean = resolveCategory(actionTag) == "ZONE"

    fun isNoiseTag(actionTag: String): Boolean = resolveCategory(actionTag) == "NOISE_CONTROL"

    fun init(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            if (initialized) return
            appContext = ctx
            val dir = File(ctx.filesDir, "captures/freefire").apply { mkdirs() }
            captureDir = dir

            // Load existing single-file captures with strict caps to prevent startup OOM/ANR
            val sanitizedAny = loadArrayInto(File(dir, "Udp_PaCkets.json"), udpRawJson, sanitizeLegacy = true, maxItems = MAX_RAW_JSON) or
                loadArrayInto(File(dir, "Tcp_PaCket.json"), tcpRawJson, sanitizeLegacy = true, maxItems = MAX_RAW_JSON) or
                loadArrayInto(File(dir, "Udp_DeCoded_DaTa.json"), udpDecodedJson, sanitizeLegacy = true, maxItems = MAX_DECODED_JSON) or
                loadArrayInto(File(dir, "Tcp_DeCoded_DaTa.json"), tcpDecodedJson, sanitizeLegacy = true, maxItems = MAX_DECODED_JSON) or
                loadArrayInto(File(dir, "Https.json"), httpJson, sanitizeLegacy = true, maxItems = MAX_HTTP_JSON)
            loadArrayInto(File(dir, "UdpxKey.json"), udpKeysJson, sanitizeLegacy = false, maxItems = 200)
            loadArrayInto(File(dir, "session_keys.json"), sessionKeysJson, sanitizeLegacy = false, maxItems = 200)

            val maxLoadedSeq = maxOf(
                maxSeqInJsonArray(udpRawJson),
                maxSeqInJsonArray(tcpRawJson),
                maxSeqInJsonArray(udpDecodedJson),
                maxSeqInJsonArray(tcpDecodedJson),
                maxSeqInJsonArray(httpJson)
            )
            if (maxLoadedSeq > seqGen.get()) {
                seqGen.set(maxLoadedSeq)
            }

            // Ensure all 8 fixed files exist on disk from the start
            ensureFileExists(File(dir, "Udp_PaCkets.json"), serializeJsonArray(udpRawJson))
            ensureFileExists(File(dir, "Tcp_PaCket.json"), serializeJsonArray(tcpRawJson))
            ensureFileExists(File(dir, "Udp_DeCoded_DaTa.json"), serializeJsonArray(udpDecodedJson))
            ensureFileExists(File(dir, "Tcp_DeCoded_DaTa.json"), serializeJsonArray(tcpDecodedJson))
            ensureFileExists(File(dir, "Https.json"), serializeJsonArray(httpJson))
            ensureFileExists(File(dir, "UdpxKey.json"), serializeJsonArray(udpKeysJson))
            ensureFileExists(File(dir, "session_keys.json"), serializeJsonArray(sessionKeysJson))

            // Load saved custom CMD -> Action labels and purge any stale SKILL pins on non-skill CMDs
            val prefs = ctx.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
            val prefsEdit = prefs.edit()
            var removedStalePins = false
            cmdLabels.clear()
            for ((k, v) in prefs.all) {
                val cmdNum = k.toIntOrNull()
                val label = v as? String
                if (cmdNum != null && !label.isNullOrBlank()) {
                    if (cmdNum in ProtocolDecoder.NON_SKILL_CMDS && resolveCategory(label) == "SKILL") {
                        prefsEdit.remove(k)
                        removedStalePins = true
                    } else {
                        cmdLabels[cmdNum] = label
                    }
                }
            }
            if (removedStalePins) {
                prefsEdit.apply()
            }
            cmdLabelsFlow.value = cmdLabels.toMap()

            val catFile = File(dir, "Packet_Categories.json")
            if (!catFile.exists() || sanitizedAny || removedStalePins) {
                writeAtomicText(catFile, buildCategoriesJsonLocked())
            }
            if (sanitizedAny) {
                dirty = true
            }

            _stats.value = CaptureStats(
                tcpCount = tcpRawJson.length().toLong(),
                udpCount = udpRawJson.length().toLong(),
                httpCount = httpJson.length().toLong(),
                decodedCount = (tcpDecodedJson.length() + udpDecodedJson.length() + httpJson.length()).toLong(),
                totalBytes = 0L
            )
            sessionKeyCount.value = sessionKeysJson.length()
            udpKeyCount.value = udpKeysJson.length()
            initialized = true
        }
    }

    fun getCmdLabel(cmd: Int): String? = synchronized(lock) { cmdLabels[cmd] }

    fun setCmdLabel(context: Context, cmd: Int, label: String) {
        val clean = label.trim().uppercase(Locale.US)
        if (clean.isEmpty()) return
        if (cmd in ProtocolDecoder.NON_SKILL_CMDS && resolveCategory(clean) == "SKILL") return
        val prefs = context.applicationContext.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
        prefs.edit().putString(cmd.toString(), clean).apply()

        synchronized(lock) {
            cmdLabels[cmd] = clean
            cmdLabelsFlow.value = cmdLabels.toMap()
            retagInMemoryLocked(cmd, clean, "Pinned by user (CMD $cmd)", "user_pinned")
        }
        CoroutineScope(Dispatchers.IO).launch { flushToDisk() }
    }

    fun removeCmdLabel(context: Context, cmd: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
        prefs.edit().remove(cmd.toString()).apply()

        synchronized(lock) {
            cmdLabels.remove(cmd)
            cmdLabelsFlow.value = cmdLabels.toMap()
            retagInMemoryLocked(cmd, "CMD_$cmd", "Custom label cleared", "auto_analysis")
        }
        CoroutineScope(Dispatchers.IO).launch { flushToDisk() }
    }

    fun clearCmdLabels(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
        prefs.edit().clear().apply()

        synchronized(lock) {
            val previousCmds = cmdLabels.keys.toList()
            cmdLabels.clear()
            cmdLabelsFlow.value = emptyMap()
            for (cmd in previousCmds) {
                retagInMemoryLocked(cmd, "CMD_$cmd", "Custom label cleared", "auto_analysis")
            }
        }
        CoroutineScope(Dispatchers.IO).launch { flushToDisk() }
    }

    private fun retagInMemoryLocked(cmd: Int, newTag: String, detail: String, source: String) {
        val newCat = resolveCategory(newTag, cmd)
        val snapshot = packets.toList()
        packets.clear()
        for (p in snapshot) {
            if (p.udpHeader?.cmd == cmd) {
                packets.addLast(
                    p.copy(
                        actionTag = newTag,
                        actionDetail = detail,
                        category = newCat,
                        labelSource = source
                    )
                )
            } else {
                packets.addLast(p)
            }
        }
        _packetFeed.value = packets.toList()
        updateJsonArrayActionTag(udpDecodedJson, cmd, newTag, detail, newCat, source)
        updateJsonArrayActionTag(udpRawJson, cmd, newTag, detail, newCat, source)
        dirty = true
    }

    private fun updateJsonArrayActionTag(
        arr: JSONArray,
        cmd: Int,
        tag: String,
        detail: String,
        category: String,
        source: String
    ) {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val hdr = obj.optJSONObject("udp_header")
            val matchCmd = hdr?.optInt("cmd", -1) ?: obj.optInt("cmd", -1)
            if (matchCmd == cmd) {
                obj.put("action_tag", tag)
                obj.put("action_detail", detail)
                obj.put("packet_role", detail)
                obj.put("category", category)
                obj.put("label_source", source)
            }
        }
    }

    fun startSession(context: Context) {
        init(context)
        ioScope?.cancel()
        ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).apply {
            launch {
                while (isActive) {
                    delay(1200)
                    try {
                        flushToDisk()
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    fun stopSession() {
        try {
            flushToDisk()
        } catch (_: Throwable) {
        }
        ioScope?.cancel()
        ioScope = null
    }

    fun nextSeq(): Long = seqGen.incrementAndGet()

    fun recordTlsSeen() {
        tlsFlowCount.value = tlsFlowCount.value + 1L
    }

    fun recordUdpKey(keyHex: String, mask: String, source: String) {
        val cleanHex = keyHex.trim().uppercase(Locale.US)
        val obj = JSONObject().apply {
            put("timestamp", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
            put("source", source)
            put("key_hex", cleanHex)
            put("mask", mask)
        }
        var added = false
        synchronized(lock) {
            for (i in 0 until udpKeysJson.length()) {
                val item = udpKeysJson.optJSONObject(i) ?: continue
                if (item.optString("key_hex").equals(cleanHex, ignoreCase = true) &&
                    item.optString("mask") == mask
                ) {
                    return
                }
            }
            udpKeysJson.put(obj)
            udpKeyCount.value = udpKeysJson.length()
            dirty = true
            added = true
        }
        if (added) {
            CoroutineScope(Dispatchers.IO).launch { flushToDisk() }
        }
    }

    fun recordSessionKey(keyHex: String, ivHex: String, source: String) {
        val cleanKey = normalizeKeyOrIvToHex(keyHex)
        val cleanIv = normalizeKeyOrIvToHex(ivHex)
        val obj = JSONObject().apply {
            put("timestamp", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
            put("source", source)
            put("key_hex", cleanKey)
            put("iv_hex", cleanIv)
            hexToBytesOrNull(cleanKey)?.let {
                put("key_b64", Base64.encodeToString(it, Base64.NO_WRAP))
            }
            hexToBytesOrNull(cleanIv)?.let {
                put("iv_b64", Base64.encodeToString(it, Base64.NO_WRAP))
            }
        }
        var added = false
        synchronized(lock) {
            for (i in 0 until sessionKeysJson.length()) {
                val item = sessionKeysJson.optJSONObject(i) ?: continue
                if (item.optString("key_hex").equals(cleanKey, ignoreCase = true) &&
                    item.optString("iv_hex").equals(cleanIv, ignoreCase = true)
                ) {
                    return
                }
            }
            sessionKeysJson.put(obj)
            sessionKeyCount.value = sessionKeysJson.length()
            dirty = true
            added = true
        }
        if (added) {
            CoroutineScope(Dispatchers.IO).launch { flushToDisk() }
        }
    }

    private fun normalizeKeyOrIvToHex(raw: String): String {
        val trimmed = raw.trim()
        val hexOnly = trimmed.replace(" ", "").replace(":", "").replace("-", "")
        if (hexOnly.length == 32 && hexOnly.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return hexOnly.uppercase(Locale.US)
        }
        return try {
            val bytes = Base64.decode(trimmed, Base64.DEFAULT)
            if (bytes.size == 16) {
                bytes.joinToString("") { "%02X".format(it) }
            } else {
                trimmed.uppercase(Locale.US)
            }
        } catch (_: Exception) {
            trimmed.uppercase(Locale.US)
        }
    }

    fun redecodeAllPending(decoder: (DecodedPacket) -> DecodedPacket): Int {
        var updatedCount = 0
        synchronized(lock) {
            val existingDecSeqs = HashSet<Long>()
            for (i in 0 until tcpDecodedJson.length()) {
                tcpDecodedJson.optJSONObject(i)?.optLong("seq", -1L)?.let { if (it >= 0) existingDecSeqs.add(it) }
            }
            for (i in 0 until udpDecodedJson.length()) {
                udpDecodedJson.optJSONObject(i)?.optLong("seq", -1L)?.let { if (it >= 0) existingDecSeqs.add(it) }
            }

            val snapshot = packets.toList()
            packets.clear()
            for (pkt in snapshot) {
                val needsHttpBodyDecode = pkt.protocol == ProtocolType.HTTP &&
                    pkt.protobufTree == null &&
                    pkt.decodedText == null &&
                    !pkt.plainHex.isNullOrBlank()
                val nextPkt = if (!pkt.decoded || needsHttpBodyDecode) decoder(pkt) else pkt
                val upgradedHttp = needsHttpBodyDecode && (nextPkt.protobufTree != null || nextPkt.decodedText != null || nextPkt.actionTag == "SESSION_KEY")
                if ((nextPkt.decoded && !pkt.decoded) || upgradedHttp) {
                    updatedCount++
                    if (nextPkt.protocol == ProtocolType.HTTP) {
                        val decObj = packetToJson(nextPkt, includeDecoded = true)
                        var replaced = false
                        for (i in 0 until httpJson.length()) {
                            if (httpJson.optJSONObject(i)?.optLong("seq", -1L) == nextPkt.seq) {
                                httpJson.put(i, decObj)
                                replaced = true
                                break
                            }
                        }
                        if (!replaced) httpJson.put(decObj)
                    } else if (existingDecSeqs.add(nextPkt.seq)) {
                        val decObj = packetToJson(nextPkt, includeDecoded = true)
                        when (nextPkt.protocol) {
                            ProtocolType.TCP -> tcpDecodedJson.put(decObj)
                            ProtocolType.UDP -> udpDecodedJson.put(decObj)
                            ProtocolType.HTTP -> httpJson.put(decObj)
                        }
                    }
                }
                packets.addLast(nextPkt)
            }
            if (updatedCount > 0) {
                _packetFeed.value = packets.toList()
                val prev = _stats.value
                _stats.value = prev.copy(
                    decodedCount = (tcpDecodedJson.length() + udpDecodedJson.length() + httpJson.length()).toLong()
                )
                dirty = true
            }
        }
        if (updatedCount > 0) {
            CoroutineScope(Dispatchers.IO).launch { flushToDisk() }
        }
        return updatedCount
    }

    data class CapturedSessionKey(
        val keyHex: String,
        val ivHex: String,
        val source: String,
        val timestamp: String
    )

    data class CapturedUdpKey(
        val keyHex: String,
        val mask: String,
        val source: String,
        val timestamp: String
    )

    fun getCapturedSessionKeys(): List<CapturedSessionKey> = synchronized(lock) {
        val out = mutableListOf<CapturedSessionKey>()
        for (i in 0 until sessionKeysJson.length()) {
            val obj = sessionKeysJson.optJSONObject(i) ?: continue
            out.add(
                CapturedSessionKey(
                    keyHex = obj.optString("key_hex", ""),
                    ivHex = obj.optString("iv_hex", ""),
                    source = obj.optString("source", ""),
                    timestamp = obj.optString("timestamp", "")
                )
            )
        }
        out
    }

    fun getCapturedUdpKeys(): List<CapturedUdpKey> = synchronized(lock) {
        val out = mutableListOf<CapturedUdpKey>()
        for (i in 0 until udpKeysJson.length()) {
            val obj = udpKeysJson.optJSONObject(i) ?: continue
            out.add(
                CapturedUdpKey(
                    keyHex = obj.optString("key_hex", ""),
                    mask = obj.optString("mask", ""),
                    source = obj.optString("source", ""),
                    timestamp = obj.optString("timestamp", "")
                )
            )
        }
        out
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

    fun addPacket(pkt: DecodedPacket) {
        val rawObj = try {
            packetToJson(pkt, includeDecoded = false)
        } catch (_: Throwable) {
            return
        }
        val decObj = if (pkt.decoded) {
            try {
                packetToJson(pkt, includeDecoded = true)
            } catch (_: Throwable) {
                null
            }
        } else null
        val nowMs = System.currentTimeMillis()
        val isUdp = pkt.protocol == ProtocolType.UDP
        val isC2s = pkt.direction == Direction.C2S

        synchronized(lock) {
            try {
                while (packets.size >= MAX_MEMORY_PACKETS) {
                    packets.removeLast()
                }
                packets.addFirst(pkt)

                when (pkt.protocol) {
                    ProtocolType.TCP -> {
                        appendBoundedJsonLocked(tcpRawJson, rawObj, MAX_RAW_JSON)
                        if (decObj != null) appendBoundedJsonLocked(tcpDecodedJson, decObj, MAX_DECODED_JSON)
                    }
                    ProtocolType.UDP -> {
                        appendBoundedJsonLocked(udpRawJson, rawObj, MAX_RAW_JSON)
                        if (decObj != null) appendBoundedJsonLocked(udpDecodedJson, decObj, MAX_DECODED_JSON)
                    }
                    ProtocolType.HTTP -> {
                        appendBoundedJsonLocked(httpJson, decObj ?: rawObj, MAX_HTTP_JSON)
                    }
                }
                dirty = true
            } catch (_: OutOfMemoryError) {
                trimArraysForLowMemoryLocked()
                dirty = true
            } catch (_: Throwable) {
            }

            val cutoff = nowMs - 1000L
            recentPulseWindow.addLast(nowMs)
            recentBytesWindow.addLast(nowMs to pkt.payloadLength)
            while (recentPulseWindow.isNotEmpty() && recentPulseWindow.first() < cutoff) {
                recentPulseWindow.removeFirst()
            }
            while (recentBytesWindow.isNotEmpty() && recentBytesWindow.first().first < cutoff) {
                recentBytesWindow.removeFirst()
            }
            val bytesInWin = recentBytesWindow.sumOf { it.second }
            _liveRate.value = LiveRate(
                pps = recentPulseWindow.size,
                kbPerSec = bytesInWin / 1024.0,
                lastIsC2s = isC2s,
                lastIsUdp = isUdp,
                lastPulseMs = nowMs
            )

            val prev = _stats.value
            _stats.value = CaptureStats(
                tcpCount = tcpRawJson.length().toLong(),
                udpCount = udpRawJson.length().toLong(),
                httpCount = httpJson.length().toLong(),
                decodedCount = (tcpDecodedJson.length() + udpDecodedJson.length() + httpJson.length()).toLong(),
                totalBytes = prev.totalBytes + pkt.payloadLength
            )
            if (packets.size <= 15 || nowMs - lastFeedEmitMs >= 150L) {
                lastFeedEmitMs = nowMs
                pendingFeedSyncJob?.cancel()
                pendingFeedSyncJob = null
                _packetFeed.value = packets.toList()
            } else if (pendingFeedSyncJob?.isActive != true) {
                pendingFeedSyncJob = ioScope?.launch {
                    delay(160L)
                    synchronized(lock) {
                        lastFeedEmitMs = System.currentTimeMillis()
                        _packetFeed.value = packets.toList()
                    }
                }
            }
        }

        _packetPulseFlow.tryEmit(
            PacketPulse(
                isUdp = isUdp,
                isC2s = isC2s,
                length = pkt.payloadLength,
                decoded = pkt.decoded,
                actionTag = pkt.actionTag,
                timestampMs = nowMs
            )
        )
    }

    fun clear() {
        synchronized(lock) {
            packets.clear()
            clearJsonArray(tcpRawJson)
            clearJsonArray(tcpDecodedJson)
            clearJsonArray(udpRawJson)
            clearJsonArray(udpDecodedJson)
            clearJsonArray(httpJson)
            clearJsonArray(udpKeysJson)
            clearJsonArray(sessionKeysJson)
            recentPulseWindow.clear()
            recentBytesWindow.clear()
            tlsFlowCount.value = 0L
            sessionKeyCount.value = 0
            udpKeyCount.value = 0
            mitmDecryptCount.value = 0L
            _liveRate.value = LiveRate()
            _stats.value = CaptureStats()
            _packetFeed.value = emptyList()
            dirty = true
        }
        flushToDisk()
    }

    fun flushToDisk() {
        val dir: File
        val udpRawText: String
        val tcpRawText: String
        val udpDecText: String
        val tcpDecText: String
        val httpText: String
        val udpKeyText: String
        val sessKeyText: String
        val categoriesText: String

        try {
            synchronized(lock) {
                dir = captureDir ?: return
                if (!dirty) return
                dirty = false
                udpRawText = serializeJsonArray(udpRawJson)
                tcpRawText = serializeJsonArray(tcpRawJson)
                udpDecText = serializeJsonArray(udpDecodedJson)
                tcpDecText = serializeJsonArray(tcpDecodedJson)
                httpText = serializeJsonArray(httpJson)
                udpKeyText = serializeJsonArray(udpKeysJson)
                sessKeyText = serializeJsonArray(sessionKeysJson)
                categoriesText = buildCategoriesJsonLocked()
            }

            writeAtomicText(File(dir, "Udp_PaCkets.json"), udpRawText)
            writeAtomicText(File(dir, "Tcp_PaCket.json"), tcpRawText)
            writeAtomicText(File(dir, "Udp_DeCoded_DaTa.json"), udpDecText)
            writeAtomicText(File(dir, "Tcp_DeCoded_DaTa.json"), tcpDecText)
            writeAtomicText(File(dir, "Https.json"), httpText)
            writeAtomicText(File(dir, "Packet_Categories.json"), categoriesText)
            writeAtomicText(File(dir, "UdpxKey.json"), udpKeyText)
            writeAtomicText(File(dir, "session_keys.json"), sessKeyText)
        } catch (_: OutOfMemoryError) {
            synchronized(lock) {
                trimArraysForLowMemoryLocked()
                dirty = true
            }
        } catch (_: Throwable) {
        }
    }

    fun getCaptureFiles(context: Context): List<CaptureFileEntry> {
        init(context)
        flushToDisk()
        val dir = synchronized(lock) { captureDir } ?: return emptyList()
        return synchronized(lock) {
            val totalCategorized = udpRawJson.length() + tcpRawJson.length() + httpJson.length()
            listOf(
                CaptureFileEntry("By Packet Type (Zone/Move/Fire/Dmg/Http)", "Packet_Categories.json", File(dir, "Packet_Categories.json"), totalCategorized),
                CaptureFileEntry("HTTP Traffic (VPN)", "Https.json", File(dir, "Https.json"), httpJson.length()),
                CaptureFileEntry("UDP Raw", "Udp_PaCkets.json", File(dir, "Udp_PaCkets.json"), udpRawJson.length()),
                CaptureFileEntry("TCP Raw", "Tcp_PaCket.json", File(dir, "Tcp_PaCket.json"), tcpRawJson.length()),
                CaptureFileEntry("UDP Decoded", "Udp_DeCoded_DaTa.json", File(dir, "Udp_DeCoded_DaTa.json"), udpDecodedJson.length()),
                CaptureFileEntry("TCP Decoded", "Tcp_DeCoded_DaTa.json", File(dir, "Tcp_DeCoded_DaTa.json"), tcpDecodedJson.length()),
                CaptureFileEntry("UDP Keys", "UdpxKey.json", File(dir, "UdpxKey.json"), udpKeysJson.length()),
                CaptureFileEntry("Session Keys", "session_keys.json", File(dir, "session_keys.json"), sessionKeysJson.length())
            )
        }
    }

    fun saveSingleFileToDownloads(context: Context, file: File): String? {
        flushToDisk()
        if (!file.exists()) return null
        val subFolder = "NetTraceVPN"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val existingUri = findExistingDownloadUri(context, file.name, subFolder)
            if (existingUri != null) {
                try {
                    resolver.openOutputStream(existingUri, "wt")?.use { out ->
                        file.inputStream().use { inp -> inp.copyTo(out) }
                    }
                    return "${Environment.DIRECTORY_DOWNLOADS}/$subFolder/${file.name}"
                } catch (_: Exception) {
                    try { resolver.delete(existingUri, null, null) } catch (_: Exception) {}
                }
            }

            // Try MediaStore.Downloads with IS_PENDING and fallback MIME types for strict OEM ROMs
            for (mime in listOf("application/json", "application/octet-stream", "text/plain")) {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subFolder")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { out ->
                            file.inputStream().use { inp -> inp.copyTo(out) }
                        }
                        val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                        resolver.update(uri, done, null, null)
                        return "${Environment.DIRECTORY_DOWNLOADS}/$subFolder/${file.name}"
                    }
                } catch (_: Exception) {
                }
            }

            // Fallback to app-scoped external Downloads directory if MediaStore refuses insert
            try {
                val extDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                if (extDir != null) {
                    val targetDir = File(extDir, subFolder).apply { mkdirs() }
                    val dest = File(targetDir, file.name)
                    file.copyTo(dest, overwrite = true)
                    return dest.absolutePath
                }
            } catch (_: Exception) {
            }
            null
        } else {
            try {
                @Suppress("DEPRECATION")
                val dlDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    subFolder
                ).apply { mkdirs() }
                val dest = File(dlDir, file.name)
                file.copyTo(dest, overwrite = true)
                dest.absolutePath
            } catch (_: Exception) {
                null
            }
        }
    }

    fun saveAllFilesToDownloads(context: Context): List<String> {
        val entries = getCaptureFiles(context)
        val saved = mutableListOf<String>()
        for (entry in entries) {
            saveSingleFileToDownloads(context, entry.file)?.let { saved.add(it) }
        }
        return saved
    }

    fun deleteSingleCaptureFile(context: Context, fileName: String): Boolean {
        init(context)
        val dir = synchronized(lock) { captureDir } ?: return false
        synchronized(lock) {
            when (fileName) {
                "Udp_PaCkets.json" -> {
                    clearJsonArray(udpRawJson)
                    packets.removeAll { it.protocol == ProtocolType.UDP }
                }
                "Tcp_PaCket.json" -> {
                    clearJsonArray(tcpRawJson)
                    packets.removeAll { it.protocol == ProtocolType.TCP }
                }
                "Udp_DeCoded_DaTa.json" -> clearJsonArray(udpDecodedJson)
                "Tcp_DeCoded_DaTa.json" -> clearJsonArray(tcpDecodedJson)
                "Https.json" -> {
                    clearJsonArray(httpJson)
                    packets.removeAll { it.protocol == ProtocolType.HTTP }
                }
                "UdpxKey.json" -> {
                    clearJsonArray(udpKeysJson)
                    udpKeyCount.value = 0
                }
                "session_keys.json" -> {
                    clearJsonArray(sessionKeysJson)
                    sessionKeyCount.value = 0
                }
                "Packet_Categories.json" -> {
                    clearJsonArray(udpRawJson)
                    clearJsonArray(tcpRawJson)
                    clearJsonArray(udpDecodedJson)
                    clearJsonArray(tcpDecodedJson)
                    clearJsonArray(httpJson)
                    packets.clear()
                }
            }
            _stats.value = CaptureStats(
                tcpCount = tcpRawJson.length().toLong(),
                udpCount = udpRawJson.length().toLong(),
                httpCount = httpJson.length().toLong(),
                decodedCount = (tcpDecodedJson.length() + udpDecodedJson.length() + httpJson.length()).toLong(),
                totalBytes = _stats.value.totalBytes
            )
            _packetFeed.value = packets.toList()
            dirty = true
        }
        flushToDisk()
        val internal = File(dir, fileName)
        if (internal.exists() && fileName == "Packet_Categories.json") {
            writeAtomicText(internal, buildCategoriesJsonLockedSafe())
        }
        deleteFromDownloads(context, fileName)
        return true
    }

    fun deleteAllCaptureFiles(context: Context): Int {
        val entries = getCaptureFiles(context)
        clear()
        for (entry in entries) {
            deleteFromDownloads(context, entry.fileName)
        }
        return entries.size
    }

    private fun buildCategoriesJsonLockedSafe(): String = synchronized(lock) {
        buildCategoriesJsonLocked()
    }

    private fun deleteFromDownloads(context: Context, displayName: String) {
        val subFolder = "NetTraceVPN"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            findExistingDownloadUri(context, displayName, subFolder)?.let { uri ->
                try {
                    context.contentResolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
            }
            try {
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { extDir ->
                    File(File(extDir, subFolder), displayName).delete()
                }
            } catch (_: Exception) {
            }
        } else {
            try {
                @Suppress("DEPRECATION")
                val dlFile = File(
                    File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        subFolder
                    ),
                    displayName
                )
                if (dlFile.exists()) dlFile.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun findExistingDownloadUri(context: Context, displayName: String, subFolder: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(displayName, "%$subFolder%")
        return try {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID))
                    Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun appendBoundedJsonLocked(arr: JSONArray, obj: JSONObject, maxSize: Int) {
        while (arr.length() >= maxSize && arr.length() > 0) {
            arr.remove(0)
        }
        arr.put(obj)
    }

    private fun trimJsonArrayTo(arr: JSONArray, keepNewest: Int) {
        while (arr.length() > keepNewest && arr.length() > 0) {
            arr.remove(0)
        }
    }

    private fun trimArraysForLowMemoryLocked() {
        while (packets.size > 500) {
            packets.removeLast()
        }
        trimJsonArrayTo(udpRawJson, 300)
        trimJsonArrayTo(tcpRawJson, 300)
        trimJsonArrayTo(udpDecodedJson, 300)
        trimJsonArrayTo(tcpDecodedJson, 300)
        trimJsonArrayTo(httpJson, 150)
    }

    private fun serializeJsonArray(arr: JSONArray): String {
        return if (arr.length() <= 150) arr.toString(2) else arr.toString()
    }

    private fun maxSeqInJsonArray(arr: JSONArray): Long {
        var maxSeq = 0L
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i)?.optLong("seq", 0L) ?: 0L
            if (s > maxSeq) maxSeq = s
        }
        return maxSeq
    }

    private fun loadArrayInto(file: File, target: JSONArray, sanitizeLegacy: Boolean, maxItems: Int): Boolean {
        if (!file.exists()) return false
        if (file.length() > MAX_LOAD_FILE_BYTES) {
            try {
                writeAtomicText(file, "[]")
            } catch (_: Throwable) {
            }
            return true
        }
        var changed = false
        try {
            val arr = JSONArray(file.readText())
            val startIdx = (arr.length() - maxItems).coerceAtLeast(0)
            if (startIdx > 0) changed = true
            for (i in startIdx until arr.length()) {
                val item = arr.get(i)
                if (sanitizeLegacy && item is JSONObject) {
                    val cmdNum = item.optJSONObject("udp_header")?.optInt("cmd", -1)?.takeIf { it >= 0 }
                        ?: if (item.has("cmd")) item.optInt("cmd", -1).takeIf { it >= 0 } else null
                    val oldTag = item.optString("action_tag", "")
                    val oldCat = item.optString("category", "")
                    val isBlockedSkill = cmdNum != null && cmdNum in ProtocolDecoder.NON_SKILL_CMDS &&
                        (resolveCategory(oldTag) == "SKILL" || oldCat == "SKILL")
                    val fixedTag = when {
                        isBlockedSkill -> if (item.optString("direction") == "C2S") "CMD_$cmdNum" else "S2C_EVT"
                        oldTag == "DMG/HIT?" -> "S2C_EVT"
                        oldTag == "FIRE/ACT?" -> "C2S_ACT"
                        oldTag == "ZONE/SYNC?" || oldTag == "ZONE/STATE" || oldTag == "ZONE/BULK" -> "ZONE_SYNC?"
                        oldTag == "SERVER_STATE" -> "ZONE_STATE"
                        oldTag == "BULK_SYNC" -> "WORLD_SYNC"
                        else -> oldTag
                    }
                    val fixedCat = resolveCategory(fixedTag, cmdNum)
                    if (fixedTag != oldTag || isBlockedSkill) {
                        item.put("action_tag", fixedTag)
                        val roleMsg = if (isBlockedSkill) {
                            "Blocked non-skill CMD $cmdNum ($oldTag -> $fixedTag)"
                        } else {
                            "Normalized legacy tag ($oldTag -> $fixedTag)"
                        }
                        item.put("packet_role", roleMsg)
                        item.put("action_detail", roleMsg)
                        if (isBlockedSkill && item.optString("label_source") == "user_pinned") {
                            item.put("label_source", "auto_analysis")
                        }
                        changed = true
                    }
                    if (!item.has("category") || fixedTag != oldTag || oldCat != fixedCat) {
                        item.put("category", fixedCat)
                        changed = true
                    }
                }
                target.put(item)
            }
        } catch (_: OutOfMemoryError) {
            clearJsonArray(target)
            changed = true
        } catch (_: Throwable) {
        }
        return changed
    }

    private fun ensureFileExists(file: File, initialText: String) {
        if (!file.exists()) {
            writeAtomicText(file, initialText)
        }
    }

    private fun buildCategoriesJsonLocked(): String {
        val categoriesOrder = listOf(
            "ZONE",
            "MOVE",
            "FIRE",
            "DAMAGE",
            "SKILL",
            "GAME_EVENT",
            "LOBBY_TCP",
            "MATCH_CONTROL",
            "NOISE_CONTROL"
        )
        val totals = LinkedHashMap<String, Int>().apply {
            for (cat in categoriesOrder) put(cat, 0)
        }
        val buckets = LinkedHashMap<String, JSONArray>().apply {
            for (cat in categoriesOrder) put(cat, JSONArray())
        }
        val cmdLegendMap = LinkedHashMap<Int, JSONObject>()

        val decodedBySeq = HashMap<Long, JSONObject>()
        for (i in 0 until udpDecodedJson.length()) {
            val obj = udpDecodedJson.optJSONObject(i) ?: continue
            decodedBySeq[obj.optLong("seq", -1L)] = obj
        }
        for (i in 0 until tcpDecodedJson.length()) {
            val obj = tcpDecodedJson.optJSONObject(i) ?: continue
            decodedBySeq[obj.optLong("seq", -1L)] = obj
        }

        fun ingest(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val rawObj = arr.optJSONObject(i) ?: continue
                val seq = rawObj.optLong("seq", -1L)
                val obj = decodedBySeq[seq] ?: rawObj
                val cmdNum = if (obj.has("cmd")) obj.optInt("cmd", -1).takeIf { it >= 0 }
                else obj.optJSONObject("udp_header")?.optInt("cmd", -1)?.takeIf { it >= 0 }
                var tag = obj.optString("action_tag", "UNKNOWN")
                var cat = obj.optString("category", "").ifBlank { resolveCategory(tag, cmdNum) }
                if (cmdNum != null && cmdNum in ProtocolDecoder.NON_SKILL_CMDS &&
                    (cat == "SKILL" || resolveCategory(tag) == "SKILL")
                ) {
                    tag = if (obj.optString("direction") == "C2S") "CMD_$cmdNum" else "S2C_EVT"
                    cat = "GAME_EVENT"
                }
                totals[cat] = (totals[cat] ?: 0) + 1

                val bucket = buckets.getOrPut(cat) { JSONArray() }
                if (bucket.length() < 400) {
                    bucket.put(obj)
                }

                if (obj.has("cmd")) {
                    val cmdNum = obj.optInt("cmd", -1)
                    if (cmdNum >= 0) {
                        val existing = cmdLegendMap[cmdNum]
                        if (existing == null) {
                            cmdLegendMap[cmdNum] = JSONObject().apply {
                                put("cmd", cmdNum)
                                put("cmd_name", obj.optString("cmd_name", "CMD_$cmdNum"))
                                put("direction", obj.optString("direction", ""))
                                put("category", cat)
                                put("action_tag", tag)
                                put("packet_role", obj.optString("packet_role", obj.optString("action_detail", "")))
                                put("label_source", obj.optString("label_source", "auto_analysis"))
                                put("count", 1)
                                put("sample_seq", seq)
                                put("sample_hex", obj.optString("packet_hex", "").take(96))
                            }
                        } else {
                            existing.put("count", existing.optInt("count", 0) + 1)
                            existing.put("category", cat)
                            existing.put("action_tag", tag)
                            existing.put("label_source", obj.optString("label_source", "auto_analysis"))
                        }
                    }
                }
            }
        }

        ingest(udpRawJson)
        ingest(tcpRawJson)
        ingest(httpJson)

        val root = JSONObject().apply {
            put("generated_at", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
            put("totals", JSONObject().apply {
                for ((k, v) in totals) put(k, v)
            })
            put("pinned_cmds", JSONObject().apply {
                for ((cmd, label) in cmdLabels.toSortedMap()) put(cmd.toString(), label)
            })
            put("cmd_legend", JSONArray().apply {
                for ((_, entry) in cmdLegendMap.toSortedMap()) put(entry)
            })
            put("packets_by_category", JSONObject().apply {
                for ((k, arr) in buckets) put(k, arr)
            })
        }
        val totalItems = udpRawJson.length() + tcpRawJson.length() + httpJson.length()
        return if (totalItems <= 150) root.toString(2) else root.toString()
    }

    private fun clearJsonArray(arr: JSONArray) {
        while (arr.length() > 0) {
            arr.remove(arr.length() - 1)
        }
    }

    private fun writeAtomicText(target: File, text: String) {
        try {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun packetToJson(pkt: DecodedPacket, includeDecoded: Boolean): JSONObject {
        val obj = JSONObject()
        val cat = pkt.category.ifBlank { resolveCategory(pkt.actionTag, pkt.udpHeader?.cmd) }
        obj.put("seq", pkt.seq)
        obj.put("timestampMs", pkt.timestampMs)
        obj.put("protocol", pkt.protocol.name)
        obj.put("direction", pkt.direction.name)
        obj.put("src", "${pkt.srcIp}:${pkt.srcPort}")
        obj.put("dst", "${pkt.dstIp}:${pkt.dstPort}")
        obj.put("length", pkt.payloadLength)
        obj.put("category", cat)
        obj.put("action_tag", pkt.actionTag)
        obj.put("packet_role", pkt.actionDetail.ifBlank { pkt.summary })
        obj.put("label_source", pkt.labelSource)
        if (pkt.actionDetail.isNotBlank()) {
            obj.put("action_detail", pkt.actionDetail)
        }
        pkt.udpHeader?.let {
            obj.put("cmd", it.cmd)
            obj.put("cmd_name", it.cmdName)
        }
        pkt.capturedUid?.let { obj.put("uid", it) }
        pkt.capturedNickname?.let { obj.put("nickname", it) }
        pkt.httpHeaders?.let { obj.put("http_headers", it) }
        pkt.decodedText?.let { obj.put("decoded_text", it) }
        obj.put("packet_hex", pkt.payloadHex)
        if (includeDecoded) {
            obj.put("decoded", pkt.decoded)
            obj.put("method", pkt.decodeMethod)
            obj.put("summary", pkt.summary)
            pkt.plainHex?.let { obj.put("plain_hex", it) }
            pkt.udpHeader?.let { hdr ->
                val hObj = JSONObject()
                hObj.put("cmd", hdr.cmd)
                hObj.put("cmd_name", hdr.cmdName)
                hObj.put("send_option", hdr.sendOption)
                hObj.put("order_id", hdr.orderId)
                hObj.put("flags", hdr.flags)
                hObj.put("layout", hdr.layout)
                hObj.put("crc7_ok", hdr.crc7Ok)
                hdr.extId?.let { hObj.put("ext_id", it) }
                hdr.extHex?.let { hObj.put("ext_hex", it) }
                obj.put("udp_header", hObj)
            }
            pkt.protobufTree?.let { obj.put("protobuf", protoToJson(it)) }
        }
        return obj
    }

    private fun protoToJson(fields: List<ProtoField>): JSONArray {
        val arr = JSONArray()
        for (f in fields) {
            val obj = JSONObject()
            obj.put("field", f.fieldNumber)
            obj.put("type", f.wireType)
            obj.put("value", f.value)
            f.nested?.let { obj.put("nested", protoToJson(it)) }
            arr.put(obj)
        }
        return arr
    }
}
