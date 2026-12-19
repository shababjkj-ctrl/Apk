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
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.util.concurrent.Executors

class PythonServerService : Service() {

    companion object {
        private const val CHANNEL_ID = "ftc_python_engine_channel"
        private val executor = Executors.newSingleThreadExecutor()
        @Volatile
        var startupError: String? = null

        fun ensureStarted(context: Context) {
            val intent = Intent(context, PythonServerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(102, buildNotification())
        bootPythonEngine()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        bootPythonEngine()
        return START_STICKY
    }

    private fun bootPythonEngine() {
        executor.execute {
            try {
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(applicationContext))
                }
                val py = Python.getInstance()
                val mod = py.getModule("android_entry")
                mod.callAttr("start_server", applicationContext.filesDir.absolutePath, 20000)
                val err = mod.callAttr("get_last_error")?.toString()
                if (!err.isNullOrBlank()) {
                    startupError = err
                }
            } catch (e: Throwable) {
                startupError = e.message ?: e.toString()
            }
        }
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
