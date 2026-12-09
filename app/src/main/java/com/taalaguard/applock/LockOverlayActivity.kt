package com.taalaguard.applock

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class LockOverlayActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TARGET_PACKAGE = "extra_target_package"
        const val EXTRA_LOCK_MODE = "extra_lock_mode"
    }

    private var targetPackage: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lock_overlay)

        targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE) ?: ""
        val modeName = intent.getStringExtra(EXTRA_LOCK_MODE) ?: LockMode.STRICT_BLOCK.name
        val mode = runCatching { LockMode.valueOf(modeName) }.getOrDefault(LockMode.STRICT_BLOCK)

        // Prevent hardware Back button from bypassing the lock screen
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                navigateHomeAndFinish()
            }
        })

        val appLabel = resolveAppLabel(targetPackage)
        val titleView = findViewById<TextView>(R.id.tvLockTitle)
        val messageView = findViewById<TextView>(R.id.tvLockMessage)
        val pinContainer = findViewById<LinearLayout>(R.id.pinContainer)
        val pinInput = findViewById<EditText>(R.id.etPinInput)
        val btnUnlock = findViewById<Button>(R.id.btnUnlock)
        val btnGoHome = findViewById<Button>(R.id.btnGoHome)

        btnGoHome.setOnClickListener {
            navigateHomeAndFinish()
        }

        when (mode) {
            LockMode.SILENT_BLOCK -> {
                // Should not normally reach here (service handles SILENT_BLOCK itself),
                // but keep exhaustive for the compiler.
                navigateHomeAndFinish()
                return
            }

            LockMode.STRICT_BLOCK -> {
                pinContainer.visibility = View.GONE
                titleView.text = "$appLabel is Locked"
                messageView.text = "এই অ্যাপটি লক করা আছে। এটি ওপেন করা যাবে না।\n\n(This app is locked and cannot be opened.)"
            }

            LockMode.FAKE_CRASH -> {
                pinContainer.visibility = View.GONE
                titleView.text = ""
                messageView.text = ""
                AlertDialog.Builder(this)
                    .setTitle("$appLabel keeps stopping")
                    .setMessage("This application could not be opened because an unexpected error occurred.")
                    .setCancelable(false)
                    .setPositiveButton("Close app") { _, _ ->
                        navigateHomeAndFinish()
                    }
                    .show()
            }

            LockMode.PIN_LOCK -> {
                pinContainer.visibility = View.VISIBLE
                titleView.text = "Unlock $appLabel"
                messageView.text = "Enter your master PIN to open $appLabel."

                btnUnlock.setOnClickListener {
                    val entered = pinInput.text.toString().trim()
                    if (entered == LockedAppsPrefs.getPinCode(this)) {
                        AppLockAccessibilityService.tempUnlockedPackage = targetPackage
                        val launchIntent = packageManager.getLaunchIntentForPackage(targetPackage)
                        if (launchIntent != null) {
                            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(launchIntent)
                        }
                        finish()
                    } else {
                        pinInput.text.clear()
                        Toast.makeText(this, "Wrong PIN", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg.ifEmpty { "Selected App" }
        }
    }

    private fun navigateHomeAndFinish() {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(homeIntent)
        finish()
    }
}
