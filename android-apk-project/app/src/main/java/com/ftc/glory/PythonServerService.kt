package com.ftc.glory

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class PythonServerService : Service() {

    companion object {
        private const val CHANNEL_ID = "ftc_python_engine_channel"

        val startupError: String?
            get() = PythonEngineRunner.lastError

        fun ensureStarted(context: Context) {
            PythonEngineRunner.start(context.applicationContext)
            try {
                val intent = Intent(context, PythonServerService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Throwable) {
                // Foreground service restrictions on some OEM devices are safely ignored
                // because PythonEngineRunner runs directly in-process.
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        try {
            startForeground(102, buildNotification())
        } catch (_: Throwable) {
        }
        PythonEngineRunner.start(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        PythonEngineRunner.start(applicationContext)
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FTC GLORY Python Engine",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FTC GLORY V5")
            .setContentText("Python BR Rank Glory engine is running on port 20000")
            .setSmallIcon(R.drawable.ic_ftc_emblem)
            .setOngoing(true)
            .build()
    }
}
