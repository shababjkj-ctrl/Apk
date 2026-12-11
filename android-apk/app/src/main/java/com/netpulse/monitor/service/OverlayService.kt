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
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.netpulse.monitor.model.CaptureBus
import com.netpulse.monitor.model.CaptureEvent
import com.netpulse.monitor.model.CaptureStats
import com.netpulse.monitor.model.PacketFilterTab
import com.netpulse.monitor.model.ProtocolType
import com.netpulse.monitor.model.effectiveCategory
import com.netpulse.monitor.model.matchesFilterTab
import com.netpulse.monitor.storage.LogStorage
import com.netpulse.monitor.storage.PinManager
import com.netpulse.monitor.storage.RetroactiveRedecoder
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
    private lateinit var logStorage: LogStorage
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var edgeHotspotView: View? = null
    private var buttonView: View? = null
    private var panelView: View? = null
    private var logScrollView: ScrollView? = null
    private var logListContainer: LinearLayout? = null
    private var buttonCountLabel: TextView? = null
    private var buttonMetaLabel: TextView? = null

    private var activeTab: PacketFilterTab = PacketFilterTab.ALL
    private var isFrozen: Boolean = false
    private var frozenLogsSnapshot: List<CaptureEvent> = emptyList()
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
        logStorage = LogStorage(this)
        PinManager.ensureLoaded(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                removeFloatingButtonAndPanel()
                if (edgeHotspotView == null) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHOW_EDGE_HOTSPOT -> showEdgeHotspot()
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
            ACTION_SHOW_BUTTON, null -> showFloatingButton()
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
                text = "NETTRACE"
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
                    if (panelView != null && !isFrozen) {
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
        val vpnTag = if (st.isVpnActive) "V " else ""
        return "${vpnTag}H:${st.httpCount} T:${st.tcpCount} U:${st.udpCount}"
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

        // Row 1: Header + HOLD/LIVE + Opacity + Size + Hide
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }

        val headerTitle = TextView(this).apply {
            text = if (CaptureBus.stats.value.isVpnActive) "NETTRACE · VPN" else "FTC OVERLAY"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val holdBtn = TextView(this).apply {
            text = if (isFrozen) "HOLD" else "LIVE"
            setTextColor(Color.parseColor(if (isFrozen) "#090D16" else "#10B981"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (isFrozen) "#F59E0B" else "#112822"))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), Color.parseColor(if (isFrozen) "#F59E0B" else "#10B981"))
            }
            setOnClickListener {
                isFrozen = !isFrozen
                if (isFrozen) {
                    frozenLogsSnapshot = CaptureBus.recentLogs.value
                } else {
                    frozenLogsSnapshot = emptyList()
                }
                refreshPanel()
            }
        }

        val alphaBtn = TextView(this).apply {
            text = when (panelAlphaMode) {
                1 -> "75%"
                2 -> "55%"
                else -> "95%"
            }
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setOnClickListener {
                panelAlphaMode = (panelAlphaMode + 1) % 3
                refreshPanel()
            }
        }

        val sizeBtn = TextView(this).apply {
            text = if (expandedHeight) "Compact" else "Tall"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setOnClickListener {
                expandedHeight = !expandedHeight
                refreshPanel()
            }
        }

        val closeBtn = TextView(this).apply {
            text = "Hide"
            setTextColor(Color.parseColor("#F87171"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(dp(6), dp(4), dp(2), dp(4))
            setOnClickListener { hideLiveLogPanel() }
        }

        header.addView(headerTitle)
        header.addView(holdBtn)
        header.addView(alphaBtn)
        header.addView(sizeBtn)
        header.addView(closeBtn)
        root.addView(header)

        // Row 2: Scrollable Category Tabs (All, HTTP, Move, Fire, Damage, Zone, Events, Lobby, Ctrl, UDP, TCP, Decoded)
        val tabScroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 0, 0, dp(6))
        }
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        PacketFilterTab.entries.forEach { tab ->
            val selected = activeTab == tab
            val tabColor = when (tab) {
                PacketFilterTab.HTTP -> "#10B981"
                PacketFilterTab.DAMAGE -> "#F43F5E"
                PacketFilterTab.FIRE -> "#F59E0B"
                PacketFilterTab.ZONE -> "#A78BFA"
                PacketFilterTab.MOVE -> "#38BDF8"
                else -> "#10B981"
            }
            val btn = TextView(this).apply {
                text = tab.label
                setTextColor(Color.parseColor(if (selected) "#090D16" else "#E2E8F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (selected) tabColor else "#1E293B"))
                    cornerRadius = dp(6).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(5) }
                setOnClickListener {
                    activeTab = tab
                    refreshPanel()
                }
            }
            tabRow.addView(btn)
        }
        tabScroller.addView(tabRow)
        root.addView(tabScroller)

        // Row 3: Quick Actions (Zero Auto-Scroll notice + Clear + Reset Pins)
        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        val statusHint = TextView(this).apply {
            text = if (isFrozen) "FROZEN (Tap row to inspect/pin)" else "Zero Auto-Scroll · ${activeTab.label}"
            setTextColor(Color.parseColor(if (isFrozen) "#F59E0B" else "#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val resetPinsBtn = TextView(this).apply {
            text = "Reset Pins"
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(3), dp(8), dp(3))
            setOnClickListener {
                PinManager.resetDefaultPins(this@OverlayService)
                RetroactiveRedecoder.refreshPinCategoriesInLogs(this@OverlayService, logStorage)
                Toast.makeText(this@OverlayService, "CMD pins reset", Toast.LENGTH_SHORT).show()
                renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
            }
        }
        val clearBtn = TextView(this).apply {
            text = "Clear"
            setTextColor(Color.parseColor("#F43F5E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(3), dp(2), dp(3))
            setOnClickListener {
                CaptureBus.clearLogs()
                frozenLogsSnapshot = emptyList()
                renderOverlayLogs(emptyList())
            }
        }
        actionBar.addView(statusHint)
        actionBar.addView(resetPinsBtn)
        actionBar.addView(clearBtn)
        root.addView(actionBar)

        val scrollHeightDp = if (expandedHeight) 390 else 240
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
            dp(356),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(64)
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
            val source = if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value
            renderOverlayLogs(source)
        }
    }

    private fun refreshPanel() {
        hideLiveLogPanel()
        showLiveLogPanel()
    }

    private fun renderOverlayLogs(logs: List<CaptureEvent>) {
        val container = logListContainer ?: return
        val pins = PinManager.ensureLoaded(this)
        container.removeAllViews()
        val filtered = logs.filter { it.matchesFilterTab(activeTab, pins) }.take(45)
        if (filtered.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = if (activeTab == PacketFilterTab.HTTP) {
                    "HTTP tab ready — waiting for :3030 proxy requests..."
                } else {
                    "No ${activeTab.label} packets yet. Start NetTrace VPN or HTTP Proxy."
                }
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(4), dp(14), dp(4), dp(14))
            }
            container.addView(emptyTv)
            return
        }

        filtered.forEach { ev ->
            val isExpanded = expandedEventId == ev.id
            val effectiveCat = ev.effectiveCategory(pins)
            val pinTag = ev.cmdId?.let { pins[it] }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(7), dp(9), dp(7))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (isExpanded) "#182235" else "#111827"))
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), Color.parseColor(if (pinTag != null) "#A78BFA" else if (isExpanded) "#334155" else "#1F2937"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    expandedEventId = if (isExpanded) null else ev.id
                    val cur = if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value
                    renderOverlayLogs(cur)
                }
            }

            val metaColor = when {
                ev.protocol == ProtocolType.HTTP -> "#10B981"
                effectiveCat == "DAMAGE" -> "#F43F5E"
                effectiveCat == "FIRE" -> "#F59E0B"
                effectiveCat == "ZONE" -> "#A78BFA"
                ev.protocol == ProtocolType.TCP -> "#FBBF24"
                else -> "#38BDF8"
            }

            val badgeText = buildString {
                append("${ev.captureSource} · $effectiveCat · ${ev.direction} · #${ev.seq} · ${ev.lengthBytes}B")
                if (pinTag != null) append(" · PIN:$pinTag")
            }

            val topLine = TextView(this).apply {
                text = badgeText
                setTextColor(Color.parseColor(metaColor))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.MONOSPACE
            }

            val summaryLine = TextView(this).apply {
                text = ev.summary
                setTextColor(Color.parseColor("#F1F5F9"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }

            row.addView(topLine)
            row.addView(summaryLine)

            if (isExpanded) {
                val detailSb = StringBuilder()
                detailSb.append("Endpoint: ${ev.endpoint}\n")
                if (!ev.decodedMethod.isNullOrBlank()) detailSb.append("Decode: ${ev.decodedMethod}\n")
                if (ev.protobufTree.isNotEmpty()) {
                    ev.protobufTree.take(10).forEach { f ->
                        detailSb.append("  f${f.fieldNumber} [${f.wireType}] = ${f.value}\n")
                    }
                }
                if (ev.decryptedHex.isNotBlank()) {
                    detailSb.append("DecHex: ${ev.decryptedHex.take(112)}\n")
                }
                val wire = ev.wireHex.ifBlank { ev.hexPreview }
                if (wire.isNotBlank()) {
                    detailSb.append("WireHex: ${wire.take(112)}")
                }
                val detailTv = TextView(this).apply {
                    text = detailSb.toString().trim()
                    setTextColor(Color.parseColor("#94A3B8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                    typeface = Typeface.MONOSPACE
                    setPadding(0, dp(4), 0, dp(4))
                }
                row.addView(detailTv)

                // UDP CMD Pinning controls right inside Overlay
                val cmdId = ev.cmdId
                if (ev.protocol == ProtocolType.UDP && cmdId != null) {
                    val pinScroller = HorizontalScrollView(this).apply {
                        isHorizontalScrollBarEnabled = false
                        setPadding(0, dp(4), 0, 0)
                    }
                    val pinRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    PinManager.PRESET_TAGS.forEach { tag ->
                        val activePin = pinTag == tag
                        val chip = TextView(this).apply {
                            text = if (activePin) "✓$tag" else "+$tag"
                            setTextColor(Color.parseColor(if (activePin) "#090D16" else "#E2E8F0"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                            setPadding(dp(7), dp(4), dp(7), dp(4))
                            background = GradientDrawable().apply {
                                setColor(Color.parseColor(if (activePin) "#A78BFA" else "#0F172A"))
                                cornerRadius = dp(5).toFloat()
                                setStroke(dp(1), Color.parseColor("#334155"))
                            }
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { marginEnd = dp(4) }
                            setOnClickListener {
                                PinManager.pinCmd(this@OverlayService, cmdId, tag)
                                RetroactiveRedecoder.refreshPinCategoriesInLogs(this@OverlayService, logStorage)
                                renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
                            }
                        }
                        pinRow.addView(chip)
                    }
                    if (pinTag != null) {
                        val unpin = TextView(this).apply {
                            text = "Unpin"
                            setTextColor(Color.parseColor("#F43F5E"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                            typeface = Typeface.MONOSPACE
                            setPadding(dp(7), dp(4), dp(7), dp(4))
                            setOnClickListener {
                                PinManager.unpinCmd(this@OverlayService, cmdId)
                                RetroactiveRedecoder.refreshPinCategoriesInLogs(this@OverlayService, logStorage)
                                renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
                            }
                        }
                        pinRow.addView(unpin)
                    }
                    pinScroller.addView(pinRow)
                    row.addView(pinScroller)
                }
            }

            container.addView(row)
        }
        // Strict zero auto-scroll: do NOT call fullScroll or jump scrollView position!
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
