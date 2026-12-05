package com.ftcgamerglory.bot

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.provider.Settings
import org.json.JSONObject
import java.io.BufferedReader
import java.io.FileReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class DeviceSecurityState(
    val deviceId: String,
    val blocked: Boolean,
    val reason: String = "",
    val activeTamperDetected: Boolean = false
)

object SecurityGuard {
    private const val EXPECTED_PACKAGE = "com.ftcgamerglory.bot"
    private const val PREFS_NAME = "ftc_security_guard_v1"
    private const val KEY_BLOCKED = "device_blocked"
    private const val KEY_REASON = "block_reason"
    private const val KEY_UNINSTALL_PROMPTED = "uninstall_prompted_once"

    private val HOOK_MARKERS = listOf(
        "frida-agent",
        "frida-gadget",
        "gum-js-loop",
        "linjector",
        "xposedbridge",
        "libxposed",
        "lsposed",
        "edxposed",
        "libsubstrate"
    )

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02X", b))
        }
        return sb.toString()
    }

    @SuppressLint("HardwareIds")
    fun getDeviceId(context: Context): String {
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty().trim()
        val rawFingerprint = listOf(
            androidId,
            Build.BRAND.orEmpty(),
            Build.MODEL.orEmpty(),
            Build.DEVICE.orEmpty(),
            Build.HARDWARE.orEmpty()
        ).joinToString(":")
        return sha256Hex(rawFingerprint.toByteArray(Charsets.UTF_8)).take(24)
    }

    fun getCurrentSigningSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val info = pi.signingInfo
                val sigs = if (info?.hasMultipleSigners() == true) {
                    info.apkContentsSigners
                } else {
                    info?.signingCertificateHistory
                }
                sigs?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                pi.signatures?.firstOrNull()?.toByteArray()
            }
            if (certBytes != null) sha256Hex(certBytes) else ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun checkProcMapsForHooks(): Boolean {
        return try {
            BufferedReader(FileReader("/proc/self/maps")).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val lower = line?.lowercase().orEmpty()
                    if (HOOK_MARKERS.any { lower.contains(it) }) {
                        return true
                    }
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    fun detectActiveTamper(context: Context): String? {
        if (context.packageName != EXPECTED_PACKAGE) {
            return "PACKAGE_CLONE_DETECTED"
        }
        val expectedSig = BuildConfig.EXPECTED_SIG_SHA256.trim().uppercase()
        if (expectedSig.length == 64) {
            val currentSig = getCurrentSigningSha256(context)
            if (currentSig.isNotEmpty() && currentSig != expectedSig) {
                return "APK_SIGNATURE_TAMPERED"
            }
        }
        if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) {
            return "DEBUGGER_ATTACHED"
        }
        if (checkProcMapsForHooks()) {
            return "HOOK_FRAMEWORK_DETECTED"
        }
        return null
    }

    fun markBlockedLocally(context: Context, reason: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BLOCKED, true)
            .putString(KEY_REASON, reason.ifBlank { "SECURITY_VIOLATION" })
            .apply()
    }

    fun clearRemoteBanCacheOnly(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_BLOCKED, false)
            .remove(KEY_REASON)
            .putBoolean(KEY_UNINSTALL_PROMPTED, false)
            .apply()
    }

    fun evaluateLocalSecurity(context: Context): DeviceSecurityState {
        val deviceId = getDeviceId(context)
        val activeTamper = detectActiveTamper(context)
        if (activeTamper != null) {
            markBlockedLocally(context, activeTamper)
            reportTamperAsync(context, deviceId, activeTamper)
            return DeviceSecurityState(
                deviceId = deviceId,
                blocked = true,
                reason = activeTamper,
                activeTamperDetected = true
            )
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BLOCKED, false)) {
            val cachedReason = prefs.getString(KEY_REASON, "DEVICE_BLOCKED").orEmpty()
                .ifBlank { "DEVICE_BLOCKED" }
            return DeviceSecurityState(
                deviceId = deviceId,
                blocked = true,
                reason = cachedReason,
                activeTamperDetected = false
            )
        }
        return DeviceSecurityState(deviceId = deviceId, blocked = false)
    }

    fun reportTamperAsync(context: Context, deviceId: String, reason: String) {
        val backendUrl = FirebaseAdminClient.getSavedBackendUrl(context)
        if (backendUrl.isEmpty()) return
        Thread {
            var conn: HttpURLConnection? = null
            try {
                val url = URL("$backendUrl/api/security/report-tamper")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }
                val payload = JSONObject()
                    .put("deviceId", deviceId)
                    .put("reason", reason)
                    .put("packageName", context.packageName)
                    .put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                    .put("sdk", Build.VERSION.SDK_INT)
                    .toString()
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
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

    /**
     * Checks Firebase RTDB (/blocked_devices/{deviceId}.json) and Trusted Backend
     * (/api/security/check-device/{deviceId}) so re-downloading the APK keeps blocked devices locked.
     */
    fun checkRemoteDeviceBan(context: Context): DeviceSecurityState {
        val local = evaluateLocalSecurity(context)
        if (local.activeTamperDetected) {
            return local
        }

        val deviceId = local.deviceId
        if (!FirebaseConfigManager.isNetworkAvailable(context)) {
            return local
        }

        val dbUrl = BuildConfig.FIREBASE_DB_URL.trim().trimEnd('/')
        if (dbUrl.startsWith("https://")) {
            var conn: HttpURLConnection? = null
            try {
                val url = URL("$dbUrl/blocked_devices/$deviceId.json?t=${System.currentTimeMillis()}")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 4500
                    readTimeout = 4500
                    useCaches = false
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Cache-Control", "no-cache")
                }
                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }.trim()
                    if (body == "true") {
                        markBlockedLocally(context, "DEVICE_PERMANENTLY_BLOCKED")
                        return DeviceSecurityState(deviceId, true, "DEVICE_PERMANENTLY_BLOCKED")
                    }
                    if (body.startsWith("{")) {
                        val obj = JSONObject(body)
                        if (obj.optBoolean("blocked", false)) {
                            val rsn = obj.optString("reason", "DEVICE_PERMANENTLY_BLOCKED")
                                .ifBlank { "DEVICE_PERMANENTLY_BLOCKED" }
                            markBlockedLocally(context, rsn)
                            return DeviceSecurityState(deviceId, true, rsn)
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }

        val backendUrl = FirebaseAdminClient.getSavedBackendUrl(context)
        if (backendUrl.isNotEmpty()) {
            var conn: HttpURLConnection? = null
            try {
                val url = URL("$backendUrl/api/security/check-device/$deviceId?t=${System.currentTimeMillis()}")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 4500
                    readTimeout = 4500
                    useCaches = false
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }.trim()
                    val obj = JSONObject(body)
                    if (obj.optBoolean("blocked", false)) {
                        val rsn = obj.optString("reason", "DEVICE_PERMANENTLY_BLOCKED")
                            .ifBlank { "DEVICE_PERMANENTLY_BLOCKED" }
                        markBlockedLocally(context, rsn)
                        return DeviceSecurityState(deviceId, true, rsn)
                    } else if (obj.optBoolean("ok", false)) {
                        clearRemoteBanCacheOnly(context)
                        return DeviceSecurityState(deviceId, false)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }

        return evaluateLocalSecurity(context)
    }

    fun shouldAutoPromptUninstallOnce(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_UNINSTALL_PROMPTED, false)) return false
        prefs.edit().putBoolean(KEY_UNINSTALL_PROMPTED, true).apply()
        return true
    }

    fun launchSystemUninstallPrompt(context: Context): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_DELETE).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
