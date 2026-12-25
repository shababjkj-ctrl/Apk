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

enum class AiProvider(
    val id: String,
    val label: String,
    val defaultUrl: String,
    val defaultModel: String,
    val tokenHint: String
) {
    GEMINI(
        id = "gemini",
        label = "Gemini",
        defaultUrl = "https://generativelanguage.googleapis.com/v1beta/models",
        defaultModel = "gemini-3.5-flash-lite",
        tokenHint = "AIza..."
    ),
    OPENAI(
        id = "openai",
        label = "OpenAI",
        defaultUrl = "https://api.openai.com/v1/chat/completions",
        defaultModel = "gpt-4o-mini",
        tokenHint = "sk-..."
    ),
    OPENROUTER(
        id = "openrouter",
        label = "OpenRouter",
        defaultUrl = "https://openrouter.ai/api/v1/chat/completions",
        defaultModel = "meta-llama/llama-3.3-70b-instruct:free",
        tokenHint = "sk-or-..."
    ),
    GROQ(
        id = "groq",
        label = "Groq",
        defaultUrl = "https://api.groq.com/openai/v1/chat/completions",
        defaultModel = "llama-3.3-70b-versatile",
        tokenHint = "gsk_..."
    ),
    XAI(
        id = "xai",
        label = "Grok (xAI)",
        defaultUrl = "https://api.x.ai/v1/chat/completions",
        defaultModel = "grok-4-fast-non-reasoning",
        tokenHint = "xai-..."
    ),
    DEEPSEEK(
        id = "deepseek",
        label = "DeepSeek",
        defaultUrl = "https://api.deepseek.com/v1/chat/completions",
        defaultModel = "deepseek-chat",
        tokenHint = "sk-..."
    ),
    CLAUDE(
        id = "claude",
        label = "Claude",
        defaultUrl = "https://api.anthropic.com/v1/messages",
        defaultModel = "claude-3-5-haiku-latest",
        tokenHint = "sk-ant-..."
    ),
    CUSTOM(
        id = "custom",
        label = "Custom",
        defaultUrl = "https://api.mistral.ai/v1/chat/completions",
        defaultModel = "mistral-small-latest",
        tokenHint = "Any Bearer token..."
    );

    companion object {
        fun byId(id: String): AiProvider = values().firstOrNull { it.id.equals(id, ignoreCase = true) } ?: GEMINI

        fun detectFromToken(token: String, current: AiProvider): AiProvider? {
            val t = token.trim()
            return when {
                t.startsWith("AIza") -> GEMINI
                t.startsWith("sk-or-") -> OPENROUTER
                t.startsWith("gsk_") -> GROQ
                t.startsWith("xai-") -> XAI
                t.startsWith("sk-ant-") -> CLAUDE
                t.startsWith("sk-") && current != DEEPSEEK && current != CUSTOM -> OPENAI
                else -> null
            }
        }
    }
}

object AiClient {
    private val executor = Executors.newSingleThreadExecutor()

    private const val SYSTEM_PROMPT =
        "You are an inline smart keyboard assistant. Reply concisely and clearly in Bengali or English matching the user's prompt."

    fun ask(context: Context, prompt: String, callback: (Result<String>) -> Unit) {
        val token = ImePrefs.getToken(context).trim()
        if (token.isBlank()) {
            callback(Result.failure(IllegalStateException("আগে KeyForge অ্যাপে যেকোনো AI টোকেন সেভ করুন।")))
            return
        }

        val provider = AiProvider.byId(ImePrefs.getAiProvider(context))
        val rawModel = ImePrefs.getAiModel(context).trim().ifEmpty { provider.defaultModel }
        val model = if (provider == AiProvider.GEMINI) {
            val cleaned = rawModel.removePrefix("models/").trim()
            if (cleaned.isEmpty() || cleaned == "gemini-2.5-flash") "gemini-3.5-flash-lite" else cleaned
        } else {
            rawModel
        }
        val customUrl = ImePrefs.getAiBaseUrl(context).trim().ifEmpty { provider.defaultUrl }

        executor.execute {
            var conn: HttpURLConnection? = null
            try {
                val (endpoint, body, authMode) = buildRequest(provider, customUrl, model, token, prompt)
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 30000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    when (authMode) {
                        "bearer" -> {
                            setRequestProperty("Authorization", "Bearer $token")
                            if (provider == AiProvider.OPENROUTER) {
                                setRequestProperty("HTTP-Referer", "https://keyforgelab.app")
                                setRequestProperty("X-Title", "KeyForge Smart Keyboard")
                            }
                        }
                        "anthropic" -> {
                            setRequestProperty("x-api-key", token)
                            setRequestProperty("anthropic-version", "2023-06-01")
                        }
                    }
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
                    val errMsg = parseErrorMessage(rawResponse, status, provider)
                    callback(Result.failure(RuntimeException(errMsg)))
                    return@execute
                }

                val text = parseSuccessText(provider, rawResponse)
                if (text.isNullOrEmpty()) {
                    callback(Result.failure(RuntimeException("${provider.label}: খালি উত্তর পাওয়া গেছে।")))
                } else {
                    callback(Result.success(text))
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Network error"
                callback(Result.failure(RuntimeException("${provider.label} error: $msg")))
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun buildRequest(
        provider: AiProvider,
        customUrl: String,
        model: String,
        token: String,
        prompt: String
    ): Triple<String, JSONObject, String> {
        return when (provider) {
            AiProvider.GEMINI -> {
                val base = customUrl.trimEnd('/')
                val endpoint = if (base.contains(":generateContent")) {
                    if (base.contains("key=")) base else "$base?key=$token"
                } else {
                    "$base/$model:generateContent?key=$token"
                }
                val body = JSONObject().apply {
                    put(
                        "contents",
                        JSONArray().put(
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", "$SYSTEM_PROMPT\n\n$prompt"))
                            )
                        )
                    )
                }
                Triple(endpoint, body, "query")
            }

            AiProvider.CLAUDE -> {
                val endpoint = customUrl.trimEnd('/').ifEmpty { AiProvider.CLAUDE.defaultUrl }
                val body = JSONObject().apply {
                    put("model", model)
                    put("max_tokens", 512)
                    put("system", SYSTEM_PROMPT)
                    put(
                        "messages",
                        JSONArray().put(
                            JSONObject().put("role", "user").put("content", prompt)
                        )
                    )
                }
                Triple(endpoint, body, "anthropic")
            }

            AiProvider.OPENAI, AiProvider.OPENROUTER, AiProvider.GROQ, AiProvider.XAI, AiProvider.DEEPSEEK, AiProvider.CUSTOM -> {
                val endpoint = normalizeChatUrl(customUrl, provider.defaultUrl)
                val messages = JSONArray()
                    .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                    .put(JSONObject().put("role", "user").put("content", prompt))
                val body = JSONObject().apply {
                    put("model", model)
                    put("messages", messages)
                    put("temperature", 0.6)
                }
                Triple(endpoint, body, "bearer")
            }
        }
    }

    private fun normalizeChatUrl(raw: String, fallback: String): String {
        val cleaned = raw.trim().trimEnd('/').ifEmpty { return fallback }
        return when {
            cleaned.endsWith("/chat/completions") || cleaned.endsWith("/completions") -> cleaned
            cleaned.endsWith("/v1") || cleaned.endsWith("/openai/v1") -> "$cleaned/chat/completions"
            else -> cleaned
        }
    }

    private fun parseSuccessText(provider: AiProvider, rawResponse: String): String? {
        val json = JSONObject(rawResponse)
        return when (provider) {
            AiProvider.GEMINI -> json.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text", "")
                ?.trim()

            AiProvider.CLAUDE -> {
                val arr = json.optJSONArray("content") ?: return null
                val out = StringBuilder()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    if (item.optString("type") == "text") {
                        out.append(item.optString("text", ""))
                    }
                }
                out.toString().trim()
            }

            else -> {
                val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: return null
                val msgContent = choice.optJSONObject("message")?.optString("content", "")
                if (!msgContent.isNullOrBlank()) return msgContent.trim()
                choice.optString("text", "").trim()
            }
        }
    }

    private fun parseErrorMessage(rawResponse: String, status: Int, provider: AiProvider): String {
        val parsed = try {
            val json = JSONObject(rawResponse)
            json.optJSONObject("error")?.optString("message")
                ?: json.optString("message").takeIf { it.isNotBlank() }
                ?: json.optString("error").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
        val hint = when (status) {
            401, 403 -> "টোকেন ভুল বা এক্সপায়ারড"
            404 -> "মডেল বা URL পাওয়া যায়নি"
            429 -> "রেট লিমিট বা কোটা শেষ"
            else -> "API Error ($status)"
        }
        return "${provider.label}: ${parsed ?: hint}"
    }
}
