package com.chessbot.overlay

import android.content.Context
import android.graphics.RectF

class BotConfig(context: Context) {
    private val prefs = context.getSharedPreferences("chess_bot_prefs", Context.MODE_PRIVATE)

    var playingWhite: Boolean
        get() = prefs.getBoolean("playing_white", true)
        set(value) = prefs.edit().putBoolean("playing_white", value).apply()

    var searchDepth: Int
        get() = prefs.getInt("search_depth", 4)
        set(value) = prefs.edit().putInt("search_depth", value.coerceIn(2, 5)).apply()

    var useTapMode: Boolean
        get() = prefs.getBoolean("use_tap_mode", true)
        set(value) = prefs.edit().putBoolean("use_tap_mode", value).apply()

    var autoIntervalMs: Long
        get() = prefs.getLong("auto_interval_ms", 900L)
        set(value) = prefs.edit().putLong("auto_interval_ms", value.coerceIn(500L, 4000L)).apply()

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    fun saveBoardRect(rect: RectF) {
        prefs.edit()
            .putFloat("board_left", rect.left)
            .putFloat("board_top", rect.top)
            .putFloat("board_right", rect.right)
            .putFloat("board_bottom", rect.bottom)
            .putBoolean("board_calibrated", true)
            .apply()
    }

    fun getBoardRect(screenWidth: Int, screenHeight: Int): RectF {
        if (!prefs.getBoolean("board_calibrated", false)) {
            val size = screenWidth * 0.92f
            val left = (screenWidth - size) / 2f
            val top = (screenHeight - size) / 2f
            return RectF(left, top, left + size, top + size)
        }
        return RectF(
            prefs.getFloat("board_left", 40f),
            prefs.getFloat("board_top", 300f),
            prefs.getFloat("board_right", screenWidth - 40f),
            prefs.getFloat("board_bottom", 300f + screenWidth - 80f)
        )
    }

    fun isCalibrated(): Boolean = prefs.getBoolean("board_calibrated", false)
}
