package com.nettrace.vpncapture.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import com.nettrace.vpncapture.BuildConfig
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

object ShizukuBridge {

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQ_CODE_SHIZUKU = 7072

    data class ShellResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String
    )

    data class ShizukuStatus(
        val installed: Boolean,
        val binderAlive: Boolean,
        val permissionGranted: Boolean,
        val uid: Int,
        val serviceBound: Boolean
    )

    private val serviceLock = Any()
    @Volatile
    private var boundService: IShizukuShellService? = null
    @Volatile
    private var pendingLatch: CountDownLatch? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null && service.pingBinder()) {
                boundService = IShizukuShellService.Stub.asInterface(service)
            } else {
                boundService = null
            }
            pendingLatch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            pendingLatch?.countDown()
        }
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openShizukuApp(context: Context): Boolean {
        return try {
            val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isBinderAlive(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun hasPermission(): Boolean {
        if (!isBinderAlive()) return false
        return try {
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun isShizukuReady(context: Context? = null): Boolean {
        if (context != null && !isShizukuInstalled(context) && !isBinderAlive()) return false
        return isBinderAlive() && hasPermission()
    }

    fun getShizukuUid(): Int {
        if (!isBinderAlive()) return -1
        return try {
            Shizuku.getUid()
        } catch (_: Throwable) {
            -1
        }
    }

    fun inspectStatus(context: Context): ShizukuStatus {
        val installed = isShizukuInstalled(context)
        val alive = isBinderAlive()
        val perm = if (alive) hasPermission() else false
        val uid = if (alive) getShizukuUid() else -1
        val svcAlive = boundService?.asBinder()?.isBinderAlive == true
        return ShizukuStatus(
            installed = installed,
            binderAlive = alive,
            permissionGranted = perm,
            uid = uid,
            serviceBound = svcAlive
        )
    }

    fun requestPermission(onResult: (Boolean) -> Unit) {
        if (!isBinderAlive()) {
            mainHandler.post { onResult(false) }
            return
        }
        if (hasPermission()) {
            mainHandler.post { onResult(true) }
            return
        }
        try {
            if (Shizuku.isPreV11()) {
                mainHandler.post { onResult(false) }
                return
            }
        } catch (_: Throwable) {
        }

        val listenerRef = AtomicReference<Shizuku.OnRequestPermissionResultListener?>()
        val listener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQ_CODE_SHIZUKU) {
                listenerRef.get()?.let {
                    try {
                        Shizuku.removeRequestPermissionResultListener(it)
                    } catch (_: Throwable) {
                    }
                }
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                mainHandler.post { onResult(granted) }
            }
        }
        listenerRef.set(listener)

        try {
            Shizuku.addRequestPermissionResultListener(listener)
            Shizuku.requestPermission(REQ_CODE_SHIZUKU)
        } catch (_: Throwable) {
            try {
                Shizuku.removeRequestPermissionResultListener(listener)
            } catch (_: Throwable) {
            }
            mainHandler.post { onResult(false) }
        }
    }

    private fun buildUserServiceArgs(context: Context): Shizuku.UserServiceArgs {
        return Shizuku.UserServiceArgs(
            ComponentName(context.applicationContext.packageName, ShizukuUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private fun getOrBindService(context: Context, forceRebind: Boolean = false): IShizukuShellService? {
        if (!isBinderAlive() || !hasPermission()) return null
        synchronized(serviceLock) {
            val current = boundService
            if (!forceRebind && current != null && current.asBinder().isBinderAlive) {
                return current
            }
            if (forceRebind) {
                boundService = null
                try {
                    Shizuku.unbindUserService(buildUserServiceArgs(context), connection, true)
                } catch (_: Throwable) {
                }
            }
            val latch = CountDownLatch(1)
            pendingLatch = latch
            try {
                Shizuku.bindUserService(buildUserServiceArgs(context), connection)
            } catch (_: Throwable) {
                pendingLatch = null
                return null
            }
            try {
                latch.await(4500L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
            } finally {
                if (pendingLatch === latch) pendingLatch = null
            }
            return boundService
        }
    }

    fun runShellScript(context: Context, script: String, timeoutSec: Long = 10L): ShellResult {
        if (!isBinderAlive()) {
            return ShellResult(-1, "", "Shizuku service is not running")
        }
        if (!hasPermission()) {
            return ShellResult(-1, "", "Shizuku permission not granted")
        }

        val timeoutMs = (timeoutSec * 1000L).coerceIn(1000L, 60_000L)
        for (attempt in 0..1) {
            val svc = getOrBindService(context, forceRebind = attempt > 0)
                ?: return ShellResult(-1, "", "Failed to bind Shizuku shell UserService")
            try {
                val raw = svc.runScript(script, timeoutMs)
                return parseEncodedOutput(raw)
            } catch (_: Throwable) {
                boundService = null
                if (attempt == 1) {
                    return ShellResult(-1, "", "Shizuku UserService binder call failed")
                }
            }
        }
        return ShellResult(-1, "", "Shizuku unavailable")
    }

    data class VpnHelperGrantResult(
        val usageOk: Boolean,
        val overlayOk: Boolean,
        val batteryOk: Boolean
    )

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            } catch (_: Throwable) {
                false
            }
        } else true
    }

    fun grantUsageAccessViaShizuku(context: Context): Boolean {
        if (!isShizukuReady(context)) return false
        val pkg = context.applicationContext.packageName
        val res = runShellScript(
            context,
            """
            cmd appops set $pkg GET_USAGE_STATS allow 2>/dev/null || appops set $pkg GET_USAGE_STATS allow 2>/dev/null
            echo "OP_RC=${'$'}?"
            """.trimIndent(),
            timeoutSec = 6L
        )
        return res.stdout.contains("OP_RC=0")
    }

    fun grantOverlayViaShizuku(context: Context): Boolean {
        if (!isShizukuReady(context)) return false
        val pkg = context.applicationContext.packageName
        val res = runShellScript(
            context,
            """
            cmd appops set $pkg SYSTEM_ALERT_WINDOW allow 2>/dev/null || appops set $pkg SYSTEM_ALERT_WINDOW allow 2>/dev/null
            echo "OV_RC=${'$'}?"
            """.trimIndent(),
            timeoutSec = 6L
        )
        return res.stdout.contains("OV_RC=0")
    }

    fun grantVpnHelperPermissions(context: Context): VpnHelperGrantResult {
        if (!isShizukuReady(context)) return VpnHelperGrantResult(false, false, isIgnoringBatteryOptimizations(context))
        val pkg = context.applicationContext.packageName
        val res = runShellScript(
            context,
            """
            cmd appops set $pkg GET_USAGE_STATS allow 2>/dev/null || appops set $pkg GET_USAGE_STATS allow 2>/dev/null
            echo "USAGE_RC=${'$'}?"
            cmd appops set $pkg SYSTEM_ALERT_WINDOW allow 2>/dev/null || appops set $pkg SYSTEM_ALERT_WINDOW allow 2>/dev/null
            echo "OV_RC=${'$'}?"
            cmd appops set $pkg POST_NOTIFICATION allow 2>/dev/null || true
            cmd appops set $pkg RUN_IN_BACKGROUND allow 2>/dev/null || true
            cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
            dumpsys deviceidle whitelist +$pkg >/dev/null 2>&1 || cmd deviceidle whitelist +$pkg >/dev/null 2>&1
            echo "BAT_RC=${'$'}?"
            """.trimIndent(),
            timeoutSec = 8L
        )
        val usageOk = res.stdout.contains("USAGE_RC=0")
        val overlayOk = res.stdout.contains("OV_RC=0")
        val batteryOk = res.stdout.contains("BAT_RC=0") || isIgnoringBatteryOptimizations(context)
        return VpnHelperGrantResult(usageOk, overlayOk, batteryOk)
    }

    private fun parseEncodedOutput(raw: String): ShellResult {
        var exitCode = -1
        var stdout = ""
        var stderr = ""
        for (line in raw.lines()) {
            when {
                line.startsWith("EXIT=") -> {
                    exitCode = line.removePrefix("EXIT=").trim().toIntOrNull() ?: -1
                }
                line.startsWith("STDOUT=") -> {
                    val b64 = line.removePrefix("STDOUT=").trim()
                    stdout = if (b64.isEmpty()) "" else try {
                        String(Base64.decode(b64, Base64.NO_WRAP), Charsets.UTF_8).trim()
                    } catch (_: Throwable) {
                        ""
                    }
                }
                line.startsWith("STDERR=") -> {
                    val b64 = line.removePrefix("STDERR=").trim()
                    stderr = if (b64.isEmpty()) "" else try {
                        String(Base64.decode(b64, Base64.NO_WRAP), Charsets.UTF_8).trim()
                    } catch (_: Throwable) {
                        ""
                    }
                }
            }
        }
        return ShellResult(exitCode, stdout, stderr)
    }

    private var receivedListener: Shizuku.OnBinderReceivedListener? = null
    private var deadListener: Shizuku.OnBinderDeadListener? = null

    fun registerBinderObserver(onChange: () -> Unit) {
        unregisterBinderObserver()
        val rx = Shizuku.OnBinderReceivedListener { mainHandler.post { onChange() } }
        val dx = Shizuku.OnBinderDeadListener { mainHandler.post { onChange() } }
        receivedListener = rx
        deadListener = dx
        try {
            Shizuku.addBinderReceivedListenerSticky(rx)
            Shizuku.addBinderDeadListener(dx)
        } catch (_: Throwable) {
        }
    }

    fun unregisterBinderObserver() {
        receivedListener?.let {
            try {
                Shizuku.removeBinderReceivedListener(it)
            } catch (_: Throwable) {
            }
        }
        deadListener?.let {
            try {
                Shizuku.removeBinderDeadListener(it)
            } catch (_: Throwable) {
            }
        }
        receivedListener = null
        deadListener = null
    }

    fun unbind(context: Context) {
        synchronized(serviceLock) {
            boundService = null
            try {
                Shizuku.unbindUserService(buildUserServiceArgs(context), connection, true)
            } catch (_: Throwable) {
            }
        }
    }
}
