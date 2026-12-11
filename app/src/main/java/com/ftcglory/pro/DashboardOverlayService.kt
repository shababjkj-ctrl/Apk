package com.ftcglory.pro

import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Floating launcher + full website dashboard. The WebView lives in the overlay window,
 * so opening it does not bring MainActivity to the foreground. */
class DashboardOverlayService : Service() {
    companion object {
        const val EXTRA_URL = "dashboard_url"
        private const val CHANNEL_ID = "ftc_dashboard_overlay"
        private const val NOTIFICATION_ID = 7314
        private const val CHANNEL_ID = "ftc_dashboard_overlay"
        private const val NOTIFICATION_ID = 7314
    }

    private lateinit var windowManager: WindowManager
    private var bubble: View? = null
    private var panel: View? = null
    private var dashboardWebView: WebView? = null
    private var currentUrl: String = ""
    private var expanded = false

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        currentUrl = intent?.getStringExtra(EXTRA_URL).orEmpty().ifBlank {
            getSharedPreferences("cloud_vault_prefs", MODE_PRIVATE).getString("deployed_url", currentUrl).orEmpty()
        }
        if (currentUrl.isBlank()) {
            Toast.makeText(this, "No saved dashboard URL", Toast.LENGTH_SHORT).show()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow Display over other apps first", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        if (bubble == null && panel == null) showBubble()
        return START_STICKY
    }

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun showBubble() {
        val button = TextView(this).apply {
            text = "FTC"
            textSize = 14f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(0, 229, 255))
            elevation = 12f
            contentDescription = "Open FTC GLORY PRO website dashboard"
            setOnClickListener { showDashboard() }
        }
        val params = WindowManager.LayoutParams(
            dp(58), dp(58), overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = dp(12); y = dp(180) }
        var downX = 0f; var downY = 0f; var moved = false
        button.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (downX - event.rawX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > dp(5) || kotlin.math.abs(dy) > dp(5)) moved = true
                    params.x += dx; params.y += dy; downX = event.rawX; downY = event.rawY
                    try { windowManager.updateViewLayout(v, params) } catch (_: Exception) { }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) showDashboard(); true }
                else -> true
            }
        }
        try {
            windowManager.addView(button, params)
            bubble = button
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun showDashboard() {
        if (expanded) return
        bubble?.let { try { windowManager.removeView(it) } catch (_: Exception) { } }
        bubble = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 13, 24))
            elevation = 18f
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(6), dp(5))
            setBackgroundColor(Color.rgb(0, 35, 48))
        }
        val title = TextView(this).apply {
            text = "FTC GLORY PRO  •  Dashboard"
            setTextColor(Color.WHITE); textSize = 13f
        }
        val minimize = Button(this).apply {
            text = "−"; textSize = 18f; isAllCaps = false
            setOnClickListener { collapseToBubble() }
        }
        val close = Button(this).apply {
            text = "×"; textSize = 18f; isAllCaps = false
            setOnClickListener { closeOverlay() }
        }
        bar.addView(title, LinearLayout.LayoutParams(0, dp(42), 1f))
        bar.addView(minimize, LinearLayout.LayoutParams(dp(48), dp(42)))
        bar.addView(close, LinearLayout.LayoutParams(dp(48), dp(42)))

        val web = WebView(this)
        dashboardWebView = web
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.databaseEnabled = true
        web.settings.cacheMode = WebSettings.LOAD_DEFAULT
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.javaScriptCanOpenWindowsAutomatically = true
        web.settings.setSupportMultipleWindows(true)
        web.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = WebViewClient()
        web.webChromeClient = WebChromeClient()
        web.loadUrl(currentUrl)

        root.addView(bar, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, dp(560), overlayType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER; softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE }
        makeDraggable(bar, params)
        try {
            windowManager.addView(root, params)
            panel = root
            expanded = true
        } catch (_: Exception) {
            web.destroy()
            dashboardWebView = null
            showBubble()
        }
    }

    private fun collapseToBubble() {
        removePanel()
        showBubble()
    }

    private fun closeOverlay() {
        removePanel()
        bubble?.let { try { windowManager.removeView(it) } catch (_: Exception) { } }
        bubble = null
        stopSelf()
    }

    private fun removePanel() {
        panel?.let { try { windowManager.removeView(it) } catch (_: Exception) { } }
        panel = null
        dashboardWebView?.apply { stopLoading(); loadUrl("about:blank"); destroy() }
        dashboardWebView = null
        expanded = false
    }

    private fun makeDraggable(view: View, params: WindowManager.LayoutParams) {
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = event.rawX; touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (touchX - event.rawX).toInt()
                    params.y = startY + (event.rawY - touchY).toInt()
                    try { windowManager.updateViewLayout(view.rootView, params) } catch (_: Exception) { }
                    true
                }
                else -> false
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "FTC floating dashboard", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("FTC GLORY PRO dashboard is active")
                .setContentText("Tap the floating FTC bubble to view your complete website dashboard")
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("FTC GLORY PRO dashboard is active")
                .setContentText("Tap the floating FTC bubble to view your complete website dashboard")
                .setOngoing(true)
                .build()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        removePanel()
        bubble?.let { try { windowManager.removeView(it) } catch (_: Exception) { } }
        bubble = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
