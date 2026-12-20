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
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object CaptureStore {
    // Live UI feed window (all disk capture files are 100% unlimited via append-only JSON streaming)
    private const val MAX_MEMORY_PACKETS = 3000
    private const val MAX_CATEGORY_SAMPLE_BUCKET = 600

    private val seqGen = AtomicLong(0)
    private val lock = Any()
    private val diskLock = Any()
    private val packets = ArrayDeque<DecodedPacket>(MAX_MEMORY_PACKETS)

    // Exact unlimited on-disk counts
    private var tcpRawCount: Int = 0
    private var tcpDecodedCount: Int = 0
    private var udpRawCount: Int = 0
    private var udpDecodedCount: Int = 0
    private var httpCount: Int = 0

    // Pending append lines queued for O(1) disk flush
    private val pendingTcpRaw = ArrayList<String>(64)
    private val pendingTcpDecoded = ArrayList<String>(64)
    private val pendingUdpRaw = ArrayList<String>(128)
    private val pendingUdpDecoded = ArrayList<String>(128)
    private val pendingHttp = ArrayList<String>(32)
    private val pendingHttpUpgrades = LinkedHashMap<Long, String>()

    // Exact unlimited running category totals & CMD legend for Packet_Categories.json
    private val categoriesOrder = listOf(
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
    private val categoryTotals = LinkedHashMap<String, Int>().apply {
        for (cat in categoriesOrder) put(cat, 0)
    }
    private val categoryBuckets = LinkedHashMap<String, JSONArray>().apply {
        for (cat in categoriesOrder) put(cat, JSONArray())
    }
    private val cmdLegendMap = LinkedHashMap<Int, JSONObject>()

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
    private var dirtyPackets = false
    private var dirtyKeys = false
    private var dirtyCategories = false
    private var lastCategoriesWriteMs = 0L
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
        synchronized(diskLock) {
            val dir: File
            val needScan: Boolean
            synchronized(lock) {
                if (initialized) return
                appContext = ctx
                dir = File(ctx.filesDir, "captures/freefire").apply { mkdirs() }
                captureDir = dir
                needScan = true
            }
            if (!needScan) return

            // Load custom CMD -> Action labels and purge any stale SKILL pins on non-skill CMDs
            val prefs = ctx.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
            val prefsEdit = prefs.edit()
            var removedStalePins = false
            val loadedLabels = HashMap<Int, String>()
            for ((k, v) in prefs.all) {
                val cmdNum = k.toIntOrNull()
                val label = v as? String
                if (cmdNum != null && !label.isNullOrBlank()) {
                    if (cmdNum in ProtocolDecoder.NON_SKILL_CMDS && resolveCategory(label) == "SKILL") {
                        prefsEdit.remove(k)
                        removedStalePins = true
                    } else {
                        loadedLabels[cmdNum] = label
                    }
                }
            }
            if (removedStalePins) prefsEdit.apply()

            // Load small key files cleanly
            val localUdpKeys = JSONArray()
            val localSessKeys = JSONArray()
            loadSmallJsonArray(File(dir, "UdpxKey.json"), localUdpKeys)
            loadSmallJsonArray(File(dir, "session_keys.json"), localSessKeys)

            // Stream existing unlimited capture files without holding huge arrays in RAM
            val decBySeq = HashMap<Long, JSONObject>()
            val udpDecFile = File(dir, "Udp_DeCoded_DaTa.json")
            val tcpDecFile = File(dir, "Tcp_DeCoded_DaTa.json")
            val udpRawFile = File(dir, "Udp_PaCkets.json")
            val tcpRawFile = File(dir, "Tcp_PaCket.json")
            val httpFile = File(dir, "Https.json")

            var uDecCount = 0
            var tDecCount = 0
            var uRawCount = 0
            var tRawCount = 0
            var hCount = 0
            var maxSeq = 0L

            val initTotals = LinkedHashMap<String, Int>().apply {
                for (cat in categoriesOrder) put(cat, 0)
            }
            val initBuckets = LinkedHashMap<String, JSONArray>().apply {
                for (cat in categoriesOrder) put(cat, JSONArray())
            }
            val initLegend = LinkedHashMap<Int, JSONObject>()

            streamEachJsonObject(udpDecFile) { obj ->
                uDecCount++
                val s = obj.optLong("seq", -1L)
                if (s > maxSeq) maxSeq = s
                if (s >= 0 && decBySeq.size < 10_000) decBySeq[s] = obj
            }
            streamEachJsonObject(tcpDecFile) { obj ->
                tDecCount++
                val s = obj.optLong("seq", -1L)
                if (s > maxSeq) maxSeq = s
                if (s >= 0 && decBySeq.size < 15_000) decBySeq[s] = obj
            }

            fun ingestInitObj(rawObj: JSONObject) {
                val seq = rawObj.optLong("seq", -1L)
                if (seq > maxSeq) maxSeq = seq
                val obj = decBySeq[seq] ?: rawObj
                updateCategoryAggregates(obj, initTotals, initBuckets, initLegend)
            }

            streamEachJsonObject(udpRawFile) { obj ->
                uRawCount++
                ingestInitObj(obj)
            }
            streamEachJsonObject(tcpRawFile) { obj ->
                tRawCount++
                ingestInitObj(obj)
            }
            streamEachJsonObject(httpFile) { obj ->
                hCount++
                ingestInitObj(obj)
            }
            decBySeq.clear()

            ensureFileExists(udpRawFile, "[]")
            ensureFileExists(tcpRawFile, "[]")
            ensureFileExists(udpDecFile, "[]")
            ensureFileExists(tcpDecFile, "[]")
            ensureFileExists(httpFile, "[]")
            ensureFileExists(File(dir, "UdpxKey.json"), serializeSmallJsonArray(localUdpKeys))
            ensureFileExists(File(dir, "session_keys.json"), serializeSmallJsonArray(localSessKeys))

            val catFile = File(dir, "Packet_Categories.json")

            synchronized(lock) {
                cmdLabels.clear()
                cmdLabels.putAll(loadedLabels)
                cmdLabelsFlow.value = cmdLabels.toMap()

                clearJsonArray(udpKeysJson)
                for (i in 0 until localUdpKeys.length()) udpKeysJson.put(localUdpKeys.get(i))
                clearJsonArray(sessionKeysJson)
                for (i in 0 until localSessKeys.length()) sessionKeysJson.put(localSessKeys.get(i))

                udpRawCount = uRawCount
                tcpRawCount = tRawCount
                udpDecodedCount = uDecCount
                tcpDecodedCount = tDecCount
                httpCount = hCount

                for (cat in categoriesOrder) {
                    categoryTotals[cat] = initTotals[cat] ?: 0
                    categoryBuckets[cat] = initBuckets[cat] ?: JSONArray()
                }
                cmdLegendMap.clear()
                cmdLegendMap.putAll(initLegend)

                if (maxSeq > seqGen.get()) {
                    seqGen.set(maxSeq)
                }

                _stats.value = CaptureStats(
                    tcpCount = tcpRawCount.toLong(),
                    udpCount = udpRawCount.toLong(),
                    httpCount = httpCount.toLong(),
                    decodedCount = (tcpDecodedCount + udpDecodedCount + httpCount).toLong(),
                    totalBytes = 0L
                )
                sessionKeyCount.value = sessionKeysJson.length()
                udpKeyCount.value = udpKeysJson.length()
                initialized = true
            }

            if (!catFile.exists() || removedStalePins) {
                val catText = synchronized(lock) { buildCategoriesJsonLocked() }
                writeAtomicText(catFile, catText)
            }
        }
    }

    fun getCmdLabel(cmd: Int): String? = synchronized(lock) { cmdLabels[cmd] }

    fun setCmdLabel(context: Context, cmd: Int, label: String) {
        val clean = label.trim().uppercase(Locale.US)
        if (clean.isEmpty()) return
        if (cmd in ProtocolDecoder.NON_SKILL_CMDS && resolveCategory(clean) == "SKILL") return
        val prefs = context.applicationContext.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
        prefs.edit().putString(cmd.toString(), clean).apply()

        val detail = "Pinned by user (CMD $cmd)"
        val newCat = synchronized(lock) {
            cmdLabels[cmd] = clean
            cmdLabelsFlow.value = cmdLabels.toMap()
            retagInMemoryLocked(cmd, clean, detail, "user_pinned")
        }
        CoroutineScope(Dispatchers.IO).launch {
            rewriteCmdTagOnDisk(cmd, clean, detail, newCat, "user_pinned")
        }
    }

    fun removeCmdLabel(context: Context, cmd: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
        prefs.edit().remove(cmd.toString()).apply()

        val newTag = "CMD_$cmd"
        val detail = "Custom label cleared"
        val newCat = synchronized(lock) {
            cmdLabels.remove(cmd)
            cmdLabelsFlow.value = cmdLabels.toMap()
            retagInMemoryLocked(cmd, newTag, detail, "auto_analysis")
        }
        CoroutineScope(Dispatchers.IO).launch {
            rewriteCmdTagOnDisk(cmd, newTag, detail, newCat, "auto_analysis")
        }
    }

    fun clearCmdLabels(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
        prefs.edit().clear().apply()

        val updates = ArrayList<Triple<Int, String, String>>()
        synchronized(lock) {
            val previousCmds = cmdLabels.keys.toList()
            cmdLabels.clear()
            cmdLabelsFlow.value = emptyMap()
            for (cmd in previousCmds) {
                val tag = "CMD_$cmd"
                val cat = retagInMemoryLocked(cmd, tag, "Custom label cleared", "auto_analysis")
                updates.add(Triple(cmd, tag, cat))
            }
        }
        if (updates.isNotEmpty()) {
            CoroutineScope(Dispatchers.IO).launch {
                for ((cmd, tag, cat) in updates) {
                    rewriteCmdTagOnDisk(cmd, tag, "Custom label cleared", cat, "auto_analysis")
                }
            }
        }
    }

    private fun retagInMemoryLocked(cmd: Int, newTag: String, detail: String, source: String): String {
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
        cmdLegendMap[cmd]?.let { leg ->
            val oldCat = leg.optString("category", "")
            val count = leg.optInt("count", 0)
            if (oldCat.isNotBlank() && oldCat != newCat && count > 0) {
                categoryTotals[oldCat] = ((categoryTotals[oldCat] ?: 0) - count).coerceAtLeast(0)
                categoryTotals[newCat] = (categoryTotals[newCat] ?: 0) + count
            }
            leg.put("category", newCat)
            leg.put("action_tag", newTag)
            leg.put("packet_role", detail)
            leg.put("label_source", source)
        }
        for ((_, arr) in categoryBuckets) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val hdr = obj.optJSONObject("udp_header")
                val matchCmd = hdr?.optInt("cmd", -1)?.takeIf { it >= 0 } ?: obj.optInt("cmd", -1)
                if (matchCmd == cmd) {
                    obj.put("action_tag", newTag)
                    obj.put("action_detail", detail)
                    obj.put("packet_role", detail)
                    obj.put("category", newCat)
                    obj.put("label_source", source)
                }
            }
        }
        dirtyCategories = true
        return newCat
    }

    private fun rewriteCmdTagOnDisk(
        cmd: Int,
        newTag: String,
        detail: String,
        newCat: String,
        source: String
    ) {
        flushToDisk()
        synchronized(diskLock) {
            val dir = synchronized(lock) { captureDir } ?: return
            val transform: (JSONObject) -> JSONObject = { obj ->
                val hdr = obj.optJSONObject("udp_header")
                val matchCmd = hdr?.optInt("cmd", -1)?.takeIf { it >= 0 } ?: obj.optInt("cmd", -1)
                if (matchCmd == cmd) {
                    obj.put("action_tag", newTag)
                    obj.put("action_detail", detail)
                    obj.put("packet_role", detail)
                    obj.put("category", newCat)
                    obj.put("label_source", source)
                }
                obj
            }
            rewriteJsonArrayStreaming(File(dir, "Udp_PaCkets.json"), transform)
            rewriteJsonArrayStreaming(File(dir, "Udp_DeCoded_DaTa.json"), transform)
            val catText = synchronized(lock) {
                dirtyCategories = false
                buildCategoriesJsonLocked()
            }
            writeAtomicText(File(dir, "Packet_Categories.json"), catText)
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
            flushToDisk(forceCategories = true)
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
            dirtyKeys = true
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
            dirtyKeys = true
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
                    val decObj = packetToJson(nextPkt, includeDecoded = true)
                    when (nextPkt.protocol) {
                        ProtocolType.TCP -> {
                            pendingTcpDecoded.add(decObj.toString())
                            tcpDecodedCount++
                            dirtyPackets = true
                        }
                        ProtocolType.UDP -> {
                            pendingUdpDecoded.add(decObj.toString())
                            udpDecodedCount++
                            dirtyPackets = true
                        }
                        ProtocolType.HTTP -> {
                            pendingHttpUpgrades[nextPkt.seq] = decObj.toString()
                            dirtyPackets = true
                        }
                    }
                    updateCategoryAggregates(decObj, categoryTotals, categoryBuckets, cmdLegendMap, incrementTotal = false)
                    dirtyCategories = true
                }
                packets.addLast(nextPkt)
            }
            if (updatedCount > 0) {
                _packetFeed.value = packets.toList()
                val prev = _stats.value
                _stats.value = prev.copy(
                    decodedCount = (tcpDecodedCount + udpDecodedCount + httpCount).toLong()
                )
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
        val rawLine = rawObj.toString()
        val decLine = decObj?.toString()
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
                        pendingTcpRaw.add(rawLine)
                        tcpRawCount++
                        if (decLine != null) {
                            pendingTcpDecoded.add(decLine)
                            tcpDecodedCount++
                        }
                    }
                    ProtocolType.UDP -> {
                        pendingUdpRaw.add(rawLine)
                        udpRawCount++
                        if (decLine != null) {
                            pendingUdpDecoded.add(decLine)
                            udpDecodedCount++
                        }
                    }
                    ProtocolType.HTTP -> {
                        pendingHttp.add(decLine ?: rawLine)
                        httpCount++
                    }
                }
                updateCategoryAggregates(decObj ?: rawObj, categoryTotals, categoryBuckets, cmdLegendMap)
                dirtyPackets = true
                dirtyCategories = true
            } catch (_: OutOfMemoryError) {
                trimMemoryCachesForLowMemoryLocked()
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
                tcpCount = tcpRawCount.toLong(),
                udpCount = udpRawCount.toLong(),
                httpCount = httpCount.toLong(),
                decodedCount = (tcpDecodedCount + udpDecodedCount + httpCount).toLong(),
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
        synchronized(diskLock) {
            val dir: File?
            val catText: String
            synchronized(lock) {
                dir = captureDir
                packets.clear()
                pendingTcpRaw.clear()
                pendingTcpDecoded.clear()
                pendingUdpRaw.clear()
                pendingUdpDecoded.clear()
                pendingHttp.clear()
                pendingHttpUpgrades.clear()
                tcpRawCount = 0
                tcpDecodedCount = 0
                udpRawCount = 0
                udpDecodedCount = 0
                httpCount = 0
                for (cat in categoriesOrder) {
                    categoryTotals[cat] = 0
                    clearJsonArray(categoryBuckets.getOrPut(cat) { JSONArray() })
                }
                cmdLegendMap.clear()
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
                dirtyPackets = false
                dirtyKeys = false
                dirtyCategories = false
                catText = buildCategoriesJsonLocked()
            }
            if (dir != null) {
                writeAtomicText(File(dir, "Udp_PaCkets.json"), "[]")
                writeAtomicText(File(dir, "Tcp_PaCket.json"), "[]")
                writeAtomicText(File(dir, "Udp_DeCoded_DaTa.json"), "[]")
                writeAtomicText(File(dir, "Tcp_DeCoded_DaTa.json"), "[]")
                writeAtomicText(File(dir, "Https.json"), "[]")
                writeAtomicText(File(dir, "Packet_Categories.json"), catText)
                writeAtomicText(File(dir, "UdpxKey.json"), "[]")
                writeAtomicText(File(dir, "session_keys.json"), "[]")
            }
        }
    }

    fun flushToDisk(forceCategories: Boolean = false) {
        synchronized(diskLock) {
            val dir: File
            val tcpRawBatch: List<String>
            val tcpDecBatch: List<String>
            val udpRawBatch: List<String>
            val udpDecBatch: List<String>
            val httpBatch: List<String>
            val httpUpgrades: Map<Long, String>
            val udpKeyText: String?
            val sessKeyText: String?
            val categoriesText: String?
            val nowMs = System.currentTimeMillis()

            synchronized(lock) {
                dir = captureDir ?: return
                val writeCategoriesNow = dirtyCategories && (forceCategories || nowMs - lastCategoriesWriteMs >= 4000L)
                if (!dirtyPackets && !dirtyKeys && !writeCategoriesNow) return

                tcpRawBatch = if (pendingTcpRaw.isNotEmpty()) pendingTcpRaw.toList().also { pendingTcpRaw.clear() } else emptyList()
                tcpDecBatch = if (pendingTcpDecoded.isNotEmpty()) pendingTcpDecoded.toList().also { pendingTcpDecoded.clear() } else emptyList()
                udpRawBatch = if (pendingUdpRaw.isNotEmpty()) pendingUdpRaw.toList().also { pendingUdpRaw.clear() } else emptyList()
                udpDecBatch = if (pendingUdpDecoded.isNotEmpty()) pendingUdpDecoded.toList().also { pendingUdpDecoded.clear() } else emptyList()
                httpBatch = if (pendingHttp.isNotEmpty()) pendingHttp.toList().also { pendingHttp.clear() } else emptyList()
                httpUpgrades = if (pendingHttpUpgrades.isNotEmpty()) LinkedHashMap(pendingHttpUpgrades).also { pendingHttpUpgrades.clear() } else emptyMap()

                udpKeyText = if (dirtyKeys) serializeSmallJsonArray(udpKeysJson) else null
                sessKeyText = if (dirtyKeys) serializeSmallJsonArray(sessionKeysJson) else null
                categoriesText = if (writeCategoriesNow) {
                    dirtyCategories = false
                    lastCategoriesWriteMs = nowMs
                    buildCategoriesJsonLocked()
                } else null

                dirtyPackets = false
                dirtyKeys = false
            }

            try {
                if (udpRawBatch.isNotEmpty()) appendJsonArrayLines(File(dir, "Udp_PaCkets.json"), udpRawBatch)
                if (tcpRawBatch.isNotEmpty()) appendJsonArrayLines(File(dir, "Tcp_PaCket.json"), tcpRawBatch)
                if (udpDecBatch.isNotEmpty()) appendJsonArrayLines(File(dir, "Udp_DeCoded_DaTa.json"), udpDecBatch)
                if (tcpDecBatch.isNotEmpty()) appendJsonArrayLines(File(dir, "Tcp_DeCoded_DaTa.json"), tcpDecBatch)
                if (httpBatch.isNotEmpty()) appendJsonArrayLines(File(dir, "Https.json"), httpBatch)
                if (httpUpgrades.isNotEmpty()) {
                    rewriteJsonArrayStreaming(File(dir, "Https.json")) { obj ->
                        val replacement = httpUpgrades[obj.optLong("seq", -1L)]
                        if (replacement != null) JSONObject(replacement) else obj
                    }
                }
                if (categoriesText != null) writeAtomicText(File(dir, "Packet_Categories.json"), categoriesText)
                if (udpKeyText != null) writeAtomicText(File(dir, "UdpxKey.json"), udpKeyText)
                if (sessKeyText != null) writeAtomicText(File(dir, "session_keys.json"), sessKeyText)
            } catch (_: OutOfMemoryError) {
                synchronized(lock) { trimMemoryCachesForLowMemoryLocked() }
            } catch (_: Throwable) {
            }
        }
    }

    fun getCaptureFiles(context: Context): List<CaptureFileEntry> {
        init(context)
        flushToDisk(forceCategories = true)
        val dir = synchronized(lock) { captureDir } ?: return emptyList()
        return synchronized(lock) {
            val totalCategorized = udpRawCount + tcpRawCount + httpCount
            listOf(
                CaptureFileEntry("By Packet Type (Zone/Move/Fire/Dmg/Http)", "Packet_Categories.json", File(dir, "Packet_Categories.json"), totalCategorized),
                CaptureFileEntry("HTTP Traffic (VPN)", "Https.json", File(dir, "Https.json"), httpCount),
                CaptureFileEntry("UDP Raw", "Udp_PaCkets.json", File(dir, "Udp_PaCkets.json"), udpRawCount),
                CaptureFileEntry("TCP Raw", "Tcp_PaCket.json", File(dir, "Tcp_PaCket.json"), tcpRawCount),
                CaptureFileEntry("UDP Decoded", "Udp_DeCoded_DaTa.json", File(dir, "Udp_DeCoded_DaTa.json"), udpDecodedCount),
                CaptureFileEntry("TCP Decoded", "Tcp_DeCoded_DaTa.json", File(dir, "Tcp_DeCoded_DaTa.json"), tcpDecodedCount),
                CaptureFileEntry("UDP Keys", "UdpxKey.json", File(dir, "UdpxKey.json"), udpKeysJson.length()),
                CaptureFileEntry("Session Keys", "session_keys.json", File(dir, "session_keys.json"), sessionKeysJson.length())
            )
        }
    }

    fun saveSingleFileToDownloads(context: Context, file: File): String? {
        flushToDisk(forceCategories = true)
        synchronized(diskLock) {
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
        synchronized(diskLock) {
            val dir = synchronized(lock) { captureDir } ?: return false
            val updatedCatText: String?
            synchronized(lock) {
                when (fileName) {
                    "Udp_PaCkets.json" -> {
                        pendingUdpRaw.clear()
                        udpRawCount = 0
                        packets.removeAll { it.protocol == ProtocolType.UDP }
                    }
                    "Tcp_PaCket.json" -> {
                        pendingTcpRaw.clear()
                        tcpRawCount = 0
                        packets.removeAll { it.protocol == ProtocolType.TCP }
                    }
                    "Udp_DeCoded_DaTa.json" -> {
                        pendingUdpDecoded.clear()
                        udpDecodedCount = 0
                    }
                    "Tcp_DeCoded_DaTa.json" -> {
                        pendingTcpDecoded.clear()
                        tcpDecodedCount = 0
                    }
                    "Https.json" -> {
                        pendingHttp.clear()
                        pendingHttpUpgrades.clear()
                        httpCount = 0
                        packets.removeAll { it.protocol == ProtocolType.HTTP }
                    }
                    "UdpxKey.json" -> {
                        clearJsonArray(udpKeysJson)
                        udpKeyCount.value = 0
                        dirtyKeys = false
                    }
                    "session_keys.json" -> {
                        clearJsonArray(sessionKeysJson)
                        sessionKeyCount.value = 0
                        dirtyKeys = false
                    }
                    "Packet_Categories.json" -> {
                        pendingUdpRaw.clear()
                        pendingTcpRaw.clear()
                        pendingUdpDecoded.clear()
                        pendingTcpDecoded.clear()
                        pendingHttp.clear()
                        pendingHttpUpgrades.clear()
                        udpRawCount = 0
                        tcpRawCount = 0
                        udpDecodedCount = 0
                        tcpDecodedCount = 0
                        httpCount = 0
                        for (cat in categoriesOrder) {
                            categoryTotals[cat] = 0
                            clearJsonArray(categoryBuckets.getOrPut(cat) { JSONArray() })
                        }
                        cmdLegendMap.clear()
                        packets.clear()
                    }
                }
                _stats.value = CaptureStats(
                    tcpCount = tcpRawCount.toLong(),
                    udpCount = udpRawCount.toLong(),
                    httpCount = httpCount.toLong(),
                    decodedCount = (tcpDecodedCount + udpDecodedCount + httpCount).toLong(),
                    totalBytes = _stats.value.totalBytes
                )
                _packetFeed.value = packets.toList()
                dirtyCategories = false
                updatedCatText = if (fileName == "Packet_Categories.json") buildCategoriesJsonLocked() else null
            }
            if (fileName == "Packet_Categories.json") {
                writeAtomicText(File(dir, "Udp_PaCkets.json"), "[]")
                writeAtomicText(File(dir, "Tcp_PaCket.json"), "[]")
                writeAtomicText(File(dir, "Udp_DeCoded_DaTa.json"), "[]")
                writeAtomicText(File(dir, "Tcp_DeCoded_DaTa.json"), "[]")
                writeAtomicText(File(dir, "Https.json"), "[]")
                writeAtomicText(File(dir, "Packet_Categories.json"), updatedCatText ?: "{}")
            } else {
                writeAtomicText(File(dir, fileName), "[]")
            }
            deleteFromDownloads(context, fileName)
        }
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

    private fun trimMemoryCachesForLowMemoryLocked() {
        while (packets.size > 400) {
            packets.removeLast()
        }
        for ((_, arr) in categoryBuckets) {
            while (arr.length() > 200) {
                arr.remove(0)
            }
        }
    }

    private fun serializeSmallJsonArray(arr: JSONArray): String {
        return if (arr.length() <= 150) arr.toString(2) else arr.toString()
    }

    private fun loadSmallJsonArray(file: File, target: JSONArray) {
        if (!file.exists() || file.length() > 4L * 1024L * 1024L) return
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) target.put(arr.get(i))
        } catch (_: Throwable) {
        }
    }

    private fun streamEachJsonObject(file: File, onObj: (JSONObject) -> Unit) {
        if (!file.exists() || file.length() <= 2L) return
        try {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                var depth = 0
                var inString = false
                var escaped = false
                var inArray = false
                val sb = StringBuilder(1024)
                val buf = CharArray(8192)
                while (true) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    for (i in 0 until n) {
                        val c = buf[i]
                        if (!inArray && depth == 0) {
                            if (c == '[') inArray = true
                            continue
                        }
                        if (depth == 0) {
                            if (c == '{') {
                                depth = 1
                                sb.setLength(0)
                                sb.append(c)
                                inString = false
                                escaped = false
                            } else if (c == ']') {
                                return
                            }
                            continue
                        }
                        sb.append(c)
                        if (inString) {
                            if (escaped) {
                                escaped = false
                            } else if (c == '\\') {
                                escaped = true
                            } else if (c == '"') {
                                inString = false
                            }
                        } else {
                            when (c) {
                                '"' -> inString = true
                                '{' -> depth++
                                '}' -> {
                                    depth--
                                    if (depth == 0) {
                                        try {
                                            onObj(JSONObject(sb.toString()))
                                        } catch (_: Throwable) {
                                        }
                                        sb.setLength(0)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun appendJsonArrayLines(file: File, lines: List<String>) {
        if (lines.isEmpty()) return
        try {
            if (!file.exists() || file.length() <= 2L) {
                val content = buildString {
                    append("[\n")
                    for (i in lines.indices) {
                        if (i > 0) append(",\n")
                        append(lines[i])
                    }
                    append("\n]")
                }
                writeAtomicText(file, content)
                return
            }
            RandomAccessFile(file, "rw").use { raf ->
                val len = raf.length()
                var closePos = len - 1L
                val searchStart = (len - 64L).coerceAtLeast(0L)
                while (closePos >= searchStart) {
                    raf.seek(closePos)
                    val b = raf.read()
                    if (b == ']'.code) break
                    if (b != ' '.code && b != '\n'.code && b != '\r'.code && b != '\t'.code) {
                        closePos = -1L
                        break
                    }
                    closePos--
                }
                if (closePos <= 0L) {
                    raf.close()
                    val tmp = File(file.parentFile, "${file.name}.tmp")
                    tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
                        writer.write("[\n")
                        var first = true
                        streamEachJsonObject(file) { obj ->
                            if (!first) writer.write(",\n")
                            writer.write(obj.toString())
                            first = false
                        }
                        for (line in lines) {
                            if (!first) writer.write(",\n")
                            writer.write(line)
                            first = false
                        }
                        writer.write("\n]")
                    }
                    if (!tmp.renameTo(file)) {
                        tmp.copyTo(file, overwrite = true)
                        tmp.delete()
                    }
                    return
                }
                var prevPos = closePos - 1L
                var prevNonWs = -1
                while (prevPos >= 0L) {
                    raf.seek(prevPos)
                    val b = raf.read()
                    if (b != ' '.code && b != '\n'.code && b != '\r'.code && b != '\t'.code) {
                        prevNonWs = b
                        break
                    }
                    prevPos--
                }
                val isEmptyArr = prevNonWs == '['.code
                val prefix = if (isEmptyArr) "\n" else ",\n"
                val chunk = buildString {
                    append(prefix)
                    for (i in lines.indices) {
                        if (i > 0) append(",\n")
                        append(lines[i])
                    }
                    append("\n]")
                }.toByteArray(Charsets.UTF_8)
                val writeStart = if (isEmptyArr) prevPos + 1L else closePos
                raf.seek(writeStart)
                raf.write(chunk)
                raf.setLength(writeStart + chunk.size)
            }
        } catch (_: OutOfMemoryError) {
        } catch (_: Throwable) {
        }
    }

    private fun rewriteJsonArrayStreaming(file: File, transform: (JSONObject) -> JSONObject) {
        if (!file.exists() || file.length() <= 2L) return
        try {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write("[\n")
                var first = true
                streamEachJsonObject(file) { obj ->
                    val next = transform(obj)
                    if (!first) writer.write(",\n")
                    writer.write(next.toString())
                    first = false
                }
                writer.write("\n]")
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private fun ensureFileExists(file: File, initialText: String) {
        if (!file.exists()) {
            writeAtomicText(file, initialText)
        }
    }

    private fun updateCategoryAggregates(
        obj: JSONObject,
        totals: MutableMap<String, Int>,
        buckets: MutableMap<String, JSONArray>,
        legendMap: MutableMap<Int, JSONObject>,
        incrementTotal: Boolean = true
    ) {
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
        if (incrementTotal) {
            totals[cat] = (totals[cat] ?: 0) + 1
        }

        val bucket = buckets.getOrPut(cat) { JSONArray() }
        if (bucket.length() < MAX_CATEGORY_SAMPLE_BUCKET) {
            bucket.put(obj)
        }

        if (cmdNum != null && cmdNum >= 0) {
            val existing = legendMap[cmdNum]
            if (existing == null) {
                legendMap[cmdNum] = JSONObject().apply {
                    put("cmd", cmdNum)
                    put("cmd_name", obj.optString("cmd_name", "CMD_$cmdNum"))
                    put("direction", obj.optString("direction", ""))
                    put("category", cat)
                    put("action_tag", tag)
                    put("packet_role", obj.optString("packet_role", obj.optString("action_detail", "")))
                    put("label_source", obj.optString("label_source", "auto_analysis"))
                    put("count", 1)
                    put("sample_seq", obj.optLong("seq", -1L))
                    put("sample_hex", obj.optString("packet_hex", "").take(96))
                }
            } else {
                if (incrementTotal) {
                    existing.put("count", existing.optInt("count", 0) + 1)
                }
                existing.put("category", cat)
                existing.put("action_tag", tag)
                existing.put("label_source", obj.optString("label_source", "auto_analysis"))
            }
        }
    }

    private fun buildCategoriesJsonLocked(): String {
        val root = JSONObject().apply {
            put("generated_at", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
            put("totals", JSONObject().apply {
                for ((k, v) in categoryTotals) put(k, v)
            })
            put("pinned_cmds", JSONObject().apply {
                for ((cmd, label) in cmdLabels.toSortedMap()) put(cmd.toString(), label)
            })
            put("cmd_legend", JSONArray().apply {
                for ((_, entry) in cmdLegendMap.toSortedMap()) put(entry)
            })
            put("packets_by_category", JSONObject().apply {
                for ((k, arr) in categoryBuckets) put(k, arr)
            })
        }
        val totalItems = udpRawCount + tcpRawCount + httpCount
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
