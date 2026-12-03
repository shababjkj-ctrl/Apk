package com.ftcgamerglory.bot

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    companion object {
        const val TELEGRAM_URL = "https://t.me/FTCGamerCommunity"
    }

    private lateinit var webView: WebView
    private lateinit var overlayBtn: TextView
    private lateinit var telegramGate: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var serverLoaded = false
    private var telegramGateDismissed = false
    private var awaitingTelegramReturn = false

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val overlayPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        updateOverlayButtonLabel()
    }

    inner class AndroidOverlayBridge {
        @JavascriptInterface
        fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this@MainActivity)

        @JavascriptInterface
        fun requestOverlayPermission() {
            runOnUiThread { openOverlaySettings() }
        }

        @JavascriptInterface
        fun showOverlayAndMinimize() {
            runOnUiThread { triggerOverlayAndMinimize() }
        }

        @JavascriptInterface
        fun openTelegram() {
            runOnUiThread { launchTelegramChannel() }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val outerFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#07090F"))
        }

        val mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Permanent native top strip with obvious Float Overlay trigger
        val nativeTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0E131F"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        val titleTv = TextView(this).apply {
            text = "FTC GAMER GLORY premium bot"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8FAFC"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tgMiniBtn = TextView(this).apply {
            text = "Telegram"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#141B2D"))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { launchTelegramChannel() }
        }

        overlayBtn = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { triggerOverlayAndMinimize() }
        }

        nativeTopBar.addView(titleTv)
        nativeTopBar.addView(tgMiniBtn)
        nativeTopBar.addView(overlayBtn)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setBackgroundColor(Color.parseColor("#07090F"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            addJavascriptInterface(AndroidOverlayBridge(), "AndroidOverlay")
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString() ?: return false
                    if (url.startsWith("https://t.me/") || url.startsWith("tg://")) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        return true
                    }
                    return false
                }
            }
        }

        mainColumn.addView(nativeTopBar)
        mainColumn.addView(webView)

        // Pre-launch Telegram Gate Screen
        telegramGate = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#07090F"))
            setPadding(dp(24), dp(24), dp(24), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val gateCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(26), dp(22), dp(22))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // User-provided FTC artwork is used as the app's hero mark.
        val gateBadge = ImageView(this).apply {
            setImageResource(R.drawable.ic_ftc_art)
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(2), Color.parseColor("#FF4B18"))
            }
            clipToOutline = true
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(112), dp(112)).apply {
                bottomMargin = dp(18)
            }
        }

        val gateHeading = TextView(this).apply {
            text = "FTC GAMER GLORY premium bot"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8FAFC"))
            gravity = Gravity.CENTER
        }

        val gateSub = TextView(this).apply {
            text = "Join our official Telegram channel before launching the bot:\n$TELEGRAM_URL"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(18))
        }

        val joinTgButton = Button(this).apply {
            text = "Join Telegram Channel (@FTCGamerCommunity)"
            isAllCaps = false
            setTextColor(Color.parseColor("#07090F"))
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                colors = intArrayOf(Color.parseColor("#FF6A00"), Color.parseColor("#E32616"))
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#FFFFA36B"))
            }
            elevation = dp(5).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(50)
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener { launchTelegramChannel() }
        }

        val continueButton = Button(this).apply {
            text = "Continue to Bot"
            isAllCaps = false
            setTextColor(Color.parseColor("#6EE7B7"))
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#141B2D"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#10B981"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            )
            setOnClickListener {
                telegramGateDismissed = true
                telegramGate.visibility = View.GONE
            }
        }

        gateCard.addView(gateBadge)
        gateCard.addView(gateHeading)
        gateCard.addView(gateSub)
        gateCard.addView(joinTgButton)
        gateCard.addView(continueButton)
        telegramGate.addView(gateCard)

        outerFrame.addView(mainColumn)
        outerFrame.addView(telegramGate)
        setContentView(outerFrame)

        webView.loadDataWithBaseURL(
            null,
            """
            <html><body style="background:#07090F;color:#F8FAFC;font-family:sans-serif;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;padding:24px;">
              <div style="width:56px;height:56px;border-radius:14px;background:#F59E0B;color:#07090F;font-weight:800;font-size:20px;display:flex;align-items:center;justify-content:center;margin-bottom:16px;">FTC</div>
              <h2 style="margin:0 0 8px 0;font-size:18px;">FTC GAMER GLORY premium bot</h2>
              <p style="margin:0;color:#94A3B8;font-size:13px;">Starting local Python engine on port 20000...</p>
            </body></html>
            """.trimIndent(),
            "text/html",
            "UTF-8",
            null
        )

        requestNotificationPermissionIfNeeded()
        updateOverlayButtonLabel()
        BotForegroundService.start(this)
        waitForServerAndLoad()

        // Automatically open Telegram channel before user enters the bot
        launchTelegramChannel()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    if (Settings.canDrawOverlays(this@MainActivity)) {
                        OverlayLogService.show(this@MainActivity, expanded = false)
                    }
                    moveTaskToBack(true)
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        updateOverlayButtonLabel()
        if (awaitingTelegramReturn) {
            awaitingTelegramReturn = false
            telegramGateDismissed = true
            telegramGate.visibility = View.GONE
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (telegramGateDismissed && Settings.canDrawOverlays(this)) {
            OverlayLogService.show(this, expanded = false)
        }
    }

    override fun onStop() {
        super.onStop()
        if (telegramGateDismissed && !isChangingConfigurations && !isFinishing && Settings.canDrawOverlays(this)) {
            OverlayLogService.show(this, expanded = false)
        }
    }

    private fun launchTelegramChannel() {
        awaitingTelegramReturn = true
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(TELEGRAM_URL)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            awaitingTelegramReturn = false
        }
    }

    private fun triggerOverlayAndMinimize() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        OverlayLogService.show(this, expanded = false)
        moveTaskToBack(true)
    }

    private fun updateOverlayButtonLabel() {
        val granted = Settings.canDrawOverlays(this)
        overlayBtn.text = if (granted) "Float Overlay" else "Enable Overlay"
        overlayBtn.setTextColor(Color.parseColor("#07090F"))
        overlayBtn.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (granted) "#10B981" else "#F59E0B"))
            cornerRadius = dp(8).toFloat()
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        overlayPermLauncher.launch(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun waitForServerAndLoad() {
        if (serverLoaded) return
        Thread {
            while (!serverLoaded) {
                try {
                    val conn = (URL("http://127.0.0.1:20000/api/ping").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 800
                        readTimeout = 800
                    }
                    if (conn.responseCode == 200) {
                        serverLoaded = true
                        handler.post {
                            webView.loadUrl("http://127.0.0.1:20000/")
                        }
                        break
                    }
                    conn.disconnect()
                } catch (_: Throwable) {
                }
                try {
                    Thread.sleep(450)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.start()
    }
}
