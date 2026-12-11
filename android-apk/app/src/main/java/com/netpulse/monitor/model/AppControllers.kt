package com.netpulse.monitor.model

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.CookieManager
import androidx.core.content.FileProvider
import com.netpulse.monitor.BuildConfig
import com.netpulse.monitor.storage.LogStorage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.TreeSet

data class AiChatMsg(
    val id: Long,
    val role: String,
    val text: String
)

data class AiChatUiState(
    val messages: List<AiChatMsg> = emptyList(),
    val isSending: Boolean = false,
    val streamingMsgId: Long? = null,
    val errorText: String? = null,
    val needsGoogleSignIn: Boolean = false,
    val silentAuthRefreshRequested: Boolean = false,
    val pendingPrompt: String? = null,
    val serverUrl: String = BuildConfig.STUDIO_API_BASE
)

object AiChatController {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        _state.value = _state.value.copy(
            isSending = false,
            streamingMsgId = null,
            silentAuthRefreshRequested = false,
            errorText = throwable.message ?: "AI request failed"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val _state = MutableStateFlow(AiChatUiState())
    val state = _state.asStateFlow()

    @Volatile private var initialized = false
    private var activeJob: Job? = null
    private val priorityRegex = Regex("register|login|guest|oauth|token|major|ver\\.php|account|brief|check|auth", RegexOption.IGNORE_CASE)
    private val technicalPromptRegex = Regex(
        "https?\\.json|tcp|udp|proto|decode|python|script|code|file|json|key|aes|tea|crc|guest|login|register|major|packet|hex|analyze|analysis|bot|maker|tool|client|working|full|complete|fix|brief|oauth|token|ফাইল|কোড|পাইথন|ডিকোড|প্যাকেট|বিশ্লেষণ|বানাও|বানাতে|বানা|বানিয়ে|বানিয়|তৈরি|জেনারেট|ফিক্স|কাজ|হেক্স|স্ক্রিপ্ট|বট|মেকার|টুল|অ্যাকাউন্ট|লগইন|রেজিস্টার|গেস্ট|ওয়ার্কিং|ওয়ার্কিং|ফুল|বড়|বড়|মুভমেন্ট",
        RegexOption.IGNORE_CASE
    )

    fun ensureInitialized(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.flush()
        }
        val prefs = appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val savedUrl = prefs.getString("ai_server_url", null)?.ifBlank { null }
            ?: BuildConfig.STUDIO_API_BASE
        _state.value = _state.value.copy(serverUrl = savedUrl)
        initialized = true
        scope.launch {
            val loaded = loadHistoryFromDisk(appCtx)
            if (loaded.isNotEmpty() && _state.value.messages.isEmpty()) {
                _state.value = _state.value.copy(messages = loaded)
            }
        }
    }

    fun updateServerUrl(context: Context, url: String) {
        val clean = url.trim()
        context.applicationContext
            .getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("ai_server_url", clean)
            .apply()
        _state.value = _state.value.copy(serverUrl = clean)
    }

    fun clearAuthError() {
        _state.value = _state.value.copy(
            errorText = null,
            needsGoogleSignIn = false,
            silentAuthRefreshRequested = false
        )
    }

    fun onSilentRefreshSucceeded(context: Context, logStorage: LogStorage) {
        val pending = _state.value.pendingPrompt
        _state.value = _state.value.copy(
            silentAuthRefreshRequested = false,
            isSending = false,
            errorText = null,
            needsGoogleSignIn = false,
            pendingPrompt = null
        )
        if (!pending.isNullOrBlank()) {
            sendPromptInternal(context, logStorage, pending, appendUserMessage = false, allowSilentWebViewRefresh = false)
        }
    }

    fun onSilentRefreshFailed() {
        val pending = _state.value.pendingPrompt
        _state.value = _state.value.copy(
            silentAuthRefreshRequested = false,
            isSending = false,
            streamingMsgId = null,
            needsGoogleSignIn = true,
            pendingPrompt = pending,
            errorText = "Dev Preview URL-এ সেশন মেয়াদ শেষ বা লগইন প্রয়োজন। নিচে 'Google Sign-In করুন' ট্যাপ করুন।"
        )
    }

    fun retryPendingPromptIfAny(context: Context, logStorage: LogStorage) {
        val pending = _state.value.pendingPrompt
        if (!pending.isNullOrBlank() && !_state.value.isSending) {
            _state.value = _state.value.copy(pendingPrompt = null, silentAuthRefreshRequested = false)
            sendPromptInternal(context, logStorage, pending, appendUserMessage = false, allowSilentWebViewRefresh = false)
        }
    }

    fun clearHistory(context: Context) {
        activeJob?.cancel()
        _state.value = _state.value.copy(
            messages = emptyList(),
            isSending = false,
            streamingMsgId = null,
            errorText = null,
            needsGoogleSignIn = false,
            silentAuthRefreshRequested = false,
            pendingPrompt = null
        )
        val appCtx = context.applicationContext
        scope.launch {
            runCatching { File(appCtx.filesDir, "ai_chat_history.json").delete() }
        }
    }

    fun sendPrompt(context: Context, logStorage: LogStorage, rawText: String) {
        sendPromptInternal(context, logStorage, rawText, appendUserMessage = true, allowSilentWebViewRefresh = true)
    }

    private fun sendPromptInternal(
        context: Context,
        logStorage: LogStorage,
        rawText: String,
        appendUserMessage: Boolean,
        allowSilentWebViewRefresh: Boolean
    ) {
        ensureInitialized(context)
        val clean = rawText.trim()
        if (clean.isEmpty() || _state.value.isSending) return

        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        val updatedHistory = if (appendUserMessage) {
            (_state.value.messages + AiChatMsg(now, "user", clean)).takeLast(40)
        } else {
            val cur = _state.value.messages
            if (cur.lastOrNull()?.role == "user" && cur.lastOrNull()?.text == clean) {
                cur.takeLast(40)
            } else {
                (cur + AiChatMsg(now, "user", clean)).takeLast(40)
            }
        }
        val replyId = now + 1L

        _state.value = _state.value.copy(
            messages = updatedHistory,
            isSending = true,
            streamingMsgId = null,
            errorText = null,
            needsGoogleSignIn = false,
            silentAuthRefreshRequested = false
        )

        activeJob = scope.launch {
            saveHistoryToDisk(appCtx, updatedHistory)
            val isSimple = updatedHistory.size <= 2 && clean.length <= 40 && !technicalPromptRegex.containsMatchIn(clean)
            val customFiles = if (isSimple) {
                buildQuickCountPayload(logStorage)
            } else {
                buildLocalCapturePayload(logStorage)
            }

            var addedBubble = false
            var lastUiPushMs = 0L
            suspend fun runStreamAttempt(): Result<String> {
                addedBubble = false
                lastUiPushMs = 0L
                return runCatching {
                    postAiChatStream(
                        baseUrl = _state.value.serverUrl,
                        history = updatedHistory,
                        customFiles = customFiles,
                        onChunk = { accumulated ->
                            val tNow = System.currentTimeMillis()
                            if (!addedBubble) {
                                addedBubble = true
                                lastUiPushMs = tNow
                                val withReply = (_state.value.messages + AiChatMsg(replyId, "model", accumulated)).takeLast(40)
                                _state.value = _state.value.copy(
                                    messages = withReply,
                                    streamingMsgId = replyId
                                )
                            } else if (tNow - lastUiPushMs >= 75L) {
                                lastUiPushMs = tNow
                                val updated = _state.value.messages.map { m ->
                                    if (m.id == replyId) m.copy(text = accumulated) else m
                                }
                                _state.value = _state.value.copy(messages = updated)
                            }
                        }
                    )
                }
            }

            var result = runStreamAttempt()
            val firstErrMsg = result.exceptionOrNull()?.message.orEmpty()
            if (result.isFailure && !addedBubble && (firstErrMsg.contains("503") || firstErrMsg.contains("চাপ") || firstErrMsg.contains("দেরি") || firstErrMsg.contains("timed out", ignoreCase = true))) {
                delay(3500L)
                result = runStreamAttempt()
            }

            result.onSuccess { fullReply ->
                val finalMessages = if (!addedBubble && fullReply.isNotEmpty()) {
                    (_state.value.messages + AiChatMsg(replyId, "model", fullReply)).takeLast(40)
                } else {
                    _state.value.messages.map { m ->
                        if (m.id == replyId && fullReply.isNotEmpty()) m.copy(text = fullReply) else m
                    }
                }
                _state.value = _state.value.copy(
                    messages = finalMessages,
                    isSending = false,
                    streamingMsgId = null,
                    silentAuthRefreshRequested = false,
                    pendingPrompt = null
                )
                saveHistoryToDisk(appCtx, finalMessages)
            }.onFailure { err ->
                val msg = err.message ?: "Unable to contact AI analyst"
                val isAuth = msg.contains("লগইন") || msg.contains("সেশন") || msg.contains("AUTH")
                if (isAuth && allowSilentWebViewRefresh && hasStoredAuthCookies(_state.value.serverUrl)) {
                    _state.value = _state.value.copy(
                        isSending = true,
                        streamingMsgId = null,
                        errorText = null,
                        needsGoogleSignIn = false,
                        silentAuthRefreshRequested = true,
                        pendingPrompt = clean
                    )
                } else {
                    _state.value = _state.value.copy(
                        isSending = false,
                        streamingMsgId = null,
                        silentAuthRefreshRequested = false,
                        errorText = msg,
                        pendingPrompt = if (isAuth) clean else _state.value.pendingPrompt,
                        needsGoogleSignIn = isAuth
                    )
                }
            }
        }
    }

    private fun loadHistoryFromDisk(context: Context): List<AiChatMsg> {
        return runCatching {
            val f = File(context.filesDir, "ai_chat_history.json")
            if (!f.exists()) return emptyList()
            val arr = JSONArray(f.readText())
            val out = ArrayList<AiChatMsg>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val role = obj.optString("role", "")
                val text = obj.optString("text", "")
                val id = obj.optLong("id", System.currentTimeMillis() + i)
                if ((role == "user" || role == "model") && text.isNotBlank()) {
                    out.add(AiChatMsg(id, role, text))
                }
            }
            out.takeLast(40)
        }.getOrDefault(emptyList())
    }

    private fun saveHistoryToDisk(context: Context, list: List<AiChatMsg>) {
        runCatching {
            val arr = JSONArray()
            for (m in list.takeLast(40)) {
                arr.put(
                    JSONObject().apply {
                        put("id", m.id)
                        put("role", m.role)
                        put("text", m.text)
                    }
                )
            }
            val tmp = File(context.filesDir, "ai_chat_history.json.tmp")
            val target = File(context.filesDir, "ai_chat_history.json")
            tmp.writeText(arr.toString())
            if (target.exists()) target.delete()
            tmp.renameTo(target)
        }
    }

    private fun buildQuickCountPayload(logStorage: LogStorage): JSONArray {
        val arr = JSONArray()
        for (name in LogStorage.ALL_FILES) {
            val snap = runCatching { logStorage.readSnapshot(name) }.getOrDefault(emptyList())
            val stub = JSONArray()
            for (i in 0 until snap.size) {
                stub.put(JSONObject().put("seq", i + 1))
            }
            arr.put(
                JSONObject().apply {
                    put("name", name)
                    put("content", stub.toString())
                }
            )
        }
        return arr
    }

    private fun compactEntryForAi(obj: JSONObject, maxHexChars: Int = 768, maxTextChars: Int = 1400): JSONObject {
        val copy = runCatching { JSONObject(obj.toString()) }.getOrElse { return JSONObject() }
        val reqObj = copy.optJSONObject("request")
        val respObj = copy.optJSONObject("response")
        val reqPath = reqObj?.optString("path_only", "").orEmpty()
        val isKeyEndpoint = priorityRegex.containsMatchIn(reqPath)
        val reqDecoded = reqObj != null && (reqObj.has("plain_text") || reqObj.has("protobuf_tree"))
        val respDecoded = respObj != null && (respObj.has("plain_text") || respObj.has("protobuf_tree"))
        val topDecoded = copy.has("plain_text") || copy.has("protobuf_tree")
        val hexCapTop = if (topDecoded) 512 else if (isKeyEndpoint) maxOf(maxHexChars, 1536) else maxHexChars
        val hexCapReq = if (isKeyEndpoint) maxOf(maxHexChars, 1536) else if (reqDecoded) 512 else maxHexChars
        val hexCapResp = if (isKeyEndpoint) maxOf(maxHexChars, 1536) else if (respDecoded) 512 else maxHexChars
        val txtCap = if (isKeyEndpoint) maxOf(maxTextChars, 2200) else maxTextChars

        fun trimStr(target: JSONObject?, key: String, cap: Int) {
            if (target == null || !target.has(key)) return
            val v = target.optString(key, "")
            if (v.length > cap) {
                target.put(key, v.substring(0, cap) + "...(truncated)")
            }
        }
        trimStr(copy, "packet_hex", hexCapTop)
        trimStr(copy, "plain_hex", hexCapTop)
        trimStr(copy, "plain_text", txtCap)
        trimStr(reqObj, "body_hex", hexCapReq)
        trimStr(reqObj, "plain_hex", hexCapReq)
        trimStr(reqObj, "plain_text", txtCap)
        trimStr(respObj, "body_hex", hexCapResp)
        trimStr(respObj, "plain_hex", hexCapResp)
        trimStr(respObj, "plain_text", txtCap)
        return copy
    }

    private fun entrySignatureKey(fileName: String, obj: JSONObject): String {
        return when (fileName) {
            LogStorage.HTTP_FILE -> {
                val req = obj.optJSONObject("request")
                val resp = obj.optJSONObject("response")
                "${req?.optString("method")}:${req?.optString("host")}:${req?.optString("path_only")}:${resp?.optInt("status")}"
            }
            LogStorage.TCP_FILE -> "${obj.optString("channel")}:${obj.optString("direction")}:${obj.optString("type")}:${obj.optString("decode")}"
            LogStorage.UDP_FILE, LogStorage.UDP_DECODED_FILE -> "${obj.optString("direction")}:${obj.optString("cmd_name", obj.optString("cmd", "raw"))}:${obj.optInt("length", 0) / 32}"
            else -> obj.optString("source", obj.optString("server", ""))
        }
    }

    fun buildLocalCapturePayload(logStorage: LogStorage): JSONArray {
        val arr = JSONArray()
        for (name in LogStorage.ALL_FILES) {
            val snapshot = runCatching { logStorage.readSnapshot(name) }.getOrDefault(emptyList())
            val isHttp = name == LogStorage.HTTP_FILE
            val hexCap = if (isHttp) 1536 else 640
            val txtCap = if (isHttp) 2000 else 1000
            val trimmedJson = runCatching {
                val total = snapshot.size
                val subset = JSONArray()
                if (total <= 24) {
                    for (i in 0 until total) {
                        subset.put(compactEntryForAi(snapshot[i], hexCap, txtCap))
                    }
                } else {
                    val chosenIndices = TreeSet<Int>()
                    val seenPrioritySigs = HashSet<String>()
                    if (isHttp) {
                        // First pick one representative per unique priority endpoint (preferring 200 OK or decoded entries)
                        for (i in 0 until total) {
                            if (seenPrioritySigs.size >= 14) break
                            val p = snapshot[i].optJSONObject("request")?.optString("path_only", "").orEmpty()
                            if (priorityRegex.containsMatchIn(p)) {
                                val sig = entrySignatureKey(name, snapshot[i])
                                if (seenPrioritySigs.add(sig)) {
                                    chosenIndices.add(i)
                                }
                            }
                        }
                    }
                    for (i in 0 until minOf(3, total)) chosenIndices.add(i)
                    val seenSigs = HashSet<String>(seenPrioritySigs)
                    for (i in 0 until total) {
                        if (chosenIndices.size >= 24) break
                        val sig = entrySignatureKey(name, snapshot[i])
                        if (seenSigs.add(sig)) {
                            chosenIndices.add(i)
                        }
                    }
                    for (i in maxOf(0, total - 4) until total) chosenIndices.add(i)
                    for (idx in chosenIndices) {
                        subset.put(compactEntryForAi(snapshot[idx], hexCap, txtCap))
                    }
                }
                subset.toString()
            }.getOrDefault("[]")
            arr.put(
                JSONObject().apply {
                    put("name", name)
                    put("content", trimmedJson)
                }
            )
        }
        return arr
    }

    private fun syncResponseCookies(targetUrl: String, conn: HttpURLConnection) {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        var anySet = false
        for ((k, values) in conn.headerFields) {
            if (k != null && k.equals("Set-Cookie", ignoreCase = true)) {
                for (cookieLine in values) {
                    if (!cookieLine.isNullOrBlank()) {
                        runCatching {
                            cm.setCookie(targetUrl, cookieLine)
                            anySet = true
                        }
                    }
                }
            }
        }
        if (anySet) {
            runCatching { cm.flush() }
        }
    }

    private fun hasStoredAuthCookies(baseUrl: String): Boolean {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return false
        runCatching { cm.setAcceptCookie(true) }
        val clean = baseUrl.trim().trimEnd('/')
        val baseCookie = if (clean.isNotEmpty()) runCatching { cm.getCookie(clean) }.getOrNull() else null
        val googleCookie = runCatching { cm.getCookie("https://accounts.google.com") }.getOrNull()
        return !baseCookie.isNullOrBlank() || !googleCookie.isNullOrBlank()
    }

    private fun trySilentHttpCookieRefresh(baseUrl: String): Boolean {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return false
        runCatching {
            cm.setAcceptCookie(true)
            cm.flush()
        }
        var currentUrl = "${baseUrl.trimEnd('/')}/api/ai/files-summary"
        repeat(8) {
            val cookieHeader = runCatching { cm.getCookie(currentUrl) }.getOrNull()
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", "application/json, text/html;q=0.9,*/*;q=0.8")
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                if (!cookieHeader.isNullOrBlank()) {
                    setRequestProperty("Cookie", cookieHeader)
                }
            }
            try {
                val status = conn.responseCode
                syncResponseCookies(currentUrl, conn)
                if (status in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return false
                    if (loc.contains("ServiceLogin", ignoreCase = true) || loc.contains("/signin/", ignoreCase = true)) {
                        return false
                    }
                    currentUrl = URL(URL(currentUrl), loc).toString()
                } else if (status in 200..299) {
                    val body = conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                    if (body.contains("\"files\"")) {
                        runCatching { cm.flush() }
                        return true
                    }
                    return false
                } else {
                    return false
                }
            } catch (_: Exception) {
                return false
            } finally {
                runCatching { conn.disconnect() }
            }
        }
        return false
    }

    private fun sendChatAttempt(
        baseUrl: String,
        payload: String
    ): Pair<Boolean, String> {
        val url = URL("$baseUrl/api/ai/chat")
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        runCatching { cm?.setAcceptCookie(true); cm?.flush() }
        val cookieHeader = runCatching { cm?.getCookie(baseUrl) }.getOrNull()
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 120000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Origin", baseUrl)
            setRequestProperty("Referer", "$baseUrl/")
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            )
            if (!cookieHeader.isNullOrBlank()) {
                setRequestProperty("Cookie", cookieHeader)
            }
        }
        try {
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            syncResponseCookies(baseUrl, conn)
            val status = conn.responseCode
            val location = conn.getHeaderField("Location") ?: ""
            val contentType = (conn.contentType ?: "").lowercase()
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            if (status in 300..399 || location.contains("__cookie_check") || contentType.contains("text/html")) {
                return false to "AUTH_GATE"
            }
            val respJson = runCatching { JSONObject(respText) }.getOrNull()
                ?: return false to "NON_JSON_HTTP_$status"
            if (status !in 200..299) {
                val errMsg = respJson.optString("error").ifBlank { "HTTP $status from AI server" }
                throw IllegalStateException(errMsg)
            }
            val reply = respJson.optString("reply").trim()
            if (reply.isEmpty()) {
                throw IllegalStateException("AI server returned an empty response.")
            }
            return true to reply
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun sendStreamAttempt(
        baseUrl: String,
        payload: String,
        onChunk: (String) -> Unit
    ): Pair<Boolean, String> {
        val url = URL("$baseUrl/api/ai/chat/stream")
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        runCatching { cm?.setAcceptCookie(true); cm?.flush() }
        val cookieHeader = runCatching { cm?.getCookie(baseUrl) }.getOrNull()
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 120000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/x-ndjson, application/json")
            setRequestProperty("Origin", baseUrl)
            setRequestProperty("Referer", "$baseUrl/")
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            )
            if (!cookieHeader.isNullOrBlank()) {
                setRequestProperty("Cookie", cookieHeader)
            }
        }
        try {
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            syncResponseCookies(baseUrl, conn)
            val status = conn.responseCode
            val location = conn.getHeaderField("Location") ?: ""
            val contentType = (conn.contentType ?: "").lowercase()

            if (status in 300..399 || location.contains("__cookie_check") || contentType.contains("text/html")) {
                return false to "AUTH_GATE"
            }
            if (status == 404) {
                return sendChatAttempt(baseUrl, payload).also { (ok, res) ->
                    if (ok && res.isNotEmpty()) onChunk(res)
                }
            }
            if (status !in 200..299) {
                val errText = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                val errMsg = runCatching { JSONObject(errText).optString("error") }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "HTTP $status from AI server"
                throw IllegalStateException(errMsg)
            }

            val acc = StringBuilder()
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    val evt = runCatching { JSONObject(trimmed) }.getOrNull() ?: continue
                    when (evt.optString("type")) {
                        "chunk" -> {
                            val t = evt.optString("text", "")
                            if (t.isNotEmpty()) {
                                acc.append(t)
                                onChunk(acc.toString())
                            }
                        }
                        "error" -> {
                            val msg = evt.optString("error").ifBlank { "AI stream error" }
                            throw IllegalStateException(msg)
                        }
                    }
                }
            }
            val full = acc.toString().trim()
            if (full.isEmpty()) {
                throw IllegalStateException("AI server returned an empty response.")
            }
            return true to full
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun postAiChatStream(
        baseUrl: String,
        history: List<AiChatMsg>,
        customFiles: JSONArray,
        onChunk: (String) -> Unit
    ): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isEmpty()) {
            throw IllegalStateException("AI server URL সেট করা নেই। উপরে 'URL' বাটনে সার্ভারের লিংক দিন।")
        }
        val msgArr = JSONArray()
        for (m in history.takeLast(14)) {
            msgArr.put(
                JSONObject().apply {
                    put("role", m.role)
                    put("text", m.text.take(12000))
                }
            )
        }
        val payload = JSONObject().apply {
            put("messages", msgArr)
            put("customFiles", customFiles)
        }.toString()

        val candidates = ArrayList<String>(2)
        candidates.add(cleanBase)
        if (cleanBase.contains("https://ais-dev-")) {
            candidates.add(cleanBase.replace("https://ais-dev-", "https://ais-pre-"))
        }

        var lastReason = ""
        for (candidate in candidates) {
            val (ok, result) = sendStreamAttempt(candidate, payload, onChunk)
            if (ok) return result
            if (result == "AUTH_GATE" && trySilentHttpCookieRefresh(candidate)) {
                val (okRetry, resultRetry) = sendStreamAttempt(candidate, payload, onChunk)
                if (okRetry) return resultRetry
                lastReason = resultRetry
            } else {
                lastReason = result
            }
        }

        if (lastReason == "AUTH_GATE") {
            throw IllegalStateException(
                "Dev Preview URL-এ সেশন মেয়াদ শেষ বা লগইন প্রয়োজন। উপরে 'Sign In' ট্যাপ করে গুগল লগইন করুন।"
            )
        }
        throw IllegalStateException("AI সার্ভার থেকে রেসপন্স আসেনি ($lastReason)।")
    }
}

data class AppUpdateUiState(
    val githubRepo: String = BuildConfig.GITHUB_REPO,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val progressPct: Int = 0,
    val updateAvailable: Boolean = false,
    val remoteVersionCode: Int = BuildConfig.VERSION_CODE,
    val remoteVersionName: String = BuildConfig.VERSION_NAME,
    val remoteAssetId: Long = 0L,
    val apkDownloadUrl: String? = null,
    val statusText: String = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
    val errorText: String? = null
)

object AppUpdateController {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        _state.value = _state.value.copy(
            checking = false,
            downloading = false,
            errorText = throwable.message ?: "Update check failed"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val _state = MutableStateFlow(AppUpdateUiState())
    val state = _state.asStateFlow()

    @Volatile private var autoCheckedOnce = false

    fun normalizeRepoInput(raw: String): String {
        var s = raw.trim().removeSuffix("/")
        if (s.startsWith("https://github.com/")) {
            s = s.removePrefix("https://github.com/")
        } else if (s.startsWith("http://github.com/")) {
            s = s.removePrefix("http://github.com/")
        }
        s = s.removeSuffix(".git")
        val parts = s.split("/").filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[0]}/${parts[1]}" else s
    }

    fun ensureInitializedAndAutoCheck(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val savedRepo = prefs.getString("github_repo", null)?.ifBlank { null }
            ?: BuildConfig.GITHUB_REPO.ifBlank { "" }
        if (savedRepo != _state.value.githubRepo) {
            _state.value = _state.value.copy(githubRepo = savedRepo)
        }
        if (!autoCheckedOnce && savedRepo.contains("/")) {
            autoCheckedOnce = true
            checkForUpdate(appCtx, manual = false)
        }
    }

    fun saveGithubRepo(context: Context, repoInput: String) {
        val normalized = normalizeRepoInput(repoInput)
        context.applicationContext
            .getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("github_repo", normalized)
            .apply()
        _state.value = _state.value.copy(
            githubRepo = normalized,
            errorText = null
        )
    }

    fun checkForUpdate(context: Context, manual: Boolean = true) {
        val appCtx = context.applicationContext
        val repo = normalizeRepoInput(_state.value.githubRepo)
        if (!repo.contains("/")) {
            if (manual) {
                _state.value = _state.value.copy(
                    errorText = "আগে GitHub repo দিন (যেমন: username/ftc-capture)"
                )
            }
            return
        }
        if (_state.value.checking || _state.value.downloading) return

        _state.value = _state.value.copy(
            checking = true,
            errorText = null,
            statusText = "আপডেট চেক হচ্ছে..."
        )

        scope.launch {
            val res = runCatching {
                val releaseJson = fetchGithubRelease(repo)
                    ?: throw IllegalStateException("GitHub Release পাওয়া যায়নি। প্রথমে GitHub Actions দিয়ে একবার বিল্ড চালান।")

                val assets = releaseJson.optJSONArray("assets") ?: JSONArray()
                var apkUrl: String? = null
                var apkAssetId = 0L
                var apkUpdatedAt = ""
                var verJsonUrl: String? = null

                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "").ifBlank { null }
                        apkAssetId = a.optLong("id", 0L)
                        apkUpdatedAt = a.optString("updated_at", "")
                    } else if (name.equals("version.json", ignoreCase = true)) {
                        verJsonUrl = a.optString("browser_download_url", "").ifBlank { null }
                    }
                }

                var remoteCode = 0
                var remoteName = releaseJson.optString("name", "").ifBlank { "latest" }
                var remoteEpoch = 0L
                var remoteSha = ""
                if (!verJsonUrl.isNullOrBlank()) {
                    runCatching {
                        val verRaw = httpGetTextFollowingRedirects(verJsonUrl)
                        val verObj = JSONObject(verRaw)
                        remoteCode = verObj.optInt("versionCode", 0)
                        remoteName = verObj.optString("versionName", remoteName)
                        remoteEpoch = verObj.optLong("buildEpoch", 0L)
                        remoteSha = verObj.optString("buildSha", "")
                        val explicitApk = verObj.optString("apkUrl", "").ifBlank { null }
                        if (apkUrl == null && explicitApk != null) apkUrl = explicitApk
                    }
                }

                if (remoteCode <= 0) {
                    val relBody = releaseJson.optString("body", "") + " " + remoteName
                    val m = Regex("(?:build\\s+|v\\d+\\.\\d+\\.)(\\d+)", RegexOption.IGNORE_CASE).find(relBody)
                    remoteCode = m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                }

                val prefs = appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                val lastSeenBuildCode = BuildConfig.VERSION_CODE
                val isSameExactBuild =
                    (remoteSha.isNotBlank() && BuildConfig.BUILD_SHA.isNotBlank() && remoteSha == BuildConfig.BUILD_SHA) ||
                        (remoteEpoch > 0L && BuildConfig.BUILD_EPOCH > 0L && remoteEpoch == BuildConfig.BUILD_EPOCH)

                val isNewerByEpoch =
                    (remoteEpoch > 0L && BuildConfig.BUILD_EPOCH > 0L && remoteEpoch > BuildConfig.BUILD_EPOCH + 5L) ||
                        (remoteEpoch > 0L && BuildConfig.BUILD_EPOCH == 0L && remoteCode >= lastSeenBuildCode)

                val lastAssetUpdatedAt = prefs.getString("last_apk_updated_at", "").orEmpty()
                val lastAssetId = prefs.getLong("last_apk_asset_id", 0L)
                val isNewerByAsset =
                    (apkUpdatedAt.isNotBlank() && lastAssetUpdatedAt.isNotBlank() && apkUpdatedAt != lastAssetUpdatedAt) ||
                        (apkAssetId != 0L && lastAssetId != 0L && apkAssetId != lastAssetId && remoteCode >= lastSeenBuildCode)

                val isNewer = !apkUrl.isNullOrBlank() && !isSameExactBuild && (
                    remoteCode > lastSeenBuildCode ||
                        isNewerByEpoch ||
                        isNewerByAsset ||
                        (remoteCode == 0 && apkAssetId != 0L && apkAssetId != lastAssetId)
                    )

                Triple(isNewer, listOf(remoteCode.toString(), remoteName, apkAssetId.toString(), apkUpdatedAt), apkUrl)
            }

            res.onSuccess { (isNewer, meta, apkUrl) ->
                val rCode = meta[0].toIntOrNull() ?: 0
                val rName = meta[1]
                val rAssetId = meta[2].toLongOrNull() ?: 0L
                val rUpdatedAt = meta[3]
                if (rUpdatedAt.isNotBlank()) {
                    appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putString("pending_apk_updated_at", rUpdatedAt)
                        .apply()
                }
                _state.value = _state.value.copy(
                    checking = false,
                    updateAvailable = isNewer,
                    remoteVersionCode = if (rCode > 0) rCode else BuildConfig.VERSION_CODE,
                    remoteVersionName = rName,
                    remoteAssetId = rAssetId,
                    apkDownloadUrl = apkUrl,
                    statusText = when {
                        isNewer -> "নতুন আপডেট পাওয়া গেছে: $rName (build $rCode)"
                        apkUrl.isNullOrBlank() -> "Release-এ কোনো .apk ফাইল পাওয়া যায়নি"
                        else -> "সর্বশেষ ভার্সন ইনস্টল আছে (ইনস্টল b${BuildConfig.VERSION_CODE} · GitHub b$rCode)"
                    },
                    errorText = null
                )
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    checking = false,
                    statusText = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    errorText = if (manual) (err.message ?: "Update check failed") else null
                )
            }
        }
    }

    fun downloadAndInstall(context: Context, onNeedInstallPermission: () -> Unit) {
        val urlStr = _state.value.apkDownloadUrl ?: return
        if (_state.value.downloading) return

        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
            onNeedInstallPermission()
            return
        }

        _state.value = _state.value.copy(
            downloading = true,
            progressPct = 0,
            errorText = null,
            statusText = "APK ডাউনলোড হচ্ছে (0%)..."
        )

        scope.launch {
            val res = runCatching {
                val updatesDir = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, "updates").apply {
                    if (!exists()) mkdirs()
                }
                val apkFile = File(updatesDir, "FTC-update.apk")
                downloadFileFollowingRedirects(urlStr, apkFile) { pct ->
                    _state.value = _state.value.copy(
                        progressPct = pct,
                        statusText = "APK ডাউনলোড হচ্ছে ($pct%)..."
                    )
                }
                apkFile
            }

            res.onSuccess { apkFile ->
                val prefs = appCtx.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                val editor = prefs.edit()
                if (_state.value.remoteAssetId != 0L) {
                    editor.putLong("last_apk_asset_id", _state.value.remoteAssetId)
                }
                val pendingUpd = prefs.getString("pending_apk_updated_at", "").orEmpty()
                if (pendingUpd.isNotBlank()) {
                    editor.putString("last_apk_updated_at", pendingUpd)
                }
                editor.apply()

                _state.value = _state.value.copy(
                    downloading = false,
                    progressPct = 100,
                    statusText = "ডাউনলোড সম্পন্ন! ইনস্টলার চালু হচ্ছে..."
                )
                runCatching {
                    val uri = FileProvider.getUriForFile(
                        appCtx,
                        "${appCtx.packageName}.fileprovider",
                        apkFile
                    )
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appCtx.startActivity(installIntent)
                }.onFailure { err ->
                    _state.value = _state.value.copy(
                        errorText = "Installer open failed: ${err.message}"
                    )
                }
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    downloading = false,
                    errorText = "ডাউনলোড ব্যর্থ: ${err.message}"
                )
            }
        }
    }

    fun openInstallPermissionSettings(context: Context) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }

    private fun extractApkUpdatedAt(rel: JSONObject): String {
        val assets = rel.optJSONArray("assets") ?: return ""
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name", "").endsWith(".apk", ignoreCase = true)) {
                return a.optString("updated_at", rel.optString("published_at", ""))
            }
        }
        return ""
    }

    private fun fetchGithubRelease(repo: String): JSONObject? {
        val candidates = ArrayList<JSONObject>(4)
        for (endpoint in listOf(
            "https://api.github.com/repos/$repo/releases/tags/latest",
            "https://api.github.com/repos/$repo/releases/latest"
        )) {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                useCaches = false
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", "FTC-CAPTURE-Updater")
            }
            try {
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val obj = JSONObject(body)
                    if (extractApkUpdatedAt(obj).isNotBlank()) {
                        candidates.add(obj)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { conn.disconnect() }
            }
        }

        // Also check recent releases list in case a tagged release has a newer APK than rolling 'latest'
        runCatching {
            val conn = (URL("https://api.github.com/repos/$repo/releases?per_page=5").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                useCaches = false
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", "FTC-CAPTURE-Updater")
            }
            try {
                if (conn.responseCode in 200..299) {
                    val arr = JSONArray(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        if (!obj.optBoolean("draft", false) && extractApkUpdatedAt(obj).isNotBlank()) {
                            candidates.add(obj)
                        }
                    }
                }
            } finally {
                runCatching { conn.disconnect() }
            }
        }

        return candidates.maxByOrNull { extractApkUpdatedAt(it) }
    }

    private fun openRedirectAwareGet(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                useCaches = false
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = false
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("User-Agent", "FTC-CAPTURE-Updater")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing location")
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else if (code in 200..299) {
                return conn
            } else {
                conn.disconnect()
                throw IllegalStateException("HTTP $code")
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun httpGetTextFollowingRedirects(urlStr: String): String {
        val conn = openRedirectAwareGet(urlStr)
        try {
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun downloadFileFollowingRedirects(
        urlStr: String,
        destFile: File,
        onProgress: (Int) -> Unit
    ) {
        val conn = openRedirectAwareGet(urlStr)
        try {
            val totalLen = conn.contentLengthLong.takeIf { it > 0 } ?: -1L
            val tmpFile = File(destFile.parentFile, "${destFile.name}.part")
            conn.inputStream.use { inp ->
                FileOutputStream(tmpFile).use { out ->
                    val buf = ByteArray(16384)
                    var downloaded = 0L
                    var lastPct = -1
                    while (true) {
                        val r = inp.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                        downloaded += r
                        if (totalLen > 0) {
                            val pct = ((downloaded * 100L) / totalLen).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            if (destFile.exists()) destFile.delete()
            tmpFile.renameTo(destFile)
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
