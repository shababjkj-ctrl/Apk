package com.ftcglory.pro

import android.os.Build
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object FirebaseRtdbClient {

    fun fetchDemoUrl(): String? {
        return try {
            val base = ConfigVault.resolveFirebaseDbUrl().trimEnd('/')
            if (base.isEmpty()) return null
            val conn = (URL("$base/demo_config/url.json").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val raw = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }.trim()
            conn.disconnect()
            if (raw == "null" || raw.isEmpty()) return null
            val unquoted = raw.removePrefix("\"").removeSuffix("\"")
            if (unquoted.startsWith("http://") || unquoted.startsWith("https://")) unquoted else null
        } catch (_: Exception) {
            null
        }
    }

    fun logDeploymentEvent(appName: String, mode: String, status: String, domain: String) {
        try {
            val base = ConfigVault.resolveFirebaseDbUrl().trimEnd('/')
            if (base.isEmpty()) return
            val conn = (URL("$base/apk_deployments.json").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            val payload = JSONObject()
                .put("app", appName)
                .put("mode", mode)
                .put("status", status)
                .put("domain", domain)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("timestamp", System.currentTimeMillis())
                .toString()

            OutputStreamWriter(conn.outputStream).use { it.write(payload) }
            conn.responseCode
            conn.disconnect()
        } catch (_: Exception) {
            // Non-blocking telemetry/sync
        }
    }
}
