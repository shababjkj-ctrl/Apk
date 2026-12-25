package com.keyforgelab.ime

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

object ImePrefs {
    private const val PREFS_NAME = "keyforge_ime_prefs"

    private const val KEY_API_TOKEN = "gemini_api_token"
    private const val KEY_AI_PROVIDER = "ai_provider"
    private const val KEY_AI_MODEL = "gemini_model"
    private const val KEY_AI_BASE_URL = "ai_base_url"
    private const val KEY_THEME = "ime_theme"
    private const val KEY_STYLE = "ime_key_style"
    private const val KEY_HEIGHT = "ime_height"
    private const val KEY_HAND_MODE = "ime_hand_mode"
    private const val KEY_HAPTIC = "ime_haptic"
    private const val KEY_SOUND = "ime_sound"
    private const val KEY_POPUP = "ime_popup"
    private const val KEY_NUM_ROW = "ime_num_row"
    private const val KEY_BN_HINTS = "ime_bn_hints"
    private const val KEY_BANGLA_LAYOUT = "ime_bangla_layout"
    private const val KEY_AUTO_CAP = "ime_auto_cap"
    private const val KEY_DOUBLE_SPACE_DOT = "ime_double_space_dot"
    private const val KEY_INVOICE_COUNTER = "ime_invoice_counter"
    private const val KEY_TOTAL_KEYS = "ime_total_keys"
    private const val KEY_PINNED_CLIPS = "ime_pinned_clips"
    private const val KEY_RECENT_CLIPS = "ime_recent_clips"
    private const val KEY_MACROS = "ime_custom_macros"
    private const val KEY_LEARNED_WORDS = "ime_learned_words"

    data class MacroItem(val title: String, val text: String)

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getToken(context: Context): String = prefs(context).getString(KEY_API_TOKEN, "") ?: ""
    fun setToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_API_TOKEN, token.trim()).apply()
    }

    fun getAiProvider(context: Context): String =
        prefs(context).getString(KEY_AI_PROVIDER, AiProvider.GEMINI.id) ?: AiProvider.GEMINI.id

    fun setAiProvider(context: Context, providerId: String) {
        prefs(context).edit().putString(KEY_AI_PROVIDER, providerId.trim().lowercase()).apply()
    }

    fun getAiModel(context: Context): String {
        val provider = AiProvider.byId(getAiProvider(context))
        return prefs(context).getString(KEY_AI_MODEL, provider.defaultModel)?.ifBlank { provider.defaultModel }
            ?: provider.defaultModel
    }

    fun setAiModel(context: Context, model: String) {
        val provider = AiProvider.byId(getAiProvider(context))
        prefs(context).edit().putString(KEY_AI_MODEL, model.trim().ifEmpty { provider.defaultModel }).apply()
    }

    fun getAiBaseUrl(context: Context): String {
        val provider = AiProvider.byId(getAiProvider(context))
        return prefs(context).getString(KEY_AI_BASE_URL, provider.defaultUrl)?.ifBlank { provider.defaultUrl }
            ?: provider.defaultUrl
    }

    fun setAiBaseUrl(context: Context, url: String) {
        val provider = AiProvider.byId(getAiProvider(context))
        prefs(context).edit().putString(KEY_AI_BASE_URL, url.trim().ifEmpty { provider.defaultUrl }).apply()
    }

    fun getThemeId(context: Context): String =
        prefs(context).getString(KEY_THEME, KeyThemes.CYBER_BLUE.id) ?: KeyThemes.CYBER_BLUE.id

    fun setThemeId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_THEME, id).apply()
    }

    fun getKeyStyleId(context: Context): String =
        prefs(context).getString(KEY_STYLE, KeyStyle.TERMINAL.id) ?: KeyStyle.TERMINAL.id

    fun setKeyStyleId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_STYLE, id).apply()
    }

    fun getBanglaLayout(context: Context): String =
        prefs(context).getString(KEY_BANGLA_LAYOUT, "probhat") ?: "probhat"

    fun setBanglaLayout(context: Context, layout: String) {
        prefs(context).edit().putString(KEY_BANGLA_LAYOUT, layout).apply()
    }

    fun getHeightMode(context: Context): String =
        prefs(context).getString(KEY_HEIGHT, "normal") ?: "normal"

    fun setHeightMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_HEIGHT, mode).apply()
    }

    fun getHandMode(context: Context): String =
        prefs(context).getString(KEY_HAND_MODE, "full") ?: "full"

    fun setHandMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_HAND_MODE, mode).apply()
    }

    fun isHapticEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_HAPTIC, true)
    fun setHapticEnabled(context: Context, v: Boolean) {
        prefs(context).edit().putBoolean(KEY_HAPTIC, v).apply()
    }

    fun isSoundEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_SOUND, false)
    fun setSoundEnabled(context: Context, v: Boolean) {
        prefs(context).edit().putBoolean(KEY_SOUND, v).apply()
    }

    fun isPopupEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_POPUP, true)
    fun setPopupEnabled(context: Context, v: Boolean) {
        prefs(context).edit().putBoolean(KEY_POPUP, v).apply()
    }

    fun isNumberRowEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_NUM_ROW, true)
    fun setNumberRowEnabled(context: Context, v: Boolean) {
        prefs(context).edit().putBoolean(KEY_NUM_ROW, v).apply()
    }

    fun isBanglaHintsEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_BN_HINTS, true)
    fun setBanglaHintsEnabled(context: Context, v: Boolean) {
        prefs(context).edit().putBoolean(KEY_BN_HINTS, v).apply()
    }

    fun isAutoCapEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_CAP, true)
    fun setAutoCapEnabled(context: Context, v: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_CAP, v).apply()
    }

    fun isDoubleSpaceDotEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_DOUBLE_SPACE_DOT, true)
    fun setDoubleSpaceDotEnabled(context: Context, v: Boolean) {
        prefs(context).edit().putBoolean(KEY_DOUBLE_SPACE_DOT, v).apply()
    }

    fun nextInvoiceNumber(context: Context): Int {
        val current = prefs(context).getInt(KEY_INVOICE_COUNTER, 101)
        prefs(context).edit().putInt(KEY_INVOICE_COUNTER, current + 1).apply()
        return current
    }

    fun incrementKeyCount(context: Context) {
        val current = prefs(context).getLong(KEY_TOTAL_KEYS, 0L)
        prefs(context).edit().putLong(KEY_TOTAL_KEYS, current + 1L).apply()
    }

    fun getTotalKeyCount(context: Context): Long = prefs(context).getLong(KEY_TOTAL_KEYS, 0L)

    fun getPinnedClips(context: Context): MutableList<String> = readList(
        context, KEY_PINNED_CLIPS, listOf(
            "আসসালামু আলাইকুম, কেমন আছেন?",
            "ধন্যবাদ, আমি একটু পরে জানাচ্ছি।"
        )
    )

    fun setPinnedClips(context: Context, items: List<String>) {
        writeList(context, KEY_PINNED_CLIPS, items.take(25))
    }

    fun getRecentClips(context: Context): MutableList<String> = readList(context, KEY_RECENT_CLIPS, emptyList())

    fun addRecentClip(context: Context, text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || cleaned.length > 500) return
        val list = getRecentClips(context)
        list.remove(cleaned)
        list.add(0, cleaned)
        writeList(context, KEY_RECENT_CLIPS, list.take(18))
    }

    fun clearRecentClips(context: Context) {
        writeList(context, KEY_RECENT_CLIPS, emptyList())
    }

    fun getMacros(context: Context): MutableList<MacroItem> {
        val raw = prefs(context).getString(KEY_MACROS, null)
        if (raw == null) {
            return mutableListOf(
                MacroItem("Salam", "আসসালামু আলাইকুম, কেমন আছেন? "),
                MacroItem("Thanks", "অসংখ্য ধন্যবাদ! "),
                MacroItem("Call Later", "এখন ব্যস্ত আছি, পরে কল দেব।"),
                MacroItem("BDT Tag", "৳ ৪,৫০০")
            )
        }
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<MacroItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val t = obj.optString("title", "").trim()
                val v = obj.optString("text", "")
                if (t.isNotEmpty() && v.isNotEmpty()) out.add(MacroItem(t, v))
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun setMacros(context: Context, items: List<MacroItem>) {
        val arr = JSONArray()
        items.take(24).forEach {
            val obj = JSONObject()
            obj.put("title", it.title)
            obj.put("text", it.text)
            arr.put(obj)
        }
        prefs(context).edit().putString(KEY_MACROS, arr.toString()).apply()
    }

    fun getLearnedWords(context: Context): MutableList<String> = readList(context, KEY_LEARNED_WORDS, emptyList())

    fun learnWord(context: Context, word: String) {
        val cleaned = word.trim()
        if (cleaned.length < 3 || cleaned.length > 24) return
        val list = getLearnedWords(context)
        list.remove(cleaned)
        list.add(0, cleaned)
        writeList(context, KEY_LEARNED_WORDS, list.take(80))
    }

    private fun readList(context: Context, key: String, defaults: List<String>): MutableList<String> {
        val raw = prefs(context).getString(key, null) ?: return defaults.toMutableList()
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "")
                if (item.isNotEmpty()) result.add(item)
            }
            result
        } catch (_: Exception) {
            defaults.toMutableList()
        }
    }

    private fun writeList(context: Context, key: String, items: List<String>) {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        prefs(context).edit().putString(key, arr.toString()).apply()
    }
}
