package com.packetshield.vpncapture.storage

import android.content.Context
import com.packetshield.vpncapture.decoder.Classification
import com.packetshield.vpncapture.decoder.ProtocolDecoder
import com.packetshield.vpncapture.decoder.TcpDecoded
import com.packetshield.vpncapture.decoder.UdpDecoded
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileReader
import java.io.FileWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class HttpCaptureRecord(
    val method: String,
    val url: String,
    val pathOnly: String,
    val status: Int,
    val reqHex: String,
    val respHex: String,
    val reqDecoded: JSONObject?,
    val respDecoded: JSONObject?,
    val classification: Classification
)

data class LivePacketRow(
    val seq: Int,
    val proto: String,
    val direction: String,
    val endpoint: String,
    val length: Int,
    val category: String,
    val actionTag: String,
    val role: String,
    val timestampMs: Long,
    val cmdId: Int? = null
)

class CaptureLogger private constructor(context: Context) {
    companion object {
        @Volatile private var instance: CaptureLogger? = null
        fun get(ctx: Context): CaptureLogger =
            instance ?: synchronized(this) { instance ?: CaptureLogger(ctx.applicationContext).also { instance = it } }
    }

    private val appCtx = context.applicationContext
    private val baseDir = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, "captures").apply { mkdirs() }
    private val tsFmt = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
    private val isoFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", java.util.Locale.US)

    val sessionName = "session_${tsFmt.format(java.util.Date())}"
    val captureDir = File(baseDir, sessionName).apply { mkdirs() }

    private val feedLock = Any()
    private val feedDeque = ArrayDeque<LivePacketRow>(220)

    private val writers = ConcurrentHashMap<String, BufferedWriter>()
    private val ioLock = Any()
    private var writesSinceFlush = 0
    @Volatile private var lastNotifyMs = 0L

    private val analyzerExec = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        LinkedBlockingQueue<Runnable>(1024),
        { r -> Thread(r, "PacketAnalyzer").apply { priority = Thread.MIN_PRIORITY } },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    private val diskExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "CaptureDisk").apply { priority = Thread.MIN_PRIORITY }
    }

    private val sessionKeysList = mutableListOf<JSONObject>()
    private val udpKeysList = mutableListOf<JSONObject>()
    private val bookmarksList = mutableListOf<JSONObject>()
    private val categoryCounts = ConcurrentHashMap<String, Int>()

    val httpCount = AtomicInteger(0)
    val tcpCount = AtomicInteger(0)
    val udpCount = AtomicInteger(0)
    val udpDecodedCount = AtomicInteger(0)
    val udpRawCount = AtomicInteger(0)
    @Volatile var onUpdate: (() -> Unit)? = null

    init {
        loadCustomLabels()
        ProtocolDecoder.onSessionKeysFound = { k, v, src -> logSessionKey(k, v, src) }
        ProtocolDecoder.onUdpKeyFound = { k, mask, srv, mid -> logUdpKey(k, mask, srv, mid) }
    }

    fun submitAnalyze(task: () -> Unit) {
        try {
            analyzerExec.execute(task)
        } catch (_: Exception) {}
    }

    fun feedSnapshot(): List<LivePacketRow> = synchronized(feedLock) { feedDeque.toList() }

    private fun nowIso(): String = synchronized(isoFmt) { isoFmt.format(java.util.Date()) }

    private fun appendJsonlAsync(file: String, line: String) {
        diskExec.execute {
            synchronized(ioLock) {
                try {
                    val bw = writers.getOrPut(file) {
                        BufferedWriter(FileWriter(File(captureDir, file), true), 16384)
                    }
                    bw.write(line)
                    bw.newLine()
                    writesSinceFlush++
                    if (writesSinceFlush >= 25) {
                        writesSinceFlush = 0
                        writers.values.forEach { it.flush() }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun incCategory(cat: String) {
        categoryCounts[cat] = (categoryCounts[cat] ?: 0) + 1
    }

    private fun loadCustomLabels() {
        val f = File(baseDir, "custom_labels.json")
        if (!f.exists()) return
        try {
            val obj = JSONObject(f.readText())
            for (key in obj.keys()) {
                val cmd = key.toIntOrNull() ?: continue
                val v = obj.optJSONObject(key) ?: continue
                val tag = v.optString("tag", "CUSTOM").uppercase()
                val cat = v.optString("category", tag).uppercase()
                val role = v.optString("role", "Pinned by user ($tag)")
                ProtocolDecoder.customUdpLabels[cmd] = Classification(cat, tag, role, "user_pinned")
            }
        } catch (_: Exception) {}
    }

    fun pinUdpCmd(cmd: Int, tag: String, note: String = "") {
        val tagU = tag.trim().uppercase()
        val role = note.trim().ifEmpty { "Pinned by user ($tagU)" }
        ProtocolDecoder.customUdpLabels[cmd] = Classification(tagU, tagU, role, "user_pinned")
        val out = JSONObject()
        for ((k, v) in ProtocolDecoder.customUdpLabels) {
            out.put(k.toString(), JSONObject().put("category", v.category).put("tag", v.actionTag).put("role", v.packetRole))
        }
        diskExec.execute {
            synchronized(ioLock) {
                try {
                    File(baseDir, "custom_labels.json").writeText(out.toString(2))
                    File(captureDir, "custom_labels.json").writeText(out.toString(2))
                } catch (_: Exception) {}
            }
        }
    }

    private fun logSessionKey(k: ByteArray, v: ByteArray, src: String) {
        val entry = JSONObject()
            .put("timestamp", nowIso())
            .put("source", src)
            .put("key_hex", ProtocolDecoder.toHex(k).uppercase())
            .put("iv_hex", ProtocolDecoder.toHex(v).uppercase())
        synchronized(sessionKeysList) { sessionKeysList.add(entry) }
        appendJsonlAsync("session_keys.jsonl", entry.toString())
        diskExec.execute {
            synchronized(ioLock) {
                try {
                    val arr = synchronized(sessionKeysList) { JSONArray(sessionKeysList) }
                    File(captureDir, "session_keys.json").writeText(arr.toString(2))
                } catch (_: Exception) {}
            }
        }
    }

    private fun logUdpKey(k: ByteArray, mask: String, server: String, matchId: Long?) {
        val entry = JSONObject()
            .put("timestamp", nowIso())
            .put("server", server)
            .put("key_hex", ProtocolDecoder.toHex(k).uppercase())
            .put("mask", mask)
            .put("match_id", matchId)
        synchronized(udpKeysList) { udpKeysList.add(entry) }
        appendJsonlAsync("UdpxKey.jsonl", entry.toString())
        diskExec.execute {
            synchronized(ioLock) {
                try {
                    val arr = synchronized(udpKeysList) { JSONArray(udpKeysList) }
                    File(captureDir, "UdpxKey.json").writeText(arr.toString(2))
                } catch (_: Exception) {}
            }
        }
    }

    fun logHttp(r: HttpCaptureRecord) {
        val seq = httpCount.incrementAndGet()
        val byteLen = maxOf(r.reqHex.length, r.respHex.length) / 2
        incCategory(r.classification.category)
        addRow(LivePacketRow(seq, "HTTP", r.method, r.pathOnly, byteLen, r.classification.category, r.classification.actionTag, r.classification.packetRole, System.currentTimeMillis()))
        val obj = JSONObject()
            .put("seq", seq)
            .put("type", "http")
            .put("timestamp", nowIso())
            .put("category", r.classification.category)
            .put("action_tag", r.classification.actionTag)
            .put("packet_role", r.classification.packetRole)
            .put("label_source", r.classification.labelSource)
            .put("request", JSONObject().put("method", r.method).put("url", r.url).put("path_only", r.pathOnly).put("body_hex", r.reqHex).put("decoded", r.reqDecoded))
            .put("response", JSONObject().put("status", r.status).put("body_hex", r.respHex).put("decoded", r.respDecoded))
        appendJsonlAsync("Https.jsonl", obj.toString())
    }

    fun logTlsSni(dstIp: String, dstPort: Int, sni: String) {
        val seq = httpCount.incrementAndGet()
        incCategory("HTTPS_SNI")
        addRow(LivePacketRow(seq, "HTTP", "TLS", "$sni ($dstIp:$dstPort)", 0, "HTTPS_SNI", "TLS_HANDSHAKE", "Encrypted HTTPS tunnel to $sni", System.currentTimeMillis()))
        val obj = JSONObject()
            .put("seq", seq)
            .put("type", "https_sni")
            .put("timestamp", nowIso())
            .put("category", "HTTPS_SNI")
            .put("action_tag", "TLS_HANDSHAKE")
            .put("packet_role", "Encrypted HTTPS tunnel to $sni")
            .put("sni", sni)
            .put("endpoint", "$dstIp:$dstPort")
        appendJsonlAsync("Https.jsonl", obj.toString())
    }

    fun logTcp(ch: String, dir: String, ip: String, port: Int, frame: ByteArray, dec: TcpDecoded, cls: Classification) {
        val seq = tcpCount.incrementAndGet()
        incCategory(cls.category)
        addRow(LivePacketRow(seq, "TCP", dir, "$ip:$port", frame.size, cls.category, cls.actionTag, cls.packetRole, System.currentTimeMillis()))
        val obj = JSONObject()
            .put("seq", seq)
            .put("timestamp", nowIso())
            .put("channel", ch)
            .put("direction", dir)
            .put("length", frame.size)
            .put("category", cls.category)
            .put("action_tag", cls.actionTag)
            .put("packet_role", cls.packetRole)
            .put("label_source", cls.labelSource)
            .put("packet_hex", ProtocolDecoder.toHex(frame))
            .put("decode", dec.decode)
            .put("plain_hex", dec.plainHex)
            .put("meta", dec.meta)
            .put("protobuf_flat", dec.protobufFlat)
            .put("protobuf_tree", dec.protobufTree)
        appendJsonlAsync("Tcp_PaCket.jsonl", obj.toString())
    }

    fun logUdp(dir: String, sip: String, sp: Int, dip: String, dp: Int, data: ByteArray, dec: UdpDecoded, cls: Classification) {
        val seq = udpCount.incrementAndGet()
        incCategory(cls.category)
        addRow(LivePacketRow(seq, "UDP", dir, "$dip:$dp", data.size, cls.category, cls.actionTag, cls.packetRole, System.currentTimeMillis(), dec.cmd))
        val hex = ProtocolDecoder.toHex(data)
        if (com.packetshield.vpncapture.CaptureConfig.SAVE_RAW_UDP) {
            udpRawCount.incrementAndGet()
            val rawObj = JSONObject().put("seq", seq).put("timestamp", nowIso()).put("channel", "udp").put("direction", dir).put("from", "$sip:$sp").put("to", "$dip:$dp").put("length", data.size).put("packet_hex", hex)
            appendJsonlAsync("Udp_PaCkets.jsonl", rawObj.toString())
        }
        if (dec.decoded) {
            udpDecodedCount.incrementAndGet()
            val decObj = JSONObject()
                .put("seq", seq).put("timestamp", nowIso()).put("direction", dir).put("from", "$sip:$sp").put("to", "$dip:$dp").put("length", data.size)
                .put("category", cls.category).put("action_tag", cls.actionTag).put("packet_role", cls.packetRole).put("label_source", cls.labelSource)
                .put("packet_hex", hex)
                .put("decoded", JSONObject().put("cmd", dec.cmd).put("cmd_name", dec.cmdName).put("type", dec.type).put("layout", dec.layout).put("encrypted", dec.encrypted).put("crc7_ok", dec.crc7Ok).put("plain_hex", dec.plainHex).put("protobuf", dec.protobufTree))
            appendJsonlAsync("Udp_DeCoded_DaTa.jsonl", decObj.toString())
        }
    }

    fun findBurstCandidates(label: String): List<Pair<String, Int>> {
        val now = System.currentTimeMillis()
        val recent = mutableMapOf<String, Int>()
        val base = mutableMapOf<String, Int>()
        for (row in feedSnapshot()) {
            val age = now - row.timestampMs
            if (age > 12000 || row.actionTag in setOf("ACK", "PING", "KEEPALIVE", "MOVE_SYNC", "SYNC_TICK")) continue
            val key = "${row.proto} ${row.direction} ${row.cmdId?.let { "cmd=$it" } ?: row.endpoint}"
            if (age <= 2500) recent[key] = (recent[key] ?: 0) + 1 else base[key] = (base[key] ?: 0) + 1
        }
        val ranked = recent.entries.sortedByDescending { it.value - (base[it.key] ?: 0) / 4 }.take(6).map { it.key to it.value }
        val bm = JSONObject().put("timestamp", nowIso()).put("label", label.uppercase()).put("top_candidates", JSONArray().apply {
            ranked.forEach { put(JSONObject().put("key", it.first).put("count_last_2_5s", it.second)) }
        })
        synchronized(bookmarksList) { bookmarksList.add(bm) }
        appendJsonlAsync("Bookmarks.jsonl", bm.toString())
        diskExec.execute {
            synchronized(ioLock) {
                try {
                    val arr = synchronized(bookmarksList) { JSONArray(bookmarksList) }
                    File(captureDir, "Bookmarks.json").writeText(arr.toString(2))
                } catch (_: Exception) {}
            }
        }
        return ranked
    }

    private fun streamJsonlToArray(jsonlName: String, jsonName: String) {
        val src = File(captureDir, jsonlName)
        val dst = File(captureDir, jsonName)
        if (!src.exists()) {
            dst.writeText("[]")
            return
        }
        BufferedWriter(FileWriter(dst), 16384).use { out ->
            out.write("[")
            var first = true
            BufferedReader(FileReader(src), 16384).use { br ->
                var line = br.readLine()
                while (line != null) {
                    val t = line.trim()
                    if (t.isNotEmpty()) {
                        if (!first) out.write(",\n")
                        out.write(t)
                        first = false
                    }
                    line = br.readLine()
                }
            }
            out.write("]")
        }
    }

    fun flushSummary() {
        val fut = diskExec.submit {
            synchronized(ioLock) {
                try {
                    writers.values.forEach { try { it.flush() } catch (_: Exception) {} }
                    streamJsonlToArray("Https.jsonl", "Https.json")
                    streamJsonlToArray("Tcp_PaCket.jsonl", "Tcp_PaCket.json")
                    if (udpRawCount.get() > 0) streamJsonlToArray("Udp_PaCkets.jsonl", "Udp_PaCkets.json")
                    streamJsonlToArray("Udp_DeCoded_DaTa.jsonl", "Udp_DeCoded_DaTa.json")
                    File(captureDir, "session_keys.json").writeText(synchronized(sessionKeysList) { JSONArray(sessionKeysList) }.toString(2))
                    File(captureDir, "UdpxKey.json").writeText(synchronized(udpKeysList) { JSONArray(udpKeysList) }.toString(2))
                    File(captureDir, "Bookmarks.json").writeText(synchronized(bookmarksList) { JSONArray(bookmarksList) }.toString(2))
                    val cats = JSONObject().put("generated_at", nowIso()).put("totals_by_category", JSONObject(categoryCounts as Map<*, *>))
                    File(captureDir, "Packet_Categories.json").writeText(cats.toString(2))
                    val doc = JSONObject()
                        .put("output_dir", captureDir.absolutePath)
                        .put("totals", JSONObject().put("http", httpCount.get()).put("tcp_frames", tcpCount.get()).put("udp_decoded", udpDecodedCount.get()).put("udp_raw", udpRawCount.get()).put("bookmarks", bookmarksList.size))
                        .put("totals_by_category", JSONObject(categoryCounts as Map<*, *>))
                    File(captureDir, "Capture_Summary.json").writeText(doc.toString(2))
                } catch (_: Exception) {}
            }
        }
        try { fut.get(4, TimeUnit.SECONDS) } catch (_: Exception) {}
    }

    fun createExportZip(): File {
        flushSummary()
        val zipFile = File(baseDir, "$sessionName.zip")
        synchronized(ioLock) {
            java.util.zip.ZipOutputStream(zipFile.outputStream().buffered()).use { zos ->
                captureDir.listFiles()?.forEach { f ->
                    if (f.isFile) {
                        zos.putNextEntry(java.util.zip.ZipEntry(f.name))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        }
        return zipFile
    }

    private fun addRow(row: LivePacketRow) {
        synchronized(feedLock) {
            feedDeque.addLast(row)
            if (feedDeque.size > 200) feedDeque.removeFirst()
        }
        val now = System.currentTimeMillis()
        if (now - lastNotifyMs >= 250L) {
            lastNotifyMs = now
            onUpdate?.invoke()
        }
    }
}
