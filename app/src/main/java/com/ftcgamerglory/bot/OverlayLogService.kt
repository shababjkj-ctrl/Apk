package com.ftcgamerglory.bot

import android.annotation.SuppressLint
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class OverlayLogService : Service() {

    companion object {
        const val ACTION_SHOW = "com.ftcgamerglory.bot.OVERLAY_SHOW"
        const val ACTION_EXPAND = "com.ftcgamerglory.bot.OVERLAY_EXPAND"
        const val ACTION_HIDE = "com.ftcgamerglory.bot.OVERLAY_HIDE"

        fun show(context: Context, expanded: Boolean = false) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, OverlayLogService::class.java).apply {
                action = if (expanded) ACTION_EXPAND else ACTION_SHOW
            }
            context.startService(intent)
        }

        fun hide(context: Context) {
            context.startService(
                Intent(context, OverlayLogService::class.java).apply { action = ACTION_HIDE }
            )
        }
    }

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bubbleView: View? = null
    private var panelView: View? = null
    private var bubbleCounterView: TextView? = null
    private var panelTitleSummary: TextView? = null
    private var logTextView: TextView? = null
    private var logScrollView: ScrollView? = null
    private var isExpanded = false

    private val logListener: () -> Unit = {
        mainHandler.post { refreshLogsUi() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        LogStore.addListener(logListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_HIDE -> {
                removeAllViews()
                stopSelf()
            }
            ACTION_EXPAND -> showExpandedPanel()
            else -> {
                if (isExpanded) {
                    refreshLogsUi()
                } else {
                    showFloatingBubble()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        LogStore.removeListener(logListener)
        removeAllViews()
    }

    private fun overlayLayoutType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingBubble() {
        isExpanded = false
        removePanelView()
        if (bubbleView != null) {
            refreshLogsUi()
            return
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EA0E131F"))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(2), Color.parseColor("#F59E0B"))
            }
            elevation = dp(10).toFloat()
        }

        val badge = TextView(this).apply {
            text = "FTC"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#090D16"))
            setPadding(dp(7), dp(3), dp(7), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F59E0B"))
                cornerRadius = dp(10).toFloat()
            }
        }

        val counter = TextView(this).apply {
            text = " GLORY · ${LogStore.snapshot().size}"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#F8FAFC"))
        }
        bubbleCounterView = counter

        container.addView(badge)
        container.addView(counter)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(18)
            y = dp(140)
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        container.setOnTouchListener { _, event ->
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
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = initX + dx
                    params.y = initY + dy
                    windowManager.updateViewLayout(container, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        showExpandedPanel()
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = container
        windowManager.addView(container, params)
        refreshLogsUi()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showExpandedPanel() {
        isExpanded = true
        removeBubbleView()
        if (panelView != null) {
            refreshLogsUi()
            return
        }

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F207090F"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
            elevation = dp(14).toFloat()
        }

        // Header (drag handle)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadii = floatArrayOf(
                    dp(18).toFloat(), dp(18).toFloat(),
                    dp(18).toFloat(), dp(18).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(this).apply {
            text = "FTC GAMER GLORY premium bot"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F59E0B"))
        }
        val subTv = TextView(this).apply {
            text = LogStore.summaryLine
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#94A3B8"))
        }
        panelTitleSummary = subTv
        titleCol.addView(titleTv)
        titleCol.addView(subTv)

        val btnApp = makeChipButton("App", "#1E293B", "#F8FAFC") {
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
            showFloatingBubble()
        }
        val btnMin = makeChipButton("—", "#1E293B", "#F59E0B") {
            showFloatingBubble()
        }
        val btnClose = makeChipButton("×", "#3B1219", "#FCA5A5") {
            removeAllViews()
            stopSelf()
        }

        header.addView(titleCol)
        header.addView(btnApp)
        header.addView(btnMin)
        header.addView(btnClose)

        // Log body
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val logsTv = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        scroll.addView(logsTv)
        logScrollView = scroll
        logTextView = logsTv

        // Footer bar
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadii = floatArrayOf(
                    0f, 0f, 0f, 0f,
                    dp(18).toFloat(), dp(18).toFloat(),
                    dp(18).toFloat(), dp(18).toFloat()
                )
            }
        }
        val btnCopy = makeChipButton("Copy Logs", "#1E293B", "#6EE7B7") {
            val allText = LogStore.snapshot().joinToString("\n") { "[${it.time}] [${it.level.uppercase()}] ${it.message}" }
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("FTC Glory Logs", allText))
            Toast.makeText(this, "Logs copied", Toast.LENGTH_SHORT).show()
        }
        val btnClear = makeChipButton("Clear", "#1E293B", "#FCA5A5") {
            LogStore.clear()
        }
        footer.addView(btnCopy)
        footer.addView(btnClear)

        card.addView(header)
        card.addView(scroll)
        card.addView(footer)

        val params = WindowManager.LayoutParams(
            (screenW * 0.92).toInt(),
            (screenH * 0.46).toInt(),
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(72)
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(card, params)
                    true
                }
                else -> false
            }
        }

        panelView = card
        windowManager.addView(card, params)
        refreshLogsUi()
    }

    private fun makeChipButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(8).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun refreshLogsUi() {
        val list = LogStore.snapshot()
        bubbleCounterView?.text = " GLORY · ${list.size}"
        panelTitleSummary?.text = LogStore.summaryLine

        val tv = logTextView ?: return
        val sb = SpannableStringBuilder()
        if (list.isEmpty()) {
            sb.append("Waiting for bot logs...")
        } else {
            val tail = if (list.size > 120) list.subList(list.size - 120, list.size) else list
            for (item in tail) {
                val start = sb.length
                val line = "[${item.time}] [${item.level.uppercase()}] ${item.message}\n"
                sb.append(line)
                val color = when {
                    item.level.contains("err") -> Color.parseColor("#F87171")
                    item.level.contains("ok") || item.level.contains("succ") -> Color.parseColor("#34D399")
                    item.level.contains("warn") -> Color.parseColor("#FBBF24")
                    else -> Color.parseColor("#7DD3FC")
                }
                sb.setSpan(
                    ForegroundColorSpan(color),
                    start,
                    (start + item.time.length + item.level.length + 6).coerceAtMost(sb.length),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        tv.text = sb
        logScrollView?.post {
            logScrollView?.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun removeBubbleView() {
        bubbleView?.let {
            try { windowManager.removeView(it) } catch (_: Throwable) {}
            bubbleView = null
            bubbleCounterView = null
        }
    }

    private fun removePanelView() {
        panelView?.let {
            try { windowManager.removeView(it) } catch (_: Throwable) {}
            panelView = null
            panelTitleSummary = null
            logTextView = null
            logScrollView = null
        }
    }

    private fun removeAllViews() {
        removeBubbleView()
        removePanelView()
    }
}
