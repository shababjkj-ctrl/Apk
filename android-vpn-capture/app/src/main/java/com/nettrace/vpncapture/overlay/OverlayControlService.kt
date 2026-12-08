package com.nettrace.vpncapture.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nettrace.vpncapture.MainActivity
import com.nettrace.vpncapture.R
import com.nettrace.vpncapture.storage.CaptureStore
import com.nettrace.vpncapture.vpn.NetTraceVpnService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

class OverlayControlService : Service() {

    companion object {
        const val ACTION_SHOW = "com.nettrace.vpncapture.OVERLAY_SHOW"
        const val ACTION_HIDE = "com.nettrace.vpncapture.OVERLAY_HIDE"
        const val EXTRA_AUTO_START_VPN = "extra_auto_start_vpn"

        private const val NOTIF_ID = 7072
        private const val CHANNEL_ID = "nettrace_overlay_channel"
    }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var tvTitle: TextView? = null
    private var tvCount: TextView? = null
    private var viewDot: View? = null
    private var rootContainer: LinearLayout? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        if (overlayView == null) {
            createOverlayBubble()
            CaptureStore.isOverlayRunning.value = true
            observeState()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 260
        }

        rootContainer = view.findViewById(R.id.overlayRoot)
        tvTitle = view.findViewById(R.id.tvOverlayTitle)
        tvCount = view.findViewById(R.id.tvOverlayCount)
        viewDot = view.findViewById(R.id.viewOverlayDot)

        view.findViewById<TextView>(R.id.btnOverlayClose).setOnClickListener {
            stopSelf()
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        params.x = initX + dx
                        params.y = initY + dy
                        try {
                            windowManager?.updateViewLayout(view, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        toggleVpnFromOverlay()
                    }
                    true
                }
                else -> false
            }
        }

        overlayView = view
        layoutParams = params
        windowManager?.addView(view, params)
        refreshBubbleUi(CaptureStore.stats.value)
    }

    private fun toggleVpnFromOverlay() {
        if (CaptureStore.isVpnRunning) {
            val stopIntent = Intent(this, NetTraceVpnService::class.java).apply {
                action = NetTraceVpnService.ACTION_STOP
            }
            startService(stopIntent)
            scope.launch {
                delay(200)
                refreshBubbleUi(CaptureStore.stats.value)
            }
        } else {
            val prep = VpnService.prepare(this)
            if (prep == null) {
                val startIntent = Intent(this, NetTraceVpnService::class.java).apply {
                    action = NetTraceVpnService.ACTION_START
                }
                ContextCompat.startForegroundService(this, startIntent)
                scope.launch {
                    delay(200)
                    refreshBubbleUi(CaptureStore.stats.value)
                }
            } else {
                val mainIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(EXTRA_AUTO_START_VPN, true)
                }
                startActivity(mainIntent)
            }
        }
    }

    private fun observeState() {
        scope.launch {
            CaptureStore.stats.collectLatest { stats ->
                refreshBubbleUi(stats)
            }
        }
        scope.launch {
            while (isActive) {
                refreshBubbleUi(CaptureStore.stats.value)
                delay(750)
            }
        }
    }

    private fun refreshBubbleUi(stats: CaptureStore.CaptureStats) {
        val active = CaptureStore.isVpnRunning
        if (active) {
            rootContainer?.setBackgroundResource(R.drawable.bg_overlay_active)
            viewDot?.setBackgroundResource(R.drawable.dot_active)
            tvTitle?.text = "VPN ON"
            tvTitle?.setTextColor(Color.parseColor("#34D399"))
            tvCount?.text = "U:${stats.udpCount} T:${stats.tcpCount}"
            tvCount?.setTextColor(Color.parseColor("#CBD5E1"))
        } else {
            rootContainer?.setBackgroundResource(R.drawable.bg_overlay_idle)
            viewDot?.setBackgroundResource(R.drawable.dot_idle)
            tvTitle?.text = "VPN OFF"
            tvTitle?.setTextColor(Color.parseColor("#F8FAFC"))
            tvCount?.text = "Tap to Start"
            tvCount?.setTextColor(Color.parseColor("#94A3B8"))
        }
    }

    override fun onDestroy() {
        CaptureStore.isOverlayRunning.value = false
        scope.cancel()
        overlayView?.let { v ->
            try {
                windowManager?.removeView(v)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Floating VPN Button",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val hideIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, OverlayControlService::class.java).apply { action = ACTION_HIDE },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("NetTrace Floating Button")
            .setContentText("Tap bubble anytime to toggle Free Fire VPN")
            .setContentIntent(openIntent)
            .addAction(0, "Hide", hideIntent)
            .setOngoing(true)
            .build()
    }
}
