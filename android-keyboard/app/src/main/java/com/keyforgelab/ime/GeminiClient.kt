package com.keyforgelab.ime

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object GeminiClient {
    private const val PREFS_NAME = "keyforge_ime_prefs"
    private const val KEY_API_TOKEN = "gemini_api_token"
    private val executor = Executors.newSingleThreadExecutor()

    fun saveToken(context: Context, token: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_API_TOKEN, token.trim())
            .apply()
    }

    fun getToken(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_API_TOKEN, "") ?: ""
    }

    fun ask(context: Context, prompt: String, callback: (Result<String>) -> Unit) {
        val token = getToken(context)
        if (token.isBlank()) {
            callback(Result.failure(IllegalStateException("Save your AI API token in KeyForge App first.")))
            return
        }

        executor.execute {
            var conn: HttpURLConnection? = null
            try {
                val endpoint =
                    "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$token"
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 25000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }

                val body = JSONObject().apply {
                    put(
                        "contents",
                        JSONArray().put(
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", prompt))
                            )
                        )
                    )
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                }

                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val rawResponse = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use {
                    it.readText()
                }

                if (status !in 200..299) {
                    callback(Result.failure(RuntimeException("API Error ($status)")))
                    return@execute
                }

                val json = JSONObject(rawResponse)
                val candidates = json.optJSONArray("candidates")
                val text = candidates
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text", "")
                    ?.trim()

                if (text.isNullOrEmpty()) {
                    callback(Result.failure(RuntimeException("Empty AI response")))
                } else {
                    callback(Result.success(text))
                }
            } catch (e: Exception) {
                callback(Result.failure(e))
            } finally {
                conn?.disconnect()
            }
        }
    }
}
