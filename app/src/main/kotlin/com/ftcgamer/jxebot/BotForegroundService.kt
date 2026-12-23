package com.ftcgamer.jxebot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import kotlin.concurrent.thread

class BotForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.ftcgamer.jxebot.START"
        const val ACTION_STOP = "com.ftcgamer.jxebot.STOP"
        const val EXTRA_CONFIG_JSON = "config_json"
        private const val CHANNEL_ID = "ftc_music_bot_channel"
        private const val NOTIF_ID = 1056

        @Volatile
        var isRunning: Boolean = false
            private set

        fun getStateJson(context: Context): String {
            return try {
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(context.applicationContext))
                }
                val py = Python.getInstance()
                val mod = py.getModule("android_runner")
                mod.callAttr("get_state_json").toString()
            } catch (t: Throwable) {
                JSONObject()
                    .put("running", isRunning)
                    .put("online", false)
                    .put("teamCode", "-")
                    .put("logs", "")
                    .toString()
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBotRuntime()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        startForeground(NOTIF_ID, buildNotification("FTC music bot চালু আছে (Auto-Guest)"))

        val cfgJson = intent?.getStringExtra(EXTRA_CONFIG_JSON) ?: "{}"
        acquireWakeLock()
        isRunning = true

        thread(name = "FtcMusicBotPy", isDaemon = true) {
            try {
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(applicationContext))
                }
                val py = Python.getInstance()
                val mod = py.getModule("android_runner")
                mod.callAttr("run_bot_blocking", filesDir.absolutePath, cfgJson)
            } catch (t: Throwable) {
                android.util.Log.e("FtcMusicBot", "Bot thread error", t)
            } finally {
                isRunning = false
            }
        }
        return START_STICKY
    }

    private fun stopBotRuntime() {
        isRunning = false
        try {
            if (Python.isStarted()) {
                Python.getInstance().getModule("android_runner").callAttr("stop_bot")
            }
        } catch (_: Throwable) {}
        releaseWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FtcMusicBot::VoiceWakeLock")
            wakeLock?.setReferenceCounted(false)
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {}
    }

    override fun onDestroy() {
        stopBotRuntime()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "FTC music bot",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getActivity(this, 0, openIntent, piFlags)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FTC music bot")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
