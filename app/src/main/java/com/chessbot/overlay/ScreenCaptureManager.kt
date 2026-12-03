package com.chessbot.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlin.math.abs

class ScreenCaptureManager(
    context: Context,
    private val mediaProjection: MediaProjection
) {
    private val width: Int
    private val height: Int
    private val densityDpi: Int
    private val imageReader: ImageReader
    private var virtualDisplay: VirtualDisplay? = null
    private val frameLock = Any()
    private var latestFullBitmap: Bitmap? = null

    init {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        width = metrics.widthPixels
        height = metrics.heightPixels
        densityDpi = metrics.densityDpi

        val handler = Handler(Looper.getMainLooper())
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width

                val fullBitmap = Bitmap.createBitmap(
                    width + rowPadding / pixelStride,
                    height,
                    Bitmap.Config.ARGB_8888
                )
                fullBitmap.copyPixelsFromBuffer(buffer)
                synchronized(frameLock) {
                    latestFullBitmap?.recycle()
                    latestFullBitmap = fullBitmap
                }
            } catch (_: Throwable) {
            } finally {
                image.close()
            }
        }, handler)

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "ChessBotScreenCapture",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader.surface,
            null,
            handler
        )
    }

    fun captureCroppedBoard(boardRect: RectF): Bitmap? {
        synchronized(frameLock) {
            val fullBitmap = latestFullBitmap ?: return null
            if (fullBitmap.isRecycled) return null
            return try {
                val left = boardRect.left.toInt().coerceIn(0, width - 8)
                val top = boardRect.top.toInt().coerceIn(0, height - 8)
                val cropW = boardRect.width().toInt().coerceIn(8, width - left)
                val cropH = boardRect.height().toInt().coerceIn(8, height - top)
                Bitmap.createBitmap(fullBitmap, left, top, cropW, cropH)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun extractSquareSignatures(boardBitmap: Bitmap): FloatArray {
        val signatures = FloatArray(64 * 3)
        val sqW = boardBitmap.width / 8f
        val sqH = boardBitmap.height / 8f

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val startX = (c * sqW + sqW * 0.25f).toInt().coerceIn(0, boardBitmap.width - 1)
                val endX = ((c + 1) * sqW - sqW * 0.25f).toInt().coerceIn(startX + 1, boardBitmap.width)
                val startY = (r * sqH + sqH * 0.25f).toInt().coerceIn(0, boardBitmap.height - 1)
                val endY = ((r + 1) * sqH - sqH * 0.25f).toInt().coerceIn(startY + 1, boardBitmap.height)

                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                var count = 0

                val stepX = maxOf(1, (endX - startX) / 6)
                val stepY = maxOf(1, (endY - startY) / 6)
                var y = startY
                while (y < endY) {
                    var x = startX
                    while (x < endX) {
                        val px = boardBitmap.getPixel(x, y)
                        sumR += (px shr 16) and 0xFF
                        sumG += (px shr 8) and 0xFF
                        sumB += px and 0xFF
                        count++
                        x += stepX
                    }
                    y += stepY
                }
                val idx = (r * 8 + c) * 3
                val inv = if (count > 0) 1f / count else 1f
                signatures[idx] = sumR * inv
                signatures[idx + 1] = sumG * inv
                signatures[idx + 2] = sumB * inv
            }
        }
        return signatures
    }

    fun findChangedVisualSquares(prev: FloatArray, curr: FloatArray, threshold: Float = 14f): Set<Int> {
        val changed = mutableSetOf<Int>()
        for (sq in 0 until 64) {
            val i = sq * 3
            val diff = (abs(prev[i] - curr[i]) + abs(prev[i + 1] - curr[i + 1]) + abs(prev[i + 2] - curr[i + 2])) / 3f
            if (diff >= threshold) {
                changed.add(sq)
            }
        }
        return changed
    }

    fun release() {
        try {
            virtualDisplay?.release()
            imageReader.close()
            synchronized(frameLock) {
                latestFullBitmap?.recycle()
                latestFullBitmap = null
            }
            mediaProjection.stop()
        } catch (_: Throwable) {
        }
    }
}
