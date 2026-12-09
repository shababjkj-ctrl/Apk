package com.taalaguard.applock

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

class AppLockAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var tempUnlockedPackage: String? = null
        private var lastBlockedTimestamp: Long = 0L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        LockedAppsPrefs.ensureDefaults(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        val currentPackage = event.packageName?.toString() ?: return

        // Ignore our own locker UI and core system UI
        if (currentPackage == packageName || currentPackage == "com.android.systemui") {
            return
        }

        // Clear temporary PIN unlock when user leaves the unlocked app for another app
        if (tempUnlockedPackage != null && currentPackage != tempUnlockedPackage) {
            if (!isLauncherPackage(currentPackage)) {
                tempUnlockedPackage = null
            }
        }

        if (currentPackage == tempUnlockedPackage) {
            return
        }

        val isLocked = LockedAppsPrefs.isAppLocked(this, currentPackage)
        if (!isLocked) return

        val now = System.currentTimeMillis()
        if (now - lastBlockedTimestamp < 350L) return
        lastBlockedTimestamp = now

        val mode = LockedAppsPrefs.getLockMode(this)

        if (mode == LockMode.SILENT_BLOCK) {
            // Immediately return to Home screen without showing any overlay or PIN prompt
            performGlobalAction(GLOBAL_ACTION_HOME)
            return
        }

        if (mode == LockMode.STRICT_BLOCK) {
            // Immediately push the target app out by returning to Home screen
            performGlobalAction(GLOBAL_ACTION_HOME)
        }

        val lockIntent = Intent(this, LockOverlayActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
            putExtra(LockOverlayActivity.EXTRA_TARGET_PACKAGE, currentPackage)
            putExtra(LockOverlayActivity.EXTRA_LOCK_MODE, mode.name)
        }
        startActivity(lockIntent)
    }

    override fun onInterrupt() {
        // Required override
    }

    private fun isLauncherPackage(pkg: String): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolveInfo = packageManager.resolveActivity(intent, 0)
        return resolveInfo?.activityInfo?.packageName == pkg
    }
}
