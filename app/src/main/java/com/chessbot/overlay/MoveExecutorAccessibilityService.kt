package com.chessbot.overlay

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

class MoveExecutorAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No event scraping needed; gestures are dispatched on user command.
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
    }

    fun executeMove(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        useTapMode: Boolean,
        onComplete: (Boolean) -> Unit
    ) {
        if (useTapMode) {
            dispatchSingleTap(fromX, fromY) { ok1 ->
                if (!ok1) {
                    onComplete(false)
                    return@dispatchSingleTap
                }
                mainHandler.postDelayed({
                    dispatchSingleTap(toX, toY) { ok2 ->
                        onComplete(ok2)
                    }
                }, 170L)
            }
        } else {
            val dragPath = Path().apply {
                moveTo(fromX, fromY)
                lineTo(toX, toY)
            }
            val stroke = GestureDescription.StrokeDescription(dragPath, 0L, 220L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onComplete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onComplete(false)
                }
            }, mainHandler)
        }
    }

    private fun dispatchSingleTap(x: Float, y: Float, callback: (Boolean) -> Unit) {
        val tapPath = Path().apply {
            moveTo(x, y)
            lineTo(x + 1f, y + 1f)
        }
        val stroke = GestureDescription.StrokeDescription(tapPath, 0L, 55L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                callback(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                callback(false)
            }
        }, mainHandler)
    }

    companion object {
        @Volatile
        var instance: MoveExecutorAccessibilityService? = null
    }
}
