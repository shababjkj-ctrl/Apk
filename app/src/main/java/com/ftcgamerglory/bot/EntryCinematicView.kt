package com.ftcgamerglory.bot

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class EntryCinematicView(context: Context) : View(context) {

    private data class Ember(
        val xFrac: Float,
        val yStart: Float,
        val speed: Float,
        val radiusDp: Float,
        val drift: Float,
        val color: Int
    )

    private val logoBitmap: Bitmap? = try {
        BitmapFactory.decodeResource(resources, R.drawable.ic_ftc_logo)
    } catch (_: Throwable) {
        null
    }

    private val embers: List<Ember> = List(46) {
        val colors = intArrayOf(
            Color.parseColor("#FF2E17"),
            Color.parseColor("#FF6B00"),
            Color.parseColor("#F59E0B"),
            Color.parseColor("#FCA5A5")
        )
        Ember(
            xFrac = Random.nextFloat(),
            yStart = 0.25f + Random.nextFloat() * 0.95f,
            speed = 0.22f + Random.nextFloat() * 0.55f,
            radiusDp = 1.4f + Random.nextFloat() * 3.0f,
            drift = (Random.nextFloat() - 0.5f) * 0.08f,
            color = colors[it % colors.size]
        )
    }

    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var onCompleteCallback: (() -> Unit)? = null
    private var completed = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val emberPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ftcShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#AA000000")
    }
    private val ftcGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.MITER
    }
    private val ftcFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
    private val barTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#181C28")
    }
    private val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }

    private val clipPath = Path()
    private val ftcPath = Path()

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    fun start(durationMs: Long = 6000L, onComplete: () -> Unit) {
        onCompleteCallback = onComplete
        completed = false
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                progress = va.animatedValue as Float
                invalidate()
                if (progress >= 1f && !completed) {
                    completed = true
                    onCompleteCallback?.invoke()
                }
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
        completed = true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
    }

    private fun buildKillerFtcPath(cx: Float, cy: Float, totalW: Float, letterH: Float): Path {
        val p = Path()
        val skew = letterH * 0.24f
        val gap = totalW * 0.06f
        val lw = (totalW - gap * 2f) / 3f
        val stroke = letterH * 0.19f

        // Left start X of F, T, C
        val xF = cx - totalW / 2f
        val xT = xF + lw + gap
        val xC = xT + lw + gap
        val top = cy - letterH / 2f
        val bot = cy + letterH / 2f
        val mid = cy - letterH * 0.04f

        // 'F' aggressive razor slash geometry
        p.moveTo(xF + skew, top)
        p.lineTo(xF + skew + lw, top)
        p.lineTo(xF + skew * 0.85f + lw * 0.92f, top + stroke)
        p.lineTo(xF + skew * 0.72f + stroke, top + stroke)
        p.lineTo(xF + skew * 0.45f + stroke, mid - stroke * 0.45f)
        p.lineTo(xF + skew * 0.45f + lw * 0.82f, mid - stroke * 0.45f)
        p.lineTo(xF + skew * 0.30f + lw * 0.72f, mid + stroke * 0.45f)
        p.lineTo(xF + skew * 0.32f + stroke, mid + stroke * 0.45f)
        p.lineTo(xF + stroke, bot)
        p.lineTo(xF, bot)
        p.close()

        // 'T' aggressive razor geometry
        p.moveTo(xT + skew * 0.95f, top)
        p.lineTo(xT + skew + lw * 1.06f, top)
        p.lineTo(xT + skew * 0.82f + lw * 0.96f, top + stroke)
        p.lineTo(xT + skew * 0.65f + lw * 0.56f, top + stroke)
        p.lineTo(xT + lw * 0.46f + stroke * 0.4f, bot)
        p.lineTo(xT + lw * 0.46f - stroke * 0.5f, bot)
        p.lineTo(xT + skew * 0.62f + lw * 0.36f, top + stroke)
        p.lineTo(xT + skew * 0.78f, top + stroke)
        p.close()

        // 'C' sharp angular claw geometry
        p.moveTo(xC + skew * 0.92f + lw * 0.14f, top)
        p.lineTo(xC + skew + lw, top)
        p.lineTo(xC + skew * 0.82f + lw * 0.90f, top + stroke)
        p.lineTo(xC + skew * 0.76f + stroke * 1.05f, top + stroke)
        p.lineTo(xC + stroke * 0.95f, bot - stroke)
        p.lineTo(xC + lw * 0.92f, bot - stroke)
        p.lineTo(xC + lw * 0.82f, bot)
        p.lineTo(xC + lw * 0.05f, bot)
        p.lineTo(xC - lw * 0.04f, bot - stroke * 0.75f)
        p.lineTo(xC + skew * 0.85f, top + stroke * 0.75f)
        p.close()

        return p
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val emblemY = h * 0.34f
        val pulse = (0.5f + 0.5f * sin(progress * PI * 7.0)).toFloat()

        // 1. Deep Crimson-Obsidian Radial Background
        canvas.drawColor(Color.parseColor("#05060B"))
        bgPaint.shader = RadialGradient(
            cx,
            emblemY,
            min(w, h) * (0.65f + 0.12f * pulse),
            intArrayOf(
                Color.parseColor("#4D0909"),
                Color.parseColor("#1A050A"),
                Color.parseColor("#05060B")
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 2. Rising Glowing Embers
        for (e in embers) {
            val yFrac = ((e.yStart - progress * e.speed * 1.6f) % 1.15f + 1.15f) % 1.15f - 0.1f
            val x = (e.xFrac + sin(progress * 8f + e.yStart * 10f).toFloat() * e.drift) * w
            val y = yFrac * h
            emberPaint.color = e.color
            emberPaint.alpha = (110 + 135 * pulse).toInt().coerceIn(40, 245)
            canvas.drawCircle(x, y, dp(e.radiusDp), emberPaint)
        }

        // 3. Expanding Shockwave & Rotating Reticle Rings around Emblem
        val emblemRadius = min(w, h) * 0.175f
        val slamProgress = (progress / 0.22f).coerceIn(0f, 1f)
        val emblemScale = 0.65f + 0.35f * sin(slamProgress * PI * 0.5).toFloat()

        // Shockwave rings
        for (idx in 0..1) {
            val wave = ((progress * 2.2f + idx * 0.5f) % 1f)
            val rad = emblemRadius * (1.05f + wave * 1.45f)
            ringPaint.strokeWidth = dp(2.2f * (1f - wave))
            ringPaint.color = if (idx == 0) Color.parseColor("#FF2E17") else Color.parseColor("#F59E0B")
            ringPaint.alpha = ((1f - wave) * 165f).toInt().coerceIn(0, 180)
            canvas.drawCircle(cx, emblemY, rad, ringPaint)
        }

        // Rotating dashed HUD arcs
        val outerArcR = emblemRadius * 1.24f
        val arcRect = RectF(cx - outerArcR, emblemY - outerArcR, cx + outerArcR, emblemY + outerArcR)
        ringPaint.strokeWidth = dp(3f)
        ringPaint.color = Color.parseColor("#FF3B1D")
        ringPaint.alpha = 220
        val rot = progress * 540f
        canvas.drawArc(arcRect, rot, 75f, false, ringPaint)
        canvas.drawArc(arcRect, rot + 180f, 75f, false, ringPaint)

        ringPaint.strokeWidth = dp(1.8f)
        ringPaint.color = Color.parseColor("#F59E0B")
        ringPaint.alpha = 200
        canvas.drawArc(arcRect, -rot * 1.3f + 90f, 55f, false, ringPaint)
        canvas.drawArc(arcRect, -rot * 1.3f + 270f, 55f, false, ringPaint)

        // 4. User's Locked Anime FTC Emblem inside Glowing Circle
        val drawR = emblemRadius * emblemScale
        if (logoBitmap != null) {
            canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, emblemY, drawR, Path.Direction.CW)
            canvas.clipPath(clipPath)
            val dst = RectF(cx - drawR, emblemY - drawR, cx + drawR, emblemY + drawR)
            canvas.drawBitmap(logoBitmap, null, dst, bitmapPaint)
            canvas.restore()
        }
        ringPaint.strokeWidth = dp(3.5f)
        ringPaint.color = Color.parseColor("#FF3B1D")
        ringPaint.alpha = 245
        canvas.drawCircle(cx, emblemY, drawR, ringPaint)

        // 5. Killer Stylized "FTC" Font Reveal + Katana Slash Sweep
        val textProgress = ((progress - 0.10f) / 0.25f).coerceIn(0f, 1f)
        val ftcY = emblemY + emblemRadius + dp(68f)
        val ftcWidth = min(w * 0.70f, dp(250f))
        val ftcHeight = dp(76f)

        if (textProgress > 0f) {
            canvas.save()
            val scaleTxt = 0.72f + 0.28f * textProgress
            canvas.scale(scaleTxt, scaleTxt, cx, ftcY)

            ftcPath.set(buildKillerFtcPath(cx, ftcY, ftcWidth, ftcHeight))

            // Heavy offset shadow
            canvas.save()
            canvas.translate(dp(4f), dp(5f))
            ftcShadowPaint.alpha = (220 * textProgress).toInt()
            canvas.drawPath(ftcPath, ftcShadowPaint)
            canvas.restore()

            // Outer fiery aura stroke
            ftcGlowPaint.strokeWidth = dp(7f)
            ftcGlowPaint.color = Color.parseColor("#FF2E17")
            ftcGlowPaint.alpha = (95 * textProgress).toInt()
            canvas.drawPath(ftcPath, ftcGlowPaint)

            // Main blazing crimson-orange-gold gradient fill
            ftcFillPaint.shader = LinearGradient(
                cx, ftcY - ftcHeight / 2f,
                cx, ftcY + ftcHeight / 2f,
                intArrayOf(
                    Color.parseColor("#FFF3B0"),
                    Color.parseColor("#F59E0B"),
                    Color.parseColor("#FF3B1D"),
                    Color.parseColor("#B91C1C")
                ),
                floatArrayOf(0f, 0.25f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            ftcFillPaint.alpha = (255 * textProgress).toInt()
            canvas.drawPath(ftcPath, ftcFillPaint)

            // Crisp bright edge highlight
            ftcGlowPaint.strokeWidth = dp(1.6f)
            ftcGlowPaint.color = Color.parseColor("#FDE68A")
            ftcGlowPaint.alpha = (180 * textProgress).toInt()
            canvas.drawPath(ftcPath, ftcGlowPaint)

            // Razor katana light slash sweeping across FTC
            val slashPhase = ((progress - 0.22f) / 0.30f).coerceIn(0f, 1f)
            if (slashPhase in 0.01f..0.99f) {
                val sx1 = cx - ftcWidth * 0.7f + slashPhase * ftcWidth * 1.4f
                val sy1 = ftcY + dp(26f) - slashPhase * dp(52f)
                slashPaint.strokeWidth = dp(4f)
                slashPaint.color = Color.parseColor("#FEF08A")
                slashPaint.alpha = ((1f - slashPhase) * 240f).toInt()
                canvas.drawLine(sx1 - dp(45f), sy1 + dp(18f), sx1 + dp(45f), sy1 - dp(18f), slashPaint)
            }

            canvas.restore()
        }

        // 6. Subtitle + Credits Unlock + Progress Bar
        val subAlpha = (((progress - 0.22f) / 0.2f).coerceIn(0f, 1f) * 255f).toInt()
        subPaint.color = Color.parseColor("#F8FAFC")
        subPaint.alpha = subAlpha
        subPaint.textSize = dp(14f)
        subPaint.letterSpacing = 0.28f
        canvas.drawText("GAMER GLORY · PREMIUM BOT", cx, ftcY + dp(62f), subPaint)

        subPaint.color = Color.parseColor("#F59E0B")
        subPaint.alpha = subAlpha
        subPaint.textSize = dp(11.5f)
        subPaint.letterSpacing = 0.14f
        val stageMsg = when {
            progress < 0.35f -> "INITIALIZING FTC CORE ENGINE..."
            progress < 0.72f -> "UNLOCKING 100,000,000 CREDITS..."
            else -> "LAUNCHING OB55 GLORY BOT..."
        }
        canvas.drawText(stageMsg, cx, ftcY + dp(90f), subPaint)

        // Energy progress bar
        val barW = min(w * 0.68f, dp(260f))
        val barH = dp(6f)
        val barX = cx - barW / 2f
        val barY = ftcY + dp(108f)
        val barRect = RectF(barX, barY, barX + barW, barY + barH)
        canvas.drawRoundRect(barRect, dp(4f), dp(4f), barTrackPaint)

        val fillW = (barW * progress.coerceIn(0f, 1f)).coerceAtLeast(dp(6f))
        barFillPaint.shader = LinearGradient(
            barX, barY, barX + barW, barY,
            intArrayOf(Color.parseColor("#FF2E17"), Color.parseColor("#F59E0B"), Color.parseColor("#FDE68A")),
            null,
            Shader.TileMode.CLAMP
        )
        val fillRect = RectF(barX, barY, barX + fillW, barY + barH)
        canvas.drawRoundRect(fillRect, dp(4f), dp(4f), barFillPaint)
    }
}
