package com.netpulse.monitor.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.netpulse.monitor.model.CaptureBus
import com.netpulse.monitor.model.CaptureEvent
import com.netpulse.monitor.model.CaptureStats
import com.netpulse.monitor.model.ProtocolType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW_BUTTON = "com.netpulse.monitor.OVERLAY_SHOW_BUTTON"
        const val ACTION_HIDE = "com.netpulse.monitor.OVERLAY_HIDE"
        const val ACTION_TOGGLE_PANEL = "com.netpulse.monitor.OVERLAY_TOGGLE_PANEL"
        const val ACTION_SHOW_EDGE_HOTSPOT = "com.netpulse.monitor.OVERLAY_SHOW_EDGE"
        const val ACTION_HIDE_EDGE_HOTSPOT = "com.netpulse.monitor.OVERLAY_HIDE_EDGE"
        const val ACTION_REFRESH_ICON = "com.netpulse.monitor.OVERLAY_REFRESH_ICON"
    }

    private lateinit var windowManager: WindowManager
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var edgeHotspotView: View? = null
    private var buttonView: View? = null
    private var panelView: View? = null
    private var logScrollView: ScrollView? = null
    private var logListContainer: LinearLayout? = null
    private var buttonCountLabel: TextView? = null
    private var buttonMetaLabel: TextView? = null

    private var activeFilter: ProtocolType? = null
    private var autoScrollEnabled: Boolean = true
    private var expandedHeight: Boolean = false
    private var panelAlphaMode: Int = 0
    private var expandedEventId: Long? = null

    private var logCollectorJob: Job? = null
    private var statsCollectorJob: Job? = null

    private lateinit var edgeParams: WindowManager.LayoutParams
    private lateinit var buttonParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                removeFloatingButtonAndPanel()
                if (edgeHotspotView == null) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHOW_EDGE_HOTSPOT -> {
                showEdgeHotspot()
            }
            ACTION_HIDE_EDGE_HOTSPOT -> {
                hideEdgeHotspot()
                if (buttonView == null && panelView == null) stopSelf()
            }
            ACTION_REFRESH_ICON -> {
                if (buttonView != null) {
                    val savedX = buttonParams.x
                    val savedY = buttonParams.y
                    removeFloatingButtonAndPanel(keepPanel = true)
                    showFloatingButton(initialPosX = savedX, initialPosY = savedY)
                }
            }
            ACTION_TOGGLE_PANEL -> {
                if (buttonView == null) showFloatingButton()
                if (panelView == null) showLiveLogPanel() else hideLiveLogPanel()
            }
            ACTION_SHOW_BUTTON, null -> {
                showFloatingButton()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        hideEdgeHotspot()
        removeFloatingButtonAndPanel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun overlayLayoutType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showEdgeHotspot() {
        if (edgeHotspotView != null || !Settings.canDrawOverlays(this)) return

        val tab = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(14), dp(4), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#880F172A"))
                cornerRadii = floatArrayOf(
                    dp(10).toFloat(), dp(10).toFloat(),
                    0f, 0f,
                    0f, 0f,
                    dp(10).toFloat(), dp(10).toFloat()
                )
                setStroke(dp(1), Color.parseColor("#8810B981"))
            }
        }

        val dot = TextView(this).apply {
            text = "◀"
            setTextColor(Color.parseColor("#10B981"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
        }
        tab.addView(dot)

        edgeParams = WindowManager.LayoutParams(
            dp(22),
            dp(64),
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            x = 0
            y = 0
        }

        var startY = 0
        var touchY = 0f
        var moved = false

        tab.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startY = edgeParams.y
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dy) > 8) moved = true
                    edgeParams.y = startY + dy
                    runCatching { windowManager.updateViewLayout(tab, edgeParams) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (buttonView == null) showFloatingButton() else removeFloatingButtonAndPanel()
                    }
                    true
                }
                else -> false
            }
        }

        if (runCatching { windowManager.addView(tab, edgeParams) }.isSuccess) {
            edgeHotspotView = tab
            CaptureBus.updateStats { it.copy(edgeHotspotVisible = true) }
        }
    }

    private fun hideEdgeHotspot() {
        edgeHotspotView?.let { runCatching { windowManager.removeView(it) } }
        edgeHotspotView = null
        CaptureBus.updateStats { it.copy(edgeHotspotVisible = false) }
    }

    private fun loadCustomIconBitmap(): Bitmap? {
        val prefs = getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val path = CaptureBus.stats.value.customOverlayIconPath
            ?: prefs.getString("overlay_icon_path", null)
            ?: File(filesDir, "overlay_icon.png").takeIf { it.exists() }?.absolutePath
            ?: return null

        val file = File(path)
        if (!file.exists()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > 256) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingButton(initialPosX: Int? = null, initialPosY: Int? = null) {
        if (buttonView != null || !Settings.canDrawOverlays(this)) return

        val prefs = getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val isCircle = prefs.getBoolean("overlay_circle_shape", CaptureBus.stats.value.overlayCircleShape)
        val customBitmap = loadCustomIconBitmap()

        val rootView: View = if (customBitmap != null) {
            val sizePx = dp(58)
            val cornerPx = if (isCircle) sizePx / 2f else dp(14).toFloat()

            val frame = FrameLayout(this).apply {
                layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            }

            val img = ImageView(this).apply {
                setImageBitmap(customBitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                    }
                }
                clipToOutline = true
            }

            val ring = View(this).apply {
                layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
                background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    cornerRadius = cornerPx
                    setStroke(dp(2), Color.parseColor("#10B981"))
                }
            }

            val badge = TextView(this).apply {
                text = "${CaptureBus.recentLogs.value.size}"
                setTextColor(Color.parseColor("#070A12"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(5), dp(1), dp(5), dp(1))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#10B981"))
                    cornerRadius = dp(8).toFloat()
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.END
                )
            }
            buttonCountLabel = badge
            buttonMetaLabel = null

            frame.addView(img)
            frame.addView(ring)
            frame.addView(badge)
            frame.elevation = dp(10).toFloat()
            frame
        } else {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F00F172A"))
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), Color.parseColor("#10B981"))
                }
                elevation = dp(10).toFloat()
            }

            val title = TextView(this).apply {
                text = "LIVE LOG"
                setTextColor(Color.parseColor("#10B981"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
            }

            val countTv = TextView(this).apply {
                text = "${CaptureBus.recentLogs.value.size}"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
            }
            buttonCountLabel = countTv

            val metaTv = TextView(this).apply {
                text = formatShortStats(CaptureBus.stats.value)
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
            }
            buttonMetaLabel = metaTv

            container.addView(title)
            container.addView(countTv)
            container.addView(metaTv)
            container
        }

        buttonParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = initialPosX ?: dp(16)
            y = initialPosY ?: dp(140)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        rootView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = buttonParams.x
                    initialY = buttonParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (initialTouchX - event.rawX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true
                    buttonParams.x = initialX + dx
                    buttonParams.y = initialY + dy
                    runCatching { windowManager.updateViewLayout(rootView, buttonParams) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (panelView == null) showLiveLogPanel() else hideLiveLogPanel()
                    }
                    true
                }
                else -> false
            }
        }

        if (runCatching { windowManager.addView(rootView, buttonParams) }.isSuccess) {
            buttonView = rootView
            CaptureBus.updateStats { it.copy(overlayVisible = true) }
            startCollectors()
        }
    }

    private fun startCollectors() {
        logCollectorJob?.cancel()
        logCollectorJob = serviceScope.launch {
            CaptureBus.recentLogs
                .collect { logs ->
                    buttonCountLabel?.text = "${logs.size}"
                    if (panelView != null) {
                        runCatching { renderOverlayLogs(logs) }
                    }
                    delay(350L)
                }
        }
        statsCollectorJob?.cancel()
        statsCollectorJob = serviceScope.launch {
            CaptureBus.stats
                .collect { st ->
                    buttonMetaLabel?.text = formatShortStats(st)
                    delay(350L)
                }
        }
    }

    private fun formatShortStats(st: CaptureStats): String {
        return "H:${st.httpCount} T:${st.tcpCount} U:${st.udpCount}"
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showLiveLogPanel() {
        if (panelView != null || !Settings.canDrawOverlays(this)) return

        val bgHex = when (panelAlphaMode) {
            1 -> "#BF0B0F17"
            2 -> "#8C0B0F17"
            else -> "#F20B0F17"
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#1E293B"))
            }
            elevation = dp(14).toFloat()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        val headerTitle = TextView(this).apply {
            text = "FTC CAPTURE"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val alphaBtn = TextView(this).apply {
            text = when (panelAlphaMode) {
                1 -> "75%"
                2 -> "55%"
                else -> "95%"
            }
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(7), dp(5), dp(7), dp(5))
            setOnClickListener {
                panelAlphaMode = (panelAlphaMode + 1) % 3
                refreshPanel()
            }
        }

        val sizeBtn = TextView(this).apply {
            text = if (expandedHeight) "Compact" else "Tall"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(7), dp(5), dp(7), dp(5))
            setOnClickListener {
                expandedHeight = !expandedHeight
                refreshPanel()
            }
        }

        val autoBtn = TextView(this).apply {
            text = if (autoScrollEnabled) "Auto" else "Manual"
            setTextColor(Color.parseColor(if (autoScrollEnabled) "#10B981" else "#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(7), dp(5), dp(7), dp(5))
            setOnClickListener {
                autoScrollEnabled = !autoScrollEnabled
                text = if (autoScrollEnabled) "Auto" else "Manual"
                setTextColor(Color.parseColor(if (autoScrollEnabled) "#10B981" else "#94A3B8"))
            }
        }

        val closeBtn = TextView(this).apply {
            text = "Hide"
            setTextColor(Color.parseColor("#F87171"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), dp(5), dp(4), dp(5))
            setOnClickListener { hideLiveLogPanel() }
        }

        header.addView(headerTitle)
        header.addView(alphaBtn)
        header.addView(sizeBtn)
        header.addView(autoBtn)
        header.addView(closeBtn)
        root.addView(header)

        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        val filters: List<Pair<String, ProtocolType?>> = listOf(
            "ALL" to null,
            "HTTP" to ProtocolType.HTTP,
            "TCP" to ProtocolType.TCP,
            "UDP" to ProtocolType.UDP
        )
        filters.forEach { (label, proto) ->
            val btn = TextView(this).apply {
                text = label
                setTextColor(Color.parseColor(if (activeFilter == proto) "#090D16" else "#E2E8F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (activeFilter == proto) "#10B981" else "#1E293B"))
                    cornerRadius = dp(6).toFloat()
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(5) }
                layoutParams = lp
                setOnClickListener {
                    activeFilter = proto
                    refreshPanel()
                }
            }
            filterRow.addView(btn)
        }

        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        filterRow.addView(spacer)

        val clearBtn = TextView(this).apply {
            text = "Clear"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(5), dp(4), dp(5))
            setOnClickListener {
                CaptureBus.clearLogs()
            }
        }
        filterRow.addView(clearBtn)
        root.addView(filterRow)

        val scrollHeightDp = if (expandedHeight) 380 else 230
        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(scrollHeightDp)
            )
        }
        logScrollView = scrollView

        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        logListContainer = listContainer
        scrollView.addView(listContainer)
        root.addView(scrollView)

        panelParams = WindowManager.LayoutParams(
            dp(344),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(68)
        }

        var pStartX = 0
        var pStartY = 0
        var pTouchX = 0f
        var pTouchY = 0f
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    pStartX = panelParams.x
                    pStartY = panelParams.y
                    pTouchX = event.rawX
                    pTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    panelParams.x = pStartX + (event.rawX - pTouchX).toInt()
                    panelParams.y = pStartY + (event.rawY - pTouchY).toInt()
                    runCatching { windowManager.updateViewLayout(root, panelParams) }
                    true
                }
                else -> false
            }
        }

        if (runCatching { windowManager.addView(root, panelParams) }.isSuccess) {
            panelView = root
            renderOverlayLogs(CaptureBus.recentLogs.value)
        }
    }

    private fun refreshPanel() {
        hideLiveLogPanel()
        showLiveLogPanel()
    }

    private fun renderOverlayLogs(logs: List<CaptureEvent>) {
        val container = logListContainer ?: return
        container.removeAllViews()
        val filtered = logs.filter { activeFilter == null || it.protocol == activeFilter }.take(35)
        if (filtered.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Waiting for packets on :3030 HTTP, :7090 TCP, :5080 UDP..."
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(4), dp(14), dp(4), dp(14))
            }
            container.addView(emptyTv)
            return
        }

        filtered.forEach { ev ->
            val isExpanded = expandedEventId == ev.id
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(7), dp(9), dp(7))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (isExpanded) "#182235" else "#111827"))
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), Color.parseColor(if (isExpanded) "#334155" else "#1F2937"))
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                layoutParams = lp
                setOnClickListener {
                    expandedEventId = if (isExpanded) null else ev.id
                    renderOverlayLogs(CaptureBus.recentLogs.value)
                }
            }

            val metaColor = when (ev.protocol) {
                ProtocolType.HTTP -> "#10B981"
                ProtocolType.TCP -> "#F59E0B"
                ProtocolType.UDP -> "#38BDF8"
                ProtocolType.KEY -> "#A78BFA"
            }

            val topLine = TextView(this).apply {
                text = "${ev.protocol} · ${ev.direction} · #${ev.seq} · ${ev.timestamp} · ${ev.lengthBytes}B"
                setTextColor(Color.parseColor(metaColor))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.MONOSPACE
            }

            val summaryLine = TextView(this).apply {
                text = ev.summary
                setTextColor(Color.parseColor("#F1F5F9"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            }

            row.addView(topLine)
            row.addView(summaryLine)

            if (isExpanded) {
                val detailSb = StringBuilder()
                detailSb.append("Endpoint: ${ev.endpoint}\n")
                if (!ev.decodedMethod.isNullOrBlank()) detailSb.append("Decode: ${ev.decodedMethod}\n")
                if (ev.protobufTree.isNotEmpty()) {
                    ev.protobufTree.take(8).forEach { f ->
                        detailSb.append("  f${f.fieldNumber} [${f.wireType}] = ${f.value}\n")
                    }
                }
                if (ev.hexPreview.isNotBlank()) {
                    detailSb.append("Hex: ${ev.hexPreview.take(96)}")
                }
                val detailTv = TextView(this).apply {
                    text = detailSb.toString().trim()
                    setTextColor(Color.parseColor("#94A3B8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    typeface = Typeface.MONOSPACE
                    setPadding(0, dp(4), 0, 0)
                }
                row.addView(detailTv)
            }

            container.addView(row)
        }

        if (autoScrollEnabled) {
            logScrollView?.post { logScrollView?.fullScroll(View.FOCUS_UP) }
        }
    }

    private fun hideLiveLogPanel() {
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        logScrollView = null
        logListContainer = null
    }

    private fun removeFloatingButtonAndPanel(keepPanel: Boolean = false) {
        logCollectorJob?.cancel()
        statsCollectorJob?.cancel()
        if (!keepPanel) {
            hideLiveLogPanel()
        }
        buttonView?.let { runCatching { windowManager.removeView(it) } }
        buttonView = null
        buttonCountLabel = null
        buttonMetaLabel = null
        if (!keepPanel) {
            CaptureBus.updateStats { it.copy(overlayVisible = false) }
        }
    }
}
