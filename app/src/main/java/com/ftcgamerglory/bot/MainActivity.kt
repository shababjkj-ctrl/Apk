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
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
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

    // Un-dismissible Firebase Remote Update / App Lock Screen
    private lateinit var updateLockOverlay: LinearLayout
    private lateinit var lockTitleTv: TextView
    private lateinit var lockMsgTv: TextView
    private lateinit var lockJoinBtn: Button
    private lateinit var lockDownloadBtn: Button

    // Un-dismissible Anti-Tamper / Permanent Device ID Ban Screen
    private lateinit var deviceBanOverlay: LinearLayout
    private lateinit var deviceBanIdTv: TextView
    private lateinit var deviceBanReasonTv: TextView

    private var activeConfig: FirebaseAppConfig = FirebaseAppConfig()
    private var isAppLocked: Boolean = false
    private var isDeviceBlocked: Boolean = false

    // Discreet In-APK Firebase Admin Panel (in-memory Bearer token only; never stored on disk)
    private lateinit var adminModalOverlay: FrameLayout
    private lateinit var adminAuthBox: LinearLayout
    private lateinit var adminControlBox: LinearLayout
    private lateinit var adminBackendInput: EditText
    private lateinit var adminPassInput: EditText
    private lateinit var adminAuthSubmitBtn: Button
    private lateinit var adminAuthStatusTv: TextView
    private lateinit var adminSessionBannerTv: TextView
    private lateinit var adminToggleEnabledBtn: Button
    private lateinit var adminTitleInput: EditText
    private lateinit var adminMsgInput: EditText
    private lateinit var adminChannelInput: EditText
    private lateinit var adminUpdateUrlInput: EditText
    private lateinit var adminSaveBtn: Button
    private lateinit var adminSaveStatusTv: TextView
    private lateinit var adminLockSessionBtn: Button
    private lateinit var adminBlockedListBox: LinearLayout
    private lateinit var adminDeviceIdInput: EditText
    private lateinit var adminBlockedStatusTv: TextView

    private var adminSessionToken: String? = null
    private var adminBackendConfigured: Boolean? = null
    private var adminFirebaseWriteReady: Boolean = false
    private var adminDraftEnabled: Boolean = true

    private val handler = Handler(Looper.getMainLooper())
    private var serverLoaded = false
    private var telegramGateDismissed = false
    private var awaitingTelegramReturn = false
    private var initialLaunchHandled = false

    private val firebasePollRunnable = object : Runnable {
        override fun run() {
            refreshSecurityAsync(manual = false)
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

        // Native Top Bar with Locked FTC Emblem + Float Overlay CTA (No Tools option)
        val nativeTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0E131F"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        val topLogo = makeCircularLogo(32, 2).apply {
            isLongClickable = true
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                openFirebaseAdminModal()
                true
            }
        }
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

        overlayBtn = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { triggerOverlayAndMinimize() }
        }

        nativeTopBar.addView(topLogo)
        nativeTopBar.addView(titleCol)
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
            setDownloadListener { url, _, _, _, _ ->
                val safeUrl = FirebaseConfigManager.sanitizeExternalUrl(url, allowTelegramScheme = false)
                if (safeUrl.isNotEmpty()) {
                    openSafeExternalUrl(safeUrl, allowTelegramScheme = false)
                } else {
                    Toast.makeText(this@MainActivity, "Unsupported download link", Toast.LENGTH_SHORT).show()
                }
            }
        }

        mainColumn.addView(nativeTopBar)
        mainColumn.addView(webView)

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
            isLongClickable = true
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                openFirebaseAdminModal()
                true
            }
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
            isLongClickable = true
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                openFirebaseAdminModal()
                true
            }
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

        adminModalOverlay = buildFirebaseAdminModal()
        deviceBanOverlay = buildDeviceBanOverlay()

        outerFrame.addView(mainColumn)
        outerFrame.addView(telegramGate)
        outerFrame.addView(updateLockOverlay)
        outerFrame.addView(adminModalOverlay)
        outerFrame.addView(deviceBanOverlay)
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

        // Enforce Anti-Tamper & Device Block synchronously BEFORE any bot startup
        val localSecurity = SecurityGuard.evaluateLocalSecurity(this)
        applyDeviceSecurityState(localSecurity)

        // Apply cached Firebase config immediately if device is allowed
        if (!isDeviceBlocked) {
            val cached = FirebaseConfigManager.getCachedConfig(this)
            applyFirebaseConfig(cached)
        }

        // Start polling Firebase Realtime Database & Security Blocklist every 45 seconds
        handler.post(firebasePollRunnable)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isDeviceBlocked || deviceBanOverlay.visibility == View.VISIBLE) {
                    finishAffinity()
                    return
                }
                if (adminModalOverlay.visibility == View.VISIBLE) {
                    closeFirebaseAdminModal()
                    return
                }
                if (isAppLocked || updateLockOverlay.visibility == View.VISIBLE) {
                    moveTaskToBack(true)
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

    private fun buildDeviceBanOverlay(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#FC04060B"))
            setPadding(dp(24), dp(24), dp(24), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { }
        }

        val card = LinearLayout(this).apply {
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

        val badge = TextView(this).apply {
            text = "SECURITY ALERT · DEVICE BLOCKED"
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

        val heading = TextView(this).apply {
            text = "Device Permanently Blocked"
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#EF4444"))
            gravity = Gravity.CENTER
        }

        deviceBanReasonTv = TextView(this).apply {
            text = "App tampering or unauthorized modification was detected on this device. All bot functions are disabled."
            textSize = 13f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(12))
            setLineSpacing(dp(4).toFloat(), 1f)
        }

        deviceBanIdTv = TextView(this).apply {
            text = "DEVICE ID: ..."
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#F59E0B"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#07090F"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(16)
            }
            gravity = Gravity.CENTER
        }

        val uninstallBtn = Button(this).apply {
            text = "Uninstall Blocked APK Now"
            isAllCaps = false
            setTextColor(Color.parseColor("#FFFFFF"))
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EF4444"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener {
                SecurityGuard.launchSystemUninstallPrompt(this@MainActivity)
            }
        }

        val recheckBtn = Button(this).apply {
            text = "Recheck Device Status"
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
                Toast.makeText(this@MainActivity, "Checking security status...", Toast.LENGTH_SHORT).show()
                refreshSecurityAsync(manual = true)
            }
        }

        card.addView(badge)
        card.addView(heading)
        card.addView(deviceBanReasonTv)
        card.addView(deviceBanIdTv)
        card.addView(uninstallBtn)
        card.addView(recheckBtn)
        root.addView(card)
        return root
    }

    private fun refreshSecurityAsync(manual: Boolean) {
        Thread {
            val state = SecurityGuard.checkRemoteDeviceBan(applicationContext)
            handler.post {
                applyDeviceSecurityState(state)
                if (manual && state.blocked) {
                    Toast.makeText(
                        this,
                        "Device ID ${state.deviceId} is blocked (${state.reason})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }.start()
    }

    private fun applyDeviceSecurityState(state: DeviceSecurityState) {
        if (state.blocked) {
            isDeviceBlocked = true
            isAppLocked = true
            deviceBanIdTv.text = "DEVICE ID: ${state.deviceId}"
            deviceBanReasonTv.text =
                "Unauthorized modification, hooking, or device ban detected (${state.reason}). Even after re-downloading, this device stays blocked."
            deviceBanOverlay.visibility = View.VISIBLE
            updateLockOverlay.visibility = View.GONE
            telegramGate.visibility = View.GONE
            adminModalOverlay.visibility = View.GONE
            webView.onPause()
            BotForegroundService.stop(this)
            if (SecurityGuard.shouldAutoPromptUninstallOnce(this)) {
                handler.postDelayed({
                    if (!isFinishing && isDeviceBlocked) {
                        SecurityGuard.launchSystemUninstallPrompt(this)
                    }
                }, 450L)
            }
        } else if (isDeviceBlocked && !state.activeTamperDetected) {
            isDeviceBlocked = false
            deviceBanOverlay.visibility = View.GONE
            applyFirebaseConfig(activeConfig)
        }
    }

    private fun beginUnlockedStartupFlow() {
        if (initialLaunchHandled || isAppLocked || isDeviceBlocked) return
        initialLaunchHandled = true
        BotForegroundService.start(this)
        waitForServerAndLoad()
        // Immediately send user to Telegram channel BEFORE bot dashboard opens
        launchTelegramChannel()
    }

    private fun refreshFirebaseConfigAsync(manual: Boolean) {
        if (isDeviceBlocked) return
        Thread {
            val result = FirebaseConfigManager.fetchAppConfig(applicationContext)
            handler.post {
                if (!isDeviceBlocked) {
                    applyFirebaseConfig(result.config)
                }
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
        if (isDeviceBlocked) {
            BotForegroundService.stop(this)
            return
        }
        activeConfig = config
        gateSubTv.text = "Join our official Telegram channel first to unlock the bot:\n${config.channelUrl}"

        val isAdminDevice = getSharedPreferences("ftc_firebase_admin_prefs", MODE_PRIVATE).getBoolean("admin_device", false)
        val locked = !config.enabled && !isAdminDevice
        isAppLocked = locked

        if (locked) {
            lockTitleTv.text = config.title.ifBlank { FirebaseConfigManager.DEFAULT_TITLE }
            lockMsgTv.text = config.message.ifBlank { FirebaseConfigManager.DEFAULT_MESSAGE }
            val hasUpdateLink = config.updateUrl.isNotEmpty()
            lockDownloadBtn.visibility = View.VISIBLE
            lockDownloadBtn.alpha = if (hasUpdateLink) 1.0f else 0.72f
            lockDownloadBtn.text = if (hasUpdateLink) "Download Update" else "Download via Telegram"
            updateLockOverlay.visibility = View.VISIBLE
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
        if (isAppLocked || isDeviceBlocked) return
        telegramGateDismissed = true
        telegramGate.visibility = View.GONE
    }

    override fun onResume() {
        super.onResume()
        updateOverlayButtonLabel()
        val localSecurity = SecurityGuard.evaluateLocalSecurity(this)
        applyDeviceSecurityState(localSecurity)
        refreshSecurityAsync(manual = false)
        refreshFirebaseConfigAsync(manual = false)
        if (!isAppLocked && !isDeviceBlocked && awaitingTelegramReturn) {
            awaitingTelegramReturn = false
            unlockTelegramGate()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(firebasePollRunnable)
        adminSessionToken = null
    }

    private fun makeAdminLabel(textStr: String): TextView {
        return TextView(this).apply {
            text = textStr
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(8), 0, dp(4))
        }
    }

    private fun makeAdminInput(hintText: String, isPassword: Boolean = false): EditText {
        return EditText(this).apply {
            hint = hintText
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13f
            setSingleLine(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#07090F"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            if (isPassword) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun buildFirebaseAdminModal(): FrameLayout {
        val backdrop = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#EA04060B"))
            setPadding(dp(16), dp(20), dp(16), dp(20))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { }
        }

        val scroll = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // Header Row
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val headerTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerTextCol.addView(TextView(this).apply {
            text = "FTC Firebase Admin Panel"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F59E0B"))
        })
        headerTextCol.addView(TextView(this).apply {
            text = "Firebase Authentication -> Realtime Database (/appConfig)"
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
        })

        adminLockSessionBtn = Button(this).apply {
            text = "Lock"
            isAllCaps = false
            visibility = View.GONE
            textSize = 11f
            setTextColor(Color.parseColor("#FCA5A5"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3B1219"))
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(34)
            ).apply {
                rightMargin = dp(6)
            }
            setOnClickListener { lockAdminSession() }
        }

        val closeBtn = Button(this).apply {
            text = "Close"
            isAllCaps = false
            textSize = 11f
            setTextColor(Color.parseColor("#E2E8F0"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#141B2D"))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            setPadding(dp(12), 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(34)
            )
            setOnClickListener { closeFirebaseAdminModal() }
        }

        headerRow.addView(headerTextCol)
        headerRow.addView(adminLockSessionBtn)
        headerRow.addView(closeBtn)
        card.addView(headerRow)

        // Auth Section (No hardcoded password in APK; verified server-side only)
        adminAuthBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        adminAuthBox.addView(makeAdminLabel("Firebase Admin Email"))
        adminBackendInput = makeAdminInput("your-admin-email@example.com")
        adminAuthBox.addView(adminBackendInput)

        adminAuthBox.addView(makeAdminLabel("Firebase Admin Password"))
        adminPassInput = makeAdminInput("Firebase Authentication password", isPassword = true)
        adminAuthBox.addView(adminPassInput)

        adminAuthSubmitBtn = Button(this).apply {
            text = "Sign In to Firebase Admin"
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#07090F"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F59E0B"))
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply {
                topMargin = dp(12)
            }
            setOnClickListener { submitAdminPasscodeAsync() }
        }
        adminAuthBox.addView(adminAuthSubmitBtn)

        adminAuthStatusTv = TextView(this).apply {
            text = "Sign in with the admin user created in Firebase Authentication."
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(8), 0, dp(4))
        }
        adminAuthBox.addView(adminAuthStatusTv)

        val openConsoleBtn = Button(this).apply {
            text = "Open Firebase Console in Browser"
            isAllCaps = false
            textSize = 11.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0B101B"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40)
            ).apply {
                topMargin = dp(8)
            }
            setOnClickListener {
                openSafeExternalUrl("https://console.firebase.google.com/", allowTelegramScheme = false)
            }
        }
        adminAuthBox.addView(openConsoleBtn)

        // Authenticated Controls Section
        adminControlBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        adminSessionBannerTv = TextView(this).apply {
            text = "Authenticated"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#6EE7B7"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#064E3B"))
                cornerRadius = dp(8).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }
        adminControlBox.addView(adminSessionBannerTv)

        adminToggleEnabledBtn = Button(this).apply {
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply {
                bottomMargin = dp(6)
            }
            setOnClickListener {
                adminDraftEnabled = !adminDraftEnabled
                renderAdminEnabledToggle()
            }
        }
        adminControlBox.addView(adminToggleEnabledBtn)

        adminControlBox.addView(makeAdminLabel("Update Title (title)"))
        adminTitleInput = makeAdminInput("UPDATE AVAILABLE")
        adminControlBox.addView(adminTitleInput)

        adminControlBox.addView(makeAdminLabel("Update Message (message)"))
        adminMsgInput = makeAdminInput("Join our Telegram channel for the latest update.")
        adminControlBox.addView(adminMsgInput)

        adminControlBox.addView(makeAdminLabel("Telegram Channel URL (channelUrl)"))
        adminChannelInput = makeAdminInput("https://t.me/FTCGamerCommunity")
        adminControlBox.addView(adminChannelInput)

        adminControlBox.addView(makeAdminLabel("APK Download URL (updateUrl - optional)"))
        adminUpdateUrlInput = makeAdminInput("https://...")
        adminControlBox.addView(adminUpdateUrlInput)

        adminSaveBtn = Button(this).apply {
            text = "Save & Push to Firebase RTDB"
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#07090F"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F59E0B"))
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply {
                topMargin = dp(14)
            }
            setOnClickListener { pushAdminConfigAsync() }
        }
        adminControlBox.addView(adminSaveBtn)

        adminSaveStatusTv = TextView(this).apply {
            text = ""
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(8), 0, 0)
        }
        adminControlBox.addView(adminSaveStatusTv)

        adminControlBox.addView(makeAdminLabel("Blocked Devices"))
        val blockedHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        adminBlockedStatusTv = TextView(this).apply {
            text = "Sign in to view blocked devices."
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val refreshBlockedBtn = Button(this).apply {
            text = "Refresh"
            isAllCaps = false
            textSize = 11f
            setOnClickListener { refreshBlockedDevicesAsync() }
        }
        blockedHeader.addView(adminBlockedStatusTv)
        blockedHeader.addView(refreshBlockedBtn)
        adminControlBox.addView(blockedHeader)
        adminDeviceIdInput = makeAdminInput("Enter 24-character Device ID")
        adminControlBox.addView(adminDeviceIdInput)
        val manualBlockBtn = Button(this).apply {
            text = "Block Device ID"
            isAllCaps = false
            textSize = 11f
            setOnClickListener { blockDeviceFromAdminAsync() }
        }
        adminControlBox.addView(manualBlockBtn)
        adminBlockedListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        adminControlBox.addView(adminBlockedListBox)

        card.addView(adminAuthBox)
        card.addView(adminControlBox)
        scroll.addView(card)
        backdrop.addView(scroll)
        return backdrop
    }

    private fun openFirebaseAdminModal() {
        if (isDeviceBlocked) return
        syncAdminFormFromActiveConfig()
        renderAdminModalState()
        adminModalOverlay.visibility = View.VISIBLE
    }

    private fun closeFirebaseAdminModal() {
        adminModalOverlay.visibility = View.GONE
        adminPassInput.setText("")
    }

    private fun syncAdminFormFromActiveConfig() {
        adminDraftEnabled = activeConfig.enabled
        renderAdminEnabledToggle()
        adminTitleInput.setText(activeConfig.title)
        adminMsgInput.setText(activeConfig.message)
        adminChannelInput.setText(activeConfig.channelUrl)
        adminUpdateUrlInput.setText(activeConfig.updateUrl)
    }

    private fun renderAdminEnabledToggle() {
        if (adminDraftEnabled) {
            adminToggleEnabledBtn.text = "APP UNLOCKED (enabled: true) — Tap to Lock"
            adminToggleEnabledBtn.setTextColor(Color.parseColor("#07090F"))
            adminToggleEnabledBtn.background = GradientDrawable().apply {
                setColor(Color.parseColor("#10B981"))
                cornerRadius = dp(10).toFloat()
            }
        } else {
            adminToggleEnabledBtn.text = "APP LOCKED / UPDATE SCREEN (enabled: false)"
            adminToggleEnabledBtn.setTextColor(Color.parseColor("#FFFFFF"))
            adminToggleEnabledBtn.background = GradientDrawable().apply {
                setColor(Color.parseColor("#EF4444"))
                cornerRadius = dp(10).toFloat()
            }
        }
    }

    private fun renderAdminModalState() {
        val authed = !adminSessionToken.isNullOrBlank()
        adminAuthBox.visibility = if (authed) View.GONE else View.VISIBLE
        adminControlBox.visibility = if (authed) View.VISIBLE else View.GONE
        adminLockSessionBtn.visibility = if (authed) View.VISIBLE else View.GONE
        adminAuthSubmitBtn.text = if (adminBackendConfigured == false) {
            "Claim & Unlock Admin"
        } else {
            "Unlock Admin Panel"
        }
        if (authed) {
            adminSessionBannerTv.text = if (adminFirebaseWriteReady) {
                "Authenticated · Firebase RTDB Admin Ready"
            } else {
                "Signed in, but this email is not the configured admin email."
            }
        }
    }

    private fun lockAdminSession() {
        adminSessionToken = null
        adminPassInput.setText("")
        adminSaveStatusTv.text = ""
        renderAdminModalState()
    }

    private fun checkBackendStatusAsync() {
        val rawUrl = adminBackendInput.text?.toString().orEmpty()
        val cleanUrl = FirebaseAdminClient.saveBackendUrl(this, rawUrl)
        if (cleanUrl.isEmpty()) {
            adminAuthStatusTv.setTextColor(Color.parseColor("#FCA5A5"))
            adminAuthStatusTv.text = "Enter a valid public https:// backend URL."
            return
        }
        adminAuthStatusTv.setTextColor(Color.parseColor("#FCD34D"))
        adminAuthStatusTv.text = "Checking Trusted Backend..."
        Thread {
            val status = FirebaseAdminClient.fetchAdminStatus(cleanUrl, adminSessionToken)
            handler.post {
                if (status.ok) {
                    adminBackendConfigured = status.configured
                    adminFirebaseWriteReady = true
                    adminAuthStatusTv.setTextColor(Color.parseColor("#6EE7B7"))
                    adminAuthStatusTv.text = if (status.configured) {
                        "Backend online. Enter your Admin passcode to unlock."
                    } else {
                        "Backend online (First-Run). Enter a new Admin passcode to claim & lock."
                    }
                    renderAdminModalState()
                } else {
                    adminAuthStatusTv.setTextColor(Color.parseColor("#FCA5A5"))
                    adminAuthStatusTv.text = status.error ?: "Unable to connect to backend."
                }
            }
        }.start()
    }

    private fun submitAdminPasscodeAsync() {
        val email = adminBackendInput.text?.toString()?.trim().orEmpty()
        val password = adminPassInput.text?.toString().orEmpty()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches() || password.length < 6) {
            adminAuthStatusTv.setTextColor(Color.parseColor("#FCA5A5"))
            adminAuthStatusTv.text = "Enter a valid Firebase admin email and password."
            return
        }
        adminAuthSubmitBtn.isEnabled = false
        adminAuthStatusTv.setTextColor(Color.parseColor("#FCD34D"))
        adminAuthStatusTv.text = "Signing in to Firebase..."
        Thread {
            val authRes = FirebaseDirectAdminClient.signIn(email, password)
            handler.post {
                adminAuthSubmitBtn.isEnabled = true
                if (authRes.ok && authRes.token.isNotBlank()) {
                    adminSessionToken = authRes.token
                    val configuredAdmin = BuildConfig.FIREBASE_ADMIN_EMAIL.trim().equals(email, ignoreCase = true)
                    if (configuredAdmin) {
                        getSharedPreferences("ftc_firebase_admin_prefs", MODE_PRIVATE).edit().putBoolean("admin_device", true).apply()
                    }
                    adminFirebaseWriteReady = configuredAdmin
                    adminPassInput.setText("")
                    adminAuthStatusTv.text = ""
                    adminSaveStatusTv.text = "Firebase admin authenticated."
                    syncAdminFormFromActiveConfig()
                    renderAdminModalState()
                    refreshBlockedDevicesAsync()
                } else {
                    adminAuthStatusTv.setTextColor(Color.parseColor("#FCA5A5"))
                    adminAuthStatusTv.text = authRes.error ?: "Firebase sign-in failed."
                }
            }
        }.start()
    }

    private fun pushAdminConfigAsync() {
        val token = adminSessionToken.orEmpty()
        if (token.isEmpty()) {
            lockAdminSession()
            return
        }

        val draft = FirebaseAppConfig(
            enabled = adminDraftEnabled,
            title = adminTitleInput.text?.toString()?.trim().orEmpty().ifEmpty { FirebaseConfigManager.DEFAULT_TITLE },
            message = adminMsgInput.text?.toString()?.trim().orEmpty(),
            channelUrl = adminChannelInput.text?.toString()?.trim().orEmpty().ifEmpty { FirebaseConfigManager.DEFAULT_CHANNEL_URL },
            updateUrl = adminUpdateUrlInput.text?.toString()?.trim().orEmpty()
        )

        adminSaveBtn.isEnabled = false
        adminSaveStatusTv.setTextColor(Color.parseColor("#FCD34D"))
        adminSaveStatusTv.text = "Pushing update to Firebase RTDB..."

        Thread {
            val pushRes = FirebaseDirectAdminClient.saveConfig(token, draft)
            handler.post {
                adminSaveBtn.isEnabled = true
                if (pushRes.unauthorized) {
                    adminSessionToken = null
                    adminAuthStatusTv.setTextColor(Color.parseColor("#FCA5A5"))
                    adminAuthStatusTv.text = pushRes.error ?: "Session expired. Unlock again."
                    renderAdminModalState()
                    return@post
                }
                if (pushRes.ok && pushRes.config != null) {
                    applyFirebaseConfig(pushRes.config)
                    syncAdminFormFromActiveConfig()
                    adminSaveStatusTv.setTextColor(Color.parseColor("#6EE7B7"))
                    adminSaveStatusTv.text = pushRes.notice
                    refreshFirebaseConfigAsync(manual = false)
                    Toast.makeText(this, pushRes.notice, Toast.LENGTH_SHORT).show()
                } else {
                    adminSaveStatusTv.setTextColor(Color.parseColor("#FCA5A5"))
                    adminSaveStatusTv.text = pushRes.error ?: "Failed to save remote config."
                }
            }
        }.start()
    }

    private fun refreshBlockedDevicesAsync() {
        val token = adminSessionToken.orEmpty()
        if (token.isBlank() || !adminFirebaseWriteReady) return
        adminBlockedStatusTv.text = "Loading blocked devices..."
        Thread {
            val result = FirebaseDirectAdminClient.fetchBlockedDevices(token)
            handler.post {
                adminBlockedListBox.removeAllViews()
                if (!result.ok) {
                    adminBlockedStatusTv.text = result.error ?: "Could not load devices."
                    if (result.unauthorized) lockAdminSession()
                    return@post
                }
                adminBlockedStatusTv.text = "${result.devices.size} blocked device(s)"
                if (result.devices.isEmpty()) {
                    adminBlockedListBox.addView(TextView(this).apply {
                        text = "No blocked devices found."
                        textSize = 12f
                        setTextColor(Color.parseColor("#94A3B8"))
                        setPadding(0, dp(8), 0, dp(8))
                    })
                    return@post
                }
                result.devices.forEach { device ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#141B2D"))
                            cornerRadius = dp(9).toFloat()
                        }
                        val params = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        params.bottomMargin = dp(7)
                        layoutParams = params
                    }
                    row.addView(TextView(this).apply {
                        text = "Device ID: ${device.deviceId}"
                        textSize = 11.5f
                        typeface = Typeface.MONOSPACE
                        setTextColor(Color.parseColor("#F8FAFC"))
                    })
                    row.addView(TextView(this).apply {
                        text = "Reason: ${device.reason}" + if (device.blockedAt.isNotBlank()) "\\nBlocked: ${device.blockedAt}" else ""
                        textSize = 10.5f
                        setTextColor(Color.parseColor("#FCA5A5"))
                        setPadding(0, dp(3), 0, dp(5))
                    })
                    val unblock = Button(this).apply {
                        text = "Unblock Device"
                        isAllCaps = false
                        textSize = 11f
                        setOnClickListener { unblockDeviceAsync(device.deviceId, this) }
                    }
                    row.addView(unblock)
                    adminBlockedListBox.addView(row)
                }
            }
        }.start()
    }

    private fun blockDeviceFromAdminAsync() {
        val deviceId = adminDeviceIdInput.text?.toString()?.trim().orEmpty()
        val token = adminSessionToken.orEmpty()
        if (token.isBlank()) {
            lockAdminSession()
            return
        }
        if (!deviceId.matches(Regex("^[A-Fa-f0-9]{24}$"))) {
            adminBlockedStatusTv.text = "Device ID must be 24 hexadecimal characters."
            return
        }
        adminBlockedStatusTv.text = "Blocking device..."
        Thread {
            val result = FirebaseDirectAdminClient.blockDevice(token, deviceId)
            handler.post {
                if (result.ok) {
                    adminDeviceIdInput.setText("")
                    Toast.makeText(this, "Device blocked: $deviceId", Toast.LENGTH_SHORT).show()
                    refreshBlockedDevicesAsync()
                } else {
                    adminBlockedStatusTv.text = result.error ?: "Block failed."
                    if (result.unauthorized) lockAdminSession()
                }
            }
        }.start()
    }

    private fun unblockDeviceAsync(deviceId: String, button: Button) {
        val token = adminSessionToken.orEmpty()
        if (token.isBlank()) {
            lockAdminSession()
            return
        }
        button.isEnabled = false
        button.text = "Unblocking..."
        Thread {
            val result = FirebaseDirectAdminClient.unblockDevice(token, deviceId)
            handler.post {
                if (result.ok) {
                    Toast.makeText(this, "Device unblocked: $deviceId", Toast.LENGTH_SHORT).show()
                    refreshBlockedDevicesAsync()
                } else {
                    button.isEnabled = true
                    button.text = "Unblock Device"
                    adminBlockedStatusTv.text = result.error ?: "Unblock failed."
                    if (result.unauthorized) lockAdminSession()
                }
            }
        }.start()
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
                                webView.loadUrl("http://127.0.0.1:20000/dashboard")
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
