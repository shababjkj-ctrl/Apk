package com.ftcgamer.jxebot

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    private val audioPickerLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                replaceDefaultAudio(uri)
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        webView = WebView(this)
        setContentView(webView)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(JxeBridge(), "JxeBridge")
        webView.loadUrl("file:///android_asset/index.html")

        // Open official Telegram channel automatically whenever APK opens fresh
        if (savedInstanceState == null) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/FTCGamerCommunity")))
            } catch (_: Throwable) {}
        }
    }

    private fun ensurePython(): Python {
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(applicationContext))
        }
        return Python.getInstance()
    }

    private fun getDisplayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Throwable) {}
        return "default_song.mp3"
    }

    private fun replaceDefaultAudio(uri: Uri) {
        thread(isDaemon = true) {
            try {
                val displayName = getDisplayName(uri)
                val rawExt = displayName.substringAfterLast('.', "mp3").lowercase().replace(Regex("[^a-z0-9]"), "")
                val ext = if (rawExt in listOf("mp3", "m4a", "aac", "ogg", "wav", "flac", "opus")) rawExt else "mp3"

                // Auto-delete all previous default song files so storage never fills up
                filesDir.listFiles()?.forEach { f ->
                    if (f.isFile && (f.name.startsWith("default_song") || f.name.startsWith("s1."))) {
                        f.delete()
                    }
                }

                val destFile = File(filesDir, "default_song.$ext")
                contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                File(filesDir, "default_song_name.txt").writeText(displayName)

                val resJson = ensurePython().getModule("android_runner")
                    .callAttr("set_default_song", destFile.absolutePath, displayName)
                    .toString()
                emitJsCallback("onSongUpdated", resJson)
            } catch (t: Throwable) {
                val errJson = JSONObject()
                    .put("ok", false)
                    .put("message", t.message ?: "Failed to save song")
                    .toString()
                emitJsCallback("onSongUpdated", errJson)
            }
        }
    }

    private fun emitJsCallback(fnName: String, jsonPayload: String) {
        runOnUiThread {
            val escaped = JSONObject.quote(jsonPayload)
            webView.evaluateJavascript("window.$fnName && window.$fnName($escaped);", null)
        }
    }

    private fun runPyAction(target: String, methodName: String, vararg args: Any) {
        thread(isDaemon = true) {
            val resJson = try {
                ensurePython().getModule("android_runner")
                    .callAttr(methodName, *args)
                    .toString()
            } catch (t: Throwable) {
                JSONObject()
                    .put("ok", false)
                    .put("target", target)
                    .put("message", t.message ?: "Action failed")
                    .toString()
            }
            emitJsCallback("onActionResult", resJson)
        }
    }

    inner class JxeBridge {
        private val prefs by lazy {
            getSharedPreferences("ftc_music_bot_cfg", Context.MODE_PRIVATE)
        }

        @JavascriptInterface
        fun getConfigJson(): String {
            return prefs.getString("config_json", "") ?: ""
        }

        @JavascriptInterface
        fun saveConfigJson(json: String) {
            prefs.edit().putString("config_json", json).apply()
        }

        @JavascriptInterface
        fun copyText(label: String, text: String) {
            runOnUiThread {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(label, text))
            }
        }

        @JavascriptInterface
        fun startBot(configJson: String) {
            saveConfigJson(configJson)
            val intent = Intent(this@MainActivity, BotForegroundService::class.java).apply {
                action = BotForegroundService.ACTION_START
                putExtra(BotForegroundService.EXTRA_CONFIG_JSON, configJson)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }

        @JavascriptInterface
        fun stopBot() {
            val intent = Intent(this@MainActivity, BotForegroundService::class.java).apply {
                action = BotForegroundService.ACTION_STOP
            }
            startService(intent)
        }

        @JavascriptInterface
        fun getBotStateJson(): String {
            return BotForegroundService.getStateJson(this@MainActivity)
        }

        @JavascriptInterface
        fun createSquad() = runPyAction("home", "create_squad_json")

        @JavascriptInterface
        fun joinSquad(code: String) = runPyAction("home", "join_squad_json", code)

        @JavascriptInterface
        fun openMic() = runPyAction("home", "open_mic_json")

        @JavascriptInterface
        fun switchNewGuest(region: String) = runPyAction("home", "switch_new_guest_json", filesDir.absolutePath, region)

        @JavascriptInterface
        fun playDefaultAudio() = runPyAction("music", "play_default_json", filesDir.absolutePath)

        @JavascriptInterface
        fun stopAudio() = runPyAction("music", "stop_audio_json")

        @JavascriptInterface
        fun createGuestAccounts(region: String, count: Int, customNick: String) {
            thread(isDaemon = true) {
                val resJson = try {
                    ensurePython().getModule("android_runner")
                        .callAttr("create_guests_json", filesDir.absolutePath, region, count, customNick)
                        .toString()
                } catch (t: Throwable) {
                    JSONObject().put("error", t.message ?: "Guest creation failed").toString()
                }
                emitJsCallback("onGuestsCreated", resJson)
            }
        }

        @JavascriptInterface
        fun pickAudioFile() {
            runOnUiThread { audioPickerLauncher.launch("audio/*") }
        }

        @JavascriptInterface
        fun openExternalUrl(url: String) {
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Throwable) {}
            }
        }
    }
}
