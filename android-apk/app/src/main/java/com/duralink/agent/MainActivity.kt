package com.duralink.agent

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {

    companion object {
        private const val REQUEST_CODE_PERMS = 200
        private const val REQUEST_CODE_SCREEN_CAST = 301
    }

    private lateinit var statusText: TextView
    private lateinit var notifStatusText: TextView
    private lateinit var screenCastStatusText: TextView
    private lateinit var batteryStatusText: TextView
    private lateinit var serverInput: EditText
    private lateinit var roomInput: EditText
    private lateinit var lockOverlay: LinearLayout
    private lateinit var lockMsgText: TextView
    private lateinit var rootContainer: LinearLayout

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AgentService.ACTION_STATUS -> {
                    statusText.text = intent.getStringExtra("status") ?: ""
                }
                AgentService.ACTION_UI_EVENT -> {
                    handleUiEvent(
                        intent.getStringExtra("event") ?: "",
                        intent.getStringExtra("message") ?: ""
                    )
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(AgentService.PREFS_NAME, Context.MODE_PRIVATE)
        val savedServer = prefs.getString(AgentService.KEY_SERVER_URL, BuildConfig.DEFAULT_SERVER_URL)
            ?: BuildConfig.DEFAULT_SERVER_URL
        val savedRoom = prefs.getString(AgentService.KEY_ROOM_CODE, BuildConfig.DEFAULT_ROOM_CODE)
            ?: BuildConfig.DEFAULT_ROOM_CODE

        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        lockOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(48, 48, 48, 48)
            visibility = View.GONE
        }

        val lockTitle = TextView(this).apply {
            text = "Device Locked Remotely"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        lockMsgText = TextView(this).apply {
            text = ""
            textSize = 15f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 40)
        }
        val unlockBtn = Button(this).apply {
            text = "Dismiss Lock"
            setOnClickListener { lockOverlay.visibility = View.GONE }
        }
        lockOverlay.addView(lockTitle)
        lockOverlay.addView(lockMsgText)
        lockOverlay.addView(unlockBtn)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        val title = TextView(this).apply {
            text = "DuraLink Phone Agent"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        }

        val subtitle = TextView(this).apply {
            text = "Auto-connected long-range agent. Runs in background for Telegram & Web control."
            textSize = 14f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, 12, 0, 32)
        }

        statusText = TextView(this).apply {
            text = AgentService.currentStatusText
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0369A1"))
            setPadding(0, 0, 0, 32)
        }

        val permBtn = Button(this).apply {
            text = "Grant Camera, Mic & GPS Permissions"
            setOnClickListener { requestAllPermissions() }
        }

        notifStatusText = TextView(this).apply {
            text = ""
            textSize = 13f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, 20, 0, 8)
        }

        val notifPermBtn = Button(this).apply {
            text = "Enable Notification Access (Read Incoming Alerts)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        screenCastStatusText = TextView(this).apply {
            text = ""
            textSize = 13f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, 20, 0, 8)
        }

        val screenCastBtn = Button(this).apply {
            text = "Enable Screen Recording"
            setOnClickListener { requestScreenCapture() }
        }

        batteryStatusText = TextView(this).apply {
            text = ""
            textSize = 13f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, 20, 0, 8)
        }

        val batteryBtn = Button(this).apply {
            text = "Keep Alive (Disable Battery Saver)"
            setOnClickListener { requestBatteryExemption() }
        }

        val serverLabel = TextView(this).apply {
            text = "Relay Server URL"
            textSize = 13f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, 32, 0, 8)
        }
        serverInput = EditText(this).apply {
            setText(savedServer)
            textSize = 14f
        }

        val roomLabel = TextView(this).apply {
            text = "Device Channel Code (Default: DURALINK)"
            textSize = 13f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, 24, 0, 8)
        }
        roomInput = EditText(this).apply {
            setText(savedRoom)
            textSize = 15f
        }

        val saveBtn = Button(this).apply {
            text = "Save & Reconnect"
            setOnClickListener {
                val url = serverInput.text.toString().trim()
                val code = roomInput.text.toString().trim().uppercase().ifBlank { "DURALINK" }
                prefs.edit()
                    .putString(AgentService.KEY_SERVER_URL, url)
                    .putString(AgentService.KEY_ROOM_CODE, code)
                    .apply()
                startAgentService("RECONNECT")
            }
        }

        content.addView(title)
        content.addView(subtitle)
        content.addView(statusText)
        content.addView(permBtn)
        content.addView(notifStatusText)
        content.addView(notifPermBtn)
        content.addView(screenCastStatusText)
        content.addView(screenCastBtn)
        content.addView(batteryStatusText)
        content.addView(batteryBtn)
        content.addView(serverLabel)
        content.addView(serverInput)
        content.addView(roomLabel)
        content.addView(roomInput)
        content.addView(saveBtn)
        scroll.addView(content)

        rootContainer.addView(lockOverlay, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.MATCH_PARENT
        ))
        rootContainer.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.MATCH_PARENT
        ))

        setContentView(rootContainer)

        requestAllPermissions()
        startAgentService(null)
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshStatusLabels()
        val filter = IntentFilter().apply {
            addAction(AgentService.ACTION_STATUS)
            addAction(AgentService.ACTION_UI_EVENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
    }

    private fun refreshStatusLabels() {
        val enabled = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        notifStatusText.text = if (enabled) {
            "Notification Forwarding: Active"
        } else {
            "Notification Forwarding: Disabled (tap below to enable)"
        }

        screenCastStatusText.text = if (ScreenRecordService.hasProjectionGrant()) {
            "Screen Recording: Ready"
        } else {
            "Screen Recording: Tap below to allow remote screen capture"
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        batteryStatusText.text = if (ignoring) {
            "Background Keep-Alive: Unrestricted (All OEMs)"
        } else {
            "Background Keep-Alive: Restricted (tap below for Xiaomi/Vivo/Samsung)"
        }
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(receiver)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val ev = intent?.getStringExtra("event") ?: return
        val msg = intent.getStringExtra("message") ?: ""
        handleUiEvent(ev, msg)
    }

    private fun handleUiEvent(event: String, message: String) {
        when (event) {
            "LOCK", "ALERT" -> {
                lockMsgText.text = message
                lockOverlay.visibility = View.VISIBLE
            }
            "UNLOCK" -> {
                lockOverlay.visibility = View.GONE
            }
            "FLASH" -> {
                rootContainer.setBackgroundColor(Color.parseColor("#FACC15"))
                Handler(Looper.getMainLooper()).postDelayed({
                    rootContainer.setBackgroundColor(Color.parseColor("#F8FAFC"))
                }, 4000)
            }
            "REQUEST_SCREEN_CAST" -> {
                requestScreenCapture()
            }
        }
    }

    private fun startAgentService(action: String?) {
        val svcIntent = Intent(this, AgentService::class.java).apply {
            if (action != null) this.action = action
        }
        ContextCompat.startForegroundService(this, svcIntent)
    }

    @Suppress("DEPRECATION")
    private fun requestScreenCapture() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_CODE_SCREEN_CAST)
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_SCREEN_CAST) {
            val pendingCmd = ScreenRecordService.pendingCmdId
            val pendingDur = ScreenRecordService.pendingDurationSec ?: 10
            ScreenRecordService.pendingCmdId = null
            ScreenRecordService.pendingDurationSec = null

            if (resultCode == RESULT_OK && data != null) {
                ScreenRecordService.savedResultCode = resultCode
                ScreenRecordService.savedResultData = data
                refreshStatusLabels()
                if (!pendingCmd.isNullOrBlank()) {
                    val srIntent = Intent(this, ScreenRecordService::class.java).apply {
                        putExtra(ScreenRecordService.EXTRA_DURATION, pendingDur)
                        putExtra(ScreenRecordService.EXTRA_CMD_ID, pendingCmd)
                    }
                    ContextCompat.startForegroundService(this, srIntent)
                }
            } else {
                refreshStatusLabels()
                if (!pendingCmd.isNullOrBlank()) {
                    AgentService.reportCommandAck(pendingCmd, "failed", "Screen capture permission denied")
                }
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMS) {
            startAgentService("REFRESH_TYPES")
        }
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQUEST_CODE_PERMS)
        }
    }
}
