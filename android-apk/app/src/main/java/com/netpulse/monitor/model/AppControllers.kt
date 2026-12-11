package com.netpulse.monitor.model

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.netpulse.monitor.BuildConfig
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateUiState(
    val githubRepo: String = BuildConfig.GITHUB_REPO,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val progressPct: Int = 0,
    val updateAvailable: Boolean = false,
    val remoteVersionCode: Int = BuildConfig.VERSION_CODE,
    val remoteVersionName: String = BuildConfig.VERSION_NAME,
    val remoteAssetId: Long = 0L,
    val apkDownloadUrl: String? = null,
    val statusText: String = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
    val errorText: String? = null
)

object AppUpdateController {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        _state.value = _state.value.copy(
            checking = false,
            downloading = false,
            errorText = throwable.message ?: "Update check failed"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val _state = MutableStateFlow(AppUpdateUiState())
    val state = _state.asStateFlow()

    @Volatile private var autoCheckedOnce = false

    fun normalizeRepoInput(raw: String): String {
        var s = raw.trim().removeSuffix("/")
        if (s.startsWith("https://github.com/")) {
            s = s.removePrefix("https://github.com/")
        } else if (s.startsWith("http://github.com/")) {
            s = s.removePrefix("http://github.com/")
        }
        s = s.removeSuffix(".git")
        val parts = s.split("/").filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[0]}/${parts[1]}" else s
    }

    fun ensureInitializedAndAutoCheck(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val savedRepo = prefs.getString("github_repo", null)?.ifBlank { null }
            ?: BuildConfig.GITHUB_REPO.ifBlank { "" }
        if (savedRepo != _state.value.githubRepo) {
            _state.value = _state.value.copy(githubRepo = savedRepo)
        }
        if (!autoCheckedOnce && savedRepo.contains("/")) {
            autoCheckedOnce = true
            checkForUpdate(appCtx, manual = false)
        }
    }

    fun saveGithubRepo(context: Context, repoInput: String) {
        val normalized = normalizeRepoInput(repoInput)
        context.applicationContext
            .getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("github_repo", normalized)
            .apply()
        _state.value = _state.value.copy(
            githubRepo = normalized,
            errorText = null
        )
    }

    fun checkForUpdate(context: Context, manual: Boolean = true) {
        val appCtx = context.applicationContext
        val repo = normalizeRepoInput(_state.value.githubRepo)
        if (!repo.contains("/")) {
            if (manual) {
                _state.value = _state.value.copy(
                    errorText = "আগে GitHub repo দিন (যেমন: username/ftc-capture)"
                )
            }
            return
        }
        if (_state.value.checking || _state.value.downloading) return

        _state.value = _state.value.copy(
            checking = true,
            errorText = null,
            statusText = "আপডেট চেক হচ্ছে..."
        )

        scope.launch {
            val res = runCatching {
                val releaseJson = fetchGithubRelease(repo)
                    ?: throw IllegalStateException("GitHub Release পাওয়া যায়নি। প্রথমে GitHub Actions দিয়ে একবার বিল্ড চালান।")

                val assets = releaseJson.optJSONArray("assets") ?: JSONArray()
                var apkUrl: String? = null
                var apkAssetId = 0L
                var apkUpdatedAt = ""
                var verJsonUrl: String? = null

                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "").ifBlank { null }
                        apkAssetId = a.optLong("id", 0L)
                        apkUpdatedAt = a.optString("updated_at", "")
                    } else if (name.equals("version.json", ignoreCase = true)) {
                        verJsonUrl = a.optString("browser_download_url", "").ifBlank { null }
                    }
                }

                var remoteCode = 0
                var remoteName = releaseJson.optString("name", "").ifBlank { "latest" }
                var remoteEpoch = 0L
                var remoteSha = ""
                if (!verJsonUrl.isNullOrBlank()) {
                    runCatching {
                        val verRaw = httpGetTextFollowingRedirects(verJsonUrl)
                        val verObj = JSONObject(verRaw)
                        remoteCode = verObj.optInt("versionCode", 0)
                        remoteName = verObj.optString("versionName", remoteName)
                        remoteEpoch = verObj.optLong("buildEpoch", 0L)
                        remoteSha = verObj.optString("buildSha", "")
                        val explicitApk = verObj.optString("apkUrl", "").ifBlank { null }
                        if (apkUrl == null && explicitApk != null) apkUrl = explicitApk
                    }
                }

                if (remoteCode <= 0) {
                    val relBody = releaseJson.optString("body", "") + " " + remoteName
                    val m = Regex("(?:build\\s+|v\\d+\\.\\d+\\.)(\\d+)", RegexOption.IGNORE_CASE).find(relBody)
                    remoteCode = m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                }

                val prefs = appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                val lastSeenBuildCode = BuildConfig.VERSION_CODE
                val isSameExactBuild =
                    (remoteSha.isNotBlank() && BuildConfig.BUILD_SHA.isNotBlank() && remoteSha == BuildConfig.BUILD_SHA) ||
                        (remoteEpoch > 0L && BuildConfig.BUILD_EPOCH > 0L && remoteEpoch == BuildConfig.BUILD_EPOCH)

                val isNewerByEpoch =
                    (remoteEpoch > 0L && BuildConfig.BUILD_EPOCH > 0L && remoteEpoch > BuildConfig.BUILD_EPOCH + 5L) ||
                        (remoteEpoch > 0L && BuildConfig.BUILD_EPOCH == 0L && remoteCode >= lastSeenBuildCode)

                val lastAssetUpdatedAt = prefs.getString("last_apk_updated_at", "").orEmpty()
                val lastAssetId = prefs.getLong("last_apk_asset_id", 0L)
                val isNewerByAsset =
                    (apkUpdatedAt.isNotBlank() && lastAssetUpdatedAt.isNotBlank() && apkUpdatedAt != lastAssetUpdatedAt) ||
                        (apkAssetId != 0L && lastAssetId != 0L && apkAssetId != lastAssetId && remoteCode >= lastSeenBuildCode)

                val isNewer = !apkUrl.isNullOrBlank() && !isSameExactBuild && (
                    remoteCode > lastSeenBuildCode ||
                        isNewerByEpoch ||
                        isNewerByAsset ||
                        (remoteCode == 0 && apkAssetId != 0L && apkAssetId != lastAssetId)
                    )

                Triple(isNewer, listOf(remoteCode.toString(), remoteName, apkAssetId.toString(), apkUpdatedAt), apkUrl)
            }

            res.onSuccess { (isNewer, meta, apkUrl) ->
                val rCode = meta[0].toIntOrNull() ?: 0
                val rName = meta[1]
                val rAssetId = meta[2].toLongOrNull() ?: 0L
                val rUpdatedAt = meta[3]
                if (rUpdatedAt.isNotBlank()) {
                    appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putString("pending_apk_updated_at", rUpdatedAt)
                        .apply()
                }
                _state.value = _state.value.copy(
                    checking = false,
                    updateAvailable = isNewer,
                    remoteVersionCode = if (rCode > 0) rCode else BuildConfig.VERSION_CODE,
                    remoteVersionName = rName,
                    remoteAssetId = rAssetId,
                    apkDownloadUrl = apkUrl,
                    statusText = when {
                        isNewer -> "নতুন আপডেট পাওয়া গেছে: $rName (build $rCode)"
                        apkUrl.isNullOrBlank() -> "Release-এ কোনো .apk ফাইল পাওয়া যায়নি"
                        else -> "সর্বশেষ ভার্সন ইনস্টল আছে (ইনস্টল b${BuildConfig.VERSION_CODE} · GitHub b$rCode)"
                    },
                    errorText = null
                )
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    checking = false,
                    statusText = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    errorText = if (manual) (err.message ?: "Update check failed") else null
                )
            }
        }
    }

    fun downloadAndInstall(context: Context, onNeedInstallPermission: () -> Unit) {
        val urlStr = _state.value.apkDownloadUrl ?: return
        if (_state.value.downloading) return

        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
            onNeedInstallPermission()
            return
        }

        _state.value = _state.value.copy(
            downloading = true,
            progressPct = 0,
            errorText = null,
            statusText = "APK ডাউনলোড হচ্ছে (0%)..."
        )

        scope.launch {
            val res = runCatching {
                val updatesDir = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, "updates").apply {
                    if (!exists()) mkdirs()
                }
                val apkFile = File(updatesDir, "FTC-update.apk")
                downloadFileFollowingRedirects(urlStr, apkFile) { pct ->
                    _state.value = _state.value.copy(
                        progressPct = pct,
                        statusText = "APK ডাউনলোড হচ্ছে ($pct%)..."
                    )
                }
                apkFile
            }

            res.onSuccess { apkFile ->
                val prefs = appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                val editor = prefs.edit()
                if (_state.value.remoteAssetId != 0L) {
                    editor.putLong("last_apk_asset_id", _state.value.remoteAssetId)
                }
                val pendingUpd = prefs.getString("pending_apk_updated_at", "").orEmpty()
                if (pendingUpd.isNotBlank()) {
                    editor.putString("last_apk_updated_at", pendingUpd)
                }
                editor.apply()

                _state.value = _state.value.copy(
                    downloading = false,
                    progressPct = 100,
                    statusText = "ডাউনলোড সম্পন্ন! ইনস্টলার চালু হচ্ছে..."
                )
                runCatching {
                    val uri = FileProvider.getUriForFile(
                        appCtx,
                        "${appCtx.packageName}.fileprovider",
                        apkFile
                    )
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appCtx.startActivity(installIntent)
                }.onFailure { err ->
                    _state.value = _state.value.copy(
                        errorText = "Installer open failed: ${err.message}"
                    )
                }
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    downloading = false,
                    errorText = "ডাউনলোড ব্যর্থ: ${err.message}"
                )
            }
        }
    }

    fun openInstallPermissionSettings(context: Context) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }

    private fun extractApkUpdatedAt(rel: JSONObject): String {
        val assets = rel.optJSONArray("assets") ?: return ""
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name", "").endsWith(".apk", ignoreCase = true)) {
                return a.optString("updated_at", rel.optString("published_at", ""))
            }
        }
        return ""
    }

    private fun fetchGithubRelease(repo: String): JSONObject? {
        val candidates = ArrayList<JSONObject>(4)
        for (endpoint in listOf(
            "https://api.github.com/repos/$repo/releases/tags/latest",
            "https://api.github.com/repos/$repo/releases/latest"
        )) {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                useCaches = false
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", "FTC-CAPTURE-Updater")
            }
            try {
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val obj = JSONObject(body)
                    if (extractApkUpdatedAt(obj).isNotBlank()) {
                        candidates.add(obj)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { conn.disconnect() }
            }
        }

        // Also check recent releases list in case a tagged release has a newer APK than rolling 'latest'
        runCatching {
            val conn = (URL("https://api.github.com/repos/$repo/releases?per_page=5").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                useCaches = false
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", "FTC-CAPTURE-Updater")
            }
            try {
                if (conn.responseCode in 200..299) {
                    val arr = JSONArray(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        if (!obj.optBoolean("draft", false) && extractApkUpdatedAt(obj).isNotBlank()) {
                            candidates.add(obj)
                        }
                    }
                }
            } finally {
                runCatching { conn.disconnect() }
            }
        }

        return candidates.maxByOrNull { extractApkUpdatedAt(it) }
    }

    private fun openRedirectAwareGet(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                useCaches = false
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = false
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", "FTC-CAPTURE-Updater")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing location")
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else if (code in 200..299) {
                return conn
            } else {
                conn.disconnect()
                throw IllegalStateException("HTTP $code")
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun httpGetTextFollowingRedirects(urlStr: String): String {
        val conn = openRedirectAwareGet(urlStr)
        try {
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun downloadFileFollowingRedirects(
        urlStr: String,
        destFile: File,
        onProgress: (Int) -> Unit
    ) {
        val conn = openRedirectAwareGet(urlStr)
        try {
            val totalLen = conn.contentLengthLong.takeIf { it > 0 } ?: -1L
            val tmpFile = File(destFile.parentFile, "${destFile.name}.part")
            conn.inputStream.use { inp ->
                FileOutputStream(tmpFile).use { out ->
                    val buf = ByteArray(16384)
                    var downloaded = 0L
                    var lastPct = -1
                    while (true) {
                        val r = inp.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                        downloaded += r
                        if (totalLen > 0) {
                            val pct = ((downloaded * 100L) / totalLen).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            if (destFile.exists()) destFile.delete()
            tmpFile.renameTo(destFile)
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
