package com.nettrace.vpncapture.http

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import com.nettrace.vpncapture.storage.CaptureStore
import org.json.JSONObject
import java.io.File

object LocalConfigManager {

    const val HTTP_PORT = 3030
    private const val PREFS_NAME = "nettrace_localconfig"
    private const val KEY_ENABLED = "localconfig_enabled"
    private const val KEY_SERVER_PRESET = "server_preset"
    private const val FILE_NAME = "localconfig.json"

    enum class ServerPreset(val label: String, val loginHost: String, val clientHost: String) {
        PPMAINE("Global / OB (ppmainecoonghj.com)", "loginbp.ppmainecoonghj.com", "clientbp.ppmainecoonghj.com"),
        GGPOLAR("GGPolar / OB (ggpolarbear.com)", "loginbp.ggpolarbear.com", "clientbp.ggpolarbear.com"),
        IND("India (ind.freefiremobile.com)", "login.ind.freefiremobile.com", "client.ind.freefiremobile.com")
    }

    val GAME_PACKAGES = listOf(
        "com.dts.freefireth",
        "com.dts.freefiremax"
    )

    data class InstallResult(
        val installedPackages: List<String>,
        val failedPackages: List<String>,
        val message: String
    )

    fun isEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        if (!enabled) {
            removeLocalConfig(context)
        }
    }

    fun getServerPreset(context: Context): ServerPreset {
        val name = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SERVER_PRESET, ServerPreset.PPMAINE.name)
        return ServerPreset.values().firstOrNull { it.name == name } ?: ServerPreset.PPMAINE
    }

    fun setServerPreset(context: Context, preset: ServerPreset) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SERVER_PRESET, preset.name)
            .apply()
        LocalHttpProxyServer.setServerHosts(preset.loginHost, preset.clientHost)
    }

    fun syncHostsFromPrefs(context: Context) {
        val preset = getServerPreset(context)
        LocalHttpProxyServer.setServerHosts(preset.loginHost, preset.clientHost)
    }

    /**
     * Minimal override without serverUrlDebug or contentServerUrl so CDN patches stay healthy
     * when testing HTTP capture on disposable/guest accounts.
     */
    fun buildLocalConfigJson(port: Int = HTTP_PORT): String {
        val proxyUrl = "http://127.0.0.1:$port/"
        return JSONObject().apply {
            put("serverLoginUrl", proxyUrl)
            put("serverUrl", proxyUrl)
            put("loginServerUrl", proxyUrl)
            put("url", proxyUrl)
            put("login_url", proxyUrl)
            put("server_url", proxyUrl)
            put("server_login_url", proxyUrl)
            put("resetGuest", false)
        }.toString(2)
    }

    fun getGameConfigFile(pkg: String): File {
        val ext = Environment.getExternalStorageDirectory()
        return File(ext, "Android/data/$pkg/files/$FILE_NAME")
    }

    fun isPackageInstalled(context: Context, pkg: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun saveTreeUri(context: Context, pkg: String, uri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: Exception) {
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("saf_tree_$pkg", uri.toString())
            .apply()
    }

    fun getSavedTreeUri(context: Context, pkg: String): Uri? {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("saf_tree_$pkg", null)
            ?: return null
        return try {
            Uri.parse(raw)
        } catch (_: Exception) {
            null
        }
    }

    fun canWriteAnyGameDir(context: Context): Boolean {
        val installed = GAME_PACKAGES.filter { isPackageInstalled(context, it) }
        if (installed.isEmpty()) return false
        for (pkg in installed) {
            if (getSavedTreeUri(context, pkg) != null) return true
            val file = getGameConfigFile(pkg)
            val parent = file.parentFile
            if (parent != null && ((parent.exists() && parent.canWrite()) || (hasAllFilesAccess() && parent.parentFile?.canWrite() == true))) {
                return true
            }
        }
        return false
    }

    fun installLocalConfig(context: Context): InstallResult {
        val ctx = context.applicationContext
        syncHostsFromPrefs(ctx)
        if (!isEnabled(ctx)) {
            removeLocalConfig(ctx)
            val offMsg = "SAFE MODE (OFF — prevents ID ban; enable only for guest/test in KEYS)"
            CaptureStore.localConfigStatus.value = offMsg
            return InstallResult(emptyList(), emptyList(), offMsg)
        }

        val jsonText = buildLocalConfigJson(HTTP_PORT)

        try {
            val refDir = File(ctx.filesDir, "captures/freefire").apply { mkdirs() }
            File(refDir, FILE_NAME).writeText(jsonText, Charsets.UTF_8)
        } catch (_: Exception) {
        }

        val installed = ArrayList<String>()
        val failed = ArrayList<String>()
        val targetPkgs = GAME_PACKAGES.filter { isPackageInstalled(ctx, it) }.ifEmpty { GAME_PACKAGES }

        for (pkg in targetPkgs) {
            if (!isPackageInstalled(ctx, pkg)) continue
            var ok = false

            val directFile = getGameConfigFile(pkg)
            try {
                directFile.parentFile?.mkdirs()
                directFile.writeText(jsonText, Charsets.UTF_8)
                if (directFile.exists() && directFile.length() > 10L) {
                    ok = true
                }
            } catch (_: Exception) {
            }

            if (!ok) {
                val treeUri = getSavedTreeUri(ctx, pkg)
                if (treeUri != null) {
                    ok = writeSafConfig(ctx, treeUri, jsonText)
                }
            }

            if (ok) installed.add(pkg) else failed.add(pkg)
        }

        val msg = when {
            installed.isNotEmpty() && failed.isEmpty() ->
                "localconfig.json active (Guest/Test) on ${installed.joinToString(", ")}"
            installed.isNotEmpty() ->
                "localconfig.json active on ${installed.joinToString(", ")} (denied: ${failed.joinToString(", ")})"
            else ->
                "localconfig.json blocked by Android Scoped Storage (grant Files access or SAF folder in KEYS)"
        }
        CaptureStore.localConfigStatus.value = msg
        return InstallResult(installed, failed, msg)
    }

    fun removeLocalConfig(context: Context) {
        val ctx = context.applicationContext
        for (pkg in GAME_PACKAGES) {
            try {
                val f = getGameConfigFile(pkg)
                if (f.exists()) f.delete()
            } catch (_: Exception) {
            }
            val treeUri = getSavedTreeUri(ctx, pkg)
            if (treeUri != null) {
                deleteSafConfig(ctx, treeUri)
            }
        }
        CaptureStore.localConfigStatus.value = if (isEnabled(ctx)) {
            "localconfig.json removed (standby)"
        } else {
            "SAFE MODE (OFF — prevents ID ban; enable only for guest/test in KEYS)"
        }
    }

    private fun findChildDocumentUri(context: Context, treeUri: Uri, targetName: String): Uri? {
        return try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol) else null
                    if (name == targetName && idCol >= 0) {
                        val docId = cursor.getString(idCol)
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun writeSafConfig(context: Context, treeUri: Uri, content: String): Boolean {
        return try {
            val existing = findChildDocumentUri(context, treeUri, FILE_NAME)
            val docUri = existing ?: run {
                val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
                DocumentsContract.createDocument(context.contentResolver, parentUri, "application/json", FILE_NAME)
            } ?: return false

            context.contentResolver.openOutputStream(docUri, "wt")?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: return false
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun deleteSafConfig(context: Context, treeUri: Uri) {
        try {
            val existing = findChildDocumentUri(context, treeUri, FILE_NAME) ?: return
            DocumentsContract.deleteDocument(context.contentResolver, existing)
        } catch (_: Exception) {
        }
    }
}
