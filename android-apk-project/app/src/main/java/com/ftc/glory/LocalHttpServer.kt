package com.ftc.glory

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

object LocalHttpServer {

    private var serverSocket: ServerSocket? = null
    private var baseUrl: String? = null
    private val pool = Executors.newCachedThreadPool()

    @Synchronized
    fun ensureStarted(context: Context): String {
        baseUrl?.let { return it }
        val appCtx = context.applicationContext
        LocalFtcEngine.init(appCtx)

        val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        val url = "http://127.0.0.1:${socket.localPort}"
        baseUrl = url

        pool.execute {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    pool.execute { handleClient(appCtx, client) }
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }
        return url
    }

    private fun handleClient(context: Context, socket: Socket) {
        socket.use { s ->
            s.soTimeout = 5000
            val input = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()

            val headerBytes = ByteArrayOutputStream()
            var prev = 0
            var matchState = 0
            while (true) {
                val b = input.read()
                if (b == -1) return
                headerBytes.write(b)
                if ((matchState == 0 && b == '\r'.code) ||
                    (matchState == 1 && b == '\n'.code) ||
                    (matchState == 2 && b == '\r'.code) ||
                    (matchState == 3 && b == '\n'.code)
                ) {
                    matchState++
                    if (matchState == 4) break
                } else {
                    matchState = if (b == '\r'.code) 1 else 0
                }
                if (headerBytes.size() > 32768) return
                prev = b
            }

            val headerStr = headerBytes.toString("UTF-8")
            val lines = headerStr.split("\r\n")
            if (lines.isEmpty()) return
            val requestLine = lines[0].split(" ")
            if (requestLine.size < 2) return

            val method = requestLine[0].uppercase()
            val fullTarget = requestLine[1]
            val qIdx = fullTarget.indexOf('?')
            val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
            val queryStr = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""

            var contentLength = 0
            for (line in lines.drop(1)) {
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val k = line.substring(0, idx).trim().lowercase()
                    if (k == "content-length") {
                        contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
                    }
                }
            }

            var bodyStr = ""
            if (contentLength in 1..1048576) {
                val buf = ByteArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val r = input.read(buf, readTotal, contentLength - readTotal)
                    if (r == -1) break
                    readTotal += r
                }
                bodyStr = String(buf, 0, readTotal, StandardCharsets.UTF_8)
            }

            if (path.startsWith("/api/")) {
                val json = routeApi(method, path, parseQuery(queryStr), bodyStr)
                writeResponse(out, 200, "application/json; charset=utf-8", json.toString().toByteArray(StandardCharsets.UTF_8))
                return
            }

            serveAsset(context, out, path)
        }
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, String>()
        for (pair in qs.split("&")) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun parseBodyJson(raw: String): JSONObject {
        if (raw.isBlank()) return JSONObject()
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun routeApi(method: String, path: String, query: Map<String, String>, bodyRaw: String): JSONObject {
        val body = parseBodyJson(bodyRaw)
        return when (path) {
            "/api/ping" -> JSONObject()
                .put("pong", true)
                .put("app", "FTC GLORY V5")
                .put("version", "OB56")
                .put("loginFree", true)
                .put("offlineApk", true)
            "/api/auth/me" -> LocalFtcEngine.getMe()
            "/api/stats" -> LocalFtcEngine.getStats()
            "/api/state" -> {
                val s = LocalFtcEngine.getStats()
                JSONObject()
                    .put("creating", s.optBoolean("creating"))
                    .put("create_meta", s.optJSONObject("create_meta"))
                    .put("create_progress", s.optJSONArray("create_progress"))
                    .put("accounts", s.optJSONArray("accounts"))
                    .put("logs", s.optJSONArray("logs"))
            }
            "/api/progress" -> LocalFtcEngine.getProgress()
            "/api/logs/clear" -> LocalFtcEngine.clearLogs()
            "/api/teams" -> LocalFtcEngine.getTeams()
            "/api/user/start_guild" -> {
                val clanId = body.optString("clan_id").ifBlank { body.optString("guild_id") }
                val count = body.optInt("count", 4)
                val region = body.optString("region", "BD")
                LocalFtcEngine.startGuild(clanId, count, region)
            }
            "/api/team/action" -> {
                val gid = body.optString("group_id").ifBlank { body.optString("clan_id") }
                val action = body.optString("action")
                LocalFtcEngine.teamAction(gid, action)
            }
            "/api/team/delete" -> {
                val gid = body.optString("group_id").ifBlank { body.optString("clan_id") }
                LocalFtcEngine.deleteTeam(gid)
            }
            "/api/account/pause" -> LocalFtcEngine.botAction(body.optString("uid"), "pause")
            "/api/account/restart" -> LocalFtcEngine.botAction(body.optString("uid"), "restart")
            "/api/account/pause_all" -> LocalFtcEngine.pauseAllToggle()
            "/api/clan/info" -> LocalFtcEngine.getClanInfo(
                query["clan_id"] ?: "",
                query["region"] ?: "BD",
                query["refresh"] == "1"
            )
            "/api/clan/reset_baseline" -> LocalFtcEngine.resetClanBaseline(
                body.optString("clan_id"),
                body.optString("region", "BD")
            )
            "/api/user/squad_info" -> LocalFtcEngine.getSquadInfo(
                query["group_id"] ?: "",
                query["clan_id"] ?: ""
            )
            "/api/user/history" -> LocalFtcEngine.getHistory()
            else -> JSONObject().put("ok", true)
        }
    }

    private fun serveAsset(context: Context, out: OutputStream, rawPath: String) {
        val clean = rawPath.trimStart('/').ifEmpty { "index.html" }
        val candidates = listOf("web/$clean", "web/index.html")
        for (assetPath in candidates) {
            try {
                val bytes = context.assets.open(assetPath).use { it.readBytes() }
                writeResponse(out, 200, mimeTypeFor(assetPath), bytes)
                return
            } catch (_: Exception) {
            }
        }
        writeResponse(out, 404, "text/plain", "Not Found".toByteArray())
    }

    private fun mimeTypeFor(name: String): String {
        return when {
            name.endsWith(".html") -> "text/html; charset=utf-8"
            name.endsWith(".js") -> "application/javascript; charset=utf-8"
            name.endsWith(".css") -> "text/css; charset=utf-8"
            name.endsWith(".png") -> "image/png"
            name.endsWith(".svg") -> "image/svg+xml"
            name.endsWith(".json") || name.endsWith(".webmanifest") -> "application/json; charset=utf-8"
            else -> "application/octet-stream"
        }
    }

    private fun writeResponse(out: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val statusText = if (status == 200) "OK" else "Not Found"
        val headers = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        out.write(body)
        out.flush()
    }
}
