package com.ftc.glory

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var offlineBar: LinearLayout
    private lateinit var localBaseUrl: String
    private val prefs by lazy { getSharedPreferences("ftc_prefs", Context.MODE_PRIVATE) }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        localBaseUrl = LocalHttpServer.ensureStarted(applicationContext)

        webView = findViewById(R.id.webView)
        offlineBar = findViewById(R.id.offlineBar)

        findViewById<Button>(R.id.btnConfigure).setOnClickListener {
            promptServerUrl()
        }

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

        webView.addJavascriptInterface(FtcAndroidBridge(), "FtcAndroidBridge")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                // Never allow Google / AI Studio auth redirects inside the standalone APK
                if (url.contains("accounts.google.com") || url.contains("aistudio.google.com")) {
                    view?.loadUrl(localBaseUrl)
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                offlineBar.visibility = View.GONE
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true && getTargetUrl() != localBaseUrl) {
                    offlineBar.visibility = View.VISIBLE
                }
            }
        }

        // Opens directly into the local built-in FTC GLORY V5 dashboard with zero login
        webView.loadUrl(getTargetUrl())
    }

    private fun getTargetUrl(): String {
        val saved = prefs.getString("server_url", BuildConfig.DEFAULT_SERVER_URL)
            ?: BuildConfig.DEFAULT_SERVER_URL
        if (saved.isBlank() ||
            saved == "local" ||
            saved.contains("ais-dev-") ||
            saved.contains("ais-pre-")
        ) {
            return localBaseUrl
        }
        return saved
    }

    private fun promptServerUrl() {
        val current = prefs.getString("server_url", "local") ?: "local"
        val input = EditText(this).apply {
            setText(if (current == "local") "" else current)
            hint = "Leave empty for Offline APK or enter http://127.0.0.1:20000"
        }
        AlertDialog.Builder(this)
            .setTitle("FTC Server Endpoint")
            .setMessage("Use built-in Offline APK mode or connect a Termux/VPS backend:")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isEmpty() || url == "local") {
                    prefs.edit().putString("server_url", "local").apply()
                    offlineBar.visibility = View.GONE
                    webView.loadUrl(localBaseUrl)
                } else if (url.startsWith("http://") || url.startsWith("https://")) {
                    prefs.edit().putString("server_url", url).apply()
                    offlineBar.visibility = View.GONE
                    webView.loadUrl(url)
                }
            }
            .setNeutralButton("Offline APK") { _, _ ->
                prefs.edit().putString("server_url", "local").apply()
                offlineBar.visibility = View.GONE
                webView.loadUrl(localBaseUrl)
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
                    localBaseUrl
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
                if (url == "local" || url.isBlank()) {
                    prefs.edit().putString("server_url", "local").apply()
                    webView.loadUrl(localBaseUrl)
                } else if (url.startsWith("http://") || url.startsWith("https://")) {
                    prefs.edit().putString("server_url", url).apply()
                    webView.loadUrl(url)
                }
            }
        }
    }
}
