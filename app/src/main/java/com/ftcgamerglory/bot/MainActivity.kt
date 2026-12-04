package com.ftcgamerglory.bot

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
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
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    companion object {
        const val TELEGRAM_URL = FirebaseConfigManager.DEFAULT_CHANNEL_URL
        const val FIREBASE_POLL_INTERVAL_MS = 45000L
    }

    private lateinit var webView: WebView
    private lateinit var overlayBtn: TextView
    private lateinit var telegramGate: LinearLayout
    private lateinit var gateSubTv: TextView
    private lateinit var toolsModal: FrameLayout
    private lateinit var keepAwakeBtn: TextView

    // Un-dismissible Firebase Remote Update / App Lock Screen
    private lateinit var updateLockOverlay: LinearLayout
    private lateinit var lockTitleTv: TextView
    private lateinit var lockMsgTv: TextView
    private lateinit var lockJoinBtn: Button
    private lateinit var lockDownloadBtn: Button

    private var activeConfig: FirebaseAppConfig = FirebaseAppConfig()
    private var isAppLocked: Boolean = false

    private val handler = Handler(Looper.getMainLooper())
    private var serverLoaded = false
    private var telegramGateDismissed = false
    private var awaitingTelegramReturn = false
    private var keepScreenAwake = false
    private var initialLaunchHandled = false

    private val firebasePollRunnable = object : Runnable {
        override fun run() {
            refreshFirebaseConfigAsync(manual = false)
            handler.postDelayed(this, FIREBASE_POLL_INTERVAL_MS)
        }
    }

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
        fun openTools() {
            runOnUiThread {
                if (!isAppLocked) toolsModal.visibility = View.VISIBLE
            }
        }

        @JavascriptInterface
        fun openTelegram() {
            runOnUiThread { launchTelegramChannel() }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makeCircularLogo(sizeDp: Int, borderDp: Int = 2): FrameLayout {
        val sizePx = dp(sizeDp)
        val borderPx = dp(borderDp)
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#07090F"))
                setStroke(borderPx, Color.parseColor("#FF3B1D"))
            }
            setPadding(borderPx, borderPx, borderPx, borderPx)
        }
        val img = ImageView(this).apply {
            setImageResource(R.drawable.ic_ftc_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        frame.addView(img)
        return frame
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val outerFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#07090F"))
            fitsSystemWindows = true
        }

        val mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Native Top Bar with Locked FTC Emblem + Tools + Float Overlay CTA
        val nativeTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0E131F"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        val topLogo = makeCircularLogo(32, 2)
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(this).apply {
            text = "FTC GAMER GLORY"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8FAFC"))
        }
        val subTv = TextView(this).apply {
            text = "premium bot · 100M Credits"
            textSize = 10f
            setTextColor(Color.parseColor("#F59E0B"))
        }
        titleCol.addView(titleTv)
        titleCol.addView(subTv)

        val toolsBtn = TextView(this).apply {
            text = "Tools"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#141B2D"))
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                if (!isAppLocked) toolsModal.visibility = View.VISIBLE
            }
        }

        overlayBtn = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { triggerOverlayAndMinimize() }
        }

        nativeTopBar.addView(topLogo)
        nativeTopBar.addView(titleCol)
        nativeTopBar.addView(toolsBtn)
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
                        openSafeExternalUrl(url, allowTelegramScheme = true)
                        return true
                    }
                    return false
                }
            }
        }

        mainColumn.addView(nativeTopBar)
        mainColumn.addView(webView)

        // Native APK Features & Tools Modal
        toolsModal = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#CC03060C"))
            visibility = View.GONE
            setPadding(dp(20), dp(20), dp(20), dp(20))
            setOnClickListener { visibility = View.GONE }
        }

        val toolsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            setOnClickListener { }
        }

        val toolsTitle = TextView(this).apply {
            text = "FTC GAMER GLORY — APK Tools"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F59E0B"))
            setPadding(0, 0, 0, dp(12))
        }
        toolsCard.addView(toolsTitle)

        keepAwakeBtn = makeToolButton("Keep Screen Awake: OFF", "#141B2D", "#E2E8F0") {
            keepScreenAwake = !keepScreenAwake
            if (keepScreenAwake) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                keepAwakeBtn.text = "Keep Screen Awake: ON"
                keepAwakeBtn.setTextColor(Color.parseColor("#34D399"))
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                keepAwakeBtn.text = "Keep Screen Awake: OFF"
                keepAwakeBtn.setTextColor(Color.parseColor("#E2E8F0"))
            }
        }
        toolsCard.addView(keepAwakeBtn)

        toolsCard.addView(makeToolButton("Ignore Battery Optimization (Prevent Kill)", "#141B2D", "#FBBF24") {
            requestBatteryWhitelist()
        })
        toolsCard.addView(makeToolButton("Open Live Console (/index)", "#141B2D", "#7DD3FC") {
            toolsModal.visibility = View.GONE
            webView.loadUrl("http://127.0.0.1:20000/index")
        })
        toolsCard.addView(makeToolButton("Open Admin Panel (/admin-panel)", "#141B2D", "#F8FAFC") {
            toolsModal.visibility = View.GONE
            webView.loadUrl("http://127.0.0.1:20000/admin-panel")
        })
        toolsCard.addView(makeToolButton("Join Official Telegram Channel", "#141B2D", "#38BDF8") {
            toolsModal.visibility = View.GONE
            launchTelegramChannel()
        })
        toolsCard.addView(makeToolButton("Close Tools", "#F59E0B", "#07090F") {
            toolsModal.visibility = View.GONE
        })
        toolsModal.addView(toolsCard)

        // Stage 1: Pre-launch Telegram Gate Screen (Runs FIRST before bot dashboard)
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
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#FF3B1D"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val gateLogo = makeCircularLogo(92, 3).apply {
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(14)
        }

        val gateHeading = TextView(this).apply {
            text = "FTC GAMER GLORY premium bot"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8FAFC"))
            gravity = Gravity.CENTER
        }

        gateSubTv = TextView(this).apply {
            text = "Join our official Telegram channel first to unlock the bot:\n${activeConfig.channelUrl}"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(18))
        }

        val joinTgButton = Button(this).apply {
            text = "Join Telegram Channel"
            isAllCaps = false
            setTextColor(Color.parseColor("#07090F"))
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F59E0B"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener { launchTelegramChannel() }
        }

        val continueButton = Button(this).apply {
            text = "Continue to FTC Bot"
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
            setOnClickListener { unlockTelegramGate() }
        }

        gateCard.addView(gateLogo)
        gateCard.addView(gateHeading)
        gateCard.addView(gateSubTv)
        gateCard.addView(joinTgButton)
        gateCard.addView(continueButton)
        telegramGate.addView(gateCard)

        // Stage 0 (Topmost Un-dismissible Lock): Firebase Realtime Database Update Lock Screen
        updateLockOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#F705070D"))
            setPadding(dp(24), dp(24), dp(24), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { }
        }

        val lockCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(26), dp(22), dp(22))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadius = dp(22).toFloat()
                setStroke(dp(2), Color.parseColor("#EF4444"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val lockBadge = TextView(this).apply {
            text = "UPDATE AVAILABLE"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FCA5A5"))
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3B1219"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#EF4444"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(14)
            }
        }

        val lockLogo = makeCircularLogo(88, 3).apply {
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(14)
        }

        lockTitleTv = TextView(this).apply {
            text = FirebaseConfigManager.DEFAULT_TITLE
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F59E0B"))
            gravity = Gravity.CENTER
        }

        lockMsgTv = TextView(this).apply {
            text = FirebaseConfigManager.DEFAULT_MESSAGE
            textSize = 13.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(18))
            setLineSpacing(dp(4).toFloat(), 1f)
        }

        lockJoinBtn = Button(this).apply {
            text = "Join Telegram Channel"
            isAllCaps = false
            setTextColor(Color.parseColor("#07090F"))
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F59E0B"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener { openSafeExternalUrl(activeConfig.channelUrl, allowTelegramScheme = true) }
        }

        lockDownloadBtn = Button(this).apply {
            text = "Download Update"
            isAllCaps = false
            setTextColor(Color.parseColor("#07090F"))
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#10B981"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener { handleDownloadUpdateClick() }
        }

        val lockRetryBtn = Button(this).apply {
            text = "Refresh Update Status"
            isAllCaps = false
            setTextColor(Color.parseColor("#CBD5E1"))
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#141B2D"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            )
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Checking Firebase status...", Toast.LENGTH_SHORT).show()
                refreshFirebaseConfigAsync(manual = true)
            }
        }

        lockCard.addView(lockBadge)
        lockCard.addView(lockLogo)
        lockCard.addView(lockTitleTv)
        lockCard.addView(lockMsgTv)
        lockCard.addView(lockJoinBtn)
        lockCard.addView(lockDownloadBtn)
        lockCard.addView(lockRetryBtn)
        updateLockOverlay.addView(lockCard)

        outerFrame.addView(mainColumn)
        outerFrame.addView(toolsModal)
        outerFrame.addView(telegramGate)
        outerFrame.addView(updateLockOverlay)
        setContentView(outerFrame)

        webView.loadDataWithBaseURL(
            null,
            """
            <html><body style="background:#07090F;color:#F8FAFC;font-family:sans-serif;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;padding:24px;">
              <h2 style="margin:0 0 8px 0;font-size:18px;color:#F59E0B;">FTC GAMER GLORY premium bot</h2>
              <p style="margin:0;color:#94A3B8;font-size:13px;">Starting Python BR Rank Glory Engine on port 20000...</p>
            </body></html>
            """.trimIndent(),
            "text/html",
            "UTF-8",
            null
        )

        requestNotificationPermissionIfNeeded()
        updateOverlayButtonLabel()

        // Apply cached Firebase config immediately before launching background services
        val cached = FirebaseConfigManager.getCachedConfig(this)
        applyFirebaseConfig(cached)

        // Start polling Firebase Realtime Database every 45 seconds (30-60s range)
        handler.post(firebasePollRunnable)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isAppLocked || updateLockOverlay.visibility == View.VISIBLE) {
                    moveTaskToBack(true)
                    return
                }
                if (toolsModal.visibility == View.VISIBLE) {
                    toolsModal.visibility = View.GONE
                    return
                }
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

    private fun beginUnlockedStartupFlow() {
        if (initialLaunchHandled || isAppLocked) return
        initialLaunchHandled = true
        BotForegroundService.start(this)
        waitForServerAndLoad()
        // Immediately send user to Telegram channel BEFORE bot dashboard opens
        launchTelegramChannel()
    }

    private fun refreshFirebaseConfigAsync(manual: Boolean) {
        Thread {
            val result = FirebaseConfigManager.fetchAppConfig(applicationContext)
            handler.post {
                applyFirebaseConfig(result.config)
                if (manual) {
                    when {
                        !result.ok -> Toast.makeText(
                            this,
                            result.error ?: "Unable to reach Firebase",
                            Toast.LENGTH_SHORT
                        ).show()
                        result.config.enabled -> Toast.makeText(
                            this,
                            "App enabled! Unlocking bot...",
                            Toast.LENGTH_SHORT
                        ).show()
                        else -> Toast.makeText(
                            this,
                            "Update required — check Telegram or Download Update",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }.start()
    }

    private fun applyFirebaseConfig(config: FirebaseAppConfig) {
        activeConfig = config
        gateSubTv.text = "Join our official Telegram channel first to unlock the bot:\n${config.channelUrl}"

        val locked = !config.enabled
        isAppLocked = locked

        if (locked) {
            lockTitleTv.text = config.title.ifBlank { FirebaseConfigManager.DEFAULT_TITLE }
            lockMsgTv.text = config.message.ifBlank { FirebaseConfigManager.DEFAULT_MESSAGE }
            val hasUpdateLink = config.updateUrl.isNotEmpty()
            lockDownloadBtn.visibility = View.VISIBLE
            lockDownloadBtn.alpha = if (hasUpdateLink) 1.0f else 0.72f
            lockDownloadBtn.text = if (hasUpdateLink) "Download Update" else "Download via Telegram"
            updateLockOverlay.visibility = View.VISIBLE
            toolsModal.visibility = View.GONE
            telegramGate.visibility = View.GONE
            webView.onPause()
            BotForegroundService.stop(this)
        } else {
            updateLockOverlay.visibility = View.GONE
            webView.onResume()
            if (!initialLaunchHandled) {
                telegramGate.visibility = if (telegramGateDismissed) View.GONE else View.VISIBLE
                beginUnlockedStartupFlow()
            } else {
                if (!telegramGateDismissed) {
                    telegramGate.visibility = View.VISIBLE
                }
                if (!BotForegroundService.isRunning()) {
                    BotForegroundService.start(this)
                    serverLoaded = false
                    waitForServerAndLoad()
                }
            }
        }
    }

    private fun handleDownloadUpdateClick() {
        val url = FirebaseConfigManager.sanitizeExternalUrl(activeConfig.updateUrl, allowTelegramScheme = false)
        if (url.isNotEmpty()) {
            openSafeExternalUrl(url, allowTelegramScheme = false)
        } else {
            Toast.makeText(
                this,
                "Direct APK link not set yet — opening Telegram channel for update",
                Toast.LENGTH_SHORT
            ).show()
            openSafeExternalUrl(activeConfig.channelUrl, allowTelegramScheme = true)
        }
    }

    private fun openSafeExternalUrl(rawUrl: String, allowTelegramScheme: Boolean) {
        val safeUrl = FirebaseConfigManager.sanitizeExternalUrl(rawUrl, allowTelegramScheme)
            .ifEmpty { TELEGRAM_URL }
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(this, "Could not open link", Toast.LENGTH_SHORT).show()
        }
    }

    private fun unlockTelegramGate() {
        if (isAppLocked) return
        telegramGateDismissed = true
        telegramGate.visibility = View.GONE
    }

    private fun makeToolButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryWhitelist() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } else {
                Toast.makeText(this, "Battery optimization already bypassed", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Throwable) {
            Toast.makeText(this, "Open Battery settings manually if needed", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        updateOverlayButtonLabel()
        refreshFirebaseConfigAsync(manual = false)
        if (!isAppLocked && awaitingTelegramReturn) {
            awaitingTelegramReturn = false
            unlockTelegramGate()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(firebasePollRunnable)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isAppLocked && telegramGateDismissed && Settings.canDrawOverlays(this)) {
            OverlayLogService.show(this, expanded = false)
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isAppLocked && telegramGateDismissed && !isChangingConfigurations && !isFinishing && Settings.canDrawOverlays(this)) {
            OverlayLogService.show(this, expanded = false)
        }
    }

    private fun launchTelegramChannel() {
        if (isAppLocked) return
        awaitingTelegramReturn = true
        val target = FirebaseConfigManager.sanitizeExternalUrl(
            activeConfig.channelUrl,
            allowTelegramScheme = true
        ).ifEmpty { TELEGRAM_URL }
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            awaitingTelegramReturn = false
        }
    }

    private fun triggerOverlayAndMinimize() {
        if (isAppLocked) return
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
            cornerRadius = dp(9).toFloat()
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
        if (serverLoaded || isAppLocked) return
        Thread {
            while (!serverLoaded && !isAppLocked) {
                try {
                    val conn = (URL("http://127.0.0.1:20000/api/ping").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 800
                        readTimeout = 800
                    }
                    if (conn.responseCode == 200) {
                        serverLoaded = true
                        handler.post {
                            if (!isAppLocked) {
                                webView.loadUrl("http://127.0.0.1:20000/")
                            }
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
