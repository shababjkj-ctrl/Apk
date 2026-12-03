package com.chessbot.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

@SuppressLint("ViewConstructor")
class BoardCalibrationView(
    context: Context,
    initialRect: RectF,
    private val onSave: (RectF) -> Unit,
    private val onCancel: () -> Unit
) : View(context) {

    private val rect = RectF(initialRect)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val fillPaint = Paint().apply {
        color = Color.parseColor("#2210B981")
        style = Paint.Style.FILL
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#34D399")
        style = Paint.Style.FILL
    }
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.FILL
    }
    private val saveBtnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 36f
        textAlign = Paint.Align.CENTER
    }

    private var activeMode = Mode.NONE
    private var lastX = 0f
    private var lastY = 0f
    private val saveBtnRect = RectF()
    private val cancelBtnRect = RectF()

    private enum class Mode { NONE, MOVE, TOP_LEFT, BOTTOM_RIGHT }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.parseColor("#55000000"))

        canvas.drawRect(rect, fillPaint)
        canvas.drawRect(rect, gridPaint)

        val sqW = rect.width() / 8f
        val sqH = rect.height() / 8f
        for (i in 1..7) {
            canvas.drawLine(rect.left + i * sqW, rect.top, rect.left + i * sqW, rect.bottom, gridPaint)
            canvas.drawLine(rect.left, rect.top + i * sqH, rect.right, rect.top + i * sqH, gridPaint)
        }

        // Corner resize handles
        canvas.drawCircle(rect.left, rect.top, 26f, handlePaint)
        canvas.drawCircle(rect.right, rect.bottom, 26f, handlePaint)

        // Action bar at top
        val btnW = 240f
        val btnH = 88f
        val barTop = 100f
        cancelBtnRect.set(width / 2f - btnW - 20f, barTop, width / 2f - 20f, barTop + btnH)
        saveBtnRect.set(width / 2f + 20f, barTop, width / 2f + btnW + 20f, barTop + btnH)

        canvas.drawRoundRect(cancelBtnRect, 20f, 20f, buttonPaint)
        canvas.drawRoundRect(saveBtnRect, 20f, 20f, saveBtnPaint)
        canvas.drawText("Cancel", cancelBtnRect.centerX(), cancelBtnRect.centerY() + 12f, textPaint)
        canvas.drawText("Save Grid", saveBtnRect.centerX(), saveBtnRect.centerY() + 12f, textPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                if (saveBtnRect.contains(x, y)) {
                    onSave(RectF(rect))
                    return true
                }
                if (cancelBtnRect.contains(x, y)) {
                    onCancel()
                    return true
                }
                activeMode = when {
                    abs(x - rect.left) < 60f && abs(y - rect.top) < 60f -> Mode.TOP_LEFT
                    abs(x - rect.right) < 60f && abs(y - rect.bottom) < 60f -> Mode.BOTTOM_RIGHT
                    rect.contains(x, y) -> Mode.MOVE
                    else -> Mode.NONE
                }
                lastX = x
                lastY = y
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastX
                val dy = y - lastY
                when (activeMode) {
                    Mode.MOVE -> rect.offset(dx, dy)
                    Mode.TOP_LEFT -> {
                        val newLeft = (rect.left + dx).coerceAtMost(rect.right - 200f)
                        val newTop = (rect.top + dy).coerceAtMost(rect.bottom - 200f)
                        rect.left = newLeft
                        rect.top = newTop
                    }
                    Mode.BOTTOM_RIGHT -> {
                        val sizeDelta = (dx + dy) / 2f
                        val newSize = (rect.width() + sizeDelta).coerceAtLeast(200f)
                        rect.right = rect.left + newSize
                        rect.bottom = rect.top + newSize
                    }
                    Mode.NONE -> Unit
                }
                lastX = x
                lastY = y
                invalidate()
            }
            MotionEvent.ACTION_UP -> activeMode = Mode.NONE
        }
        return true
    }
}
