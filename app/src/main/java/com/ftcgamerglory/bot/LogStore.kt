package com.ftcgamerglory.bot

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class LogEntry(
    val time: String,
    val level: String,
    val message: String
)

object LogStore {
    private const val MAX_LOGS = 400
    private val entries = ArrayList<LogEntry>(MAX_LOGS)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    var serverOnline: Boolean = false

    @Volatile
    var summaryLine: String = "Starting Python engine..."

    @Synchronized
    fun append(message: String, level: String = "info") {
        val clean = message
            .replace(Regex("\u001B\\[[;\\d]*m"), "")
            .trim()
        if (clean.isEmpty()) return

        val now = timeFormat.format(Date())
        if (entries.size >= MAX_LOGS) {
            entries.removeAt(0)
        }
        entries.add(LogEntry(now, level.lowercase(Locale.US), clean))
        notifyListeners()
    }

    @Synchronized
    fun snapshot(): List<LogEntry> = ArrayList(entries)

    @Synchronized
    fun clear() {
        entries.clear()
        notifyListeners()
    }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (l in listeners) {
            try {
                l()
            } catch (_: Throwable) {
            }
        }
    }
}
