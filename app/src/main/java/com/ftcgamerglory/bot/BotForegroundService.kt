package com.ftcgamerglory.bot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

class BotForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "ftc_glory_bot_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.ftcgamerglory.bot.ACTION_STOP"
        const val ACTION_OVERLAY = "com.ftcgamerglory.bot.ACTION_OVERLAY"

        private val running = AtomicBoolean(false)

        fun isRunning(): Boolean = running.get()

        fun start(context: Context) {
            val intent = Intent(context, BotForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            OverlayLogService.hide(context)
            if (!running.get()) return
            try {
                context.startService(
                    Intent(context, BotForegroundService::class.java).apply {
                        action = ACTION_STOP
                    }
                )
            } catch (_: Throwable) {
            }
        }
    }

    inner class LogBridge {
        @Suppress("unused")
        fun onLog(message: String, level: String) {
            LogStore.append(message, level)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (SecurityGuard.evaluateLocalSecurity(this).blocked) {
            running.set(false)
            stopSelf()
            return
        }
        createNotificationChannel()
        val notif = buildNotification("FTC GAMER GLORY premium bot — Running on port 20000")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        startPythonIfNeeded()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (SecurityGuard.evaluateLocalSecurity(this).blocked) {
            running.set(false)
            OverlayLogService.hide(this)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                running.set(false)
                OverlayLogService.hide(this)
                Thread {
                    try {
                        val conn = (URL("http://127.0.0.1:20000/api/account/pause_all").openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 800
                            readTimeout = 800
                        }
                        conn.responseCode
                        conn.disconnect()
                    } catch (_: Throwable) {
                    }
                }.start()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_OVERLAY -> {
                OverlayLogService.show(this, expanded = true)
            }
        }
        startPythonIfNeeded()
        return START_STICKY
    }

    private fun startPythonIfNeeded() {
        if (SecurityGuard.evaluateLocalSecurity(this).blocked) return
        if (!running.compareAndSet(false, true)) return

        Thread({
            try {
                LogStore.append("Initializing FTC GAMER GLORY Python runtime...", "info")
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(applicationContext))
                }
                val py = Python.getInstance()
                val dataDir = File(filesDir, "ftc_bot_data").apply { mkdirs() }.absolutePath
                val runner = py.getModule("android_runner")
                LogStore.append("Launching app.py web server on http://127.0.0.1:20000", "info")
                runner.callAttr("start_bot_server", dataDir, LogBridge())
            } catch (t: Throwable) {
                LogStore.append("Python runtime error: ${t.message ?: t.javaClass.simpleName}", "error")
                running.set(false)
            }
        }, "FTC-Python-Server").apply {
            isDaemon = true
            start()
        }

        Thread({
            while (running.get()) {
                try {
                    val conn = (URL("http://127.0.0.1:20000/api/stats").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 1500
                        readTimeout = 2000
                    }
                    if (conn.responseCode == 200) {
                        val text = conn.inputStream.bufferedReader().use { it.readText() }
                        val json = JSONObject(text)
                        val online = json.optInt("total_online", 0)
                        val total = json.optInt("total_accounts", 0)
                        val activeMatches = json.optInt("total_active_matches", 0)
                        val matches = json.optInt("total_matches", 0)
                        val glory = json.optInt("total_glory", 0)

                        val accArr = json.optJSONArray("accounts")
                        val workers = ArrayList<BotWorkerInfo>()
                        if (accArr != null) {
                            for (i in 0 until accArr.length()) {
                                val o = accArr.optJSONObject(i) ?: continue
                                workers.add(
                                    BotWorkerInfo(
                                        uid = o.optString("uid", ""),
                                        nickname = o.optString("nickname", "Bot"),
                                        status = o.optString("status", "ONLINE"),
                                        activeMatches = o.optInt("active_matches", 0),
                                        matches = o.optInt("matches", 0),
                                        glory = o.optInt("clan_glory", 0),
                                        isPaused = o.optBoolean("is_paused", false)
                                    )
                                )
                            }
                        }

                        LogStore.updateSnapshot(online, total, activeMatches, matches, glory, workers)
                    }
                    conn.disconnect()
                } catch (_: Throwable) {
                }
                try {
                    Thread.sleep(2200)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "FTC-Stats-Poller").apply {
            isDaemon = true
            start()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FTC GAMER GLORY Bot Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the Python bot server running in background"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val overlayIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, BotForegroundService::class.java).apply { action = ACTION_OVERLAY },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, BotForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ftc_launcher)
            .setContentTitle("FTC GAMER GLORY premium bot")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Show Overlay", overlayIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }
}
