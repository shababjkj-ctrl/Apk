package com.ftc.glory

import android.content.Context
import android.content.res.AssetManager
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object PythonEngineRunner {
    private val executor = Executors.newSingleThreadExecutor()
    private val starting = AtomicBoolean(false)

    @Volatile
    var lastError: String? = null

    @Volatile
    var statusText: String = "Extracting FTC runtime files..."

    fun start(context: Context) {
        if (!starting.compareAndSet(false, true)) {
            return
        }
        val appContext = context.applicationContext
        lastError = null
        statusText = "Extracting FTC templates & assets..."

        executor.execute {
            try {
                val dataDir = appContext.filesDir
                extractRuntimeAssets(appContext.assets, "ftc_runtime", dataDir)

                statusText = "Booting Python 3.11 BR engine..."
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(appContext))
                }

                val py = Python.getInstance()
                val mod = py.getModule("android_entry")
                val res = mod.callAttr("start_server", dataDir.absolutePath, 20000)?.toString() ?: ""

                val pyErr = mod.callAttr("get_last_error")?.toString()
                if (!pyErr.isNullOrBlank()) {
                    lastError = pyErr
                    starting.set(false)
                } else if (res == "error") {
                    lastError = "Python android_entry failed during initialization"
                    starting.set(false)
                } else {
                    statusText = "Waiting for FTC web dashboard (port 20000)..."
                }
            } catch (t: Throwable) {
                lastError = t.stackTraceToString()
                starting.set(false)
            }
        }
    }

    fun resetAndRetry(context: Context) {
        lastError = null
        starting.set(false)
        start(context)
    }

    fun pollPythonError(): String? {
        if (!lastError.isNullOrBlank()) {
            return lastError
        }
        return try {
            if (Python.isStarted()) {
                val err = Python.getInstance()
                    .getModule("android_entry")
                    .callAttr("get_last_error")
                    ?.toString()
                if (!err.isNullOrBlank()) {
                    lastError = err
                    return err
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractRuntimeAssets(assets: AssetManager, assetPath: String, targetDir: File) {
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val children = assets.list(assetPath) ?: return
        if (children.isEmpty()) {
            // Single file inside assetPath
            val outFile = targetDir
            val parent = outFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            // Preserve existing user database users.json if already populated
            if (outFile.name == "users.json" && outFile.exists() && outFile.length() > 10) {
                return
            }
            assets.open(assetPath).use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            return
        }

        for (child in children) {
            val childAssetPath = "$assetPath/$child"
            val grandChildren = assets.list(childAssetPath)
            val targetChild = File(targetDir, child)
            if (grandChildren != null && grandChildren.isNotEmpty()) {
                extractRuntimeAssets(assets, childAssetPath, targetChild)
            } else {
                if (child == "users.json" && targetChild.exists() && targetChild.length() > 10) {
                    continue
                }
                assets.open(childAssetPath).use { input ->
                    FileOutputStream(targetChild).use { output ->
                        input.copyTo(output)
                    }
                }
            }
        }
    }
}
