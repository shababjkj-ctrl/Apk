package com.netpulse.monitor.storage

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

object PinManager {
    private const val PREFS_NAME = "netpulse_pins"
    private const val KEY_PIN_MAP = "cmd_pins_json"

    val PRESET_TAGS = listOf("MOVE", "FIRE", "DAMAGE", "SAFEZONE", "LOOT", "EMOTE")

    // Default structural pins (strictly NO fake auto-damage guesses)
    val DEFAULT_PINS: Map<Int, String> = mapOf(
        101 to "SAFEZONE",
        102 to "SAFEZONE",
        849 to "SAFEZONE"
    )

    private val _pins = MutableStateFlow<Map<Int, String>>(emptyMap())
    val pins = _pins.asStateFlow()

    @Volatile private var loaded = false

    fun ensureLoaded(context: Context): Map<Int, String> {
        if (loaded) return _pins.value
        synchronized(this) {
            if (loaded) return _pins.value
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_PIN_MAP, null)
            val map = linkedMapOf<Int, String>()
            if (raw == null) {
                map.putAll(DEFAULT_PINS)
                saveInternal(context, map)
            } else {
                runCatching {
                    val obj = JSONObject(raw)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val kStr = keys.next()
                        val cmd = kStr.toIntOrNull() ?: continue
                        val tag = obj.optString(kStr, "").trim()
                        if (tag.isNotEmpty()) map[cmd] = tag
                    }
                }
            }
            _pins.value = map.toMap()
            loaded = true
            return _pins.value
        }
    }

    fun getPinTag(cmdId: Int?): String? {
        if (cmdId == null) return null
        return _pins.value[cmdId]
    }

    fun pinCmd(context: Context, cmdId: Int, tag: String) {
        ensureLoaded(context)
        val cleanTag = tag.trim().uppercase().take(24)
        if (cleanTag.isEmpty()) return
        synchronized(this) {
            val next = LinkedHashMap(_pins.value)
            next[cmdId] = cleanTag
            _pins.value = next.toMap()
            saveInternal(context, next)
        }
    }

    fun unpinCmd(context: Context, cmdId: Int) {
        ensureLoaded(context)
        synchronized(this) {
            val next = LinkedHashMap(_pins.value)
            if (next.remove(cmdId) != null) {
                _pins.value = next.toMap()
                saveInternal(context, next)
            }
        }
    }

    fun clearAllPins(context: Context) {
        synchronized(this) {
            loaded = true
            _pins.value = emptyMap()
            saveInternal(context, emptyMap())
        }
    }

    fun resetDefaultPins(context: Context) {
        synchronized(this) {
            loaded = true
            val next = LinkedHashMap(DEFAULT_PINS)
            _pins.value = next.toMap()
            saveInternal(context, next)
        }
    }

    fun tagToCategory(tag: String): String {
        return when (tag.uppercase()) {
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

    private fun saveInternal(context: Context, map: Map<Int, String>) {
        val obj = JSONObject()
        for ((k, v) in map) {
            obj.put(k.toString(), v)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PIN_MAP, obj.toString())
            .apply()
    }
}
