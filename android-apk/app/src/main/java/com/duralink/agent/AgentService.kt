package com.duralink.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.sin

class AgentService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val CHANNEL_ID = "duralink_agent_channel"
        const val ACTION_STATUS = "com.duralink.agent.STATUS"
        const val ACTION_UI_EVENT = "com.duralink.agent.UI_EVENT"
        const val PREFS_NAME = "duralink_prefs"
        const val KEY_SERVER_URL = "server_url"
        const val KEY_ROOM_CODE = "room_code"

        @Volatile
        var currentStatusText: String = "Initializing..."

        @Volatile
        private var activeInstance: AgentService? = null

        fun forwardNotification(
            id: String,
            appName: String,
            packageName: String,
            title: String,
            text: String,
            timestamp: Long
        ) {
            activeInstance?.sendNotificationJson(id = id, appName = appName, pkg = packageName, title = title, text = text, timestamp = timestamp)
        }

        fun reportCommandAck(id: String, status: String, detail: String) {
            if (id.isBlank()) return
            activeInstance?.sendAck(id, status, detail)
        }

        fun sendVideoData(
            dataUrl: String,
            durationSec: Int,
            facing: String,
            cmdId: String,
            detail: String
        ) {
            activeInstance?.emitVideoPayload(dataUrl, durationSec, facing, cmdId, detail)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var destroyed = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var activeRingtone: Ringtone? = null

    @Volatile
    private var sirenRunning = false
    private var torchActive = false
    private var screenLocked = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var micRecording = false

    private var lastLat: Double? = null
    private var lastLng: Double? = null
    private var lastAcc: Double? = null
    private var lastGpsTs: Long? = null

    private var locationManager: LocationManager? = null
    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            lastLat = location.latitude
            lastLng = location.longitude
            lastAcc = location.accuracy.toDouble()
            lastGpsTs = location.time
            sendTelemetry()
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val telemetryRunnable = object : Runnable {
        override fun run() {
            if (!destroyed) {
                sendTelemetry()
                mainHandler.postDelayed(this, 5000)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        createNotificationChannel()
        startAgentForeground("DuraLink Agent Running", preferAllGrantedTypes = false)
        tts = TextToSpeech(this, this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        startGpsUpdates()
        connectWebSocket()
        mainHandler.postDelayed(telemetryRunnable, 2500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "RECONNECT" -> {
                startAgentForeground(currentStatusText, preferAllGrantedTypes = true)
                webSocket?.close(1000, "Reconnect requested")
                connectWebSocket()
            }
            "REFRESH_TYPES" -> {
                startAgentForeground(currentStatusText, preferAllGrantedTypes = true)
                startGpsUpdates()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        stopSiren()
        stopRing()
        webSocket?.close(1000, "Service destroyed")
        tts?.shutdown()
        locationManager?.removeUpdates(locationListener)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
    }

    private fun getServerUrl(): String {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SERVER_URL, BuildConfig.DEFAULT_SERVER_URL)
            ?: BuildConfig.DEFAULT_SERVER_URL
    }

    private fun getRoomCode(): String {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_ROOM_CODE, BuildConfig.DEFAULT_ROOM_CODE)
            ?: BuildConfig.DEFAULT_ROOM_CODE
    }

    private fun toWsUrl(httpUrl: String): String {
        val clean = httpUrl.trim().trimEnd('/')
        return when {
            clean.startsWith("https://") -> "wss://${clean.removePrefix("https://")}/ws"
            clean.startsWith("http://") -> "ws://${clean.removePrefix("http://")}/ws"
            clean.startsWith("wss://") || clean.startsWith("ws://") -> "$clean/ws"
            else -> "wss://$clean/ws"
        }
    }

    private fun updateStatus(text: String) {
        currentStatusText = text
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(101, buildNotification(text))
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra("status", text))
    }

    private fun connectWebSocket() {
        if (destroyed) return
        val wsUrl = toWsUrl(getServerUrl())
        val room = getRoomCode()
        updateStatus("Connecting to $room...")

        val req = Request.Builder().url(wsUrl).build()
        webSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                val joinMsg = JSONObject().apply {
                    put("type", "join")
                    put("roomCode", room)
                    put("role", "target")
                    put("deviceName", deviceModel)
                }
                ws.send(joinMsg.toString())
                updateStatus("Online · Room $room")
                sendTelemetry()
            }

            override fun onMessage(ws: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "target:ping" -> {
                            val pong = JSONObject().apply {
                                put("type", "target:pong")
                                put("clientTs", json.optLong("clientTs"))
                            }
                            ws.send(pong.toString())
                        }
                        "command:dispatch" -> {
                            val cmd = json.optJSONObject("command") ?: return
                            handleRemoteCommand(cmd)
                        }
                    }
                } catch (_: Exception) {
                }
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                scheduleReconnect()
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                updateStatus("Reconnecting (${t.message ?: "offline"})...")
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (destroyed) return
        mainHandler.postDelayed({ connectWebSocket() }, 4000)
    }

    private fun sendAck(id: String, status: String, detail: String) {
        val msg = JSONObject().apply {
            put("type", "command:ack")
            put("id", id)
            put("status", status)
            put("detail", detail)
        }
        webSocket?.send(msg.toString())
    }

    private fun emitVideoPayload(
        dataUrl: String,
        durationSec: Int,
        facing: String,
        cmdId: String,
        detail: String
    ) {
        val msg = JSONObject().apply {
            put("type", "media:video")
            put("id", "vid_${System.currentTimeMillis()}")
            put("dataUrl", dataUrl)
            put("durationSec", durationSec)
            put("facing", facing)
            put("capturedAt", System.currentTimeMillis())
        }
        webSocket?.send(msg.toString())
        if (cmdId.isNotBlank()) {
            sendAck(cmdId, "executed", detail)
        }
    }

    private fun sendNotificationJson(
        id: String,
        appName: String,
        pkg: String,
        title: String,
        text: String,
        timestamp: Long
    ) {
        val notif = JSONObject().apply {
            put("id", id)
            put("appName", appName)
            put("packageName", pkg)
            put("title", title)
            put("text", text)
            put("timestamp", timestamp)
        }
        val msg = JSONObject().apply {
            put("type", "notification:new")
            put("notification", notif)
        }
        webSocket?.send(msg.toString())
    }

    private fun sendTelemetry() {
        val ws = webSocket ?: return
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val metrics = resources.displayMetrics

        val data = JSONObject().apply {
            put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            put("platform", "Android ${Build.VERSION.RELEASE}")
            put("batteryLevel", if (batPct in 0..100) batPct else JSONObject.NULL)
            put("batteryCharging", charging)
            put("networkType", getNetworkLabel())
            put("downlinkMbps", JSONObject.NULL)
            put("rttMs", JSONObject.NULL)
            put("latitude", lastLat ?: JSONObject.NULL)
            put("longitude", lastLng ?: JSONObject.NULL)
            put("accuracyMeters", lastAcc ?: JSONObject.NULL)
            put("speedMps", JSONObject.NULL)
            put("gpsTimestamp", lastGpsTs ?: JSONObject.NULL)
            put("cameraActive", false)
            put("cameraFacing", "environment")
            put("torchActive", torchActive)
            put("sirenActive", sirenRunning)
            put("ringActive", activeRingtone?.isPlaying == true)
            put("screenLocked", screenLocked)
            put("wakeLockActive", wakeLock?.isHeld == true)
            put("screenFlashActive", false)
            put("micRecording", micRecording)
            put("screenWidth", metrics.widthPixels)
            put("screenHeight", metrics.heightPixels)
            put("updatedAt", System.currentTimeMillis())
        }

        val wrapper = JSONObject().apply {
            put("type", "telemetry:update")
            put("data", data)
        }
        ws.send(wrapper.toString())
    }

    private fun getNetworkLabel(): String {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return "offline"
        val caps = cm.getNetworkCapabilities(net) ?: return "online"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "4G/5G"
            else -> "online"
        }
    }

    private fun startGpsUpdates() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) {
            return
        }
        try {
            val lm = locationManager ?: return
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000L, 5f, locationListener, Looper.getMainLooper())
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let {
                    lastLat = it.latitude
                    lastLng = it.longitude
                    lastAcc = it.accuracy.toDouble()
                    lastGpsTs = it.time
                }
            } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 10f, locationListener, Looper.getMainLooper())
            }
        } catch (_: SecurityException) {
        }
    }

    private fun handleRemoteCommand(cmd: JSONObject) {
        val id = cmd.optString("id")
        val action = cmd.optString("action")
        val payload = cmd.optJSONObject("payload")

        try {
            when (action) {
                "siren_start" -> {
                    startSiren()
                    sendAck(id, "executed", "Android siren active")
                }
                "siren_stop" -> {
                    stopSiren()
                    sendAck(id, "executed", "Siren stopped")
                }
                "ring_start" -> {
                    startRing()
                    sendAck(id, "executed", "Ringtone playing")
                }
                "ring_stop" -> {
                    stopRing()
                    sendAck(id, "executed", "Ringtone stopped")
                }
                "vibrate" -> {
                    val mode = payload?.optString("pattern") ?: "pulse"
                    triggerVibrate(mode)
                    sendAck(id, "executed", "Vibration ($mode)")
                }
                "speak_tts" -> {
                    val text = payload?.optString("text") ?: ""
                    if (text.isNotBlank() && ttsReady) {
                        val hasBengali = text.any { it in '\u0980'..'\u09FF' }
                        val targetLocale = if (hasBengali) Locale("bn", "BD") else Locale.US
                        val avail = tts?.isLanguageAvailable(targetLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
                        tts?.language = if (avail >= TextToSpeech.LANG_AVAILABLE) targetLocale else Locale.US
                        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "duralink_tts")
                        sendAck(id, "executed", "Spoken on Android TTS")
                    } else {
                        sendAck(id, "failed", "TTS not ready or empty text")
                    }
                }
                "torch_toggle" -> {
                    toggleTorch()
                    sendAck(id, "executed", "Torch ${if (torchActive) "ON" else "OFF"}")
                }
                "gps_request" -> {
                    startGpsUpdates()
                    sendTelemetry()
                    sendAck(id, "executed", "GPS refreshed")
                }
                "wake_lock_toggle" -> {
                    toggleWakeLock()
                    sendAck(id, "executed", "WakeLock ${if (wakeLock?.isHeld == true) "ON" else "OFF"}")
                }
                "camera_snapshot" -> {
                    val facing = payload?.optString("facing") ?: "environment"
                    captureCameraSnapshot(facing, id)
                }
                "video_clip" -> {
                    val facing = if (payload?.optString("facing") == "user") "user" else "environment"
                    val rawDur = payload?.optInt("durationSec", 10) ?: 10
                    val dur = rawDur.coerceIn(3, 45)
                    recordVideoClip(dur, facing, id)
                }
                "screen_record" -> {
                    val rawDur = payload?.optInt("durationSec", 10) ?: 10
                    val dur = rawDur.coerceIn(3, 30)
                    if (ScreenRecordService.hasProjectionGrant()) {
                        val srIntent = Intent(this, ScreenRecordService::class.java).apply {
                            putExtra(ScreenRecordService.EXTRA_DURATION, dur)
                            putExtra(ScreenRecordService.EXTRA_CMD_ID, id)
                        }
                        ContextCompat.startForegroundService(this, srIntent)
                    } else {
                        ScreenRecordService.pendingDurationSec = dur
                        ScreenRecordService.pendingCmdId = id
                        val promptIntent = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra("event", "REQUEST_SCREEN_CAST")
                            putExtra("message", "${dur}s")
                        }
                        try {
                            startActivity(promptIntent)
                        } catch (e: Exception) {
                            ScreenRecordService.pendingCmdId = null
                            ScreenRecordService.pendingDurationSec = null
                            sendAck(id, "failed", "Open DuraLink on phone and tap 'Enable Screen Recording' first")
                        }
                    }
                }
                "audio_record", "audio_record_10" -> {
                    val dur = if (action == "audio_record_10") 10 else 5
                    recordAudioClip(dur, id)
                }
                "lock_screen" -> {
                    screenLocked = true
                    val msg = payload?.optString("message") ?: "Device locked remotely"
                    launchUiOverlay("LOCK", msg)
                    sendAck(id, "executed", "Lock overlay shown")
                }
                "unlock_screen" -> {
                    screenLocked = false
                    launchUiOverlay("UNLOCK", "")
                    sendAck(id, "executed", "Unlocked")
                }
                "push_alert" -> {
                    val msg = payload?.optString("message") ?: "Alert"
                    launchUiOverlay("ALERT", msg)
                    sendAck(id, "executed", "Alert shown")
                }
                "screen_flash" -> {
                    launchUiOverlay("FLASH", "")
                    sendAck(id, "executed", "Screen flash triggered")
                }
                "open_url" -> {
                    val url = payload?.optString("url") ?: ""
                    if (url.isNotBlank()) {
                        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(i)
                        sendAck(id, "executed", "Opened URL")
                    } else {
                        sendAck(id, "failed", "Empty URL")
                    }
                }
                else -> sendAck(id, "failed", "Unsupported on APK: $action")
            }
            sendTelemetry()
        } catch (e: Exception) {
            sendAck(id, "failed", e.message ?: "Execution error")
        }
    }

    private fun startSiren() {
        stopSiren()
        sirenRunning = true
        thread(start = true) {
            val sampleRate = 22050
            val bufSize = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            track.play()
            val samples = ShortArray(1024)
            var phase = 0.0
            var step = 0
            while (sirenRunning && !destroyed) {
                val freq = if ((step / 12) % 2 == 0) 1350.0 else 720.0
                val inc = 2.0 * Math.PI * freq / sampleRate
                for (i in samples.indices) {
                    samples[i] = (sin(phase) * 28000.0).toInt().toShort()
                    phase += inc
                }
                track.write(samples, 0, samples.size)
                step++
            }
            track.stop()
            track.release()
        }
    }

    private fun stopSiren() {
        sirenRunning = false
    }

    private fun startRing() {
        stopRing()
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val rt = RingtoneManager.getRingtone(applicationContext, uri)
        activeRingtone = rt
        rt?.play()
    }

    private fun stopRing() {
        activeRingtone?.stop()
        activeRingtone = null
    }

    @Suppress("DEPRECATION")
    private fun triggerVibrate(mode: String) {
        val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        val pattern = if (mode == "sos") {
            longArrayOf(0, 150, 80, 150, 80, 150, 200, 400, 80, 400, 80, 400, 200, 150, 80, 150, 80, 150)
        } else {
            longArrayOf(0, 300, 120, 300, 120, 500)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            vib.vibrate(pattern, -1)
        }
    }

    private fun toggleTorch() {
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        for (cid in cm.cameraIdList) {
            val chars = cm.getCameraCharacteristics(cid)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val lens = chars.get(CameraCharacteristics.LENS_FACING)
            if (hasFlash && lens == CameraCharacteristics.LENS_FACING_BACK) {
                torchActive = !torchActive
                cm.setTorchMode(cid, torchActive)
                return
            }
        }
        throw IllegalStateException("No rear flash available")
    }

    private fun toggleWakeLock() {
        val current = wakeLock
        if (current != null && current.isHeld) {
            current.release()
            wakeLock = null
        } else {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DuraLink::AgentWakeLock").apply {
                acquire(60 * 60 * 1000L)
            }
        }
    }

    private fun captureCameraSnapshot(facing: String, cmdId: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            sendAck(cmdId, "failed", "Camera permission not granted in APK")
            return
        }
        val camThread = HandlerThread("DuraLinkCam").apply { start() }
        val camHandler = Handler(camThread.looper)
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetLens = if (facing == "user") CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK

        val camId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetLens
        } ?: cm.cameraIdList.firstOrNull()

        if (camId == null) {
            camThread.quitSafely()
            sendAck(cmdId, "failed", "No camera found")
            return
        }

        val chars = cm.getCameraCharacteristics(camId)
        val snapSize = pickBestJpegSize(chars)
        val reader = ImageReader.newInstance(snapSize.width, snapSize.height, ImageFormat.JPEG, 2)
        try {
            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    reader.setOnImageAvailableListener({ r ->
                        val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        val buf = img.planes[0].buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        img.close()
                        camera.close()
                        r.close()
                        camThread.quitSafely()

                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        val msg = JSONObject().apply {
                            put("type", "media:snapshot")
                            put("id", "snap_${System.currentTimeMillis()}")
                            put("dataUrl", "data:image/jpeg;base64,$b64")
                            put("facing", facing)
                            put("capturedAt", System.currentTimeMillis())
                        }
                        webSocket?.send(msg.toString())
                        sendAck(cmdId, "executed", "Android photo captured ($facing)")
                    }, camHandler)

                    val reqBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                        addTarget(reader.surface)
                    }
                    @Suppress("DEPRECATION")
                    camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            session.capture(reqBuilder.build(), null, camHandler)
                        }
                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            camera.close()
                            reader.close()
                            camThread.quitSafely()
                            sendAck(cmdId, "failed", "Camera session configure failed")
                        }
                    }, camHandler)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    reader.close()
                    camThread.quitSafely()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    reader.close()
                    camThread.quitSafely()
                    sendAck(cmdId, "failed", "Camera error $error")
                }
            }, camHandler)
        } catch (e: SecurityException) {
            reader.close()
            camThread.quitSafely()
            sendAck(cmdId, "failed", "Camera permission denied")
        }
    }

    @Suppress("DEPRECATION")
    private fun recordVideoClip(durationSec: Int, facing: String, cmdId: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            sendAck(cmdId, "failed", "Camera & Mic permissions required in APK")
            return
        }

        val camThread = HandlerThread("DuraLinkVid").apply { start() }
        val camHandler = Handler(camThread.looper)
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val targetLens = if (facing == "user") CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val camId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetLens
        } ?: cm.cameraIdList.firstOrNull()

        if (camId == null) {
            camThread.quitSafely()
            sendAck(cmdId, "failed", "No camera found")
            return
        }

        val chars = cm.getCameraCharacteristics(camId)
        val vidSize = pickBestVideoSize(chars)
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION)
            ?: if (facing == "user") 270 else 90

        val outFile = File(cacheDir, "duralink_vid_${System.currentTimeMillis()}.mp4")
        val recorder = MediaRecorder()
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setVideoSize(vidSize.width, vidSize.height)
            recorder.setVideoFrameRate(24)
            recorder.setVideoEncodingBitRate(480_000)
            recorder.setOrientationHint(sensorOrientation)
            recorder.setOutputFile(outFile.absolutePath)
            recorder.prepare()
        } catch (e: Exception) {
            recorder.release()
            camThread.quitSafely()
            outFile.delete()
            sendAck(cmdId, "failed", "Recorder prepare failed: ${e.message}")
            return
        }

        try {
            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    val surface = recorder.surface
                    val reqBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(surface)
                    }
                    camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            try {
                                session.setRepeatingRequest(reqBuilder.build(), null, camHandler)
                                recorder.start()
                            } catch (e: Exception) {
                                camera.close()
                                recorder.release()
                                camThread.quitSafely()
                                outFile.delete()
                                sendAck(cmdId, "failed", "Video start failed: ${e.message}")
                                return
                            }

                            mainHandler.postDelayed({
                                try {
                                    session.stopRepeating()
                                } catch (_: Exception) {
                                }
                                try {
                                    recorder.stop()
                                } catch (_: Exception) {
                                }
                                recorder.release()
                                camera.close()
                                camThread.quitSafely()

                                try {
                                    val bytes = outFile.readBytes()
                                    outFile.delete()
                                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                                    val msg = JSONObject().apply {
                                        put("type", "media:video")
                                        put("id", "vid_${System.currentTimeMillis()}")
                                        put("dataUrl", "data:video/mp4;base64,$b64")
                                        put("durationSec", durationSec)
                                        put("facing", facing)
                                        put("capturedAt", System.currentTimeMillis())
                                    }
                                    webSocket?.send(msg.toString())
                                    sendAck(cmdId, "executed", "${durationSec}s Android $facing video sent")
                                } catch (e: Exception) {
                                    sendAck(cmdId, "failed", e.message ?: "Video upload failed")
                                }
                            }, durationSec * 1000L)
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            camera.close()
                            recorder.release()
                            camThread.quitSafely()
                            outFile.delete()
                            sendAck(cmdId, "failed", "Video session configure failed")
                        }
                    }, camHandler)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    recorder.release()
                    camThread.quitSafely()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    recorder.release()
                    camThread.quitSafely()
                    sendAck(cmdId, "failed", "Camera video error $error")
                }
            }, camHandler)
        } catch (e: SecurityException) {
            recorder.release()
            camThread.quitSafely()
            outFile.delete()
            sendAck(cmdId, "failed", "Camera permission denied")
        }
    }

    @Suppress("DEPRECATION")
    private fun recordAudioClip(durationSec: Int, cmdId: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            sendAck(cmdId, "failed", "Microphone permission not granted")
            return
        }
        micRecording = true
        val outFile = File(cacheDir, "duralink_mic_${System.currentTimeMillis()}.m4a")
        val recorder = MediaRecorder()
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setOutputFile(outFile.absolutePath)
            recorder.prepare()
            recorder.start()
        } catch (e: Exception) {
            micRecording = false
            recorder.release()
            outFile.delete()
            sendAck(cmdId, "failed", "Mic error: ${e.message}")
            return
        }

        mainHandler.postDelayed({
            try {
                recorder.stop()
                recorder.release()
                micRecording = false
                val bytes = outFile.readBytes()
                outFile.delete()
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val msg = JSONObject().apply {
                    put("type", "audio:clip")
                    put("id", "aud_${System.currentTimeMillis()}")
                    put("dataUrl", "data:audio/mp4;base64,$b64")
                    put("durationSec", durationSec)
                    put("capturedAt", System.currentTimeMillis())
                }
                webSocket?.send(msg.toString())
                sendAck(cmdId, "executed", "${durationSec}s Android mic clip sent")
            } catch (e: Exception) {
                micRecording = false
                recorder.release()
                outFile.delete()
                sendAck(cmdId, "failed", e.message ?: "Audio encode error")
            }
        }, durationSec * 1000L)
    }

    private fun pickBestJpegSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
        return sizes.filter { it.width <= 1280 && it.height <= 960 }
            .maxByOrNull { it.width * it.height }
            ?: sizes.minByOrNull { it.width * it.height }
            ?: Size(640, 480)
    }

    private fun pickBestVideoSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
        return sizes.filter { it.width in 320..640 && it.height in 240..640 }
            .maxByOrNull { it.width * it.height }
            ?: sizes.filter { it.width <= 1280 }
                .minByOrNull { kotlin.math.abs(it.width - 640) }
            ?: sizes.minByOrNull { it.width * it.height }
            ?: Size(640, 480)
    }

    private fun startAgentForeground(statusText: String, preferAllGrantedTypes: Boolean) {
        val notif = buildNotification(statusText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            if (preferAllGrantedTypes && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                ) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                }
            }
            try {
                startForeground(101, notif, types)
            } catch (_: Exception) {
                startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            }
        } else {
            startForeground(101, notif)
        }
    }

    private fun launchUiOverlay(type: String, message: String) {
        sendBroadcast(
            Intent(ACTION_UI_EVENT)
                .setPackage(packageName)
                .putExtra("event", type)
                .putExtra("message", message)
        )
        if (type == "LOCK" || type == "ALERT") {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("event", type)
                putExtra("message", message)
            }
            startActivity(intent)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DuraLink Background Agent",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DuraLink Phone Agent")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
