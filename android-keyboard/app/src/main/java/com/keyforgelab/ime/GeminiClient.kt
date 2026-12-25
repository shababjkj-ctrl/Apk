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
    private val executor = Executors.newSingleThreadExecutor()

    fun saveToken(context: Context, token: String) = ImePrefs.setToken(context, token)
    fun getToken(context: Context): String = ImePrefs.getToken(context)

    fun ask(context: Context, prompt: String, callback: (Result<String>) -> Unit) {
        val token = ImePrefs.getToken(context)
        if (token.isBlank()) {
            callback(Result.failure(IllegalStateException("Save your Gemini API Token in KeyForge App first.")))
            return
        }
        val model = ImePrefs.getAiModel(context)

        executor.execute {
            var conn: HttpURLConnection? = null
            try {
                val endpoint =
                    "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$token"
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 28000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }

                val body = JSONObject().apply {
                    put(
                        "contents",
                        JSONArray().put(
                            JSONObject().put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put(
                                        "text",
                                        "You are an inline smart keyboard assistant. Reply concisely and clearly in Bengali or English matching the prompt:\n$prompt"
                                    )
                                )
                            )
                        )
                    )
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                }

                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val rawResponse = if (stream != null) {
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                } else {
                    ""
                }

                if (status !in 200..299) {
                    val errMsg = try {
                        JSONObject(rawResponse).optJSONObject("error")?.optString("message")
                    } catch (_: Exception) {
                        null
                    }
                    callback(Result.failure(RuntimeException(errMsg ?: "API Error ($status)")))
                    return@execute
                }

                val json = JSONObject(rawResponse)
                val text = json.optJSONArray("candidates")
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
