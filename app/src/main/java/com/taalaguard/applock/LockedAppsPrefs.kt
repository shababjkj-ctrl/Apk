package com.taalaguard.applock

import android.content.Context

enum class LockMode {
    SILENT_BLOCK, // Immediately returns to Home with zero popup - clicking app does nothing
    STRICT_BLOCK, // Returns home and shows an unclosable lock screen
    FAKE_CRASH,   // Shows realistic "App keeps stopping" dialog
    PIN_LOCK      // Requires master PIN to temporarily unlock
}

object LockedAppsPrefs {
    private const val PREFS_NAME = "taalaguard_prefs"
    private const val KEY_LOCKED_PACKAGES = "locked_packages"
    private const val KEY_PIN_CODE = "pin_code"
    private const val KEY_LOCK_MODE = "lock_mode"
    private const val KEY_INITIALIZED = "initialized"

    private val DEFAULT_LOCKED = setOf(
        "org.telegram.messenger"
    )

    fun ensureDefaults(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_INITIALIZED, false)) {
            prefs.edit()
                .putStringSet(KEY_LOCKED_PACKAGES, DEFAULT_LOCKED)
                .putString(KEY_PIN_CODE, "2580")
                .putString(KEY_LOCK_MODE, LockMode.STRICT_BLOCK.name)
                .putBoolean(KEY_INITIALIZED, true)
                .apply()
        }
    }

    fun getLockedPackages(context: Context): MutableSet<String> {
        ensureDefaults(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_LOCKED_PACKAGES, emptySet())?.toMutableSet() ?: mutableSetOf()
    }

    fun setAppLocked(context: Context, packageName: String, locked: Boolean) {
        val current = getLockedPackages(context)
        if (locked) {
            current.add(packageName)
        } else {
            current.remove(packageName)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_LOCKED_PACKAGES, current)
            .apply()
    }

    fun isAppLocked(context: Context, packageName: String): Boolean {
        return getLockedPackages(context).contains(packageName)
    }

    fun getPinCode(context: Context): String {
        ensureDefaults(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_PIN_CODE, "2580") ?: "2580"
    }

    fun setPinCode(context: Context, pin: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PIN_CODE, pin)
            .apply()
    }

    fun getLockMode(context: Context): LockMode {
        ensureDefaults(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LOCK_MODE, LockMode.STRICT_BLOCK.name)
        return runCatching { LockMode.valueOf(raw ?: "") }.getOrDefault(LockMode.STRICT_BLOCK)
    }

    fun setLockMode(context: Context, mode: LockMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LOCK_MODE, mode.name)
            .apply()
    }
}
