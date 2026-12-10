package com.nettrace.vpncapture.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.nettrace.vpncapture.model.DecodedPacket
import com.nettrace.vpncapture.model.ProtoField
import com.nettrace.vpncapture.model.ProtocolType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object CaptureStore {
    private const val MAX_MEMORY_PACKETS = 5000
    private val seqGen = AtomicLong(0)
    private val lock = Any()
    private val packets = ArrayDeque<DecodedPacket>(MAX_MEMORY_PACKETS)

    private val tcpRawJson = JSONArray()
    private val tcpDecodedJson = JSONArray()
    private val udpRawJson = JSONArray()
    private val udpDecodedJson = JSONArray()
    private val udpKeysJson = JSONArray()
    private val sessionKeysJson = JSONArray()

    private val _packetFeed = MutableStateFlow<List<DecodedPacket>>(emptyList())
    val packetFeed: StateFlow<List<DecodedPacket>> = _packetFeed

    private val _stats = MutableStateFlow(CaptureStats())
    val stats: StateFlow<CaptureStats> = _stats

    val lastError = MutableStateFlow<String?>(null)
    val isOverlayRunning = MutableStateFlow(false)
    val vpnRunningState = MutableStateFlow(false)
    val cmdLabelsFlow = MutableStateFlow<Map<Int, String>>(emptyMap())

    private const val PREF_CMD_LABELS = "nettrace_cmd_labels"
    private val cmdLabels = HashMap<Int, String>()

    @Volatile
    var isVpnRunning: Boolean = false
        private set

    fun setVpnRunning(active: Boolean) {
        isVpnRunning = active
        vpnRunningState.value = active
    }

    private var appContext: Context? = null
    private var captureDir: File? = null
    private var ioScope: CoroutineScope? = null
    private var dirty = false
    private var initialized = false

    data class CaptureStats(
        val tcpCount: Long = 0,
        val udpCount: Long = 0,
        val decodedCount: Long = 0,
        val totalBytes: Long = 0
    )

    data class CaptureFileEntry(
        val label: String,
        val fileName: String,
        val file: File,
        val itemCount: Int
    )

    fun init(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            if (initialized) return
            appContext = ctx
            val dir = File(ctx.filesDir, "captures/freefire").apply { mkdirs() }
            captureDir = dir

            // Load existing single-file captures (append mode, zero duplicate folders)
            loadArrayInto(File(dir, "Udp_PaCkets.json"), udpRawJson)
            loadArrayInto(File(dir, "Tcp_PaCket.json"), tcpRawJson)
            loadArrayInto(File(dir, "Udp_DeCoded_DaTa.json"), udpDecodedJson)
            loadArrayInto(File(dir, "Tcp_DeCoded_DaTa.json"), tcpDecodedJson)
            loadArrayInto(File(dir, "UdpxKey.json"), udpKeysJson)
            loadArrayInto(File(dir, "session_keys.json"), sessionKeysJson)

            // Ensure all 6 files exist on disk from the start
            ensureFileExists(File(dir, "Udp_PaCkets.json"), udpRawJson)
            ensureFileExists(File(dir, "Tcp_PaCket.json"), tcpRawJson)
            ensureFileExists(File(dir, "Udp_DeCoded_DaTa.json"), udpDecodedJson)
            ensureFileExists(File(dir, "Tcp_DeCoded_DaTa.json"), tcpDecodedJson)
            ensureFileExists(File(dir, "UdpxKey.json"), udpKeysJson)
            ensureFileExists(File(dir, "session_keys.json"), sessionKeysJson)

            // Load saved custom CMD -> Action labels
            val prefs = ctx.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
            cmdLabels.clear()
            for ((k, v) in prefs.all) {
                val cmdNum = k.toIntOrNull()
                val label = v as? String
                if (cmdNum != null && !label.isNullOrBlank()) {
                    cmdLabels[cmdNum] = label
                }
            }
            cmdLabelsFlow.value = cmdLabels.toMap()

            _stats.value = CaptureStats(
                tcpCount = tcpRawJson.length().toLong(),
                udpCount = udpRawJson.length().toLong(),
                decodedCount = (tcpDecodedJson.length() + udpDecodedJson.length()).toLong(),
                totalBytes = 0L
            )
            initialized = true
        }
    }

    fun getCmdLabel(cmd: Int): String? = synchronized(lock) { cmdLabels[cmd] }

    fun setCmdLabel(context: Context, cmd: Int, label: String) {
        val clean = label.trim().uppercase(Locale.US)
        if (clean.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
        prefs.edit().putString(cmd.toString(), clean).apply()

        synchronized(lock) {
            cmdLabels[cmd] = clean
            cmdLabelsFlow.value = cmdLabels.toMap()
            retagInMemoryLocked(cmd, clean, "User-labeled CMD $cmd")
        }
    }

    fun removeCmdLabel(context: Context, cmd: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_CMD_LABELS, Context.MODE_PRIVATE)
        prefs.edit().remove(cmd.toString()).apply()

        synchronized(lock) {
            cmdLabels.remove(cmd)
            cmdLabelsFlow.value = cmdLabels.toMap()
            retagInMemoryLocked(cmd, "CMD_$cmd", "Custom label cleared")
        }
    }

    private fun retagInMemoryLocked(cmd: Int, newTag: String, detail: String) {
        val snapshot = packets.toList()
        packets.clear()
        for (p in snapshot) {
            if (p.udpHeader?.cmd == cmd) {
                packets.addLast(p.copy(actionTag = newTag, actionDetail = detail))
            } else {
                packets.addLast(p)
            }
        }
        _packetFeed.value = packets.toList()
        updateJsonArrayActionTag(udpDecodedJson, cmd, newTag, detail)
        updateJsonArrayActionTag(udpRawJson, cmd, newTag, detail)
        dirty = true
    }

    private fun updateJsonArrayActionTag(arr: JSONArray, cmd: Int, tag: String, detail: String) {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val hdr = obj.optJSONObject("udp_header")
            val matchCmd = hdr?.optInt("cmd", -1) ?: obj.optInt("cmd", -1)
            if (matchCmd == cmd) {
                obj.put("action_tag", tag)
                obj.put("action_detail", detail)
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
                    flushToDisk()
                }
            }
        }
    }

    fun stopSession() {
        flushToDisk()
        ioScope?.cancel()
        ioScope = null
    }

    fun nextSeq(): Long = seqGen.incrementAndGet()

    fun recordUdpKey(keyHex: String, mask: String, source: String) {
        val obj = JSONObject().apply {
            put("timestamp", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
            put("source", source)
            put("key_hex", keyHex)
            put("mask", mask)
        }
        synchronized(lock) {
            for (i in 0 until udpKeysJson.length()) {
                val item = udpKeysJson.optJSONObject(i) ?: continue
                if (item.optString("key_hex") == keyHex && item.optString("mask") == mask) return
            }
            udpKeysJson.put(obj)
            dirty = true
        }
    }

    fun recordSessionKey(keyHex: String, ivHex: String, source: String) {
        val obj = JSONObject().apply {
            put("timestamp", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
            put("source", source)
            put("key_hex", keyHex)
            put("iv_hex", ivHex)
        }
        synchronized(lock) {
            for (i in 0 until sessionKeysJson.length()) {
                val item = sessionKeysJson.optJSONObject(i) ?: continue
                if (item.optString("key_hex") == keyHex && item.optString("iv_hex") == ivHex) return
            }
            sessionKeysJson.put(obj)
            dirty = true
        }
    }

    fun addPacket(pkt: DecodedPacket) {
        val rawObj = packetToJson(pkt, includeDecoded = false)
        val decObj = if (pkt.decoded) packetToJson(pkt, includeDecoded = true) else null

        synchronized(lock) {
            if (packets.size >= MAX_MEMORY_PACKETS) {
                packets.removeLast()
            }
            packets.addFirst(pkt)

            if (pkt.protocol == ProtocolType.TCP) {
                tcpRawJson.put(rawObj)
                if (decObj != null) tcpDecodedJson.put(decObj)
            } else {
                udpRawJson.put(rawObj)
                if (decObj != null) udpDecodedJson.put(decObj)
            }
            dirty = true

            val prev = _stats.value
            _stats.value = CaptureStats(
                tcpCount = tcpRawJson.length().toLong(),
                udpCount = udpRawJson.length().toLong(),
                decodedCount = (tcpDecodedJson.length() + udpDecodedJson.length()).toLong(),
                totalBytes = prev.totalBytes + pkt.payloadLength
            )
            _packetFeed.value = packets.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            packets.clear()
            clearJsonArray(tcpRawJson)
            clearJsonArray(tcpDecodedJson)
            clearJsonArray(udpRawJson)
            clearJsonArray(udpDecodedJson)
            clearJsonArray(udpKeysJson)
            clearJsonArray(sessionKeysJson)
            seqGen.set(0)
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
        val udpKeyText: String
        val sessKeyText: String

        synchronized(lock) {
            dir = captureDir ?: return
            if (!dirty) return
            dirty = false
            udpRawText = udpRawJson.toString(2)
            tcpRawText = tcpRawJson.toString(2)
            udpDecText = udpDecodedJson.toString(2)
            tcpDecText = tcpDecodedJson.toString(2)
            udpKeyText = udpKeysJson.toString(2)
            sessKeyText = sessionKeysJson.toString(2)
        }

        writeAtomicText(File(dir, "Udp_PaCkets.json"), udpRawText)
        writeAtomicText(File(dir, "Tcp_PaCket.json"), tcpRawText)
        writeAtomicText(File(dir, "Udp_DeCoded_DaTa.json"), udpDecText)
        writeAtomicText(File(dir, "Tcp_DeCoded_DaTa.json"), tcpDecText)
        writeAtomicText(File(dir, "UdpxKey.json"), udpKeyText)
        writeAtomicText(File(dir, "session_keys.json"), sessKeyText)
    }

    fun getCaptureFiles(context: Context): List<CaptureFileEntry> {
        init(context)
        flushToDisk()
        val dir = synchronized(lock) { captureDir } ?: return emptyList()
        return synchronized(lock) {
            listOf(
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

    private fun loadArrayInto(file: File, target: JSONArray) {
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                target.put(arr.get(i))
            }
        } catch (_: Exception) {
        }
    }

    private fun ensureFileExists(file: File, arr: JSONArray) {
        if (!file.exists()) {
            writeAtomicText(file, arr.toString(2))
        }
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
        obj.put("seq", pkt.seq)
        obj.put("timestampMs", pkt.timestampMs)
        obj.put("protocol", pkt.protocol.name)
        obj.put("direction", pkt.direction.name)
        obj.put("src", "${pkt.srcIp}:${pkt.srcPort}")
        obj.put("dst", "${pkt.dstIp}:${pkt.dstPort}")
        obj.put("length", pkt.payloadLength)
        obj.put("action_tag", pkt.actionTag)
        if (pkt.actionDetail.isNotBlank()) {
            obj.put("action_detail", pkt.actionDetail)
        }
        pkt.udpHeader?.let { obj.put("cmd", it.cmd) }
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
