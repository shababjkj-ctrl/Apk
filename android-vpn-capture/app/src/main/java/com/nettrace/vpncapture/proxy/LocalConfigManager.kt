package com.nettrace.vpncapture.proxy

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File

object LocalConfigManager {

    private const val PREFS_NAME = "nettrace_localconfig"
    private const val KEY_HTTP_ENABLED = "http_capture_enabled"
    private const val KEY_PROXY_PORT = "proxy_port"
    private const val KEY_UPSTREAM_HOST = "upstream_host"
    private const val KEY_CUSTOM_JSON = "custom_localconfig_json"

    const val PROXY_HOST = "127.0.0.1"
    const val VPN_GATEWAY_IP = "10.8.0.1"
    const val DEFAULT_PROXY_PORT = 3030
    const val DEFAULT_UPSTREAM_HOST = "loginbp.ggblueshark.com"

    val TARGET_PACKAGES = listOf(
        "com.dts.freefireth",
        "com.dts.freefiremax"
    )

    data class InstallResult(
        val writtenPaths: List<String>,
        val failedMessages: List<String>,
        val installedTargetPackages: List<String>,
        val needsStoragePermission: Boolean
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isHttpCaptureEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HTTP_ENABLED, true)

    fun setHttpCaptureEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HTTP_ENABLED, enabled).apply()
    }

    fun getProxyPort(context: Context): Int =
        prefs(context).getInt(KEY_PROXY_PORT, DEFAULT_PROXY_PORT).coerceIn(1024, 65535)

    fun setProxyPort(context: Context, port: Int) {
        prefs(context).edit().putInt(KEY_PROXY_PORT, port.coerceIn(1024, 65535)).apply()
    }

    fun getUpstreamHost(context: Context): String {
        val raw = prefs(context).getString(KEY_UPSTREAM_HOST, DEFAULT_UPSTREAM_HOST)?.trim().orEmpty()
        return raw.removePrefix("https://").removePrefix("http://").trimEnd('/').ifBlank { DEFAULT_UPSTREAM_HOST }
    }

    fun setUpstreamHost(context: Context, host: String) {
        val clean = host.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
        prefs(context).edit().putString(KEY_UPSTREAM_HOST, clean.ifBlank { DEFAULT_UPSTREAM_HOST }).apply()
    }

    fun buildDefaultConfigJson(port: Int = DEFAULT_PROXY_PORT): String {
        val base = "http://$VPN_GATEWAY_IP:$port"
        return JSONObject().apply {
            put("Url", base)
            put("LoginUrl", base)
            put("ServerUrl", base)
            put("VerUrl", base)
            put("DirUrl", base)
        }.toString(2)
    }

    fun buildDomainConfigJson(upstreamHost: String = DEFAULT_UPSTREAM_HOST): String {
        val clean = upstreamHost.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
            .ifBlank { DEFAULT_UPSTREAM_HOST }
        val base = "http://$clean"
        return JSONObject().apply {
            put("Url", base)
            put("LoginUrl", base)
            put("ServerUrl", base)
            put("VerUrl", base)
            put("DirUrl", base)
        }.toString(2)
    }

    fun buildLocalLoopbackConfigJson(port: Int = DEFAULT_PROXY_PORT): String {
        val base = "http://$PROXY_HOST:$port"
        return JSONObject().apply {
            put("Url", base)
            put("LoginUrl", base)
            put("ServerUrl", base)
            put("VerUrl", base)
            put("DirUrl", base)
        }.toString(2)
    }

    fun getEffectiveConfigJson(context: Context): String {
        val custom = prefs(context).getString(KEY_CUSTOM_JSON, "")?.trim().orEmpty()
        return if (custom.isNotEmpty()) custom else buildDefaultConfigJson(getProxyPort(context))
    }

    fun setCustomConfigJson(context: Context, jsonText: String) {
        prefs(context).edit().putString(KEY_CUSTOM_JSON, jsonText.trim()).apply()
    }

    fun resetCustomConfigJson(context: Context) {
        prefs(context).edit().remove(KEY_CUSTOM_JSON).apply()
    }

    fun hasStorageAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun getInstalledTargetPackages(context: Context): List<String> {
        val pm = context.packageManager
        return TARGET_PACKAGES.filter { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun localConfigFileForPackage(pkg: String): File {
        val extRoot = Environment.getExternalStorageDirectory()
        return File(extRoot, "Android/data/$pkg/files/localconfig.json")
    }

    fun findActiveLocalConfigPaths(context: Context): List<String> {
        val out = mutableListOf<String>()
        for (pkg in getInstalledTargetPackages(context)) {
            val f = localConfigFileForPackage(pkg)
            if (f.exists() && f.length() > 0L) {
                out.add(f.absolutePath)
            }
        }
        return out
    }

    fun installToFreeFire(context: Context): InstallResult {
        val installedPkgs = getInstalledTargetPackages(context)
        if (installedPkgs.isEmpty()) {
            return InstallResult(
                writtenPaths = emptyList(),
                failedMessages = listOf("Free Fire is not installed on this device"),
                installedTargetPackages = emptyList(),
                needsStoragePermission = false
            )
        }
        val needsPerm = !hasStorageAccess(context)
        val payload = getEffectiveConfigJson(context)
        val written = mutableListOf<String>()
        val failed = mutableListOf<String>()

        for (pkg in installedPkgs) {
            val target = localConfigFileForPackage(pkg)
            try {
                target.parentFile?.mkdirs()
                target.writeText(payload)
                if (target.exists() && target.length() > 0L) {
                    written.add(target.absolutePath)
                } else {
                    failed.add("$pkg: file could not be verified after write")
                }
            } catch (e: Exception) {
                failed.add("$pkg: ${e.message ?: "Access denied by Android Scoped Storage"}")
            }
        }

        return InstallResult(
            writtenPaths = written,
            failedMessages = failed,
            installedTargetPackages = installedPkgs,
            needsStoragePermission = needsPerm && written.isEmpty()
        )
    }

    fun removeFromFreeFire(context: Context): Pair<Int, Int> {
        var removed = 0
        var failed = 0
        for (pkg in TARGET_PACKAGES) {
            val target = localConfigFileForPackage(pkg)
            try {
                if (target.exists()) {
                    if (target.delete()) removed++ else failed++
                }
            } catch (_: Exception) {
                failed++
            }
        }
        return removed to failed
    }

    fun exportToDownloads(context: Context): String? {
        val subFolder = "NetTraceVPN"
        val fileName = "localconfig.json"
        val content = getEffectiveConfigJson(context).toByteArray(Charsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            for (mime in listOf("application/json", "text/plain", "application/octet-stream")) {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subFolder")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { it.write(content) }
                        val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                        resolver.update(uri, done, null, null)
                        return "${Environment.DIRECTORY_DOWNLOADS}/$subFolder/$fileName"
                    }
                } catch (_: Exception) {
                }
            }
        }

        return try {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                subFolder
            ).apply { mkdirs() }
            val dest = File(dir, fileName)
            dest.writeBytes(content)
            dest.absolutePath
        } catch (_: Exception) {
            try {
                val appDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), subFolder).apply { mkdirs() }
                val dest = File(appDir, fileName)
                dest.writeBytes(content)
                dest.absolutePath
            } catch (_: Exception) {
                null
            }
        }
    }
}
