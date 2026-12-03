package com.chessbot.overlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var config: BotConfig
    private lateinit var overlayStatusText: TextView
    private lateinit var accessStatusText: TextView
    private lateinit var sideToggleBtn: Button
    private lateinit var depthToggleBtn: Button
    private lateinit var inputToggleBtn: Button
    private lateinit var apiKeyInput: EditText

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, OverlayBotService::class.java).apply {
                putExtra(OverlayBotService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayBotService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Screen capture permission is required to read the board.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = BotConfig(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }

        val title = TextView(this).apply {
            text = "ChessBot Overlay"
            setTextColor(Color.WHITE)
            textSize = 26f
        }
        val subtitle = TextView(this).apply {
            text = "Floating AI assistant for Play Store chess games. Grant permissions below, launch overlay, then open your chess game."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 14f
            setPadding(0, 12, 0, 36)
        }

        content.addView(title)
        content.addView(subtitle)

        // Step 1: Overlay permission
        overlayStatusText = TextView(this).apply {
            textSize = 13f
            setPadding(0, 0, 0, 12)
        }
        val overlayBtn = createActionButton("1. Grant Floating Overlay Permission", "#1E293B") {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
        content.addView(overlayStatusText)
        content.addView(overlayBtn)

        // Step 2: Accessibility permission
        accessStatusText = TextView(this).apply {
            textSize = 13f
            setPadding(0, 28, 0, 12)
        }
        val accessBtn = createActionButton("2. Enable Accessibility Auto-Move Service", "#1E293B") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        content.addView(accessStatusText)
        content.addView(accessBtn)

        // Settings section
        val settingsTitle = TextView(this).apply {
            text = "Bot Settings"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(0, 44, 0, 16)
        }
        content.addView(settingsTitle)

        sideToggleBtn = createActionButton("", "#1E293B") {
            config.playingWhite = !config.playingWhite
            refreshLabels()
        }
        depthToggleBtn = createActionButton("", "#1E293B") {
            config.searchDepth = when (config.searchDepth) {
                3 -> 4
                4 -> 5
                else -> 3
            }
            refreshLabels()
        }
        inputToggleBtn = createActionButton("", "#1E293B") {
            config.useTapMode = !config.useTapMode
            refreshLabels()
        }

        content.addView(sideToggleBtn)
        content.addView(depthToggleBtn)
        content.addView(inputToggleBtn)

        val apiLabel = TextView(this).apply {
            text = "Optional Gemini API Key (for universal mid-game board themes; leave empty for 100% offline engine):"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, 28, 0, 10)
        }
        apiKeyInput = EditText(this).apply {
            hint = "AIza... (optional)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(config.geminiApiKey)
            setPadding(28, 24, 28, 24)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = 18f
            }
        }
        content.addView(apiLabel)
        content.addView(apiKeyInput)

        val launchBtn = createActionButton("Start Floating AI Overlay", "#10B981").apply {
            setPadding(0, 24, 0, 24)
            setOnClickListener {
                config.geminiApiKey = apiKeyInput.text.toString()
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Please grant Overlay permission first.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (MoveExecutorAccessibilityService.instance == null) {
                    Toast.makeText(this@MainActivity, "Please enable Accessibility Service first.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projectionLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }
        val launchWrapper = LinearLayout(this).apply {
            setPadding(0, 42, 0, 0)
            addView(launchBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        content.addView(launchWrapper)

        root.addView(content)
        setContentView(root)
        refreshLabels()
    }

    override fun onResume() {
        super.onResume()
        refreshLabels()
    }

    private fun refreshLabels() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasAccess = MoveExecutorAccessibilityService.instance != null

        overlayStatusText.text = if (hasOverlay) "Overlay Permission: Granted" else "Overlay Permission: Required"
        overlayStatusText.setTextColor(Color.parseColor(if (hasOverlay) "#34D399" else "#FBBF24"))

        accessStatusText.text = if (hasAccess) "Accessibility Auto-Move: Enabled" else "Accessibility Auto-Move: Disabled"
        accessStatusText.setTextColor(Color.parseColor(if (hasAccess) "#34D399" else "#FBBF24"))

        sideToggleBtn.text = "Playing Side: " + if (config.playingWhite) "White (Bottom)" else "Black (Bottom)"
        depthToggleBtn.text = "AI Engine Depth: Level ${config.searchDepth}"
        inputToggleBtn.text = "Move Input: " + if (config.useTapMode) "Tap-to-Move (Safe)" else "Drag Gesture"
    }

    private fun createActionButton(title: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = title
            isAllCaps = false
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 14f
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 22f
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 18
            }
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }
}
