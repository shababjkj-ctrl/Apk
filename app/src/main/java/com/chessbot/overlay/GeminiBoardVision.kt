package com.chessbot.overlay

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object GeminiBoardVision {

    fun recognizeFenFromBitmap(
        boardBitmap: Bitmap,
        apiKey: String,
        playingWhite: Boolean
    ): String? {
        if (apiKey.isBlank()) return null

        val scaled = Bitmap.createScaledBitmap(boardBitmap, 512, 512, true)
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 88, baos)
        if (scaled !== boardBitmap) scaled.recycle()
        val base64Image = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

        val turnChar = if (playingWhite) "w" else "b"
        val bottomLabel = if (playingWhite) "White pieces at bottom (rank 1)" else "Black pieces at bottom (rank 8)"

        val prompt = """
            Analyze this cropped 8x8 chessboard screenshot.
            Orientation: $bottomLabel.
            Side to move now: $turnChar.
            Return ONLY the valid FEN string (for example: rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1).
            Do not include markdown, quotes, or any explanation.
        """.trimIndent()

        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", prompt) })
                        put(JSONObject().apply {
                            put("inline_data", JSONObject().apply {
                                put("mime_type", "image/jpeg")
                                put("data", base64Image)
                            })
                        })
                    })
                })
            })
        }

        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = 12000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }

        return try {
            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            if (conn.responseCode !in 200..299) return null
            val responseText = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(responseText)
            val candidate = json
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text", "")
                ?.trim()
                ?.lineSequence()
                ?.firstOrNull { it.contains("/") }
                ?.trim()
            candidate
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
