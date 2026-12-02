package com.netpulse.monitor.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.netpulse.monitor.model.LogFileInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.ArrayDeque

class LogStorage(private val context: Context) {

    companion object {
        const val HTTP_FILE = "Https.json"
        const val TCP_FILE = "Tcp_PaCket.json"
        const val UDP_FILE = "Udp_PaCkets.json"
        const val UDP_DECODED_FILE = "Udp_DeCoded_DaTa.json"
        const val UDP_KEYS_FILE = "UdpxKey.json"
        const val SESSION_KEYS_FILE = "session_keys.json"

        private const val MAX_ENTRIES = 400
        private const val SAVE_INTERVAL_MS = 1500L

        val ALL_FILES = listOf(
            HTTP_FILE,
            TCP_FILE,
            UDP_FILE,
            UDP_DECODED_FILE,
            UDP_KEYS_FILE,
            SESSION_KEYS_FILE
        )

        private val memLock = Any()
        private val diskLock = Any()
        private val memoryCache = HashMap<String, ArrayDeque<JSONObject>>()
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
            ALL_FILES.forEach { name ->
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

    fun flushPending(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val snapshots = HashMap<String, List<JSONObject>>()
        synchronized(memLock) {
            val iter = dirtyFiles.iterator()
            while (iter.hasNext()) {
                val name = iter.next()
                val last = lastSaveTimeMs[name] ?: 0L
                if (force || (now - last) >= SAVE_INTERVAL_MS) {
                    val deque = memoryCache[name] ?: continue
                    snapshots[name] = ArrayList<JSONObject>(deque)
                    lastSaveTimeMs[name] = now
                    iter.remove()
                }
            }
        }
        if (snapshots.isEmpty()) return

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
            memoryCache[fileName]?.clear()
            dirtyFiles.remove(fileName)
            lastSaveTimeMs[fileName] = System.currentTimeMillis()
        }
        synchronized(diskLock) {
            runCatching { File(logDir, fileName).writeText("[]") }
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

    /**
     * Exports a JSON log file directly to the public Downloads/NetPulseLogs folder
     * so users can easily open it in any Android File Manager without root/restricted folder issues.
     */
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
            ALL_FILES.associateWith { name -> memoryCache[name]?.size ?: 0 }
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
