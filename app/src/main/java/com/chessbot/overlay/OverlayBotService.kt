package com.chessbot.overlay

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OverlayBotService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var config: BotConfig
    private val engine = ChessEngine()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    private var captureManager: ScreenCaptureManager? = null
    private var overlayView: View? = null
    private var calibrationView: BoardCalibrationView? = null

    private lateinit var statusLabel: TextView
    private lateinit var aiBtn: TextView
    private lateinit var autoBtn: TextView
    private lateinit var sideBtn: TextView

    private var isAutoMode = false
    private var isBusy = false
    private var lastBoardSignatures: FloatArray? = null
    private var autoJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        config = BotConfig(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val dataIntent = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)

        if (resultCode == Activity.RESULT_OK && dataIntent != null && captureManager == null) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, dataIntent)
            if (projection != null) {
                captureManager = ScreenCaptureManager(this, projection)
            }
        }

        if (overlayView == null) {
            showFloatingOverlay()
        }
        return START_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingOverlay() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(18, 12, 18, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB0F172A"))
                cornerRadius = 42f
                setStroke(2, Color.parseColor("#334155"))
            }
        }

        val dragHandle = TextView(this).apply {
            text = "⋮⋮"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 16f
            setPadding(8, 6, 14, 6)
        }

        aiBtn = createPillButton("AI", "#10B981", "#FFFFFF").apply {
            setOnClickListener { triggerSingleAiMove() }
        }

        autoBtn = createPillButton("AUTO", "#1E293B", "#CBD5E1").apply {
            setOnClickListener { toggleAutoMode() }
        }

        sideBtn = createPillButton(if (config.playingWhite) "W" else "B", "#1E293B", "#E2E8F0").apply {
            setOnClickListener {
                config.playingWhite = !config.playingWhite
                text = if (config.playingWhite) "W" else "B"
                lastBoardSignatures = null
                updateStatus(if (config.playingWhite) "White" else "Black")
            }
        }

        val gridBtn = createPillButton("GRID", "#1E293B", "#E2E8F0").apply {
            setOnClickListener { openCalibrationOverlay() }
        }

        val syncBtn = createPillButton("SYNC", "#1E293B", "#E2E8F0").apply {
            setOnClickListener {
                engine.resetToStart()
                lastBoardSignatures = null
                captureSnapshotSignature()
                updateStatus("Synced")
            }
        }

        statusLabel = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            setPadding(12, 0, 12, 0)
        }

        val closeBtn = createPillButton("✕", "#3F1D24", "#FCA5A5").apply {
            setOnClickListener { stopSelf() }
        }

        container.addView(dragHandle)
        container.addView(aiBtn)
        container.addView(spacerView())
        container.addView(autoBtn)
        container.addView(spacerView())
        container.addView(sideBtn)
        container.addView(spacerView())
        container.addView(gridBtn)
        container.addView(spacerView())
        container.addView(syncBtn)
        container.addView(statusLabel)
        container.addView(closeBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 140
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        dragHandle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        overlayView = container
        windowManager.addView(container, params)
    }

    private fun createPillButton(label: String, bgHex: String, textHex: String): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(textHex))
            textSize = 12f
            setPadding(22, 12, 22, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 26f
            }
        }
    }

    private fun spacerView(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(10, 1)
    }

    private fun updateStatus(text: String) {
        handler.post { statusLabel.text = text }
    }

    private fun getScreenDimensions(): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun openCalibrationOverlay() {
        if (calibrationView != null) return
        val (w, h) = getScreenDimensions()
        val rect = config.getBoardRect(w, h)

        calibrationView = BoardCalibrationView(
            context = this,
            initialRect = rect,
            onSave = { savedRect ->
                config.saveBoardRect(savedRect)
                closeCalibrationOverlay()
                lastBoardSignatures = null
                captureSnapshotSignature()
                Toast.makeText(this, "Board Grid Saved", Toast.LENGTH_SHORT).show()
            },
            onCancel = {
                closeCalibrationOverlay()
            }
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(calibrationView, params)
    }

    private fun closeCalibrationOverlay() {
        calibrationView?.let {
            windowManager.removeView(it)
            calibrationView = null
        }
    }

    private fun captureSnapshotSignature() {
        val cm = captureManager ?: return
        val (w, h) = getScreenDimensions()
        val boardRect = config.getBoardRect(w, h)
        val bmp = cm.captureCroppedBoard(boardRect) ?: return
        lastBoardSignatures = cm.extractSquareSignatures(bmp)
        bmp.recycle()
    }

    private fun triggerSingleAiMove() {
        if (isBusy) return
        val accessibility = MoveExecutorAccessibilityService.instance
        if (accessibility == null) {
            Toast.makeText(this, "Enable Accessibility Service first!", Toast.LENGTH_SHORT).show()
            updateStatus("No Access")
            return
        }
        val cm = captureManager
        if (cm == null) {
            updateStatus("No Screen")
            return
        }

        isBusy = true
        updateStatus("Reading...")

        scope.launch {
            try {
                val (w, h) = getScreenDimensions()
                val boardRect = config.getBoardRect(w, h)
                val mySide = if (config.playingWhite) 1 else -1

                val bestResult = withContext(Dispatchers.Default) {
                    val bmp = cm.captureCroppedBoard(boardRect) ?: return@withContext null
                    try {
                        val apiKey = config.geminiApiKey
                        if (apiKey.isNotBlank()) {
                            val fen = GeminiBoardVision.recognizeFenFromBitmap(bmp, apiKey, config.playingWhite)
                            if (fen != null) {
                                engine.loadFen(fen)
                            }
                        } else {
                            val currSig = cm.extractSquareSignatures(bmp)
                            val prevSig = lastBoardSignatures
                            if (prevSig != null && engine.sideToMove != mySide) {
                                val changed = cm.findChangedVisualSquares(prevSig, currSig)
                                val oppMove = engine.findMatchingMoveByChangedSquares(changed, config.playingWhite)
                                if (oppMove != null) {
                                    engine.makeMove(oppMove)
                                }
                            }
                            lastBoardSignatures = currSig
                        }

                        engine.sideToMove = mySide
                        engine.findBestMove(config.searchDepth)
                    } finally {
                        bmp.recycle()
                    }
                }

                val move = bestResult?.move
                if (move == null) {
                    updateStatus("No Move")
                    isBusy = false
                    return@launch
                }

                val fromPt = ChessEngine.squareToScreenPoint(move.from, boardRect, config.playingWhite)
                val toPt = ChessEngine.squareToScreenPoint(move.to, boardRect, config.playingWhite)

                updateStatus(bestResult.uci)
                accessibility.executeMove(
                    fromX = fromPt.x,
                    fromY = fromPt.y,
                    toX = toPt.x,
                    toY = toPt.y,
                    useTapMode = config.useTapMode
                ) { ok ->
                    if (ok) {
                        engine.makeMove(move)
                        handler.postDelayed({
                            captureSnapshotSignature()
                            isBusy = false
                        }, 320L)
                    } else {
                        updateStatus("Tap Err")
                        isBusy = false
                    }
                }
            } catch (_: Throwable) {
                updateStatus("Error")
                isBusy = false
            }
        }
    }

    private fun toggleAutoMode() {
        isAutoMode = !isAutoMode
        (autoBtn.background as? GradientDrawable)?.setColor(
            Color.parseColor(if (isAutoMode) "#0284C7" else "#1E293B")
        )
        autoBtn.setTextColor(Color.parseColor(if (isAutoMode) "#FFFFFF" else "#CBD5E1"))

        if (isAutoMode) {
            updateStatus("Auto ON")
            captureSnapshotSignature()
            startAutoLoop()
        } else {
            autoJob?.cancel()
            updateStatus("Auto OFF")
        }
    }

    private fun startAutoLoop() {
        autoJob?.cancel()
        autoJob = scope.launch {
            while (isAutoMode) {
                kotlinx.coroutines.delay(config.autoIntervalMs)
                if (!isAutoMode || isBusy) continue
                val cm = captureManager ?: continue
                val (w, h) = getScreenDimensions()
                val boardRect = config.getBoardRect(w, h)
                val changedCount = withContext(Dispatchers.Default) {
                    val bmp = cm.captureCroppedBoard(boardRect) ?: return@withContext 0
                    try {
                        val currSig = cm.extractSquareSignatures(bmp)
                        val prevSig = lastBoardSignatures
                        if (prevSig == null) {
                            lastBoardSignatures = currSig
                            return@withContext 0
                        }
                        cm.findChangedVisualSquares(prevSig, currSig).size
                    } finally {
                        bmp.recycle()
                    }
                }
                if (changedCount >= 2) {
                    kotlinx.coroutines.delay(220L)
                    if (isAutoMode && !isBusy) {
                        triggerSingleAiMove()
                    }
                }
            }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "ChessBot Overlay",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("ChessBot Overlay Active")
            .setContentText("Floating AI overlay is ready over your chess app.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isAutoMode = false
        autoJob?.cancel()
        scope.cancel()
        closeCalibrationOverlay()
        overlayView?.let { windowManager.removeView(it) }
        captureManager?.release()
    }

    companion object {
        private const val CHANNEL_ID = "chess_bot_overlay_channel"
        private const val NOTIFICATION_ID = 4041
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
    }
}
