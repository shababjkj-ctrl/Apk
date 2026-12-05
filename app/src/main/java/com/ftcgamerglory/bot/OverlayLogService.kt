package com.ftcgamerglory.bot

import android.annotation.SuppressLint
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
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
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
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
            try {
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }

        fun hide(context: Context) {
            try {
                context.startService(
                    Intent(context, OverlayLogService::class.java).apply { action = ACTION_HIDE }
                )
            } catch (_: Throwable) {
            }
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
    private var workersContainer: LinearLayout? = null
    private var isExpanded = false

    private var activeHudTab = 0 // 0 = Logs, 1 = Bots, 2 = Controls
    private var logFilter = "ALL"
    private var overlayAlpha = 0.96f

    private var tabLogsView: View? = null
    private var tabBotsView: View? = null
    private var tabCtrlView: View? = null
    private var tabBtnLogs: TextView? = null
    private var tabBtnBots: TextView? = null
    private var tabBtnCtrl: TextView? = null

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

    private fun makeCircularLogoView(sizeDp: Int, borderDp: Int = 2): FrameLayout {
        val sizePx = dp(sizeDp)
        val borderPx = dp(borderDp)
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#07090F"))
                setStroke(borderPx, Color.parseColor("#F59E0B"))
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
            setPadding(dp(5), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00B101B"))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(2), Color.parseColor("#F59E0B"))
            }
            elevation = dp(12).toFloat()
        }

        val logoCircle = makeCircularLogoView(40, 2)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, 0, 0)
        }
        val brandTv = TextView(this).apply {
            text = "FTC GLORY"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F59E0B"))
        }
        val counter = TextView(this).apply {
            text = "${LogStore.onlineCount}/${LogStore.totalCount} · ${LogStore.snapshot().size} logs"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
        }
        bubbleCounterView = counter
        textCol.addView(brandTv)
        textCol.addView(counter)

        container.addView(logoCircle)
        container.addView(textCol)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(150)
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        val screenW = resources.displayMetrics.widthPixels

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
                    } else {
                        // Snap neatly to nearest horizontal screen edge
                        val center = params.x + container.width / 2
                        params.x = if (center < screenW / 2) dp(10) else (screenW - container.width - dp(10)).coerceAtLeast(dp(10))
                        windowManager.updateViewLayout(container, params)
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
            alpha = overlayAlpha
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F507090F"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
            elevation = dp(16).toFloat()
        }

        // Header (drag handle)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadii = floatArrayOf(
                    dp(20).toFloat(), dp(20).toFloat(),
                    dp(20).toFloat(), dp(20).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
        }

        val headerLogo = makeCircularLogoView(34, 1)
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(this).apply {
            text = "FTC GAMER GLORY premium bot"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F59E0B"))
        }
        val subTv = TextView(this).apply {
            text = LogStore.summaryLine
            textSize = 10f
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

        header.addView(headerLogo)
        header.addView(titleCol)
        header.addView(btnApp)
        header.addView(btnMin)
        header.addView(btnClose)

        // HUD Tabs Bar
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setBackgroundColor(Color.parseColor("#0B101B"))
        }
        tabBtnLogs = makeTabButton("LIVE LOGS", 0)
        tabBtnBots = makeTabButton("BOTS", 1)
        tabBtnCtrl = makeTabButton("CONTROLS", 2)
        tabBar.addView(tabBtnLogs)
        tabBar.addView(tabBtnBots)
        tabBar.addView(tabBtnCtrl)

        // Tab 0: Logs
        val logsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(6), dp(10), dp(4))
        }
        for (lvl in listOf("ALL", "OK", "INFO", "ERR")) {
            val chip = makeChipButton(lvl, "#141B2D", "#CBD5E1") {
                logFilter = lvl
                refreshLogsUi()
            }
            filterRow.addView(chip)
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(dp(12), dp(6), dp(12), dp(8))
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
        logsLayout.addView(filterRow)
        logsLayout.addView(scroll)
        tabLogsView = logsLayout

        // Tab 1: Bots
        val botsScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        val botsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        botsScroll.addView(botsCol)
        workersContainer = botsCol
        tabBotsView = botsScroll

        // Tab 2: Quick Controls
        val ctrlScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        val ctrlCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val clanInput = EditText(this).apply {
            hint = "Guild / Clan ID (e.g. 3101807266)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 12f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2840"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val btnDeploy = makeFullActionButton("Quick Deploy 4-Bot Squad (BD)", "#F59E0B", "#07090F") {
            val cid = clanInput.text.toString().trim()
            if (cid.isEmpty()) {
                Toast.makeText(this, "Enter Clan ID first", Toast.LENGTH_SHORT).show()
            } else {
                sendBotApi("/api/create_team", JSONObject().apply {
                    put("clan_id", cid)
                    put("region", "BD")
                    put("count", 4)
                }, "Squad launch queued for $cid")
            }
        }
        val btnPauseAll = makeFullActionButton("Pause / Resume All Bots", "#141B2D", "#6EE7B7") {
            sendBotApi("/api/account/pause_all", JSONObject(), "Toggled pause on all bots")
        }
        val btnOpenTg = makeFullActionButton("Open Telegram (@FTCGamerCommunity)", "#141B2D", "#38BDF8") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(MainActivity.TELEGRAM_URL)).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        }
        ctrlCol.addView(clanInput)
        ctrlCol.addView(btnDeploy)
        ctrlCol.addView(btnPauseAll)
        ctrlCol.addView(btnOpenTg)
        ctrlScroll.addView(ctrlCol)
        tabCtrlView = ctrlScroll

        // Footer bar
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E131F"))
                cornerRadii = floatArrayOf(
                    0f, 0f, 0f, 0f,
                    dp(20).toFloat(), dp(20).toFloat(),
                    dp(20).toFloat(), dp(20).toFloat()
                )
            }
        }
        val btnAlpha = makeChipButton("Opacity", "#1E293B", "#FBBF24") {
            overlayAlpha = when {
                overlayAlpha > 0.90f -> 0.80f
                overlayAlpha > 0.72f -> 0.65f
                else -> 0.96f
            }
            card.alpha = overlayAlpha
        }
        val btnCopy = makeChipButton("Copy", "#1E293B", "#6EE7B7") {
            val allText = LogStore.snapshot().joinToString("\n") { "[${it.time}] [${it.level.uppercase()}] ${it.message}" }
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("FTC Glory Logs", allText))
            Toast.makeText(this, "Logs copied", Toast.LENGTH_SHORT).show()
        }
        val btnClear = makeChipButton("Clear", "#1E293B", "#FCA5A5") {
            LogStore.clear()
        }
        footer.addView(btnAlpha)
        footer.addView(btnCopy)
        footer.addView(btnClear)

        card.addView(header)
        card.addView(tabBar)
        card.addView(logsLayout)
        card.addView(botsScroll)
        card.addView(ctrlScroll)
        card.addView(footer)

        // Allow typing in Quick Controls by switching focusable only when needed
        val params = WindowManager.LayoutParams(
            (screenW * 0.92).toInt(),
            (screenH * 0.54).toInt(),
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(64)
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
        selectHudTab(activeHudTab)
        refreshLogsUi()
    }

    private fun makeTabButton(label: String, tabIdx: Int): TextView {
        return TextView(this).apply {
            text = label
            textSize = 11f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = if (tabIdx < 2) dp(6) else 0
            }
            setOnClickListener { selectHudTab(tabIdx) }
        }
    }

    private fun selectHudTab(idx: Int) {
        activeHudTab = idx
        tabLogsView?.visibility = if (idx == 0) View.VISIBLE else View.GONE
        tabBotsView?.visibility = if (idx == 1) View.VISIBLE else View.GONE
        tabCtrlView?.visibility = if (idx == 2) View.VISIBLE else View.GONE

        listOf(tabBtnLogs, tabBtnBots, tabBtnCtrl).forEachIndexed { i, btn ->
            btn?.apply {
                val active = (i == idx)
                setTextColor(Color.parseColor(if (active) "#07090F" else "#94A3B8"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (active) "#F59E0B" else "#141B2D"))
                    cornerRadius = dp(8).toFloat()
                }
            }
        }
        refreshLogsUi()
    }

    private fun makeFullActionButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener { onClick() }
        }
    }

    private fun makeChipButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(8).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(5)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun sendBotApi(endpoint: String, body: JSONObject, successToast: String) {
        Thread {
            try {
                val conn = (URL("http://127.0.0.1:20000$endpoint").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 2000
                    readTimeout = 3000
                }
                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                val code = conn.responseCode
                conn.disconnect()
                mainHandler.post {
                    Toast.makeText(
                        this,
                        if (code == 200) successToast else "Request failed ($code)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    Toast.makeText(this, "Bot server unreachable", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun refreshLogsUi() {
        val list = LogStore.snapshot()
        bubbleCounterView?.text = "${LogStore.onlineCount}/${LogStore.totalCount} · ${list.size} logs"
        panelTitleSummary?.text = LogStore.summaryLine

        // Update Logs view
        logTextView?.let { tv ->
            val filtered = list.filter { item ->
                when (logFilter) {
                    "OK" -> item.level.contains("ok") || item.level.contains("succ")
                    "INFO" -> item.level.contains("info")
                    "ERR" -> item.level.contains("err") || item.level.contains("warn")
                    else -> true
                }
            }
            val sb = SpannableStringBuilder()
            if (filtered.isEmpty()) {
                sb.append("Waiting for matching logs...")
            } else {
                val tail = if (filtered.size > 120) filtered.subList(filtered.size - 120, filtered.size) else filtered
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
            logScrollView?.post { logScrollView?.fullScroll(View.FOCUS_DOWN) }
        }

        // Update Bots list view when visible
        if (activeHudTab == 1) {
            workersContainer?.let { col ->
                col.removeAllViews()
                val workers = LogStore.workers
                if (workers.isEmpty()) {
                    col.addView(TextView(this).apply {
                        text = "No active bots connected yet."
                        textSize = 12f
                        setTextColor(Color.parseColor("#94A3B8"))
                    })
                } else {
                    for (w in workers) {
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            background = GradientDrawable().apply {
                                setColor(Color.parseColor("#0E131F"))
                                cornerRadius = dp(10).toFloat()
                                setStroke(dp(1), Color.parseColor("#1E2840"))
                            }
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                        }
                        val infoCol = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        infoCol.addView(TextView(this).apply {
                            text = "${w.nickname} (${w.status})"
                            textSize = 11f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(Color.parseColor(if (w.isPaused) "#FBBF24" else "#34D399"))
                        })
                        infoCol.addView(TextView(this).apply {
                            text = "UID ${w.uid} · Live ${w.activeMatches} · Done ${w.matches} · Glory ${w.glory}"
                            textSize = 10f
                            typeface = Typeface.MONOSPACE
                            setTextColor(Color.parseColor("#94A3B8"))
                        })
                        val btnToggle = makeChipButton(if (w.isPaused) "Resume" else "Pause", "#1E293B", "#F8FAFC") {
                            sendBotApi("/api/account/pause", JSONObject().put("uid", w.uid), "Updated ${w.nickname}")
                        }
                        row.addView(infoCol)
                        row.addView(btnToggle)
                        col.addView(row)
                    }
                }
            }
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
            workersContainer = null
        }
    }

    private fun removeAllViews() {
        removeBubbleView()
        removePanelView()
    }
}
