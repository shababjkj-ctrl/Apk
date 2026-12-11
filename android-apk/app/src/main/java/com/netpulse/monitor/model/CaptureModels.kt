package com.netpulse.monitor.model

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ProtocolType {
    HTTP, TCP, UDP, KEY
}

enum class Direction {
    C2S, S2C, REQ, RESP, INFO
}

enum class PacketFilterTab(val label: String) {
    ALL("All"),
    HTTP("HTTP"),
    MOVE("Move"),
    FIRE("Fire"),
    DAMAGE("Damage"),
    ZONE("Zone"),
    EVENTS("Events"),
    LOBBY("Lobby"),
    CTRL("Ctrl"),
    UDP("UDP"),
    TCP("TCP"),
    DECODED("Decoded")
}

data class ProtobufField(
    val fieldNumber: Int,
    val wireType: String,
    val value: String,
    val nested: List<ProtobufField> = emptyList()
)

data class CaptureEvent(
    val id: Long,
    val seq: Int,
    val timestamp: String,
    val protocol: ProtocolType,
    val direction: Direction,
    val endpoint: String,
    val summary: String,
    val lengthBytes: Int,
    val statusCode: Int? = null,
    val durationMs: Long? = null,
    val hexPreview: String = "",
    val wireHex: String = "",
    val decryptedHex: String = "",
    val asciiPreview: String = "",
    val decodedMethod: String? = null,
    val cmdId: Int? = null,
    val cmdName: String? = null,
    val actionCategory: String = "CTRL",
    val actionTag: String? = null,
    val captureSource: String = "PROXY",
    val crc7Ok: Boolean? = null,
    val protobufTree: List<ProtobufField> = emptyList(),
    val rawJson: String = ""
)

fun CaptureEvent.matchesFilterTab(tab: PacketFilterTab, pinnedCmds: Map<Int, String>): Boolean {
    val effectiveCat = effectiveCategory(pinnedCmds)
    return when (tab) {
        PacketFilterTab.ALL -> true
        PacketFilterTab.HTTP -> protocol == ProtocolType.HTTP || effectiveCat == "HTTP"
        PacketFilterTab.MOVE -> effectiveCat == "MOVE"
        PacketFilterTab.FIRE -> effectiveCat == "FIRE"
        PacketFilterTab.DAMAGE -> effectiveCat == "DAMAGE"
        PacketFilterTab.ZONE -> effectiveCat == "ZONE"
        PacketFilterTab.EVENTS -> effectiveCat == "EVENTS"
        PacketFilterTab.LOBBY -> effectiveCat == "LOBBY"
        PacketFilterTab.CTRL -> effectiveCat == "CTRL"
        PacketFilterTab.UDP -> protocol == ProtocolType.UDP
        PacketFilterTab.TCP -> protocol == ProtocolType.TCP
        PacketFilterTab.DECODED -> protobufTree.isNotEmpty() || decryptedHex.isNotBlank() ||
            (!decodedMethod.isNullOrBlank() && decodedMethod != "TLS_HTTPS" && decodedMethod != "DNS")
    }
}

fun CaptureEvent.effectiveCategory(pinnedCmds: Map<Int, String>): String {
    if (protocol == ProtocolType.HTTP) return "HTTP"
    val pin = cmdId?.let { pinnedCmds[it] }
    if (!pin.isNullOrBlank()) {
        return when (pin.uppercase()) {
            "MOVE" -> "MOVE"
            "FIRE" -> "FIRE"
            "DAMAGE" -> "DAMAGE"
            "SAFEZONE", "ZONE" -> "ZONE"
            "LOOT", "EMOTE", "EVENTS" -> "EVENTS"
            "LOBBY" -> "LOBBY"
            "CTRL" -> "CTRL"
            else -> "EVENTS"
        }
    }
    return if (actionCategory == "DAMAGE") "EVENTS" else actionCategory
}

data class CaptureStats(
    val isCapturing: Boolean = false,
    val isVpnActive: Boolean = false,
    val vpnStartTimeMs: Long = 0L,
    val targetAppsActive: String = "",
    val vpnAutoStopOnExit: Boolean = false,
    val usageAccessGranted: Boolean = false,
    val isPaused: Boolean = false,
    val captureHttp: Boolean = true,
    val captureTcp: Boolean = true,
    val captureUdp: Boolean = true,
    val captureStartTimeMs: Long = 0L,
    val totalBytes: Long = 0L,
    val overlayVisible: Boolean = false,
    val edgeHotspotVisible: Boolean = false,
    val httpCount: Int = 0,
    val tcpCount: Int = 0,
    val tcpDecodedCount: Int = 0,
    val udpCount: Int = 0,
    val udpDecodedCount: Int = 0,
    val tlsHttpsCount: Int = 0,
    val keysCount: Int = 0,
    val activeOnlineTarget: String = "Standby",
    val activeChatTarget: String = "Standby",
    val activeMatchTarget: String = "Standby",
    val activeUdpKeyHex: String? = null,
    val activeUdpMask: String? = null,
    val activeSessionKeyHex: String? = null,
    val lastTlsSni: String? = null,
    val customOverlayIconPath: String? = null,
    val overlayCircleShape: Boolean = true,
    val logDirectoryPath: String = ""
)

data class LogFileInfo(
    val fileName: String,
    val entryCount: Int,
    val sizeBytes: Long,
    val lastModified: Long
)

data class UdpCmdStat(
    val cmdId: Int,
    val cmdName: String,
    val direction: Direction,
    val category: String,
    val tag: String,
    val count: Int,
    val lastLen: Int,
    val lastSeenMs: Long
)

object CaptureBus {
    private const val MAX_RECENT_LOGS = 1500
    private const val MAX_TRACKED_CMDS = 256

    private val _stats = MutableStateFlow(CaptureStats())
    val stats = _stats.asStateFlow()

    private val _events = MutableSharedFlow<CaptureEvent>(replay = 120, extraBufferCapacity = 256)
    val events = _events.asSharedFlow()

    private val _recentLogs = MutableStateFlow<List<CaptureEvent>>(emptyList())
    val recentLogs = _recentLogs.asStateFlow()

    private val _cmdStats = MutableStateFlow<Map<Int, UdpCmdStat>>(emptyMap())
    val cmdStats = _cmdStats.asStateFlow()

    private val _cmdBaseline = MutableStateFlow<Map<Int, Int>?>(null)
    val cmdBaseline = _cmdBaseline.asStateFlow()

    private val logLock = Any()
    private val logBuffer = java.util.ArrayDeque<CaptureEvent>(MAX_RECENT_LOGS + 32)
    private val cmdStatMap = LinkedHashMap<Int, UdpCmdStat>()
    @Volatile private var lastEmitUiMs = 0L

    fun updateStats(transform: (CaptureStats) -> CaptureStats) {
        _stats.value = transform(_stats.value)
    }

    private fun trimBufferLocked() {
        while (logBuffer.size > MAX_RECENT_LOGS) {
            val it = logBuffer.descendingIterator()
            var removed = false
            var scanned = 0
            while (it.hasNext() && scanned < 240) {
                val cand = it.next()
                scanned++
                if (cand.protocol == ProtocolType.UDP && (cand.actionCategory == "MOVE" || cand.actionCategory == "CTRL")) {
                    it.remove()
                    removed = true
                    break
                }
            }
            if (!removed) {
                logBuffer.removeLast()
            }
        }
    }

    private fun recordCmdStatLocked(event: CaptureEvent) {
        if (event.protocol != ProtocolType.UDP) return
        val cmd = event.cmdId ?: return
        val prev = cmdStatMap[cmd]
        cmdStatMap[cmd] = UdpCmdStat(
            cmdId = cmd,
            cmdName = event.cmdName ?: prev?.cmdName ?: "cmd_$cmd",
            direction = event.direction,
            category = event.actionCategory,
            tag = event.actionTag ?: event.actionCategory,
            count = (prev?.count ?: 0) + 1,
            lastLen = event.lengthBytes,
            lastSeenMs = System.currentTimeMillis()
        )
        if (cmdStatMap.size > MAX_TRACKED_CMDS) {
            val oldestKey = cmdStatMap.entries.minByOrNull { it.value.lastSeenMs }?.key
            if (oldestKey != null) cmdStatMap.remove(oldestKey)
        }
    }

    fun markCmdBaseline() {
        synchronized(logLock) {
            _cmdBaseline.value = cmdStatMap.mapValues { it.value.count }
        }
    }

    fun clearCmdBaseline() {
        _cmdBaseline.value = null
    }

    fun emitEvent(event: CaptureEvent) {
        if (_stats.value.isPaused) return
        _events.tryEmit(event)
        synchronized(logLock) {
            logBuffer.addFirst(event)
            recordCmdStatLocked(event)
            trimBufferLocked()
            val now = System.currentTimeMillis()
            if (now - lastEmitUiMs >= 160L || _recentLogs.value.size < 25) {
                lastEmitUiMs = now
                _recentLogs.value = logBuffer.toList()
                _cmdStats.value = HashMap(cmdStatMap)
            }
        }
    }

    fun emitEventsBatch(events: List<CaptureEvent>) {
        if (events.isEmpty() || _stats.value.isPaused) return
        synchronized(logLock) {
            for (ev in events) {
                _events.tryEmit(ev)
                logBuffer.addFirst(ev)
                recordCmdStatLocked(ev)
            }
            trimBufferLocked()
            val now = System.currentTimeMillis()
            if (now - lastEmitUiMs >= 160L || _recentLogs.value.size < 25) {
                lastEmitUiMs = now
                _recentLogs.value = logBuffer.toList()
                _cmdStats.value = HashMap(cmdStatMap)
            }
        }
    }

    fun updateRecentLogs(transform: (List<CaptureEvent>) -> List<CaptureEvent>) {
        synchronized(logLock) {
            val updated = transform(logBuffer.toList())
            logBuffer.clear()
            for (ev in updated.take(MAX_RECENT_LOGS)) {
                logBuffer.addLast(ev)
            }
            lastEmitUiMs = System.currentTimeMillis()
            _recentLogs.value = logBuffer.toList()
            _cmdStats.value = HashMap(cmdStatMap)
        }
    }

    fun clearLogs() {
        synchronized(logLock) {
            logBuffer.clear()
            cmdStatMap.clear()
            lastEmitUiMs = 0L
            _recentLogs.value = emptyList()
            _cmdStats.value = emptyMap()
            _cmdBaseline.value = null
        }
    }
}
