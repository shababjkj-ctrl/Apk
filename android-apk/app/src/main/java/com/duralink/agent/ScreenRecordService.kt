package com.duralink.agent

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import androidx.core.app.NotificationCompat
import java.io.File

class ScreenRecordService : Service() {

    companion object {
        const val CHANNEL_ID = "duralink_screen_record"
        const val EXTRA_DURATION = "duration_sec"
        const val EXTRA_CMD_ID = "cmd_id"

        @Volatile
        var savedResultCode: Int? = null

        @Volatile
        var savedResultData: Intent? = null

        @Volatile
        var pendingDurationSec: Int? = null

        @Volatile
        var pendingCmdId: String? = null

        fun hasProjectionGrant(): Boolean {
            return savedResultCode == Activity.RESULT_OK && savedResultData != null
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(102, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(102, notif)
        }

        val durationSec = (intent?.getIntExtra(EXTRA_DURATION, 10) ?: 10).coerceIn(3, 30)
        val cmdId = intent?.getStringExtra(EXTRA_CMD_ID) ?: ""

        val code = savedResultCode
        val data = savedResultData
        if (code != Activity.RESULT_OK || data == null) {
            AgentService.reportCommandAck(cmdId, "failed", "Screen capture permission not granted")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startRecording(code, data, durationSec, cmdId)
        } catch (e: Exception) {
            cleanupProjection()
            AgentService.reportCommandAck(cmdId, "failed", "Screen record error: ${e.message}")
            stopSelf()
        }

        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun startRecording(resultCode: Int, data: Intent, durationSec: Int, cmdId: String) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data)
        if (projection == null) {
            AgentService.reportCommandAck(cmdId, "failed", "MediaProjection unavailable; re-grant screen access")
            savedResultCode = null
            savedResultData = null
            stopSelf()
            return
        }
        mediaProjection = projection

        // Android 14+ requires registering callback before createVirtualDisplay
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    cleanupProjection()
                }
            }, handler)
        }

        val dm = resources.displayMetrics
        val rawW = dm.widthPixels.coerceAtLeast(320)
        val rawH = dm.heightPixels.coerceAtLeast(480)
        val scale = (480.0 / rawW).coerceAtMost(1.0)
        val recW = ((rawW * scale).toInt() / 16) * 16
        val recH = ((rawH * scale).toInt() / 16) * 16
        val width = recW.coerceAtLeast(320)
        val height = recH.coerceAtLeast(480)

        val outFile = File(cacheDir, "duralink_scr_${System.currentTimeMillis()}.mp4")
        val mr = MediaRecorder()
        mr.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        mr.setVideoSize(width, height)
        mr.setVideoFrameRate(18)
        mr.setVideoEncodingBitRate(480_000)
        mr.setOutputFile(outFile.absolutePath)
        mr.prepare()
        recorder = mr

        virtualDisplay = projection.createVirtualDisplay(
            "DuraLinkScreen",
            width,
            height,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            mr.surface,
            null,
            handler
        )

        mr.start()

        handler.postDelayed({
            try {
                mr.stop()
            } catch (_: Exception) {
            }
            cleanupProjection()

            try {
                val bytes = outFile.readBytes()
                outFile.delete()
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                AgentService.sendVideoData(
                    dataUrl = "data:video/mp4;base64,$b64",
                    durationSec = durationSec,
                    facing = "environment",
                    cmdId = cmdId,
                    detail = "${durationSec}s Android screen recording sent"
                )
            } catch (e: Exception) {
                AgentService.reportCommandAck(cmdId, "failed", e.message ?: "Screen video upload failed")
            }

            // On Android 14+, MediaProjection tokens are single-use per projection session
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                savedResultCode = null
                savedResultData = null
            }

            stopSelf()
        }, durationSec * 1000L)
    }

    private fun cleanupProjection() {
        try {
            recorder?.release()
        } catch (_: Exception) {
        }
        recorder = null
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null
        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        cleanupProjection()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "DuraLink Screen Capture",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DuraLink Screen Recording")
            .setContentText("Recording screen for remote controller...")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()
    }
}
