package com.nettrace.vpncapture.storage

import android.content.ContentValues
import android.content.Context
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
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object CaptureStore {
    private const val MAX_MEMORY_PACKETS = 5000
    private val seqGen = AtomicLong(0)
    private val lock = Any()
    private val packets = ArrayDeque<DecodedPacket>(MAX_MEMORY_PACKETS)
    private val pendingPcapQueue = ArrayDeque<DecodedPacket>()

    private val tcpRawList = mutableListOf<DecodedPacket>()
    private val tcpDecodedList = mutableListOf<DecodedPacket>()
    private val udpRawList = mutableListOf<DecodedPacket>()
    private val udpDecodedList = mutableListOf<DecodedPacket>()
    private val udpKeysList = mutableListOf<JSONObject>()
    private val sessionKeysList = mutableListOf<JSONObject>()

    private val _packetFeed = MutableStateFlow<List<DecodedPacket>>(emptyList())
    val packetFeed: StateFlow<List<DecodedPacket>> = _packetFeed

    private val _stats = MutableStateFlow(CaptureStats())
    val stats: StateFlow<CaptureStats> = _stats

    private val _activeSessionName = MutableStateFlow<String?>(null)
    val activeSessionName: StateFlow<String?> = _activeSessionName

    val lastError = MutableStateFlow<String?>(null)

    @Volatile
    var isVpnRunning: Boolean = false

    private var appContext: Context? = null
    private var sessionDir: File? = null
    private var pcapOut: BufferedOutputStream? = null
    private var ioScope: CoroutineScope? = null
    private var dirty = false

    data class CaptureStats(
        val tcpCount: Long = 0,
        val udpCount: Long = 0,
        val decodedCount: Long = 0,
        val totalBytes: Long = 0
    )

    data class CaptureFileEntry(
        val label: String,
        val file: File,
        val count: Int
    )

    data class SavedSessionInfo(
        val name: String,
        val dir: File,
        val filesCount: Int,
        val totalBytes: Long,
        val lastModifiedMs: Long
    )

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    fun startSession(context: Context) {
        init(context)
        val ctx = context.applicationContext
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "FreeFire_$stamp"
        val dir = File(File(ctx.filesDir, "captures"), name).apply { mkdirs() }

        synchronized(lock) {
            closePcapLocked()
            sessionDir = dir
            _activeSessionName.value = name
            dirty = true

            val pcapFile = File(dir, "capture.pcap")
            val fos = FileOutputStream(pcapFile)
            val bos = BufferedOutputStream(fos, 32768)
            val globalHeader = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0xA1B2C3D4.toInt())
                .putShort(2)
                .putShort(4)
                .putInt(0)
                .putInt(0)
                .putInt(65535)
                .putInt(101)
                .array()
            bos.write(globalHeader)
            bos.flush()
            pcapOut = bos
        }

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
        synchronized(lock) {
            closePcapLocked()
        }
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
            val exists = udpKeysList.any {
                it.optString("key_hex") == keyHex && it.optString("mask") == mask
            }
            if (!exists) {
                udpKeysList.add(obj)
                dirty = true
            }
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
            val exists = sessionKeysList.any {
                it.optString("key_hex") == keyHex && it.optString("iv_hex") == ivHex
            }
            if (!exists) {
                sessionKeysList.add(obj)
                dirty = true
            }
        }
    }

    fun addPacket(pkt: DecodedPacket) {
        synchronized(lock) {
            if (packets.size >= MAX_MEMORY_PACKETS) {
                packets.removeLast()
            }
            packets.addFirst(pkt)

            if (pkt.protocol == ProtocolType.TCP) {
                tcpRawList.add(pkt)
                if (pkt.decoded) {
                    tcpDecodedList.add(pkt)
                }
            } else {
                udpRawList.add(pkt)
                if (pkt.decoded) {
                    udpDecodedList.add(pkt)
                }
            }
            if (pkt.ipPacket.isNotEmpty()) {
                pendingPcapQueue.addLast(pkt)
            }
            dirty = true

            val prev = _stats.value
            _stats.value = CaptureStats(
                tcpCount = prev.tcpCount + if (pkt.protocol == ProtocolType.TCP) 1 else 0,
                udpCount = prev.udpCount + if (pkt.protocol == ProtocolType.UDP) 1 else 0,
                decodedCount = prev.decodedCount + if (pkt.decoded) 1 else 0,
                totalBytes = prev.totalBytes + pkt.payloadLength
            )
            _packetFeed.value = packets.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            packets.clear()
            tcpRawList.clear()
            tcpDecodedList.clear()
            udpRawList.clear()
            udpDecodedList.clear()
            udpKeysList.clear()
            sessionKeysList.clear()
            pendingPcapQueue.clear()
            seqGen.set(0)
            _stats.value = CaptureStats()
            _packetFeed.value = emptyList()
            dirty = true
        }
    }

    fun flushToDisk() {
        val dir: File
        val pcapBatch: List<DecodedPacket>
        val tcpRawSnap: List<DecodedPacket>
        val tcpDecSnap: List<DecodedPacket>
        val udpRawSnap: List<DecodedPacket>
        val udpDecSnap: List<DecodedPacket>
        val udpKeysSnap: JSONArray
        val sessKeysSnap: JSONArray
        val shouldWriteJson: Boolean

        synchronized(lock) {
            dir = sessionDir ?: return
            pcapBatch = pendingPcapQueue.toList()
            pendingPcapQueue.clear()
            shouldWriteJson = dirty
            dirty = false
            tcpRawSnap = if (shouldWriteJson) tcpRawList.toList() else emptyList()
            tcpDecSnap = if (shouldWriteJson) tcpDecodedList.toList() else emptyList()
            udpRawSnap = if (shouldWriteJson) udpRawList.toList() else emptyList()
            udpDecSnap = if (shouldWriteJson) udpDecodedList.toList() else emptyList()
            udpKeysSnap = JSONArray().apply {
                if (shouldWriteJson) udpKeysList.forEach { put(it) }
            }
            sessKeysSnap = JSONArray().apply {
                if (shouldWriteJson) sessionKeysList.forEach { put(it) }
            }
        }

        if (pcapBatch.isNotEmpty()) {
            synchronized(lock) {
                val bos = pcapOut
                if (bos != null) {
                    for (pkt in pcapBatch) {
                        val raw = pkt.ipPacket
                        val sec = (pkt.timestampMs / 1000L).toInt()
                        val usec = ((pkt.timestampMs % 1000L) * 1000L).toInt()
                        val recHeader = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(sec)
                            .putInt(usec)
                            .putInt(raw.size)
                            .putInt(raw.size)
                            .array()
                        bos.write(recHeader)
                        bos.write(raw)
                    }
                    bos.flush()
                }
            }
        }

        if (shouldWriteJson) {
            writeAtomicJson(File(dir, "Udp_PaCkets.json"), packetsToJsonArray(udpRawSnap, includeDecoded = false))
            writeAtomicJson(File(dir, "Tcp_PaCket.json"), packetsToJsonArray(tcpRawSnap, includeDecoded = false))
            writeAtomicJson(File(dir, "Udp_DeCoded_DaTa.json"), packetsToJsonArray(udpDecSnap, includeDecoded = true))
            writeAtomicJson(File(dir, "Tcp_DeCoded_DaTa.json"), packetsToJsonArray(tcpDecSnap, includeDecoded = true))
            writeAtomicJson(File(dir, "UdpxKey.json"), udpKeysSnap)
            writeAtomicJson(File(dir, "session_keys.json"), sessKeysSnap)
        }
    }

    fun getSessionFileEntries(dir: File): List<CaptureFileEntry> {
        val defs = listOf(
            "UDP Raw (Udp_PaCkets.json)" to "Udp_PaCkets.json",
            "TCP Raw (Tcp_PaCket.json)" to "Tcp_PaCket.json",
            "UDP Decoded (Udp_DeCoded_DaTa.json)" to "Udp_DeCoded_DaTa.json",
            "TCP Decoded (Tcp_DeCoded_DaTa.json)" to "Tcp_DeCoded_DaTa.json",
            "UDP Keys (UdpxKey.json)" to "UdpxKey.json",
            "Session Keys (session_keys.json)" to "session_keys.json",
            "Wireshark PCAP (capture.pcap)" to "capture.pcap"
        )
        return defs.mapNotNull { (label, fileName) ->
            val f = File(dir, fileName)
            if (f.exists()) {
                CaptureFileEntry(label = label, file = f, count = 0)
            } else {
                null
            }
        }
    }

    fun listSavedSessions(context: Context): List<SavedSessionInfo> {
        val root = File(context.filesDir, "captures")
        if (!root.exists()) return emptyList()
        return (root.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .map { dir ->
                val files = dir.listFiles()?.filter { it.isFile } ?: emptyList()
                SavedSessionInfo(
                    name = dir.name,
                    dir = dir,
                    filesCount = files.size,
                    totalBytes = files.sumOf { it.length() },
                    lastModifiedMs = dir.lastModified()
                )
            }
            .sortedByDescending { it.lastModifiedMs }
    }

    fun saveSingleFileToDownloads(context: Context, sessionName: String, file: File): String? {
        flushToDisk()
        if (!file.exists()) return null
        val subFolder = "NetTraceVPN/$sessionName"
        val mime = if (file.name.endsWith(".pcap")) "application/vnd.tcpdump.pcap" else "application/json"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subFolder")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { inp -> inp.copyTo(out) }
            }
            "${Environment.DIRECTORY_DOWNLOADS}/$subFolder/${file.name}"
        } else {
            @Suppress("DEPRECATION")
            val dlDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                subFolder
            ).apply { mkdirs() }
            val dest = File(dlDir, file.name)
            file.copyTo(dest, overwrite = true)
            dest.absolutePath
        }
    }

    fun saveSessionToDownloads(context: Context, session: SavedSessionInfo? = null): List<String> {
        flushToDisk()
        val sourceDir = session?.dir ?: synchronized(lock) { sessionDir }
            ?: return emptyList()
        val files = sourceDir.listFiles()?.filter { it.isFile && it.length() > 0 } ?: return emptyList()
        val savedNames = mutableListOf<String>()
        for (file in files) {
            saveSingleFileToDownloads(context, sourceDir.name, file)?.let { savedNames.add(it) }
        }
        return savedNames
    }

    fun exportPcap(context: Context): File {
        flushToDisk()
        synchronized(lock) {
            val activeFile = sessionDir?.let { File(it, "capture.pcap") }
            if (activeFile != null && activeFile.exists() && activeFile.length() > 24) {
                val copyDir = File(context.cacheDir, "exports").apply { mkdirs() }
                val dest = File(copyDir, "${sessionDir?.name ?: "nettrace"}.pcap")
                activeFile.copyTo(dest, overwrite = true)
                return dest
            }
        }

        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "nettrace_${System.currentTimeMillis()}.pcap")
        val snapshot = synchronized(lock) { packets.reversed() }

        FileOutputStream(file).use { fos ->
            val globalHeader = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0xA1B2C3D4.toInt())
                .putShort(2)
                .putShort(4)
                .putInt(0)
                .putInt(0)
                .putInt(65535)
                .putInt(101)
                .array()
            fos.write(globalHeader)

            for (pkt in snapshot) {
                val raw = pkt.ipPacket
                if (raw.isEmpty()) continue
                val sec = (pkt.timestampMs / 1000L).toInt()
                val usec = ((pkt.timestampMs % 1000L) * 1000L).toInt()
                val recHeader = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(sec)
                    .putInt(usec)
                    .putInt(raw.size)
                    .putInt(raw.size)
                    .array()
                fos.write(recHeader)
                fos.write(raw)
            }
        }
        return file
    }

    fun exportJson(context: Context): File {
        flushToDisk()
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "nettrace_decoded_${System.currentTimeMillis()}.json")
        val snapshot = synchronized(lock) { packets.reversed() }
        file.writeText(packetsToJsonArray(snapshot, includeDecoded = true).toString(2))
        return file
    }

    private fun closePcapLocked() {
        try {
            pcapOut?.flush()
            pcapOut?.close()
        } catch (_: Exception) {
        }
        pcapOut = null
    }

    private fun writeAtomicJson(target: File, arr: JSONArray) {
        try {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(arr.toString(2))
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun packetsToJsonArray(list: List<DecodedPacket>, includeDecoded: Boolean): JSONArray {
        val arr = JSONArray()
        for (pkt in list) {
            val obj = JSONObject()
            obj.put("seq", pkt.seq)
            obj.put("timestampMs", pkt.timestampMs)
            obj.put("protocol", pkt.protocol.name)
            obj.put("direction", pkt.direction.name)
            obj.put("src", "${pkt.srcIp}:${pkt.srcPort}")
            obj.put("dst", "${pkt.dstIp}:${pkt.dstPort}")
            obj.put("length", pkt.payloadLength)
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
            arr.put(obj)
        }
        return arr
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
