package com.nettrace.vpncapture.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Futuristic router-style signal wave & hardware port LED visualizer.
 * Driven strictly by real captured packet pulses (never fake random data).
 */
class TelemetryScopeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { COMPACT_RADAR, HUD_SCOPE }

    var mode: Mode = Mode.HUD_SCOPE
        set(value) {
            field = value
            invalidate()
        }

    private var isCapturing = false
    private var livePps = 0
    private var liveKbPerSec = 0.0

    // Router signal wave & hardware LED states (0f..1f), driven by real packets
    private var signalWavePhase = 0f
    private var rippleRadius = 0f
    private var signalLevel = 0f
    private var udpLed = 0f
    private var tcpLed = 0f
    private var decLed = 0f
    private var linkLed = 0f

    // Recent burst history for stepped router signal bars
    private val barCount = 12
    private val signalBars = FloatArray(barCount)
    private var barWriteIdx = 0
    private var lastFrameMs = 0L
    private var lastHitMs = 0L

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F2136")
        strokeWidth = dp(0.75f)
        style = Paint.Style.STROKE
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ledGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(9f)
        typeface = android.graphics.Typeface.MONOSPACE
        isFakeBoldText = true
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(8f)
        typeface = android.graphics.Typeface.MONOSPACE
    }

    private val rectF = RectF()
    private val arcRect = RectF()
    private var animScheduled = false

    private val tickRunnable = Runnable {
        animScheduled = false
        stepAndRedraw()
    }

    fun setCapturing(active: Boolean) {
        if (isCapturing != active) {
            isCapturing = active
            if (!active) {
                livePps = 0
                liveKbPerSec = 0.0
                signalLevel = 0f
                linkLed = 0f
            } else {
                linkLed = 1f
            }
            scheduleTickIfNeeded()
            invalidate()
        }
    }

    fun updateRate(pps: Int, kbPerSec: Double) {
        livePps = pps
        liveKbPerSec = kbPerSec
        if (isCapturing && pps > 0) {
            val targetLevel = (pps / 35f).coerceIn(0.22f, 1f)
            signalLevel = max(signalLevel, targetLevel)
        }
        invalidate()
    }

    fun pushPacketPulse(isUdp: Boolean, isC2s: Boolean, byteLen: Int, decoded: Boolean = false) {
        val strength = (byteLen / 520f).coerceIn(0.28f, 1.0f)
        signalLevel = max(signalLevel, strength)
        signalBars[barWriteIdx] = max(signalBars[barWriteIdx], strength)
        barWriteIdx = (barWriteIdx + 1) % barCount

        if (isUdp) udpLed = 1f else tcpLed = 1f
        if (decoded) decLed = 1f
        linkLed = 1f

        if (rippleRadius <= 0.02f || rippleRadius > 0.45f) {
            rippleRadius = 0.06f
        }
        lastHitMs = SystemClock.uptimeMillis()
        scheduleTickIfNeeded()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrameMs = SystemClock.uptimeMillis()
        scheduleTickIfNeeded()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tickRunnable)
        animScheduled = false
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            scheduleTickIfNeeded()
        } else {
            removeCallbacks(tickRunnable)
            animScheduled = false
        }
    }

    private fun scheduleTickIfNeeded() {
        if (animScheduled || visibility != VISIBLE || !isAttachedToWindow) return
        val hasEnergy = isCapturing ||
            udpLed > 0.02f ||
            tcpLed > 0.02f ||
            decLed > 0.02f ||
            signalLevel > 0.02f ||
            rippleRadius > 0.01f
        if (hasEnergy) {
            animScheduled = true
            postDelayed(tickRunnable, 33L)
        }
    }

    private fun stepAndRedraw() {
        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs).coerceIn(8L, 100L)) / 1000f
        lastFrameMs = now

        if (isCapturing) {
            signalWavePhase = (signalWavePhase + dt * 2.1f) % 1f
            linkLed = 0.7f + 0.3f * kotlin.math.sin(now / 260.0).toFloat()
        } else {
            linkLed = 0f
        }

        udpLed = (udpLed - dt * 4.2f).coerceAtLeast(0f)
        tcpLed = (tcpLed - dt * 4.2f).coerceAtLeast(0f)
        decLed = (decLed - dt * 3.2f).coerceAtLeast(0f)
        signalLevel = (signalLevel - dt * 1.35f).coerceAtLeast(if (isCapturing && livePps > 0) 0.2f else 0f)

        if (rippleRadius > 0f) {
            rippleRadius += dt * 1.65f
            if (rippleRadius >= 1f) rippleRadius = 0f
        }

        if (now - lastHitMs > 55L) {
            for (i in 0 until barCount) {
                signalBars[i] = (signalBars[i] - dt * 0.95f).coerceAtLeast(0f)
            }
        }

        invalidate()
        scheduleTickIfNeeded()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        if (mode == Mode.COMPACT_RADAR) {
            drawCompactRouterSignal(canvas)
        } else {
            drawHudRouterPanel(canvas)
        }
    }

    /**
     * Compact Router Signal Icon (Concentric Wi-Fi/Router Signal Arcs + 5 Stepped Signal Bars)
     */
    private fun drawCompactRouterSignal(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()

        // Left: Classic Router Signal Wave Arcs radiating upward from glowing base dot
        val iconW = min(h * 1.05f, w * 0.48f)
        val originX = dp(3f) + iconW * 0.5f
        val originY = h - dp(5f)

        // Base router emitter node
        fillPaint.color = when {
            !isCapturing -> Color.parseColor("#475569")
            udpLed > 0.25f || tcpLed > 0.25f -> Color.parseColor("#22D3EE")
            else -> Color.parseColor("#10B981")
        }
        canvas.drawCircle(originX, originY, dp(2.6f), fillPaint)

        // 3 Router Signal Wave Arcs (225 deg -> 315 deg, pointing straight up like router signal!)
        val maxR = min(iconW * 0.52f, h - dp(9f))
        arcPaint.strokeWidth = dp(2.0f)
        for (ring in 1..3) {
            val r = maxR * (ring / 3f)
            arcRect.set(originX - r, originY - r, originX + r, originY + r)

            val waveOffset = ((signalWavePhase * 3f) - (ring - 1))
            val waveGlow = if (isCapturing) {
                val dist = kotlin.math.abs(((waveOffset % 3f) + 3f) % 3f)
                (1f - min(dist, 3f - dist) * 0.7f).coerceIn(0.28f, 1f)
            } else {
                0.2f
            }

            val hitBoost = max(udpLed, tcpLed)
            val activeAlpha = if (isCapturing) {
                (95 + (waveGlow * 120) + (hitBoost * 40)).toInt().coerceIn(80, 255)
            } else {
                55
            }

            arcPaint.color = when {
                !isCapturing -> Color.argb(activeAlpha, 100, 116, 139)
                tcpLed > udpLed && ring == 3 -> Color.argb(activeAlpha, 56, 189, 248)
                else -> Color.argb(activeAlpha, 34, 211, 238)
            }
            canvas.drawArc(arcRect, 224f, 92f, false, arcPaint)
        }

        // Expanding live packet signal ripple arc when traffic hits
        if (isCapturing && rippleRadius > 0f) {
            val rr = maxR * (0.25f + rippleRadius * 0.9f)
            arcRect.set(originX - rr, originY - rr, originX + rr, originY + rr)
            val alpha = ((1f - rippleRadius) * 230).toInt().coerceIn(0, 230)
            arcPaint.strokeWidth = dp(1.5f)
            arcPaint.color = Color.argb(alpha, 52, 211, 153)
            canvas.drawArc(arcRect, 220f, 100f, false, arcPaint)
        }

        // Right: 5-Bar Stepped Router Signal Strength Meter
        val barsStartX = originX + maxR + dp(6f)
        val barsEndX = w - dp(2f)
        if (barsEndX > barsStartX + dp(14f)) {
            val steps = 5
            val gap = dp(2.2f)
            val barW = ((barsEndX - barsStartX) - gap * (steps - 1)) / steps
            val bottom = h - dp(4f)
            val maxBarH = h - dp(8f)
            val litBars = if (!isCapturing) {
                0
            } else {
                val baseLit = if (livePps > 0) 2 else 1
                val dynamicLit = (max(signalLevel, max(udpLed, tcpLed) * 0.85f) * steps).toInt()
                max(baseLit, dynamicLit).coerceIn(1, steps)
            }

            for (i in 0 until steps) {
                val barFrac = 0.28f + 0.72f * ((i + 1).toFloat() / steps)
                val bh = maxBarH * barFrac
                val bx = barsStartX + i * (barW + gap)
                rectF.set(bx, bottom - bh, bx + barW, bottom)
                fillPaint.color = when {
                    !isCapturing -> Color.parseColor("#1E293B")
                    i < litBars && i >= 3 -> Color.parseColor("#22D3EE")
                    i < litBars -> Color.parseColor("#10B981")
                    else -> Color.parseColor("#13253D")
                }
                canvas.drawRoundRect(rectF, dp(1.2f), dp(1.2f), fillPaint)
            }
        }
    }

    /**
     * Expanded Router Telemetry Panel:
     * Left: Animated Router Signal Waves (4 expanding RF arcs)
     * Center: Live Cascading Stepped Signal Bars
     * Right: Physical Gaming-Router Style Hardware LEDs (LINK, UDP, TCP, DEC)
     */
    private fun drawHudRouterPanel(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(1f)
        rectF.set(pad, pad, w - pad, h - pad)

        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            Color.parseColor("#040914"),
            Color.parseColor("#071324"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rectF, dp(10f), dp(10f), bgPaint)

        borderPaint.color = if (isCapturing) Color.parseColor("#155E75") else Color.parseColor("#16283E")
        canvas.drawRoundRect(rectF, dp(10f), dp(10f), borderPaint)

        // Subtle horizontal router faceplate lines
        canvas.drawLine(dp(8f), h * 0.34f, w - dp(8f), h * 0.34f, gridPaint)

        // Top header readout inside router faceplate
        textPaint.color = if (isCapturing) Color.parseColor("#22D3EE") else Color.parseColor("#64748B")
        val label = if (isCapturing) "ROUTER LINK ACTIVE · $livePps PKT/S" else "ROUTER STANDBY · LINK READY"
        canvas.drawText(label, dp(10f), dp(13.5f), textPaint)

        subTextPaint.color = Color.parseColor("#7DD3FC")
        val rateText = "%.1f KB/S".format(liveKbPerSec)
        val rw = subTextPaint.measureText(rateText)
        canvas.drawText(rateText, w - rw - dp(10f), dp(13.5f), subTextPaint)

        // Lower body Y bounds
        val bodyTop = h * 0.38f
        val bodyBottom = h - dp(6f)
        val bodyH = (bodyBottom - bodyTop).coerceAtLeast(dp(16f))

        // 1. Left Zone: Router Antenna & Curved Concentric Signal Waves
        val emitterX = dp(24f)
        val emitterY = bodyBottom - dp(3f)
        val maxArcR = min(dp(26f), bodyH - dp(2f))

        // Router base emitter dot + halo
        if (isCapturing) {
            ledGlowPaint.color = Color.argb(65, 34, 211, 238)
            canvas.drawCircle(emitterX, emitterY, dp(6.5f), ledGlowPaint)
        }
        fillPaint.color = if (isCapturing) Color.parseColor("#22D3EE") else Color.parseColor("#475569")
        canvas.drawCircle(emitterX, emitterY, dp(2.8f), fillPaint)

        // 4 curved router signal arcs
        arcPaint.strokeWidth = dp(1.9f)
        for (ring in 1..4) {
            val r = maxArcR * (ring / 4f)
            arcRect.set(emitterX - r, emitterY - r, emitterX + r, emitterY + r)
            val wavePos = ((signalWavePhase * 4f) - (ring - 1))
            val norm = ((wavePos % 4f) + 4f) % 4f
            val pulse = (1f - min(norm, 4f - norm) * 0.55f).coerceIn(0.22f, 1f)
            val alpha = if (isCapturing) {
                (70 + pulse * 145 + max(udpLed, tcpLed) * 40).toInt().coerceIn(70, 255)
            } else {
                45
            }
            arcPaint.color = if (isCapturing) {
                if (ring >= 3) Color.argb(alpha, 34, 211, 238) else Color.argb(alpha, 16, 185, 129)
            } else {
                Color.argb(alpha, 100, 116, 139)
            }
            canvas.drawArc(arcRect, 218f, 104f, false, arcPaint)
        }

        if (isCapturing && rippleRadius > 0f) {
            val rr = maxArcR * (0.2f + rippleRadius * 0.95f)
            arcRect.set(emitterX - rr, emitterY - rr, emitterX + rr, emitterY + rr)
            val alpha = ((1f - rippleRadius) * 235).toInt().coerceIn(0, 235)
            arcPaint.strokeWidth = dp(1.5f)
            arcPaint.color = Color.argb(alpha, 110, 231, 183)
            canvas.drawArc(arcRect, 214f, 112f, false, arcPaint)
        }

        // 2. Center Zone: 12 Router Stepped Signal Bars reacting to live bursts
        val ledZoneW = dp(112f)
        val barsStartX = emitterX + maxArcR + dp(14f)
        val barsEndX = (w - ledZoneW - dp(10f)).coerceAtLeast(barsStartX + dp(40f))
        val spanW = barsEndX - barsStartX
        val gap = dp(3f)
        val bw = ((spanW - gap * (barCount - 1)) / barCount).coerceAtLeast(dp(2.5f))

        for (i in 0 until barCount) {
            val ringIdx = (barWriteIdx + i) % barCount
            val energy = signalBars[ringIdx]
            val minStep = 0.16f + (i.toFloat() / barCount) * 0.18f
            val level = if (isCapturing) max(energy, minStep * 0.65f) else minStep * 0.45f
            val bh = bodyH * level.coerceIn(0.10f, 1f)
            val bx = barsStartX + i * (bw + gap)
            rectF.set(bx, bodyBottom - bh, bx + bw, bodyBottom)
            fillPaint.color = when {
                !isCapturing -> Color.parseColor("#18273D")
                energy > 0.65f -> Color.parseColor("#22D3EE")
                energy > 0.25f -> Color.parseColor("#10B981")
                else -> Color.parseColor("#133A47")
            }
            canvas.drawRoundRect(rectF, dp(1.5f), dp(1.5f), fillPaint)
        }

        // 3. Right Zone: 4 Physical Router Port Status LEDs (LINK, UDP, TCP, DEC)
        val ledsStartX = w - ledZoneW
        val ledSlotW = ledZoneW / 4f
        val ledY = bodyTop + bodyH * 0.40f
        drawRouterLed(canvas, ledsStartX + ledSlotW * 0.5f, ledY, "LINK", linkLed, Color.parseColor("#10B981"))
        drawRouterLed(canvas, ledsStartX + ledSlotW * 1.5f, ledY, "UDP", udpLed, Color.parseColor("#22D3EE"))
        drawRouterLed(canvas, ledsStartX + ledSlotW * 2.5f, ledY, "TCP", tcpLed, Color.parseColor("#38BDF8"))
        drawRouterLed(canvas, ledsStartX + ledSlotW * 3.5f, ledY, "DEC", decLed, Color.parseColor("#FBBF24"))
    }

    private fun drawRouterLed(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        label: String,
        intensity: Float,
        onColor: Int
    ) {
        val active = isCapturing && intensity > 0.08f
        if (active) {
            val haloAlpha = (intensity * 95).toInt().coerceIn(25, 95)
            ledGlowPaint.color = Color.argb(
                haloAlpha,
                Color.red(onColor),
                Color.green(onColor),
                Color.blue(onColor)
            )
            canvas.drawCircle(cx, cy, dp(7.5f), ledGlowPaint)
        }

        // Rounded LED lens
        val halfW = dp(4.5f)
        val halfH = dp(3.0f)
        rectF.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        fillPaint.color = if (active) {
            Color.argb(
                (140 + intensity * 115).toInt().coerceIn(140, 255),
                Color.red(onColor),
                Color.green(onColor),
                Color.blue(onColor)
            )
        } else {
            Color.parseColor("#16263B")
        }
        canvas.drawRoundRect(rectF, dp(1.5f), dp(1.5f), fillPaint)

        // Port label under LED
        subTextPaint.color = if (active) onColor else Color.parseColor("#64748B")
        val tw = subTextPaint.measureText(label)
        canvas.drawText(label, cx - tw * 0.5f, cy + dp(12.5f), subTextPaint)
    }
}
