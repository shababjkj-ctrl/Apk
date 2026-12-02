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
    val asciiPreview: String = "",
    val decodedMethod: String? = null,
    val cmdName: String? = null,
    val crc7Ok: Boolean? = null,
    val protobufTree: List<ProtobufField> = emptyList(),
    val rawJson: String = ""
)

data class CaptureStats(
    val isCapturing: Boolean = false,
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
    val udpCount: Int = 0,
    val udpDecodedCount: Int = 0,
    val keysCount: Int = 0,
    val activeOnlineTarget: String = "Standby",
    val activeChatTarget: String = "Standby",
    val activeMatchTarget: String = "Standby",
    val activeUdpKeyHex: String? = null,
    val activeUdpMask: String? = null,
    val activeSessionKeyHex: String? = null,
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

object CaptureBus {
    private val _stats = MutableStateFlow(CaptureStats())
    val stats = _stats.asStateFlow()

    private val _events = MutableSharedFlow<CaptureEvent>(replay = 120, extraBufferCapacity = 256)
    val events = _events.asSharedFlow()

    private val _recentLogs = MutableStateFlow<List<CaptureEvent>>(emptyList())
    val recentLogs = _recentLogs.asStateFlow()

    private val logLock = Any()
    private val logBuffer = java.util.ArrayDeque<CaptureEvent>(260)
    @Volatile private var lastEmitUiMs = 0L

    fun updateStats(transform: (CaptureStats) -> CaptureStats) {
        _stats.value = transform(_stats.value)
    }

    fun emitEvent(event: CaptureEvent) {
        if (_stats.value.isPaused) return
        _events.tryEmit(event)
        synchronized(logLock) {
            logBuffer.addFirst(event)
            while (logBuffer.size > 250) {
                logBuffer.removeLast()
            }
            val now = System.currentTimeMillis()
            if (now - lastEmitUiMs >= 180L || _recentLogs.value.size < 20) {
                lastEmitUiMs = now
                _recentLogs.value = logBuffer.toList()
            }
        }
    }

    fun emitEventsBatch(events: List<CaptureEvent>) {
        if (events.isEmpty() || _stats.value.isPaused) return
        synchronized(logLock) {
            for (ev in events) {
                _events.tryEmit(ev)
                logBuffer.addFirst(ev)
                while (logBuffer.size > 250) {
                    logBuffer.removeLast()
                }
            }
            val now = System.currentTimeMillis()
            if (now - lastEmitUiMs >= 180L || _recentLogs.value.size < 20) {
                lastEmitUiMs = now
                _recentLogs.value = logBuffer.toList()
            }
        }
    }

    fun clearLogs() {
        synchronized(logLock) {
            logBuffer.clear()
            lastEmitUiMs = 0L
            _recentLogs.value = emptyList()
        }
    }
}
