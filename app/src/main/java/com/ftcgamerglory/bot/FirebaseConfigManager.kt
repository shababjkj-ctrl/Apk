package com.ftcgamerglory.bot

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class FirebaseAppConfig(
    val enabled: Boolean = true,
    val title: String = FirebaseConfigManager.DEFAULT_TITLE,
    val message: String = FirebaseConfigManager.DEFAULT_MESSAGE,
    val channelUrl: String = FirebaseConfigManager.DEFAULT_CHANNEL_URL,
    val updateUrl: String = ""
)

data class FirebaseFetchResult(
    val ok: Boolean,
    val config: FirebaseAppConfig,
    val fromCache: Boolean,
    val error: String? = null
)

object FirebaseConfigManager {
    const val DEFAULT_TITLE = "UPDATE AVAILABLE"
    const val DEFAULT_MESSAGE = "Join our Telegram channel for the latest update."
    const val DEFAULT_CHANNEL_URL = "https://t.me/FTCGamerCommunity"
    private const val PREFS_NAME = "ftc_firebase_rtdb_guard"

    fun sanitizeExternalUrl(raw: String?, allowTelegramScheme: Boolean = false): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = Uri.parse(trimmed)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.trim().orEmpty()
            val validHttps = scheme == "https" && host.isNotEmpty()
            val validTg = allowTelegramScheme && scheme == "tg" && host.isNotEmpty()
            if (validHttps || validTg) trimmed else ""
        } catch (_: Throwable) {
            ""
        }
    }

    fun getCachedConfig(context: Context): FirebaseAppConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("enabled", true)
        val title = prefs.getString("title", DEFAULT_TITLE)?.ifBlank { DEFAULT_TITLE } ?: DEFAULT_TITLE
        val message = prefs.getString("message", DEFAULT_MESSAGE)?.ifBlank { DEFAULT_MESSAGE } ?: DEFAULT_MESSAGE
        val channelUrl = sanitizeExternalUrl(
            prefs.getString("channelUrl", DEFAULT_CHANNEL_URL),
            allowTelegramScheme = true
        ).ifEmpty { DEFAULT_CHANNEL_URL }
        val updateUrl = sanitizeExternalUrl(prefs.getString("updateUrl", ""), allowTelegramScheme = false)
        return FirebaseAppConfig(
            enabled = enabled,
            title = title,
            message = message,
            channelUrl = channelUrl,
            updateUrl = updateUrl
        )
    }

    private fun saveCachedConfig(context: Context, config: FirebaseAppConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("enabled", config.enabled)
            .putString("title", config.title)
            .putString("message", config.message)
            .putString("channelUrl", config.channelUrl)
            .putString("updateUrl", config.updateUrl)
            .putLong("lastSyncMs", System.currentTimeMillis())
            .apply()
    }

    fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            true
        }
    }

    private fun httpGetJsonString(endpointUrl: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = URL(endpointUrl)
            conn = (endpoint.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                Pair(code, "")
            } else {
                val body = conn.inputStream.bufferedReader().use { it.readText() }.trim()
                Pair(code, body)
            }
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun parseEnabledFlag(cfgJson: JSONObject): Boolean {
        val raw = when {
            cfgJson.has("enabled") -> cfgJson.opt("enabled")
            cfgJson.has("app_enabled") -> cfgJson.opt("app_enabled")
            else -> return true
        }
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> {
                val s = raw.trim().lowercase()
                !(s == "false" || s == "0" || s == "no" || s == "off")
            }
            else -> true
        }
    }

    /**
     * Strictly read-only HTTPS GET against Firebase Realtime Database /appConfig.json.
     * No admin credentials or database secrets exist in the APK.
     */
    fun fetchAppConfig(context: Context): FirebaseFetchResult {
        val cached = getCachedConfig(context)
        if (!isNetworkAvailable(context)) {
            return FirebaseFetchResult(
                ok = false,
                config = cached,
                fromCache = true,
                error = "No internet connection"
            )
        }

        val baseDbUrl = BuildConfig.FIREBASE_DB_URL.trim().trimEnd('/')
        if (!baseDbUrl.startsWith("https://")) {
            return FirebaseFetchResult(
                ok = false,
                config = cached,
                fromCache = true,
                error = "Invalid Firebase URL"
            )
        }

        return try {
            val (appCode, appBody) = httpGetJsonString("$baseDbUrl/appConfig.json?t=${System.currentTimeMillis()}")
            var rawBody = appBody
            if (appCode != HttpURLConnection.HTTP_OK) {
                val (rootCode, rootBody) = httpGetJsonString("$baseDbUrl/.json?t=${System.currentTimeMillis()}")
                if (rootCode != HttpURLConnection.HTTP_OK) {
                    return FirebaseFetchResult(
                        ok = false,
                        config = cached,
                        fromCache = true,
                        error = "Firebase HTTP $appCode"
                    )
                }
                rawBody = rootBody
            } else if (rawBody.isEmpty() || rawBody == "null") {
                val (rootCode, rootBody) = httpGetJsonString("$baseDbUrl/.json?t=${System.currentTimeMillis()}")
                if (rootCode == HttpURLConnection.HTTP_OK && rootBody.isNotEmpty() && rootBody != "null") {
                    rawBody = rootBody
                }
            }

            if (rawBody.isEmpty() || rawBody == "null") {
                return FirebaseFetchResult(
                    ok = true,
                    config = cached,
                    fromCache = true,
                    error = null
                )
            }

            val rootJson = JSONObject(rawBody)
            val cfgJson = rootJson.optJSONObject("appConfig") ?: rootJson

            val enabled = parseEnabledFlag(cfgJson)
            val title = cfgJson.optString("title", DEFAULT_TITLE)
                .trim()
                .ifEmpty { DEFAULT_TITLE }
                .take(120)
            val message = cfgJson.optString("message", DEFAULT_MESSAGE)
                .trim()
                .ifEmpty { DEFAULT_MESSAGE }
                .take(500)

            val rawChannel = cfgJson.optString("channelUrl", "").ifBlank {
                cfgJson.optString("telegram_url", "")
            }
            val channelUrl = sanitizeExternalUrl(rawChannel, allowTelegramScheme = true)
                .ifEmpty { DEFAULT_CHANNEL_URL }

            val rawUpdate = cfgJson.optString("updateUrl", "").ifBlank {
                cfgJson.optString("update_url", "")
            }
            val updateUrl = sanitizeExternalUrl(rawUpdate, allowTelegramScheme = false)

            val fresh = FirebaseAppConfig(
                enabled = enabled,
                title = title,
                message = message,
                channelUrl = channelUrl,
                updateUrl = updateUrl
            )
            saveCachedConfig(context, fresh)

            FirebaseFetchResult(
                ok = true,
                config = fresh,
                fromCache = false,
                error = null
            )
        } catch (_: IOException) {
            FirebaseFetchResult(
                ok = false,
                config = cached,
                fromCache = true,
                error = "Network unavailable"
            )
        } catch (_: Throwable) {
            FirebaseFetchResult(
                ok = false,
                config = cached,
                fromCache = true,
                error = "Failed to parse Firebase config"
            )
        }
    }
}
