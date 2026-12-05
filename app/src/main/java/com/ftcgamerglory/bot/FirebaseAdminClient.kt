package com.ftcgamerglory.bot

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class AdminStatusResult(
    val ok: Boolean,
    val configured: Boolean = false,
    val authenticated: Boolean = false,
    val firebaseWriteConfigured: Boolean = false,
    val firebaseDbUrl: String = "",
    val error: String? = null
)

data class AdminAuthResult(
    val ok: Boolean,
    val token: String = "",
    val error: String? = null
)

data class AdminPushResult(
    val ok: Boolean,
    val config: FirebaseAppConfig? = null,
    val syncedToFirebase: Boolean = false,
    val notice: String = "",
    val unauthorized: Boolean = false,
    val error: String? = null
)

object FirebaseAdminClient {
    private const val PREFS_NAME = "ftc_firebase_admin_prefs"
    private const val KEY_BACKEND_URL = "trusted_backend_url"

    fun sanitizeBackendUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = Uri.parse(trimmed)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase()?.trim().orEmpty()
            if (scheme != "https" || host.isEmpty()) return ""
            if (
                host == "localhost" ||
                host == "127.0.0.1" ||
                host == "::1" ||
                host.startsWith("10.") ||
                host.startsWith("192.168.") ||
                host.startsWith("169.254.")
            ) {
                return ""
            }
            val portPart = if (uri.port > 0 && uri.port != 443) ":${uri.port}" else ""
            "https://$host$portPart"
        } catch (_: Throwable) {
            ""
        }
    }

    fun getSavedBackendUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = sanitizeBackendUrl(prefs.getString(KEY_BACKEND_URL, ""))
        if (stored.isNotEmpty()) return stored
        return sanitizeBackendUrl(BuildConfig.ADMIN_BACKEND_URL)
    }

    fun saveBackendUrl(context: Context, rawUrl: String): String {
        val clean = sanitizeBackendUrl(rawUrl)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BACKEND_URL, clean)
            .apply()
        return clean
    }

    fun fetchAdminStatus(backendUrl: String, token: String? = null): AdminStatusResult {
        val cleanBase = sanitizeBackendUrl(backendUrl)
        if (cleanBase.isEmpty()) {
            return AdminStatusResult(ok = false, error = "Enter a valid https:// Trusted Backend URL")
        }
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$cleanBase/api/admin/status?t=${System.currentTimeMillis()}")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                useCaches = false
                setRequestProperty("Accept", "application/json")
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val err = runCatching { JSONObject(bodyStr).optString("error") }.getOrDefault("")
                return AdminStatusResult(ok = false, error = err.ifBlank { "Backend returned HTTP $code" })
            }
            val json = JSONObject(bodyStr)
            AdminStatusResult(
                ok = json.optBoolean("ok", false),
                configured = json.optBoolean("configured", false),
                authenticated = json.optBoolean("authenticated", false),
                firebaseWriteConfigured = json.optBoolean("firebaseWriteConfigured", false),
                firebaseDbUrl = json.optString("firebaseDbUrl", "")
            )
        } catch (_: IOException) {
            AdminStatusResult(ok = false, error = "Could not reach Trusted Backend")
        } catch (_: Throwable) {
            AdminStatusResult(ok = false, error = "Invalid response from Trusted Backend")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    fun authenticate(backendUrl: String, mode: String, passcode: String): AdminAuthResult {
        val cleanBase = sanitizeBackendUrl(backendUrl)
        if (cleanBase.isEmpty()) {
            return AdminAuthResult(ok = false, error = "Enter a valid https:// Trusted Backend URL")
        }
        val cleanPass = passcode.trim()
        if (cleanPass.length < 6) {
            return AdminAuthResult(ok = false, error = "Passcode must be at least 6 characters")
        }
        val safeMode = if (mode == "claim") "claim" else "login"
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$cleanBase/api/admin/$safeMode")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6000
                readTimeout = 6000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            val payload = JSONObject().put("passcode", cleanPass).toString()
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(bodyStr) }.getOrNull()
            if (code in 200..299 && json?.optBoolean("ok", false) == true) {
                val token = json.optString("token", "")
                if (token.isNotEmpty()) {
                    AdminAuthResult(ok = true, token = token)
                } else {
                    AdminAuthResult(ok = false, error = "Backend did not return a session token")
                }
            } else {
                val msg = json?.optString("error").orEmpty().ifBlank { "Authentication failed (HTTP $code)" }
                AdminAuthResult(ok = false, error = msg)
            }
        } catch (_: IOException) {
            AdminAuthResult(ok = false, error = "Network error while contacting backend")
        } catch (_: Throwable) {
            AdminAuthResult(ok = false, error = "Unable to authenticate")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    fun logout(backendUrl: String, token: String?) {
        val cleanBase = sanitizeBackendUrl(backendUrl)
        if (cleanBase.isEmpty() || token.isNullOrBlank()) return
        Thread {
            var conn: HttpURLConnection? = null
            try {
                val url = URL("$cleanBase/api/admin/logout")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4000
                    readTimeout = 4000
                    setRequestProperty("Authorization", "Bearer $token")
                }
                conn.responseCode
            } catch (_: Throwable) {
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }.start()
    }

    fun pushRemoteConfig(
        backendUrl: String,
        token: String,
        config: FirebaseAppConfig
    ): AdminPushResult {
        val cleanBase = sanitizeBackendUrl(backendUrl)
        if (cleanBase.isEmpty()) {
            return AdminPushResult(ok = false, error = "Invalid Trusted Backend URL")
        }
        if (token.isBlank()) {
            return AdminPushResult(ok = false, unauthorized = true, error = "Admin session required")
        }
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$cleanBase/api/remote-config")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
            }
            val payload = JSONObject()
                .put("enabled", config.enabled)
                .put("title", config.title.trim().ifEmpty { FirebaseConfigManager.DEFAULT_TITLE })
                .put("message", config.message.trim())
                .put("channelUrl", config.channelUrl.trim().ifEmpty { FirebaseConfigManager.DEFAULT_CHANNEL_URL })
                .put("updateUrl", config.updateUrl.trim())
                .toString()

            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bodyStr = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(bodyStr) }.getOrNull()

            if (code == HttpURLConnection.HTTP_UNAUTHORIZED) {
                return AdminPushResult(
                    ok = false,
                    unauthorized = true,
                    error = json?.optString("error").orEmpty().ifBlank { "Session expired — sign in again" }
                )
            }
            if (code !in 200..299 || json?.optBoolean("ok", false) != true) {
                return AdminPushResult(
                    ok = false,
                    error = json?.optString("error").orEmpty().ifBlank { "Update failed (HTTP $code)" }
                )
            }

            val cfgObj = json.optJSONObject("config")
            val parsedCfg = if (cfgObj != null) {
                FirebaseAppConfig(
                    enabled = cfgObj.optBoolean("enabled", config.enabled),
                    title = cfgObj.optString("title", config.title),
                    message = cfgObj.optString("message", config.message),
                    channelUrl = cfgObj.optString("channelUrl", config.channelUrl),
                    updateUrl = cfgObj.optString("updateUrl", config.updateUrl)
                )
            } else {
                config
            }

            AdminPushResult(
                ok = true,
                config = parsedCfg,
                syncedToFirebase = json.optBoolean("syncedToFirebase", false),
                notice = json.optString("syncNotice", "Saved remote config.")
            )
        } catch (_: IOException) {
            AdminPushResult(ok = false, error = "Network error while syncing Firebase config")
        } catch (_: Throwable) {
            AdminPushResult(ok = false, error = "Unable to push remote config")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }
}


/** Direct Firebase Email/Password sign-in and authenticated RTDB write. */

data class BlockedDeviceEntry(
    val deviceId: String,
    val reason: String,
    val blockedAt: String
)

data class BlockedDevicesResult(
    val ok: Boolean,
    val devices: List<BlockedDeviceEntry> = emptyList(),
    val error: String? = null,
    val unauthorized: Boolean = false
)

object FirebaseDirectAdminClient {
    fun signIn(email: String, password: String): AdminAuthResult {
        val key = BuildConfig.FIREBASE_API_KEY.trim()
        if (key.isBlank() || key == "PASTE_FIREBASE_WEB_API_KEY_HERE") {
            return AdminAuthResult(ok = false, error = "Add Firebase Web API Key in firebase.properties and rebuild.")
        }
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=$key")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 8000; readTimeout = 8000; doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            val body = JSONObject().put("email", email.trim()).put("password", password).put("returnSecureToken", true).toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val json = JSONObject(stream?.bufferedReader()?.use { it.readText() }.orEmpty())
            val token = json.optString("idToken", "")
            if (code in 200..299 && token.isNotBlank()) AdminAuthResult(true, token)
            else AdminAuthResult(false, error = json.optJSONObject("error")?.optString("message") ?: "Firebase sign-in failed")
        } catch (_: Throwable) { AdminAuthResult(false, error = "Could not connect to Firebase Authentication") }
        finally { conn?.disconnect() }
    }

    fun saveConfig(idToken: String, config: FirebaseAppConfig): AdminPushResult {
        val base = BuildConfig.FIREBASE_DB_URL.trim().trimEnd('/')
        if (!base.startsWith("https://") || idToken.isBlank()) return AdminPushResult(false, error = "Firebase settings or login missing")
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$base/appConfig.json?auth=${java.net.URLEncoder.encode(idToken, "UTF-8")}")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"; connectTimeout = 8000; readTimeout = 8000; doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            val payload = JSONObject().put("enabled", config.enabled).put("title", config.title.take(120))
                .put("message", config.message.take(500)).put("channelUrl", config.channelUrl).put("updateUrl", config.updateUrl).toString()
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val result = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299) AdminPushResult(true, config, true, "Saved to Firebase Realtime Database.")
            else AdminPushResult(false, unauthorized = code == 401 || code == 403, error = "Firebase write failed (HTTP $code): ${result.take(180)}")
        } catch (_: Throwable) { AdminPushResult(false, error = "Unable to save Firebase config") }
        finally { conn?.disconnect() }
    }

    fun fetchBlockedDevices(idToken: String): BlockedDevicesResult {
        val base = BuildConfig.FIREBASE_DB_URL.trim().trimEnd('/')
        if (!base.startsWith("https://") || idToken.isBlank()) {
            return BlockedDevicesResult(false, error = "Firebase admin login required")
        }
        var conn: HttpURLConnection? = null
        return try {
            val token = java.net.URLEncoder.encode(idToken, "UTF-8")
            val url = URL("$base/blocked_devices.json?auth=$token&t=${System.currentTimeMillis()}")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return BlockedDevicesResult(false, error = "Firebase read failed (HTTP $code): ${raw.take(160)}", unauthorized = code == 401 || code == 403)
            }
            if (raw.isBlank() || raw == "null") return BlockedDevicesResult(true)
            val root = JSONObject(raw)
            val items = mutableListOf<BlockedDeviceEntry>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val value = root.opt(id)
                if (value == null || value == JSONObject.NULL || value == false) continue
                val obj = value as? JSONObject
                val reason = obj?.optString("reason", "Blocked")?.ifBlank { "Blocked" }
                    ?: if (value == true) "Blocked" else value.toString()
                val blockedAt = if (obj != null) obj.optString("blockedAt", obj.optString("timestamp", "")) else ""
                items.add(BlockedDeviceEntry(id, reason, blockedAt))
            }
            BlockedDevicesResult(true, items.sortedBy { it.deviceId })
        } catch (_: Throwable) {
            BlockedDevicesResult(false, error = "Could not load blocked devices")
        } finally {
            conn?.disconnect()
        }
    }

    fun unblockDevice(idToken: String, deviceId: String): BlockedDevicesResult {
        val base = BuildConfig.FIREBASE_DB_URL.trim().trimEnd('/')
        if (!base.startsWith("https://") || idToken.isBlank() || !deviceId.matches(Regex("^[A-Za-z0-9_-]{6,80}$"))) {
            return BlockedDevicesResult(false, error = "Invalid device ID or admin session")
        }
        var conn: HttpURLConnection? = null
        return try {
            val token = java.net.URLEncoder.encode(idToken, "UTF-8")
            val encodedId = java.net.URLEncoder.encode(deviceId, "UTF-8")
            val url = URL("$base/blocked_devices/$encodedId.json?auth=$token")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "DELETE"
                connectTimeout = 8000
                readTimeout = 8000
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299) BlockedDevicesResult(true)
            else BlockedDevicesResult(false, error = "Unblock failed (HTTP $code): ${raw.take(140)}", unauthorized = code == 401 || code == 403)
        } catch (_: Throwable) {
            BlockedDevicesResult(false, error = "Could not unblock this device")
        } finally {
            conn?.disconnect()
        }
    }


    fun blockDevice(idToken: String, deviceId: String): BlockedDevicesResult {
        val base = BuildConfig.FIREBASE_DB_URL.trim().trimEnd('/')
        if (!base.startsWith("https://") || idToken.isBlank() || !deviceId.matches(Regex("^[A-Fa-f0-9]{24}$"))) {
            return BlockedDevicesResult(false, error = "Enter a valid 24-character device ID")
        }
        var conn: HttpURLConnection? = null
        return try {
            val token = java.net.URLEncoder.encode(idToken, "UTF-8")
            val encodedId = java.net.URLEncoder.encode(deviceId, "UTF-8")
            val url = URL("$base/blocked_devices/$encodedId.json?auth=$token")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write("true".toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299) BlockedDevicesResult(true)
            else BlockedDevicesResult(false, error = "Block failed (HTTP $code): ${raw.take(140)}", unauthorized = code == 401 || code == 403)
        } catch (_: Throwable) {
            BlockedDevicesResult(false, error = "Could not block this device")
        } finally {
            conn?.disconnect()
        }
    }

}
