package com.ftc.glory

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class OverlayLogService : Service() {

    companion object {
        const val ACTION_START = "com.ftc.glory.START_OVERLAY"
        const val EXTRA_SERVER_URL = "server_url"
        private const val CHANNEL_ID = "ftc_overlay_channel"
    }

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: View
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var bubbleContainer: View
    private lateinit var hudContainer: View
    private lateinit var hudMetrics: TextView
    private lateinit var hudLogsText: TextView
    private lateinit var hudLogScroll: ScrollView

    private var serverUrl: String = "local"
    private var localBaseUrl: String = ""
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var running = false

    private val pollTask = object : Runnable {
        override fun run() {
            if (!running) return
            fetchLiveLogs()
            handler.postDelayed(this, 2000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        localBaseUrl = LocalHttpServer.ensureStarted(applicationContext)
        createNotificationChannel()
        startForeground(101, buildNotification())

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = LayoutInflater.from(this).inflate(R.layout.overlay_logs_hud, null)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 28
            y = 180
        }

        bubbleContainer = overlayView.findViewById(R.id.bubbleContainer)
        hudContainer = overlayView.findViewById(R.id.hudContainer)
        hudMetrics = overlayView.findViewById(R.id.hudMetrics)
        hudLogsText = overlayView.findViewById(R.id.hudLogsText)
        hudLogScroll = overlayView.findViewById(R.id.hudLogScroll)

        attachDragListener(bubbleContainer, isBubble = true)
        attachDragListener(overlayView.findViewById(R.id.hudDragHeader), isBubble = false)

        overlayView.findViewById<Button>(R.id.btnMinimize).setOnClickListener {
            hudContainer.visibility = View.GONE
            bubbleContainer.visibility = View.VISIBLE
        }

        overlayView.findViewById<Button>(R.id.btnCloseOverlay).setOnClickListener {
            stopSelf()
        }

        overlayView.findViewById<Button>(R.id.btnPauseAll).setOnClickListener {
            triggerPauseAll()
        }

        windowManager.addView(overlayView, layoutParams)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incoming = intent?.getStringExtra(EXTRA_SERVER_URL)
        if (!incoming.isNullOrBlank()) {
            serverUrl = incoming.trimEnd('/')
        }
        if (!running) {
            running = true
            handler.post(pollTask)
        }
        return START_STICKY
    }

    private fun isLocalMode(): Boolean {
        return serverUrl.isBlank() ||
            serverUrl == "local" ||
            serverUrl == localBaseUrl ||
            serverUrl.contains("ais-pre-") ||
            serverUrl.contains("ais-dev-")
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(target: View, isBubble: Boolean) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        target.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 6 || kotlin.math.abs(dy) > 6) moved = true
                    layoutParams.x = initialX + dx
                    layoutParams.y = initialY + dy
                    windowManager.updateViewLayout(overlayView, layoutParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && isBubble) {
                        bubbleContainer.visibility = View.GONE
                        hudContainer.visibility = View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun fetchLiveLogs() {
        executor.execute {
            try {
                val json = if (isLocalMode()) {
                    LocalFtcEngine.getStats()
                } else {
                    val conn = (URL("$serverUrl/api/stats").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3000
                        readTimeout = 3000
                    }
                    JSONObject(conn.inputStream.bufferedReader().readText())
                }

                val online = json.optInt("total_online", 0)
                val totalBots = json.optInt("total_accounts", 0)
                val activeMatches = json.optInt("total_active_matches", 0)
                val glory = json.optLong("total_glory", 0L)
                val logsArr = json.optJSONArray("logs")
                val sb = StringBuilder()
                if (logsArr != null) {
                    val start = kotlin.math.max(0, logsArr.length() - 25)
                    for (i in start until logsArr.length()) {
                        val item = logsArr.optJSONObject(i) ?: continue
                        val t = item.optString("time", "")
                        val msg = item.optString("message", "")
                        sb.append("[").append(t).append("] ").append(msg).append("\n")
                    }
                }
                val finalLogs = if (sb.isNotEmpty()) sb.toString().trim() else "Connected · Waiting for squad logs..."
                handler.post {
                    hudMetrics.text = "Bots: $online/$totalBots · Live: $activeMatches · Glory: $glory"
                    hudLogsText.text = finalLogs
                    hudLogScroll.post { hudLogScroll.fullScroll(View.FOCUS_DOWN) }
                }
            } catch (_: Exception) {
                handler.post {
                    hudMetrics.text = "Reconnecting..."
                }
            }
        }
    }

    private fun triggerPauseAll() {
        executor.execute {
            try {
                if (isLocalMode()) {
                    LocalFtcEngine.pauseAllToggle()
                } else {
                    val conn = (URL("$serverUrl/api/account/pause_all").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 3000
                        readTimeout = 3000
                    }
                    conn.inputStream.close()
                }
                fetchLiveLogs()
            } catch (_: Exception) {
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FTC GLORY Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FTC GLORY V5")
            .setContentText("Floating log overlay is running")
            .setSmallIcon(R.drawable.ic_ftc_emblem)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(pollTask)
        executor.shutdownNow()
        if (::overlayView.isInitialized && overlayView.isAttachedToWindow) {
            windowManager.removeView(overlayView)
        }
        super.onDestroy()
    }
}
