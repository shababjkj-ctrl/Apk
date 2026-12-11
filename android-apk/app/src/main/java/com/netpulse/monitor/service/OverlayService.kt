package com.netpulse.monitor.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.LinearInterpolator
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
import com.netpulse.monitor.model.Direction
import com.netpulse.monitor.model.PacketFilterTab
import com.netpulse.monitor.model.ProtocolType
import com.netpulse.monitor.model.UdpCmdStat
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
import kotlin.math.cos
import kotlin.math.sin

class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW_BUTTON = "com.netpulse.monitor.OVERLAY_SHOW_BUTTON"
        const val ACTION_HIDE = "com.netpulse.monitor.OVERLAY_HIDE"
        const val ACTION_TOGGLE_PANEL = "com.netpulse.monitor.OVERLAY_TOGGLE_PANEL"
        const val ACTION_SHOW_EDGE_HOTSPOT = "com.netpulse.monitor.OVERLAY_SHOW_EDGE"
        const val ACTION_HIDE_EDGE_HOTSPOT = "com.netpulse.monitor.OVERLAY_HIDE_EDGE"
        const val ACTION_REFRESH_ICON = "com.netpulse.monitor.OVERLAY_REFRESH_ICON"

        private val COL_BG_VOID = Color.parseColor("#04070D")
        private val COL_CYAN = Color.parseColor("#00E5FF")
        private val COL_EMERALD = Color.parseColor("#00E676")
        private val COL_AMBER = Color.parseColor("#FFB300")
        private val COL_ROSE = Color.parseColor("#FF2E5B")
        private val COL_VIOLET = Color.parseColor("#A78BFA")
        private val COL_SLATE_DIM = Color.parseColor("#475B78")
        private val COL_TEXT_PRIMARY = Color.parseColor("#F1F6FC")
        private val COL_TEXT_MUTED = Color.parseColor("#7F93B0")
    }

    private lateinit var windowManager: WindowManager
    private lateinit var logStorage: LogStorage
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var edgeHotspotView: View? = null
    private var buttonView: View? = null
    private var panelView: View? = null
    private var logScrollView: ScrollView? = null
    private var logListContainer: LinearLayout? = null

    private var hudOrbView: HudRingOrbView? = null
    private var customBadgeLabel: TextView? = null
    private var customRingView: HudRingOrbView? = null
    private var panelFrameDrawable: HudFrameDrawable? = null
    private var waveView: PacketWaveView? = null
    private var waveStatsLabel: TextView? = null
    private var waveRateLabel: TextView? = null

    private var activeTab: PacketFilterTab = PacketFilterTab.ALL
    private var isFrozen: Boolean = false
    private var frozenLogsSnapshot: List<CaptureEvent> = emptyList()
    private var expandedHeight: Boolean = false
    private var panelAlphaMode: Int = 0
    private var expandedEventId: Long? = null

    private var lastTotalPackets: Long = -1L
    private var lastHttpCount: Long = -1L
    private var lastTcpCount: Long = -1L
    private var lastUdpCount: Long = -1L
    private var lastSampleMs: Long = 0L
    private var currentPps: Int = 0
    private val ppsHistory = IntArray(28)
    private val httpHistory = IntArray(28)
    private val tcpHistory = IntArray(28)
    private val udpHistory = IntArray(28)
    private var lastPulseEventId: Long = -1L
    private var lastRenderedMaxEventId: Long = -1L

    private var logCollectorJob: Job? = null
    private var statsCollectorJob: Job? = null
    private var rateTickerJob: Job? = null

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

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    private fun dpf(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        resources.displayMetrics
    )

    private fun currentAccent(st: CaptureStats = CaptureBus.stats.value): Int = when {
        isFrozen -> COL_AMBER
        activeTab == PacketFilterTab.DAMAGE && panelView != null -> COL_ROSE
        st.isVpnActive -> COL_CYAN
        st.isCapturing -> COL_EMERALD
        else -> COL_SLATE_DIM
    }

    private fun orbAccent(st: CaptureStats = CaptureBus.stats.value): Int = when {
        st.isPaused -> COL_AMBER
        st.isVpnActive -> COL_CYAN
        st.isCapturing -> COL_EMERALD
        else -> COL_SLATE_DIM
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun formatCompactCount(n: Int): String = when {
        n >= 1_000_000 -> String.format("%.1fM", n / 1_000_000f)
        n >= 10_000 -> "${n / 1000}K"
        n >= 1_000 -> String.format("%.1fK", n / 1000f)
        else -> "$n"
    }

    private fun totalPacketCount(st: CaptureStats): Long {
        return st.httpCount.toLong() + st.tcpCount.toLong() + st.udpCount.toLong()
    }

    // ─── Custom Futuristic Drawables & Canvas HUD Views ──────────────────────────

    private inner class HudFrameDrawable(
        private val bgAlpha: Int,
        private val accentColor: Int,
        private val cutDp: Float = 11f,
        private val drawGridHeader: Boolean = true,
        private val topColorRgb: Int = Color.parseColor("#050B16"),
        private val bottomColorRgb: Int = Color.parseColor("#081222")
    ) : Drawable() {

        private var beamPhase = 0.28f
        private var activeScan = false

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1f)
            color = withAlpha(accentColor, 92)
        }
        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.8f)
            strokeCap = Paint.Cap.SQUARE
            color = withAlpha(accentColor, 238)
        }
        private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.8f)
        }
        private val cometPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(2.8f)
            strokeCap = Paint.Cap.ROUND
        }
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(0.6f)
            color = withAlpha(accentColor, 18)
        }
        private val path = Path()

        fun updateBeam(phase: Float, scanning: Boolean) {
            beamPhase = phase
            activeScan = scanning
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val pad = dpf(1f)
            val cut = dpf(cutDp).coerceAtMost(minOf(w, h) * 0.28f)
            val l = b.left + pad
            val t = b.top + pad
            val r = b.right - pad
            val bt = b.bottom - pad

            path.reset()
            path.moveTo(l + cut, t)
            path.lineTo(r, t)
            path.lineTo(r, bt - cut)
            path.lineTo(r - cut, bt)
            path.lineTo(l, bt)
            path.lineTo(l, t + cut)
            path.close()

            fillPaint.shader = LinearGradient(
                l, t, l, bt,
                withAlpha(topColorRgb, bgAlpha),
                withAlpha(bottomColorRgb, bgAlpha),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, fillPaint)

            if (drawGridHeader) {
                canvas.save()
                canvas.clipPath(path)
                val gridH = dpf(96f).coerceAtMost(h)
                val step = dpf(16f)
                var gx = l
                while (gx < r) {
                    canvas.drawLine(gx, t, gx, t + gridH, gridPaint)
                    gx += step
                }
                var gy = t + step
                while (gy < t + gridH) {
                    canvas.drawLine(l, gy, r, gy, gridPaint)
                    gy += step
                }
                canvas.restore()
            }

            canvas.drawPath(path, borderPaint)

            // Base luminous top edge beam
            val beamStart = l + cut
            val beamEnd = r - dpf(2f)
            beamPaint.shader = LinearGradient(
                beamStart, t, beamEnd, t,
                intArrayOf(
                    withAlpha(accentColor, 20),
                    withAlpha(accentColor, 165),
                    withAlpha(accentColor, 35)
                ),
                floatArrayOf(0f, 0.35f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawLine(beamStart, t, beamEnd, t, beamPaint)

            // Active gliding laser tracer comet across top HUD bezel
            if (activeScan && beamEnd > beamStart + dpf(24f)) {
                val span = beamEnd - beamStart
                val headX = beamStart + span * beamPhase
                val tailLen = span * 0.28f
                val tailX = (headX - tailLen).coerceAtLeast(beamStart)
                cometPaint.shader = LinearGradient(
                    tailX, t, headX, t,
                    intArrayOf(
                        withAlpha(accentColor, 0),
                        withAlpha(accentColor, 235),
                        Color.argb(245, 232, 252, 255)
                    ),
                    floatArrayOf(0f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawLine(tailX, t, headX, t, cometPaint)
            }

            // Crisp tactical corner brackets
            val arm = dpf(11f)
            canvas.drawLine(l + cut + arm, t, l + cut, t, bracketPaint)
            canvas.drawLine(l + cut, t, l, t + cut, bracketPaint)
            canvas.drawLine(l, t + cut, l, t + cut + arm, bracketPaint)
            canvas.drawLine(r - arm, t, r, t, bracketPaint)
            canvas.drawLine(r, t, r, t + arm, bracketPaint)
            canvas.drawLine(r, bt - cut - arm, r, bt - cut, bracketPaint)
            canvas.drawLine(r, bt - cut, r - cut, bt, bracketPaint)
            canvas.drawLine(r - cut, bt, r - cut - arm, bt, bracketPaint)
            canvas.drawLine(l, bt - arm, l, bt, bracketPaint)
            canvas.drawLine(l, bt, l + arm, bt, bracketPaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private inner class HudRingOrbView(
        context: Context,
        private val ringOnly: Boolean = false,
        private val squareMode: Boolean = false
    ) : View(context) {

        private var sweepAngle = 0f
        private var active = false
        private var accent = COL_CYAN
        private var burstColor = COL_CYAN
        private var modeText = "IDLE"
        private var countText = "0"
        private var rateText = "0/s"
        private var pulseBoost = 0f

        // Up to 4 concurrent expanding sonar intercept ping ripples (0f..1f, -1f = inactive)
        private val rippleProgress = FloatArray(4) { -1f }
        private val rippleColors = IntArray(4) { COL_CYAN }
        private var nextRippleSlot = 0
        private var lastFrameMs = 0L

        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val conePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val spokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.2f)
        }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(4.2f)
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.2f)
        }
        private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.3f)
            pathEffect = DashPathEffect(floatArrayOf(dpf(4.5f), dpf(3.5f)), 0f)
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(2.4f)
            strokeCap = Paint.Cap.ROUND
        }
        private val pipGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val pipCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(250, 236, 253, 255)
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.2f)
        }
        private val modePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = dpf(7.3f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        private val countPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = dpf(14f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            color = COL_TEXT_PRIMARY
        }
        private val ratePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = dpf(7.3f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            color = COL_TEXT_MUTED
        }
        private val rectOuter = RectF()
        private val rectInner = RectF()
        private val squarePath = Path()
        private val sweepMatrix = Matrix()

        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = System.currentTimeMillis()
                val dt = if (lastFrameMs > 0L) ((now - lastFrameMs).coerceIn(8L, 64L) / 1000f) else 0.016f
                lastFrameMs = now
                // Slightly speed up radar sweep during real live packet bursts
                val degPerSec = 148f + pulseBoost * 150f
                sweepAngle = (sweepAngle + degPerSec * dt) % 360f
                if (pulseBoost > 0f) {
                    pulseBoost = (pulseBoost - dt * 2.1f).coerceAtLeast(0f)
                }
                for (i in rippleProgress.indices) {
                    val p = rippleProgress[i]
                    if (p >= 0f) {
                        val next = p + dt * 1.45f
                        rippleProgress[i] = if (next >= 1f) -1f else next
                    }
                }
                invalidate()
            }
        }

        fun emitRipple(color: Int) {
            if (!active) return
            burstColor = color
            pulseBoost = 1f
            rippleProgress[nextRippleSlot] = 0f
            rippleColors[nextRippleSlot] = color
            nextRippleSlot = (nextRippleSlot + 1) % rippleProgress.size
        }

        fun updateState(
            isActive: Boolean,
            accentColor: Int,
            mode: String,
            count: String,
            rate: String,
            hasTraffic: Boolean,
            signalColor: Int = accentColor
        ) {
            accent = accentColor
            modeText = mode
            countText = count
            rateText = rate
            if (isActive != active) {
                active = isActive
                if (active) {
                    lastFrameMs = System.currentTimeMillis()
                    if (!animator.isStarted) animator.start()
                } else {
                    animator.cancel()
                    sweepAngle = 0f
                    pulseBoost = 0f
                    rippleProgress.fill(-1f)
                }
            }
            if (hasTraffic && active) {
                emitRipple(signalColor)
            }
            invalidate()
        }

        fun stopAnimation() {
            animator.cancel()
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            val radius = minOf(w, h) / 2f - dpf(2.8f)

            if (squareMode && ringOnly) {
                val r = dpf(14f)
                val pad = dpf(1.8f)
                rectOuter.set(pad, pad, w - pad, h - pad)
                trackPaint.shader = null
                trackPaint.color = withAlpha(accent, if (active) (115 + (pulseBoost * 120).toInt()) else 105)
                trackPaint.strokeWidth = dpf(1.8f)
                canvas.drawRoundRect(rectOuter, r, r, trackPaint)
                if (active) {
                    val sg = SweepGradient(
                        cx, cy,
                        intArrayOf(
                            withAlpha(burstColor, 0),
                            withAlpha(burstColor, 245),
                            withAlpha(accent, 0),
                            withAlpha(accent, 165),
                            withAlpha(accent, 0)
                        ),
                        floatArrayOf(0f, 0.22f, 0.34f, 0.72f, 0.86f)
                    )
                    sweepMatrix.setRotate(sweepAngle, cx, cy)
                    sg.setLocalMatrix(sweepMatrix)
                    arcPaint.strokeWidth = dpf(2.5f)
                    arcPaint.shader = sg
                    squarePath.reset()
                    squarePath.addRoundRect(rectOuter, r, r, Path.Direction.CW)
                    canvas.drawPath(squarePath, arcPaint)
                }
                val arm = dpf(9f)
                arcPaint.shader = null
                arcPaint.color = withAlpha(if (pulseBoost > 0.25f) burstColor else accent, 245)
                arcPaint.strokeWidth = dpf(2.2f)
                canvas.drawLine(pad, pad + arm, pad, pad + r * 0.45f, arcPaint)
                canvas.drawLine(w - pad - arm, pad, w - pad - r * 0.45f, pad, arcPaint)
                canvas.drawLine(w - pad, h - pad - arm, w - pad, h - pad - r * 0.45f, arcPaint)
                canvas.drawLine(pad + arm, h - pad, pad + r * 0.45f, h - pad, arcPaint)
                return
            }

            if (!ringOnly) {
                corePaint.shader = RadialGradient(
                    cx, cy - radius * 0.25f, radius * 1.15f,
                    Color.argb(244, 11, 24, 44),
                    Color.argb(248, 3, 7, 14),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, radius, corePaint)

                // Active translucent sweeping radar cone + leading lock spoke
                if (active) {
                    canvas.save()
                    canvas.rotate(sweepAngle, cx, cy)
                    conePaint.shader = SweepGradient(
                        cx, cy,
                        intArrayOf(
                            withAlpha(accent, 0),
                            withAlpha(accent, 14),
                            withAlpha(accent, (64 + (pulseBoost * 56).toInt()).coerceAtMost(130)),
                            withAlpha(accent, 0)
                        ),
                        floatArrayOf(0f, 0.08f, 0.24f, 0.265f)
                    )
                    canvas.drawCircle(cx, cy, radius - dpf(1.4f), conePaint)
                    val spokeRad = Math.toRadians(0.24 * 360.0)
                    spokePaint.color = withAlpha(if (pulseBoost > 0.3f) burstColor else accent, 175)
                    canvas.drawLine(
                        cx,
                        cy,
                        cx + (radius - dpf(1.5f)) * cos(spokeRad).toFloat(),
                        cy + (radius - dpf(1.5f)) * sin(spokeRad).toFloat(),
                        spokePaint
                    )
                    canvas.restore()
                }

                // Expanding sonar ping ripples emitted strictly on real traffic bursts
                for (i in rippleProgress.indices) {
                    val p = rippleProgress[i]
                    if (p < 0f) continue
                    val eased = 1f - (1f - p) * (1f - p)
                    val rr = radius * (0.28f + eased * 0.71f)
                    val alpha = ((1f - p) * 215f).toInt().coerceIn(0, 215)
                    ripplePaint.color = withAlpha(rippleColors[i], alpha)
                    ripplePaint.strokeWidth = dpf(1.8f * (1f - p * 0.55f))
                    canvas.drawCircle(cx, cy, rr, ripplePaint)
                }

                // Reactive glow rim pulsing with real incoming traffic
                val activeGlowColor = if (pulseBoost > 0.2f) burstColor else accent
                rimPaint.color = withAlpha(activeGlowColor, if (active) (34 + (pulseBoost * 98).toInt()) else 16)
                canvas.drawCircle(cx, cy, radius - dpf(1f), rimPaint)
            }

            // Outer hairline track
            trackPaint.strokeWidth = dpf(1.1f)
            trackPaint.color = withAlpha(accent, if (active) 98 else 70)
            canvas.drawCircle(cx, cy, radius, trackPaint)

            // Counter-rotating dashed telemetry reticle + inner counter pip
            if (!ringOnly) {
                val innerR = radius - dpf(5.2f)
                rectInner.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
                dashPaint.color = withAlpha(accent, if (active) 95 else 38)
                canvas.save()
                canvas.rotate(-sweepAngle * 0.62f, cx, cy)
                canvas.drawArc(rectInner, 0f, 360f, false, dashPaint)
                if (active) {
                    pipGlowPaint.color = withAlpha(accent, 190)
                    canvas.drawCircle(cx + innerR, cy, dpf(1.6f), pipGlowPaint)
                }
                canvas.restore()
            }

            // Outer sweeping dual laser arcs + glowing tracer head bead
            rectOuter.set(cx - radius, cy - radius, cx + radius, cy + radius)
            arcPaint.strokeWidth = dpf(2.4f)
            if (active) {
                canvas.save()
                canvas.rotate(sweepAngle, cx, cy)
                arcPaint.shader = SweepGradient(
                    cx, cy,
                    intArrayOf(
                        withAlpha(accent, 0),
                        withAlpha(accent, 250),
                        withAlpha(accent, 0),
                        withAlpha(accent, 150),
                        withAlpha(accent, 0)
                    ),
                    floatArrayOf(0f, 0.24f, 0.30f, 0.72f, 0.85f)
                )
                canvas.drawCircle(cx, cy, radius, arcPaint)
                val headRad = Math.toRadians(0.24 * 360.0)
                val hx = cx + radius * cos(headRad).toFloat()
                val hy = cy + radius * sin(headRad).toFloat()
                val headColor = if (pulseBoost > 0.25f) burstColor else accent
                pipGlowPaint.color = withAlpha(headColor, (150 + (pulseBoost * 100).toInt()).coerceAtMost(255))
                canvas.drawCircle(hx, hy, dpf(3.2f + pulseBoost * 1.4f), pipGlowPaint)
                canvas.drawCircle(hx, hy, dpf(1.45f), pipCorePaint)
                canvas.restore()
            } else {
                arcPaint.shader = null
                arcPaint.color = withAlpha(accent, 160)
                canvas.drawArc(rectOuter, -135f, 90f, false, arcPaint)
                canvas.drawArc(rectOuter, 45f, 90f, false, arcPaint)
            }

            // Cardinal precision tick marks
            tickPaint.color = withAlpha(accent, if (active) 215 else 110)
            val tickLen = dpf(3.5f)
            for (deg in intArrayOf(0, 90, 180, 270)) {
                val rad = Math.toRadians(deg.toDouble())
                val x1 = cx + (radius - tickLen) * cos(rad).toFloat()
                val y1 = cy + (radius - tickLen) * sin(rad).toFloat()
                val x2 = cx + (radius + dpf(1f)) * cos(rad).toFloat()
                val y2 = cy + (radius + dpf(1f)) * sin(rad).toFloat()
                canvas.drawLine(x1, y1, x2, y2, tickPaint)
            }

            if (!ringOnly) {
                modePaint.color = if (active) (if (pulseBoost > 0.3f) burstColor else accent) else COL_TEXT_MUTED
                canvas.drawText(modeText, cx, cy - dpf(11.5f), modePaint)
                canvas.drawText(countText, cx, cy + dpf(5.2f), countPaint)
                ratePaint.color = if (active && rateText != "0/s") withAlpha(accent, 235) else COL_TEXT_MUTED
                canvas.drawText(rateText, cx, cy + dpf(16.5f), ratePaint)
            }
        }
    }

    private inner class PacketWaveView(context: Context) : View(context) {
        private var totals = IntArray(28)
        private var httpBars = IntArray(28)
        private var tcpBars = IntArray(28)
        private var udpBars = IntArray(28)
        private val peakHold = FloatArray(28)
        private var accent = COL_CYAN
        private var scanning = false
        private var scanPhase = 0f
        private var lastTickMs = 0L

        // Pre-allocated duplex TX/RX tracer pulses (0f..1f traveling across bus, -1f = empty)
        private val pulsePos = FloatArray(14) { -1f }
        private val pulseIsTx = BooleanArray(14)
        private val pulseCol = IntArray(14) { COL_CYAN }
        private val pulseSpeed = FloatArray(14) { 1.8f }
        private var nextPulse = 0

        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(46, 127, 147, 176)
            strokeWidth = dpf(0.75f)
        }
        private val topGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(24, 127, 147, 176)
            strokeWidth = dpf(0.75f)
        }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val scanLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.2f)
        }
        private val busPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(0.9f)
        }
        private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(2.3f)
            strokeCap = Paint.Cap.ROUND
        }
        private val busLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dpf(6.8f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        private val scanAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = System.currentTimeMillis()
                val dt = if (lastTickMs > 0L) ((now - lastTickMs).coerceIn(10L, 64L) / 1000f) else 0.016f
                lastTickMs = now
                scanPhase = (scanPhase + dt * 0.42f) % 1f
                // Gravity decay on real spectrum peak-hold cap markers
                for (i in peakHold.indices) {
                    if (peakHold[i] > 0f) {
                        peakHold[i] = (peakHold[i] - dt * 0.58f).coerceAtLeast(0f)
                    }
                }
                // Advance active TX / RX packet tracer darts along duplex bus rail
                for (i in pulsePos.indices) {
                    val p = pulsePos[i]
                    if (p >= 0f) {
                        val next = p + dt * pulseSpeed[i]
                        pulsePos[i] = if (next >= 1f) -1f else next
                    }
                }
                panelFrameDrawable?.updateBeam(scanPhase, scanning)
                invalidate()
            }
        }

        fun setData(
            totalHist: IntArray,
            httpHist: IntArray,
            tcpHist: IntArray,
            udpHist: IntArray,
            accentColor: Int,
            isScanning: Boolean
        ) {
            totals = totalHist.copyOf()
            httpBars = httpHist.copyOf()
            tcpBars = tcpHist.copyOf()
            udpBars = udpHist.copyOf()
            accent = accentColor

            val maxVal = (totals.maxOrNull() ?: 0).coerceAtLeast(6)
            for (i in 0 until minOf(totals.size, peakHold.size)) {
                val ratio = if (totals[i] <= 0) 0f else (totals[i].toFloat() / maxVal.toFloat()).coerceIn(0.14f, 1f)
                // Shift peak history visually in step by latching upward immediately
                if (ratio > peakHold[i]) peakHold[i] = ratio
            }

            if (isScanning != scanning) {
                scanning = isScanning
                if (scanning) {
                    lastTickMs = System.currentTimeMillis()
                    if (!scanAnimator.isStarted) scanAnimator.start()
                } else {
                    scanAnimator.cancel()
                    pulsePos.fill(-1f)
                    panelFrameDrawable?.updateBeam(0.32f, false)
                }
            }
            invalidate()
        }

        fun spawnPulse(isTx: Boolean, color: Int) {
            if (!scanning) return
            pulsePos[nextPulse] = 0f
            pulseIsTx[nextPulse] = isTx
            pulseCol[nextPulse] = color
            pulseSpeed[nextPulse] = 1.65f + (nextPulse % 3) * 0.32f
            nextPulse = (nextPulse + 1) % pulsePos.size
        }

        fun stopAnimation() {
            scanAnimator.cancel()
        }

        override fun onDetachedFromWindow() {
            scanAnimator.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f || totals.isEmpty()) return

            val busH = dpf(13f)
            val padY = dpf(2f)
            val specBottom = (h - busH - dpf(2f)).coerceAtLeast(dpf(10f))
            val usableH = (specBottom - padY).coerceAtLeast(4f)

            // Reference oscilloscope hairlines
            canvas.drawLine(0f, specBottom, w, specBottom, basePaint)
            canvas.drawLine(0f, padY + usableH * 0.5f, w, padY + usableH * 0.5f, basePaint)
            canvas.drawLine(0f, padY, w, padY, topGridPaint)

            // Gliding phosphor vertical scanner sweep ribbon when live
            val scanX = w * scanPhase
            if (scanning) {
                val sweepW = dpf(38f)
                val leftX = (scanX - sweepW).coerceAtLeast(0f)
                scanPaint.shader = LinearGradient(
                    leftX, 0f, scanX, 0f,
                    intArrayOf(withAlpha(accent, 0), withAlpha(accent, 42)),
                    null,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(leftX, padY, scanX, specBottom, scanPaint)
            }

            val maxVal = (totals.maxOrNull() ?: 0).coerceAtLeast(6)
            val n = totals.size
            val gap = dpf(2f)
            val barW = ((w - gap * (n - 1)) / n).coerceAtLeast(dpf(1.5f))

            for (i in 0 until n) {
                val x = i * (barW + gap)
                val totalV = totals[i]
                val barCenter = x + barW * 0.5f
                val nearSweep = if (scanning) (1f - (abs(barCenter - scanX) / dpf(26f)).coerceIn(0f, 1f)) else 0f

                if (totalV <= 0) {
                    capPaint.color = withAlpha(accent, (42 + (nearSweep * 95).toInt()).coerceAtMost(145))
                    canvas.drawRect(x, specBottom - dpf(1.4f), x + barW, specBottom, capPaint)
                } else {
                    val ratio = (totalV.toFloat() / maxVal.toFloat()).coerceIn(0.14f, 1f)
                    val totalH = usableH * ratio
                    val hCount = httpBars[i].coerceAtLeast(0)
                    val tCount = tcpBars[i].coerceAtLeast(0)
                    val uCount = udpBars[i].coerceAtLeast(0)
                    val sumProto = (hCount + tCount + uCount).coerceAtLeast(1)

                    var cursorY = specBottom
                    val boostAlpha = (205 + (nearSweep * 48).toInt()).coerceAtMost(255)
                    if (uCount > 0) {
                        val segH = totalH * (uCount.toFloat() / sumProto.toFloat())
                        barPaint.color = withAlpha(COL_CYAN, boostAlpha)
                        canvas.drawRect(x, cursorY - segH, x + barW, cursorY, barPaint)
                        cursorY -= segH
                    }
                    if (tCount > 0) {
                        val segH = totalH * (tCount.toFloat() / sumProto.toFloat())
                        barPaint.color = withAlpha(COL_AMBER, boostAlpha)
                        canvas.drawRect(x, cursorY - segH, x + barW, cursorY, barPaint)
                        cursorY -= segH
                    }
                    if (hCount > 0) {
                        val segH = totalH * (hCount.toFloat() / sumProto.toFloat())
                        barPaint.color = withAlpha(COL_EMERALD, boostAlpha)
                        canvas.drawRect(x, cursorY - segH, x + barW, cursorY, barPaint)
                        cursorY -= segH
                    }
                    if (cursorY == specBottom) {
                        barPaint.color = withAlpha(accent, boostAlpha)
                        canvas.drawRect(x, specBottom - totalH, x + barW, specBottom, barPaint)
                    }
                }

                // Falling gravity peak-hold cap
                val pk = peakHold[i]
                if (pk > 0.04f) {
                    val capY = (specBottom - usableH * pk).coerceAtLeast(padY)
                    capPaint.color = Color.argb(235, 224, 249, 255)
                    canvas.drawRect(x, capY, x + barW, (capY + dpf(1.5f)).coerceAtMost(specBottom), capPaint)
                }
            }

            if (scanning) {
                scanLinePaint.color = withAlpha(accent, 195)
                canvas.drawLine(scanX, padY, scanX, specBottom, scanLinePaint)
            }

            // Bottom Duplex TX ▲ / RX ▼ Packet Transit Bus Rail
            val busY = h - busH * 0.45f
            val labelPad = dpf(24f)
            val railLeft = labelPad
            val railRight = (w - labelPad).coerceAtLeast(railLeft + dpf(20f))

            busLabelPaint.textAlign = Paint.Align.LEFT
            busLabelPaint.color = if (scanning) withAlpha(COL_CYAN, 200) else COL_SLATE_DIM
            canvas.drawText("TX▲", 0f, busY + dpf(2.3f), busLabelPaint)

            busLabelPaint.textAlign = Paint.Align.RIGHT
            busLabelPaint.color = if (scanning) withAlpha(COL_AMBER, 200) else COL_SLATE_DIM
            canvas.drawText("RX▼", w, busY + dpf(2.3f), busLabelPaint)

            busPaint.color = withAlpha(accent, if (scanning) 68 else 36)
            canvas.drawLine(railLeft, busY, railRight, busY, busPaint)

            val railLen = railRight - railLeft
            val dashLen = dpf(14f)
            var txActive = false
            var rxActive = false
            for (i in pulsePos.indices) {
                val p = pulsePos[i]
                if (p < 0f) continue
                val isTx = pulseIsTx[i]
                if (isTx) txActive = true else rxActive = true
                val col = pulseCol[i]
                val alpha = ((1f - p * 0.35f) * 250f).toInt().coerceIn(70, 250)
                if (isTx) {
                    val hx = railLeft + railLen * p
                    val tx = (hx - dashLen).coerceAtLeast(railLeft)
                    pulsePaint.color = withAlpha(col, alpha)
                    canvas.drawLine(tx, busY, hx, busY, pulsePaint)
                } else {
                    val hx = railRight - railLen * p
                    val tx = (hx + dashLen).coerceAtMost(railRight)
                    pulsePaint.color = withAlpha(col, alpha)
                    canvas.drawLine(hx, busY, tx, busY, pulsePaint)
                }
            }
            // Subtle standby carrier notch when scanning with zero active traffic
            if (scanning && !txActive && !rxActive) {
                val cxPos = railLeft + railLen * scanPhase
                pulsePaint.color = withAlpha(accent, 95)
                canvas.drawLine(cxPos - dpf(4f), busY, cxPos + dpf(4f), busY, pulsePaint)
            }
        }
    }

    private fun makeTabBackground(selected: Boolean, accentColor: Int): Drawable {
        if (!selected) {
            return GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
            }
        }
        val fill = GradientDrawable().apply {
            setColor(withAlpha(accentColor, 26))
        }
        val underline = GradientDrawable().apply {
            setColor(accentColor)
        }
        return LayerDrawable(arrayOf(fill, underline)).apply {
            setLayerGravity(1, Gravity.BOTTOM)
            setLayerHeight(1, dp(2))
        }
    }

    // ─── Right-Edge Tactical Dock Handle ─────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    private fun showEdgeHotspot() {
        if (edgeHotspotView != null || !Settings.canDrawOverlays(this)) return

        val tab = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC050B16"))
                cornerRadii = floatArrayOf(
                    dpf(9f), dpf(9f),
                    0f, 0f,
                    0f, 0f,
                    dpf(9f), dpf(9f)
                )
                setStroke(dp(1), withAlpha(COL_CYAN, 145))
            }
            elevation = dpf(8f)
        }

        val bar = View(this).apply {
            background = GradientDrawable().apply {
                setColor(COL_CYAN)
                cornerRadius = dpf(2f)
            }
            layoutParams = FrameLayout.LayoutParams(dp(2), dp(28), Gravity.CENTER)
        }
        tab.addView(bar)

        edgeParams = WindowManager.LayoutParams(
            dp(16),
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

    // ─── Floating Concentric Telemetry Orb ───────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingButton(initialPosX: Int? = null, initialPosY: Int? = null) {
        if (buttonView != null || !Settings.canDrawOverlays(this)) return

        val prefs = getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val isCircle = prefs.getBoolean("overlay_circle_shape", CaptureBus.stats.value.overlayCircleShape)
        val customBitmap = loadCustomIconBitmap()
        val st = CaptureBus.stats.value
        val active = st.isVpnActive || st.isCapturing
        val accent = orbAccent(st)
        val totalLbl = formatCompactCount(totalPacketCount(st).toInt().coerceAtLeast(CaptureBus.recentLogs.value.size))
        val modeLbl = when {
            st.isPaused -> "PAUSE"
            st.isVpnActive && st.isCapturing -> "HYBRID"
            st.isVpnActive -> "VPN"
            st.isCapturing -> "HTTP"
            else -> "IDLE"
        }

        val rootView: View = if (customBitmap != null) {
            val sizePx = dp(64)
            val innerPx = dp(56)
            val cornerPx = if (isCircle) innerPx / 2f else dpf(12f)

            val frame = FrameLayout(this).apply {
                layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
                elevation = dpf(12f)
            }

            val img = ImageView(this).apply {
                setImageBitmap(customBitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(innerPx, innerPx, Gravity.CENTER)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                    }
                }
                clipToOutline = true
            }

            val ring = HudRingOrbView(this, ringOnly = true, squareMode = !isCircle).apply {
                layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
                updateState(active, accent, modeLbl, totalLbl, "${currentPps}/s", false)
            }
            customRingView = ring
            hudOrbView = null

            val badge = TextView(this).apply {
                text = totalLbl
                setTextColor(COL_BG_VOID)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(5), dp(1), dp(5), dp(1))
                background = GradientDrawable().apply {
                    setColor(accent)
                    cornerRadius = dpf(4f)
                    setStroke(dp(1), COL_BG_VOID)
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.END
                )
            }
            customBadgeLabel = badge

            frame.addView(img)
            frame.addView(ring)
            frame.addView(badge)
            frame
        } else {
            val orbSize = dp(68)
            val orb = HudRingOrbView(this, ringOnly = false).apply {
                layoutParams = FrameLayout.LayoutParams(orbSize, orbSize)
                elevation = dpf(12f)
                updateState(active, accent, modeLbl, totalLbl, "${currentPps}/s", false)
            }
            hudOrbView = orb
            customRingView = null
            customBadgeLabel = null
            orb
        }

        val sizeParam = if (customBitmap != null) dp(64) else dp(68)
        buttonParams = WindowManager.LayoutParams(
            sizeParam,
            sizeParam,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = initialPosX ?: dp(14)
            y = initialPosY ?: dp(136)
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
                    rootView.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80L).start()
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
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    rootView.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                    if (event.action == MotionEvent.ACTION_UP && !moved) {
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

    private fun refreshOrbAndWave(st: CaptureStats, hasTraffic: Boolean, signalColor: Int = orbAccent(st)) {
        val active = st.isVpnActive || st.isCapturing
        val accent = orbAccent(st)
        val total = totalPacketCount(st).toInt().coerceAtLeast(CaptureBus.recentLogs.value.size)
        val totalLbl = formatCompactCount(total)
        val modeLbl = when {
            st.isPaused -> "PAUSE"
            st.isVpnActive && st.isCapturing -> "HYBRID"
            st.isVpnActive -> "VPN"
            st.isCapturing -> "HTTP"
            else -> "IDLE"
        }
        val rateLbl = if (active) "${currentPps}/s" else "IDLE"
        hudOrbView?.updateState(active, accent, modeLbl, totalLbl, rateLbl, hasTraffic, signalColor)
        customRingView?.updateState(active, accent, modeLbl, totalLbl, rateLbl, hasTraffic, signalColor)
        customBadgeLabel?.apply {
            text = totalLbl
            (background as? GradientDrawable)?.setColor(if (hasTraffic) signalColor else accent)
        }
        val pAccent = currentAccent(st)
        val scanning = active && !isFrozen && !st.isPaused
        waveView?.setData(ppsHistory, httpHistory, tcpHistory, udpHistory, pAccent, scanning)
        waveRateLabel?.apply {
            text = when {
                isFrozen -> "HOLD · ${currentPps} pkt/s"
                currentPps > 0 -> "LOCK · ${currentPps} pkt/s"
                active -> "SCAN · 0 pkt/s"
                else -> "IDLE · 0 pkt/s"
            }
            setTextColor(if (currentPps > 0 || isFrozen) pAccent else if (active) withAlpha(pAccent, 185) else COL_TEXT_MUTED)
        }
        waveStatsLabel?.text = "H:${st.httpCount} · T:${st.tcpCount} · U:${st.udpCount} · DEC:${st.udpDecodedCount}"
    }

    private fun startCollectors() {
        logCollectorJob?.cancel()
        logCollectorJob = serviceScope.launch {
            CaptureBus.recentLogs.collect { logs ->
                if (logs.isNotEmpty()) {
                    val newestId = logs.first().id
                    if (lastPulseEventId >= 0L && newestId > lastPulseEventId) {
                        val pins = PinManager.ensureLoaded(this@OverlayService)
                        val fresh = logs.takeWhile { it.id > lastPulseEventId }.take(5)
                        var rippleCol: Int? = null
                        fresh.forEach { ev ->
                            val cat = ev.effectiveCategory(pins)
                            val col = when {
                                cat == "DAMAGE" -> COL_ROSE
                                ev.protocol == ProtocolType.HTTP -> COL_EMERALD
                                ev.protocol == ProtocolType.TCP -> COL_AMBER
                                cat == "ZONE" -> COL_VIOLET
                                else -> COL_CYAN
                            }
                            if (cat == "DAMAGE" || rippleCol == null) rippleCol = col
                            waveView?.spawnPulse(ev.direction == Direction.C2S, col)
                        }
                        rippleCol?.let { col ->
                            hudOrbView?.emitRipple(col)
                            customRingView?.emitRipple(col)
                        }
                    }
                    lastPulseEventId = newestId
                }
                if (panelView != null && !isFrozen) {
                    runCatching { renderOverlayLogs(logs) }
                }
                delay(280L)
            }
        }
        statsCollectorJob?.cancel()
        statsCollectorJob = serviceScope.launch {
            CaptureBus.stats.collect { st ->
                refreshOrbAndWave(st, false)
                delay(320L)
            }
        }
        rateTickerJob?.cancel()
        rateTickerJob = serviceScope.launch {
            while (true) {
                val now = System.currentTimeMillis()
                val st = CaptureBus.stats.value
                val total = totalPacketCount(st)
                val hNow = st.httpCount.toLong()
                val tNow = st.tcpCount.toLong()
                val uNow = st.udpCount.toLong()
                var delta = 0L
                var dh = 0
                var dt = 0
                var du = 0
                if (lastTotalPackets >= 0L && now > lastSampleMs && total >= lastTotalPackets) {
                    delta = total - lastTotalPackets
                    dh = (hNow - lastHttpCount).coerceAtLeast(0L).toInt()
                    dt = (tNow - lastTcpCount).coerceAtLeast(0L).toInt()
                    du = (uNow - lastUdpCount).coerceAtLeast(0L).toInt()
                    val dtMs = (now - lastSampleMs).coerceAtLeast(150L)
                    currentPps = ((delta * 1000L) / dtMs).toInt()
                } else {
                    currentPps = 0
                }
                lastTotalPackets = total
                lastHttpCount = hNow
                lastTcpCount = tNow
                lastUdpCount = uNow
                lastSampleMs = now

                System.arraycopy(ppsHistory, 1, ppsHistory, 0, ppsHistory.size - 1)
                System.arraycopy(httpHistory, 1, httpHistory, 0, httpHistory.size - 1)
                System.arraycopy(tcpHistory, 1, tcpHistory, 0, tcpHistory.size - 1)
                System.arraycopy(udpHistory, 1, udpHistory, 0, udpHistory.size - 1)
                ppsHistory[ppsHistory.size - 1] = currentPps
                httpHistory[httpHistory.size - 1] = dh
                tcpHistory[tcpHistory.size - 1] = dt
                udpHistory[udpHistory.size - 1] = du

                val sigCol = when {
                    dh > 0 && dh >= du && dh >= dt -> COL_EMERALD
                    dt > 0 && dt > du -> COL_AMBER
                    du > 0 -> COL_CYAN
                    else -> orbAccent(st)
                }
                refreshOrbAndWave(st, delta > 0L, sigCol)
                delay(360L)
            }
        }
    }

    // ─── Expandable Futuristic Tactical Glass HUD Panel ──────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    private fun showLiveLogPanel() {
        if (panelView != null || !Settings.canDrawOverlays(this)) return

        val st = CaptureBus.stats.value
        val accent = currentAccent(st)
        val bgAlpha = when (panelAlphaMode) {
            1 -> 196 // ~75%
            2 -> 146 // ~55%
            else -> 240 // ~94%
        }

        val frame = HudFrameDrawable(bgAlpha = bgAlpha, accentColor = accent, cutDp = 12f, drawGridHeader = true)
        panelFrameDrawable = frame
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = frame
            elevation = dpf(16f)
        }

        // Row 1: Tactical Drag Header + LIVE/HOLD + Alpha + Height + Close
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }

        val liveGlyph = if (isFrozen) "■" else if (st.isVpnActive || st.isCapturing) "●" else "○"
        val modeName = when {
            st.isVpnActive && st.isCapturing -> "NETTRACE · HYBRID"
            st.isVpnActive -> "NETTRACE · VPN"
            st.isCapturing -> "NETTRACE · HTTP"
            else -> "NETTRACE · HUD"
        }
        val headerTitle = TextView(this).apply {
            text = "$liveGlyph $modeName"
            setTextColor(COL_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val holdBtn = TextView(this).apply {
            text = if (isFrozen) "HOLD" else "LIVE"
            setTextColor(if (isFrozen) COL_BG_VOID else accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.06f
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                setColor(if (isFrozen) COL_AMBER else withAlpha(accent, 24))
                cornerRadius = dpf(4f)
                setStroke(dp(1), if (isFrozen) COL_AMBER else withAlpha(accent, 175))
            }
            setOnClickListener {
                isFrozen = !isFrozen
                frozenLogsSnapshot = if (isFrozen) CaptureBus.recentLogs.value else emptyList()
                refreshPanel()
            }
        }

        val alphaBtn = TextView(this).apply {
            text = when (panelAlphaMode) {
                1 -> "75%"
                2 -> "55%"
                else -> "95%"
            }
            setTextColor(COL_CYAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(7), dp(3), dp(5), dp(3))
            setOnClickListener {
                panelAlphaMode = (panelAlphaMode + 1) % 3
                refreshPanel()
            }
        }

        val sizeBtn = TextView(this).apply {
            text = if (expandedHeight) "MINI" else "TALL"
            setTextColor(COL_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(5), dp(3), dp(6), dp(3))
            setOnClickListener {
                expandedHeight = !expandedHeight
                refreshPanel()
            }
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(COL_ROSE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(6), dp(2), dp(2), dp(2))
            setOnClickListener { hideLiveLogPanel() }
        }

        header.addView(headerTitle)
        header.addView(holdBtn)
        header.addView(alphaBtn)
        header.addView(sizeBtn)
        header.addView(closeBtn)
        root.addView(header)

        // Row 2: Live Packet Throughput Telemetry Strip (real pkt/s waveform)
        val waveMeta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(2))
        }
        val statsTv = TextView(this).apply {
            text = "H:${st.httpCount} · T:${st.tcpCount} · U:${st.udpCount} · DEC:${st.udpDecodedCount}"
            setTextColor(COL_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f)
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val rateTv = TextView(this).apply {
            text = if (isFrozen) "HOLD · ${currentPps} pkt/s" else "${currentPps} pkt/s"
            setTextColor(if (currentPps > 0 || isFrozen) accent else COL_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        waveStatsLabel = statsTv
        waveRateLabel = rateTv
        waveMeta.addView(statsTv)
        waveMeta.addView(rateTv)
        root.addView(waveMeta)

        val wave = PacketWaveView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply {
                bottomMargin = dp(6)
            }
            val scanning = (st.isVpnActive || st.isCapturing) && !isFrozen && !st.isPaused
            setData(ppsHistory, httpHistory, tcpHistory, udpHistory, accent, scanning)
        }
        waveView = wave
        root.addView(wave)

        // Thin divider line
        root.addView(View(this).apply {
            setBackgroundColor(withAlpha(accent, 45))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })

        // Row 3: Scrollable Bottom-Underlined Category Tab Rail
        val tabScroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        PacketFilterTab.entries.forEach { tab ->
            val selected = activeTab == tab
            val tabColor = when (tab) {
                PacketFilterTab.HTTP -> COL_EMERALD
                PacketFilterTab.DAMAGE -> COL_ROSE
                PacketFilterTab.FIRE -> COL_AMBER
                PacketFilterTab.ZONE -> COL_VIOLET
                PacketFilterTab.TCP -> COL_AMBER
                else -> COL_CYAN
            }
            val btn = TextView(this).apply {
                text = tab.label
                setTextColor(if (selected) tabColor else COL_TEXT_MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f)
                typeface = Typeface.create(Typeface.MONOSPACE, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setPadding(dp(9), dp(6), dp(9), dp(6))
                background = makeTabBackground(selected, tabColor)
                setOnClickListener {
                    activeTab = tab
                    refreshPanel()
                }
            }
            tabRow.addView(btn)
        }
        tabScroller.addView(tabRow)
        root.addView(tabScroller)

        root.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#16263F"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                bottomMargin = dp(5)
            }
        })

        // Row 4: Sub-toolbar (Zero Auto-Scroll notice + Reset Pins + Clear)
        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        val statusHint = TextView(this).apply {
            text = if (isFrozen) "Frozen · tap row to inspect or pin" else "Manual scroll · ${activeTab.label}"
            setTextColor(if (isFrozen) COL_AMBER else COL_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val resetPinsBtn = TextView(this).apply {
            text = "Reset Pins"
            setTextColor(COL_CYAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setOnClickListener {
                PinManager.resetDefaultPins(this@OverlayService)
                renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
                Toast.makeText(this@OverlayService, "CMD pins reset", Toast.LENGTH_SHORT).show()
                serviceScope.launch(Dispatchers.IO) {
                    RetroactiveRedecoder.refreshPinCategoriesInLogs(this@OverlayService, logStorage)
                    serviceScope.launch {
                        renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
                    }
                }
            }
        }
        val clearBtn = TextView(this).apply {
            text = "Clear"
            setTextColor(COL_ROSE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(6), dp(2), dp(2), dp(2))
            setOnClickListener {
                CaptureBus.clearLogs()
                frozenLogsSnapshot = emptyList()
                ppsHistory.fill(0)
                currentPps = 0
                renderOverlayLogs(emptyList())
                refreshOrbAndWave(CaptureBus.stats.value, false)
            }
        }
        actionBar.addView(statusHint)
        actionBar.addView(resetPinsBtn)
        actionBar.addView(clearBtn)
        root.addView(actionBar)

        val scrollHeightDp = if (expandedHeight) 396 else 248
        val scrollView = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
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

        val panelFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        panelParams = WindowManager.LayoutParams(
            dp(362),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            panelFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = if (::panelParams.isInitialized) panelParams.x else 0
            y = if (::panelParams.isInitialized) panelParams.y else dp(56)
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

        if (activeTab == PacketFilterTab.DAMAGE) {
            renderDamageCmdFinder(container, pins)
        }

        if (filtered.isEmpty()) {
            val pinnedDmg = pins.filterValues { it == "DAMAGE" }.keys
            val emptyTv = TextView(this).apply {
                text = when {
                    activeTab == PacketFilterTab.HTTP -> "Waiting for HTTP proxy requests on :3030..."
                    activeTab == PacketFilterTab.DAMAGE && pinnedDmg.isEmpty() ->
                        "এখনো কোনো DAMAGE CMD পিন করা হয়নি — উপরের MARK ব্যবহার করে +DMG ট্যাপ করুন।"
                    activeTab == PacketFilterTab.DAMAGE ->
                        "Pinned CMD ${pinnedDmg.joinToString(", ")} — পরবর্তী হিটের অপেক্ষায়..."
                    else -> "No ${activeTab.label} packets yet. Enable NetTrace VPN or HTTP Proxy."
                }
                setTextColor(COL_TEXT_MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.MONOSPACE
                setPadding(dp(4), dp(14), dp(4), dp(14))
            }
            container.addView(emptyTv)
            return
        }

        val prevMaxId = lastRenderedMaxEventId
        filtered.firstOrNull()?.let { top ->
            if (!isFrozen && top.id > lastRenderedMaxEventId) {
                lastRenderedMaxEventId = top.id
            }
        }

        filtered.forEach { ev ->
            val isExpanded = expandedEventId == ev.id
            val isFreshRow = !isFrozen && prevMaxId >= 0L && ev.id > prevMaxId
            val effectiveCat = ev.effectiveCategory(pins)
            val pinTag = ev.cmdId?.let { pins[it] }

            val accent = when {
                ev.protocol == ProtocolType.HTTP -> COL_EMERALD
                effectiveCat == "DAMAGE" -> COL_ROSE
                effectiveCat == "FIRE" -> COL_AMBER
                effectiveCat == "ZONE" -> COL_VIOLET
                ev.protocol == ProtocolType.TCP -> COL_AMBER
                else -> COL_CYAN
            }

            val baseRowColor = if (isExpanded) Color.parseColor("#E60D1A2E") else Color.parseColor("#B808101E")
            val rowBg = GradientDrawable().apply {
                setColor(if (isFreshRow) withAlpha(accent, 92) else baseRowColor)
                cornerRadius = dpf(4f)
                setStroke(
                    dp(1),
                    when {
                        isFreshRow -> withAlpha(accent, 230)
                        pinTag != null -> withAlpha(COL_VIOLET, 165)
                        isExpanded -> withAlpha(accent, 175)
                        else -> Color.parseColor("#16263F")
                    }
                )
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(7), dp(9), dp(7))
                background = rowBg
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5) }
                setOnClickListener {
                    expandedEventId = if (isExpanded) null else ev.id
                    renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
                }
            }

            if (isFreshRow) {
                ValueAnimator.ofArgb(withAlpha(accent, 88), baseRowColor).apply {
                    duration = 380L
                    addUpdateListener { anim ->
                        rowBg.setColor(anim.animatedValue as Int)
                    }
                    start()
                }
            }

            val dirGlyph = if (ev.direction == Direction.C2S) "▲ C2S" else "▼ S2C"
            val tagText = pinTag?.let { "PIN:$it" } ?: (ev.actionTag ?: effectiveCat)
            val topLine = TextView(this).apply {
                text = "${ev.protocol} · $dirGlyph · #${ev.seq} · ${ev.lengthBytes}B · $tagText"
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }

            val summaryLine = TextView(this).apply {
                text = ev.summary
                setTextColor(COL_TEXT_PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.6f)
                setPadding(0, dp(2), 0, 0)
            }

            row.addView(topLine)
            row.addView(summaryLine)

            if (isExpanded) {
                row.addView(View(this).apply {
                    setBackgroundColor(withAlpha(accent, 55))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                        topMargin = dp(5)
                        bottomMargin = dp(4)
                    }
                })

                val detailSb = StringBuilder()
                detailSb.append("${ev.captureSource} · ${ev.endpoint}\n")
                if (!ev.decodedMethod.isNullOrBlank()) detailSb.append("Decode: ${ev.decodedMethod}\n")
                if (ev.protobufTree.isNotEmpty()) {
                    ev.protobufTree.take(10).forEach { f ->
                        detailSb.append("  f${f.fieldNumber} [${f.wireType}] = ${f.value}\n")
                    }
                }
                if (ev.decryptedHex.isNotBlank()) {
                    detailSb.append("Plain: ${ev.decryptedHex.take(120)}\n")
                }
                val wire = ev.wireHex.ifBlank { ev.hexPreview }
                if (wire.isNotBlank()) {
                    detailSb.append("Wire: ${wire.take(120)}")
                }
                val detailTv = TextView(this).apply {
                    text = detailSb.toString().trim()
                    setTextColor(COL_TEXT_MUTED)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                    typeface = Typeface.MONOSPACE
                }
                row.addView(detailTv)

                val cmdId = ev.cmdId
                if (ev.protocol == ProtocolType.UDP && cmdId != null) {
                    val pinScroller = HorizontalScrollView(this).apply {
                        isHorizontalScrollBarEnabled = false
                        setPadding(0, dp(6), 0, 0)
                    }
                    val pinRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    PinManager.PRESET_TAGS.forEach { tag ->
                        val activePin = pinTag == tag
                        val chipColor = if (tag == "DAMAGE") COL_ROSE else COL_CYAN
                        val chip = TextView(this).apply {
                            text = if (activePin) "✓ $tag" else "+$tag"
                            setTextColor(if (activePin) COL_BG_VOID else COL_TEXT_PRIMARY)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f)
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                            setPadding(dp(7), dp(3), dp(7), dp(3))
                            background = GradientDrawable().apply {
                                setColor(if (activePin) chipColor else Color.parseColor("#0B1628"))
                                cornerRadius = dpf(3f)
                                setStroke(dp(1), if (activePin) chipColor else Color.parseColor("#243A5E"))
                            }
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { marginEnd = dp(4) }
                            setOnClickListener {
                                applyPinAsync(cmdId, tag)
                            }
                        }
                        pinRow.addView(chip)
                    }
                    if (pinTag != null) {
                        val unpin = TextView(this).apply {
                            text = "Unpin"
                            setTextColor(COL_ROSE)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f)
                            typeface = Typeface.MONOSPACE
                            setPadding(dp(7), dp(3), dp(5), dp(3))
                            setOnClickListener { applyPinAsync(cmdId, null) }
                        }
                        pinRow.addView(unpin)
                    }
                    pinScroller.addView(pinRow)
                    row.addView(pinScroller)
                }
            }

            container.addView(row)
        }
        // Strict zero auto-scroll preserved
    }

    private fun renderDamageCmdFinder(container: LinearLayout, pins: Map<Int, String>) {
        val cmdStats = CaptureBus.cmdStats.value
        val baseline = CaptureBus.cmdBaseline.value
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), dp(8), dp(9), dp(7))
            background = HudFrameDrawable(
                bgAlpha = 224,
                accentColor = COL_ROSE,
                cutDp = 7f,
                drawGridHeader = false,
                topColorRgb = Color.parseColor("#160812"),
                bottomColorRgb = Color.parseColor("#0B0712")
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = "DAMAGE CMD FINDER"
            setTextColor(Color.parseColor("#FF6B8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val markBtn = TextView(this).apply {
            text = if (baseline == null) "MARK" else "RE-MARK"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                setColor(COL_ROSE)
                cornerRadius = dpf(3f)
            }
            setOnClickListener {
                CaptureBus.markCmdBaseline()
                renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
            }
        }
        head.addView(titleTv)
        head.addView(markBtn)
        if (baseline != null) {
            val clrBtn = TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor("#FF6B8A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setPadding(dp(7), dp(2), dp(2), dp(2))
                setOnClickListener {
                    CaptureBus.clearCmdBaseline()
                    renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
                }
            }
            head.addView(clrBtn)
        }
        card.addView(head)

        val hintTv = TextView(this).apply {
            text = when {
                cmdStats.isEmpty() -> "ম্যাচে ঢুকে ফায়ার/ডেমেজ দিলে ডিকোডেড CMD এখানে দেখাবে।"
                baseline == null -> "আগে MARK চাপুন → টার্গেটে ডেমেজ দিন → নতুন CMD (+Δ)-এ +DMG ট্যাপ করুন।"
                else -> "MARK চালু — এখন ডেমেজ দিন, বিরল নতুন CMD উপরে (+Δ) দেখাবে।"
            }
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
            setPadding(0, dp(3), 0, dp(4))
        }
        card.addView(hintTv)

        val candidates = cmdStats.values
            .filter { it.cmdId >= 6 && pins[it.cmdId] != "DAMAGE" }
            .mapNotNull { st ->
                val delta = if (baseline != null) st.count - (baseline[st.cmdId] ?: 0) else st.count
                if (baseline != null && delta <= 0) null else (st to delta)
            }
            .sortedWith(
                compareByDescending<Pair<UdpCmdStat, Int>> {
                    it.first.category == "EVENTS" || it.first.category == "FIRE"
                }.thenBy { it.second }.thenByDescending { it.first.lastSeenMs }
            )
            .take(6)

        candidates.forEach { (st, delta) ->
            val cRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(3), dp(6), dp(3))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#C8080F1D"))
                    cornerRadius = dpf(3f)
                    setStroke(dp(1), withAlpha(if (baseline != null) COL_AMBER else COL_ROSE, 65))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(3) }
            }
            val countLbl = if (baseline != null) "+$delta" else "×${st.count}"
            val infoTv = TextView(this).apply {
                text = "${st.cmdName} · ${st.direction} · ${st.lastLen}B · $countLbl"
                setTextColor(if (baseline != null) COL_AMBER else COL_TEXT_PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
                typeface = Typeface.MONOSPACE
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val pinBtn = TextView(this).apply {
                text = "+DMG"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(7), dp(2), dp(7), dp(2))
                background = GradientDrawable().apply {
                    setColor(COL_ROSE)
                    cornerRadius = dpf(3f)
                }
                setOnClickListener { applyPinAsync(st.cmdId, "DAMAGE") }
            }
            cRow.addView(infoTv)
            cRow.addView(pinBtn)
            card.addView(cRow)
        }
        container.addView(card)
    }

    private fun applyPinAsync(cmdId: Int, tag: String?) {
        if (tag != null) {
            PinManager.pinCmd(this, cmdId, tag)
        } else {
            PinManager.unpinCmd(this, cmdId)
        }
        renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
        serviceScope.launch(Dispatchers.IO) {
            RetroactiveRedecoder.refreshPinCategoriesInLogs(this@OverlayService, logStorage)
            serviceScope.launch {
                renderOverlayLogs(if (isFrozen) frozenLogsSnapshot else CaptureBus.recentLogs.value)
            }
        }
    }

    private fun hideLiveLogPanel() {
        waveView?.stopAnimation()
        panelFrameDrawable?.updateBeam(0.32f, false)
        panelFrameDrawable = null
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        logScrollView = null
        logListContainer = null
        waveView = null
        waveStatsLabel = null
        waveRateLabel = null
    }

    private fun removeFloatingButtonAndPanel(keepPanel: Boolean = false) {
        logCollectorJob?.cancel()
        statsCollectorJob?.cancel()
        rateTickerJob?.cancel()
        hudOrbView?.stopAnimation()
        customRingView?.stopAnimation()
        hudOrbView = null
        customRingView = null
        customBadgeLabel = null
        if (!keepPanel) {
            hideLiveLogPanel()
        }
        buttonView?.let { runCatching { windowManager.removeView(it) } }
        buttonView = null
        if (!keepPanel) {
            CaptureBus.updateStats { it.copy(overlayVisible = false) }
        }
    }
}
