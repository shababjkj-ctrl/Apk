package com.ftc.glory

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var offlineBar: LinearLayout
    private lateinit var bootOverlay: LinearLayout
    private lateinit var bootStatusText: TextView

    private val prefs by lazy { getSharedPreferences("ftc_prefs", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var loadedOnce = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        offlineBar = findViewById(R.id.offlineBar)
        bootOverlay = findViewById(R.id.bootOverlay)
        bootStatusText = findViewById(R.id.bootStatusText)

        findViewById<Button>(R.id.btnConfigure).setOnClickListener {
            promptServerUrl()
        }

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

        webView.addJavascriptInterface(FtcAndroidBridge(), "FtcAndroidBridge")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.contains("accounts.google.com") || url.contains("aistudio.google.com")) {
                    view?.loadUrl(getServerUrl())
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                offlineBar.visibility = View.GONE
                bootOverlay.visibility = View.GONE
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true && loadedOnce) {
                    offlineBar.visibility = View.VISIBLE
                }
            }
        }

        // Boot the real Python aiohttp + br_engine server inside Android
        PythonServerService.ensureStarted(applicationContext)
        waitForPythonAndLoad(0)
    }

    private fun getServerUrl(): String {
        val saved = prefs.getString("server_url", BuildConfig.DEFAULT_SERVER_URL)
            ?: BuildConfig.DEFAULT_SERVER_URL
        if (saved.isBlank() ||
            saved == "local" ||
            saved.contains("ais-dev-") ||
            saved.contains("ais-pre-")
        ) {
            return "http://127.0.0.1:20000"
        }
        return saved
    }

    private fun waitForPythonAndLoad(attempt: Int) {
        val target = getServerUrl().trimEnd('/')
        if (target != "http://127.0.0.1:20000") {
            loadedOnce = true
            webView.loadUrl(target)
            return
        }

        executor.execute {
            var ready = false
            try {
                val conn = (URL("$target/api/ping").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 800
                    readTimeout = 800
                }
                ready = conn.responseCode in 200..299
                conn.disconnect()
            } catch (_: Exception) {
            }

            handler.post {
                if (ready) {
                    loadedOnce = true
                    webView.loadUrl("$target/")
                } else {
                    val err = PythonServerService.startupError
                    if (!err.isNullOrBlank()) {
                        bootStatusText.text = "Python error: $err"
                    } else if (attempt < 75) {
                        handler.postDelayed({ waitForPythonAndLoad(attempt + 1) }, 350L)
                    } else {
                        bootOverlay.visibility = View.GONE
                        offlineBar.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun promptServerUrl() {
        val input = EditText(this).apply {
            setText(getServerUrl())
            hint = "http://127.0.0.1:20000"
        }
        AlertDialog.Builder(this)
            .setTitle("FTC Server Endpoint")
            .setMessage("Default is built-in Android Python server (http://127.0.0.1:20000):")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    prefs.edit().putString("server_url", url).apply()
                    offlineBar.visibility = View.GONE
                    loadedOnce = true
                    webView.loadUrl(url)
                }
            }
            .setNeutralButton("Built-in (20000)") { _, _ ->
                prefs.edit().putString("server_url", "http://127.0.0.1:20000").apply()
                offlineBar.visibility = View.GONE
                waitForPythonAndLoad(0)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    inner class FtcAndroidBridge {
        @JavascriptInterface
        fun isAndroidApk(): Boolean = true

        @JavascriptInterface
        fun hasOverlayPermission(): Boolean {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this@MainActivity)
        }

        @JavascriptInterface
        fun requestOverlayPermission() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                    Toast.makeText(this@MainActivity, "Allow Display Over Other Apps for FTC Overlay", Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface
        fun startOverlay(serverUrl: String) {
            runOnUiThread {
                if (!hasOverlayPermission()) {
                    requestOverlayPermission()
                    return@runOnUiThread
                }
                val targetUrl = if (serverUrl.isNotBlank() && !serverUrl.contains("ais-pre-") && !serverUrl.contains("ais-dev-")) {
                    serverUrl
                } else {
                    getServerUrl()
                }
                val intent = Intent(this@MainActivity, OverlayLogService::class.java).apply {
                    action = OverlayLogService.ACTION_START
                    putExtra(OverlayLogService.EXTRA_SERVER_URL, targetUrl)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
        }

        @JavascriptInterface
        fun stopOverlay() {
            runOnUiThread {
                stopService(Intent(this@MainActivity, OverlayLogService::class.java))
            }
        }

        @JavascriptInterface
        fun setServerUrl(url: String) {
            runOnUiThread {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    prefs.edit().putString("server_url", url).apply()
                    webView.loadUrl(url)
                }
            }
        }
    }
}
