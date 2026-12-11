package com.netpulse.monitor.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.netpulse.monitor.crypto.PacketDecoder
import com.netpulse.monitor.model.CaptureEvent
import com.netpulse.monitor.model.LogFileInfo
import com.netpulse.monitor.model.effectiveCategory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

class LogStorage(private val context: Context) {

    companion object {
        const val HTTP_FILE = "Https.json"
        const val TCP_FILE = "Tcp_PaCket.json"
        const val UDP_FILE = "Udp_PaCkets.json"
        const val UDP_DECODED_FILE = "Udp_DeCoded_DaTa.json"
        const val TCP_DECODED_FILE = "Tcp_DeCoded_DaTa.json"
        const val UDP_KEYS_FILE = "UdpxKey.json"
        const val SESSION_KEYS_FILE = "session_keys.json"
        const val PACKET_CATEGORIES_FILE = "Packet_Categories.json"

        private const val MAX_ENTRIES = 450
        private const val MAX_CAT_ENTRIES = 120
        private const val SAVE_INTERVAL_MS = 1400L

        val ALL_FILES = listOf(
            HTTP_FILE,
            UDP_FILE,
            TCP_FILE,
            UDP_DECODED_FILE,
            TCP_DECODED_FILE,
            UDP_KEYS_FILE,
            SESSION_KEYS_FILE,
            PACKET_CATEGORIES_FILE
        )

        private val ARRAY_FILES = setOf(
            HTTP_FILE,
            UDP_FILE,
            TCP_FILE,
            UDP_DECODED_FILE,
            TCP_DECODED_FILE,
            UDP_KEYS_FILE,
            SESSION_KEYS_FILE
        )

        private val CATEGORY_KEYS = listOf("HTTP", "MOVE", "FIRE", "DAMAGE", "ZONE", "EVENTS", "LOBBY", "CTRL")

        private val memLock = Any()
        private val diskLock = Any()
        private val memoryCache = HashMap<String, ArrayDeque<JSONObject>>()
        private val categoryCache = LinkedHashMap<String, ArrayDeque<JSONObject>>().apply {
            CATEGORY_KEYS.forEach { put(it, ArrayDeque(MAX_CAT_ENTRIES + 8)) }
        }
        private val dirtyFiles = HashSet<String>()
        private val lastSaveTimeMs = HashMap<String, Long>()
        @Volatile
        private var initializedDirPath: String? = null
    }

    val logDir: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply {
        if (!exists()) mkdirs()
    }

    init {
        ensureInitialized()
    }

    private fun ensureInitialized() {
        val dirPath = logDir.absolutePath
        if (initializedDirPath == dirPath) return
        synchronized(memLock) {
            if (initializedDirPath == dirPath) return
            ARRAY_FILES.forEach { name ->
                val file = File(logDir, name)
                if (!file.exists()) {
                    runCatching { file.writeText("[]") }
                }
                val deque = ArrayDeque<JSONObject>(MAX_ENTRIES + 8)
                runCatching {
                    val text = if (file.exists()) file.readText() else "[]"
                    val arr = JSONArray(text)
                    val start = (arr.length() - MAX_ENTRIES).coerceAtLeast(0)
                    for (i in start until arr.length()) {
                        val obj = arr.optJSONObject(i)
                        if (obj != null) deque.addLast(obj)
                    }
                }
                memoryCache[name] = deque
            }
            val catFile = File(logDir, PACKET_CATEGORIES_FILE)
            if (!catFile.exists()) {
                runCatching { catFile.writeText(buildCategorySummaryJson(PinManager.ensureLoaded(context)).toString(2)) }
            } else {
                runCatching {
                    val obj = JSONObject(catFile.readText())
                    val catsObj = obj.optJSONObject("categories")
                    if (catsObj != null) {
                        CATEGORY_KEYS.forEach { cat ->
                            val arr = catsObj.optJSONArray(cat)
                            val dq = categoryCache.getOrPut(cat) { ArrayDeque(MAX_CAT_ENTRIES + 8) }
                            dq.clear()
                            if (arr != null) {
                                val start = (arr.length() - MAX_CAT_ENTRIES).coerceAtLeast(0)
                                for (i in start until arr.length()) {
                                    arr.optJSONObject(i)?.let { dq.addLast(it) }
                                }
                            }
                        }
                    }
                }
            }
            initializedDirPath = dirPath
        }
    }

    fun appendEntry(fileName: String, entry: JSONObject) {
        synchronized(memLock) {
            val deque = memoryCache.getOrPut(fileName) { ArrayDeque<JSONObject>(MAX_ENTRIES + 8) }
            deque.addLast(entry)
            while (deque.size > MAX_ENTRIES) {
                deque.removeFirst()
            }
            dirtyFiles.add(fileName)
        }
    }

    fun appendCategoryEvent(event: CaptureEvent) {
        val pins = PinManager.ensureLoaded(context)
        val cat = event.effectiveCategory(pins)
        val item = JSONObject().apply {
            put("seq", event.seq)
            put("timestamp", event.timestamp)
            put("protocol", event.protocol.name)
            put("direction", event.direction.name)
            put("source", event.captureSource)
            put("category", cat)
            event.actionTag?.let { put("tag", it) }
            event.cmdId?.let { put("cmd", it) }
            event.cmdName?.let { put("cmd_name", it) }
            put("endpoint", event.endpoint)
            put("length", event.lengthBytes)
            put("summary", event.summary)
            event.decodedMethod?.let { put("method", it) }
        }
        synchronized(memLock) {
            val dq = categoryCache.getOrPut(cat) { ArrayDeque(MAX_CAT_ENTRIES + 8) }
            dq.addLast(item)
            while (dq.size > MAX_CAT_ENTRIES) {
                dq.removeFirst()
            }
            dirtyFiles.add(PACKET_CATEGORIES_FILE)
        }
    }

    fun rebuildCategoriesFromEvents(events: List<CaptureEvent>) {
        val pins = PinManager.ensureLoaded(context)
        synchronized(memLock) {
            CATEGORY_KEYS.forEach { categoryCache.getOrPut(it) { ArrayDeque(MAX_CAT_ENTRIES + 8) }.clear() }
            for (ev in events.asReversed()) {
                val cat = ev.effectiveCategory(pins)
                val dq = categoryCache.getOrPut(cat) { ArrayDeque(MAX_CAT_ENTRIES + 8) }
                dq.addLast(JSONObject().apply {
                    put("seq", ev.seq)
                    put("timestamp", ev.timestamp)
                    put("protocol", ev.protocol.name)
                    put("direction", ev.direction.name)
                    put("source", ev.captureSource)
                    put("category", cat)
                    ev.actionTag?.let { put("tag", it) }
                    ev.cmdId?.let { put("cmd", it) }
                    ev.cmdName?.let { put("cmd_name", it) }
                    put("endpoint", ev.endpoint)
                    put("length", ev.lengthBytes)
                    put("summary", ev.summary)
                })
                while (dq.size > MAX_CAT_ENTRIES) dq.removeFirst()
            }
            dirtyFiles.add(PACKET_CATEGORIES_FILE)
        }
        flushPending(force = true)
    }

    fun replaceEntries(fileName: String, entries: List<JSONObject>) {
        synchronized(memLock) {
            val deque = memoryCache.getOrPut(fileName) { ArrayDeque<JSONObject>(MAX_ENTRIES + 8) }
            deque.clear()
            for (obj in entries.takeLast(MAX_ENTRIES)) {
                deque.addLast(obj)
            }
            dirtyFiles.add(fileName)
        }
        flushPending(force = true)
    }

    private fun buildCategorySummaryJson(pins: Map<Int, String>): JSONObject {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        val pinnedObj = JSONObject()
        for ((cmd, tag) in pins) {
            pinnedObj.put(cmd.toString(), tag)
        }
        val legendObj = JSONObject()
        for ((cmd, name) in PacketDecoder.UDP_CMD_NAMES) {
            legendObj.put(cmd.toString(), name)
        }
        val countsObj = JSONObject()
        val catsObj = JSONObject()
        CATEGORY_KEYS.forEach { cat ->
            val dq = categoryCache[cat]
            val arr = JSONArray()
            dq?.forEach { arr.put(it) }
            countsObj.put(cat, arr.length())
            catsObj.put(cat, arr)
        }
        return JSONObject().apply {
            put("updated_at", fmt.format(Date()))
            put("pinned_cmds", pinnedObj)
            put("cmd_legend", legendObj)
            put("counts", countsObj)
            put("categories", catsObj)
        }
    }

    fun flushPending(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val snapshots = HashMap<String, List<JSONObject>>()
        var categoryJsonSnapshot: JSONObject? = null
        val pins = PinManager.ensureLoaded(context)
        synchronized(memLock) {
            val iter = dirtyFiles.iterator()
            while (iter.hasNext()) {
                val name = iter.next()
                val last = lastSaveTimeMs[name] ?: 0L
                if (force || (now - last) >= SAVE_INTERVAL_MS) {
                    if (name == PACKET_CATEGORIES_FILE) {
                        categoryJsonSnapshot = buildCategorySummaryJson(pins)
                    } else {
                        val deque = memoryCache[name] ?: continue
                        snapshots[name] = ArrayList<JSONObject>(deque)
                    }
                    lastSaveTimeMs[name] = now
                    iter.remove()
                }
            }
        }
        if (snapshots.isEmpty() && categoryJsonSnapshot == null) return

        synchronized(diskLock) {
            for ((name, list) in snapshots) {
                runCatching {
                    val arr = JSONArray()
                    for (obj in list) arr.put(obj)
                    val file = File(logDir, name)
                    val tmp = File(logDir, "$name.tmp")
                    tmp.writeText(arr.toString())
                    if (file.exists()) file.delete()
                    tmp.renameTo(file)
                }
            }
            categoryJsonSnapshot?.let { catJson ->
                runCatching {
                    val file = File(logDir, PACKET_CATEGORIES_FILE)
                    val tmp = File(logDir, "$PACKET_CATEGORIES_FILE.tmp")
                    tmp.writeText(catJson.toString(2))
                    if (file.exists()) file.delete()
                    tmp.renameTo(file)
                }
            }
        }
    }

    fun flushAll() {
        flushPending(force = true)
    }

    fun readSnapshot(fileName: String): List<JSONObject> {
        return synchronized(memLock) {
            val deque = memoryCache[fileName]
            if (deque != null) ArrayList<JSONObject>(deque) else emptyList<JSONObject>()
        }
    }

    fun readRawJson(fileName: String): String {
        if (fileName == PACKET_CATEGORIES_FILE) {
            val pins = PinManager.ensureLoaded(context)
            return synchronized(memLock) {
                buildCategorySummaryJson(pins).toString(2)
            }
        }
        val snapshot = readSnapshot(fileName)
        if (snapshot.isNotEmpty()) {
            val arr = JSONArray()
            for (obj in snapshot) arr.put(obj)
            return runCatching {
                if (snapshot.size > 80) arr.toString() else arr.toString(2)
            }.getOrDefault("[]")
        }
        synchronized(diskLock) {
            val file = File(logDir, fileName)
            return runCatching {
                if (file.exists()) file.readText() else "[]"
            }.getOrDefault("[]")
        }
    }

    fun clearFile(fileName: String) {
        synchronized(memLock) {
            if (fileName == PACKET_CATEGORIES_FILE) {
                CATEGORY_KEYS.forEach { categoryCache[it]?.clear() }
            } else {
                memoryCache[fileName]?.clear()
            }
            dirtyFiles.remove(fileName)
            lastSaveTimeMs[fileName] = System.currentTimeMillis()
        }
        synchronized(diskLock) {
            runCatching {
                if (fileName == PACKET_CATEGORIES_FILE) {
                    File(logDir, fileName).writeText(buildCategorySummaryJson(PinManager.ensureLoaded(context)).toString(2))
                } else {
                    File(logDir, fileName).writeText("[]")
                }
            }
        }
    }

    fun clearAll() {
        ALL_FILES.forEach { clearFile(it) }
    }

    fun getShareUri(fileName: String): Uri {
        flushPending(force = true)
        val file = File(logDir, fileName)
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    fun exportToDownloads(fileName: String): String {
        flushPending(force = true)
        val raw = readRawJson(fileName)
        val bytes = raw.toByteArray(Charsets.UTF_8)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NetPulseLogs")
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create MediaStore entry")
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            "Downloads/NetPulseLogs/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dlDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "NetPulseLogs"
            ).apply { if (!exists()) mkdirs() }
            val outFile = File(dlDir, fileName)
            outFile.writeBytes(bytes)
            outFile.absolutePath
        }
    }

    fun exportAllToDownloads(): Int {
        var count = 0
        ALL_FILES.forEach { name ->
            runCatching {
                exportToDownloads(name)
                count++
            }
        }
        return count
    }

    fun listFiles(): List<LogFileInfo> {
        flushPending(force = true)
        val counts = synchronized(memLock) {
            ALL_FILES.associateWith { name ->
                if (name == PACKET_CATEGORIES_FILE) {
                    categoryCache.values.sumOf { it.size }
                } else {
                    memoryCache[name]?.size ?: 0
                }
            }
        }
        synchronized(diskLock) {
            return ALL_FILES.map { name ->
                val f = File(logDir, name)
                LogFileInfo(
                    fileName = name,
                    entryCount = counts[name] ?: 0,
                    sizeBytes = if (f.exists()) f.length() else 0L,
                    lastModified = if (f.exists()) f.lastModified() else 0L
                )
            }
        }
    }
}
