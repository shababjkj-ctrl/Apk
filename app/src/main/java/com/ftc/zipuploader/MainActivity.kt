package com.ftc.zipuploader

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class MainActivity : Activity() {
    private val owner = "shababjkj-ctrl"
    private val repo = "Apk"
    private val branch = "main"
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private lateinit var tokenInput: EditText
    private lateinit var status: TextView
    private lateinit var uploadButton: Button
    private var zipUri: Uri? = null
    private var zipName = "No ZIP selected"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
            setBackgroundColor(0xFF0C1019.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 16)
        }
        fun label(text: String, size: Float = 15f, color: Int = 0xFFEAF0FF.toInt()): TextView =
            TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(color)
                setPadding(0, 10, 0, 10)
            }
        content.addView(label("FTC ZIP UPLOADER", 25f))
        content.addView(label("ZIP → GitHub → Actions Build → APK download", 13f, 0xFF9BA9C4.toInt()))
        content.addView(label("1. GitHub Personal Access Token"))
        tokenInput = EditText(this).apply {
            hint = "github_pat_... / ghp_..."
            setHintTextColor(0xFF77839A.toInt())
            setTextColor(0xFFFFFFFF.toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setPadding(14, 12, 14, 12)
            setBackgroundColor(0xFF202A3B.toInt())
        }
        content.addView(tokenInput, LinearLayout.LayoutParams(-1, 54))
        content.addView(label("Token stays only in app memory and is cleared after the job."))
        val tokenHelp = label(
            "Token permissions: Fine-grained PAT → Repository access: Apk → Contents: Read and write; Actions: Read and write. Do not share your token.",
            12f, 0xFFFFD28A.toInt()
        )
        content.addView(tokenHelp)
        content.addView(label("2. Select project ZIP"))
        val choose = Button(this).apply {
            text = "SELECT ZIP FILE"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, 1001)
            }
        }
        content.addView(choose, LinearLayout.LayoutParams(-1, 52))
        val selected = label(zipName, 13f, 0xFFB7C5DD.toInt())
        content.addView(selected)
        choose.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, 1001)
        }
        content.addView(label("Target repository"))
        content.addView(label("$owner/$repo  •  branch: $branch", 16f, 0xFF7FE0B5.toInt()))
        uploadButton = Button(this).apply {
            text = "UPLOAD & BUILD"
            setOnClickListener { startUpload() }
        }
        content.addView(uploadButton, LinearLayout.LayoutParams(-1, 56))
        content.addView(label("Status / build log"))
        status = TextView(this).apply {
            text = "Ready. Select a ZIP and enter your GitHub token."
            textSize = 13f
            setTextColor(0xFFD9E2F2.toInt())
            setPadding(14, 14, 14, 14)
            setBackgroundColor(0xFF182131.toInt())
            minHeight = 150
        }
        content.addView(status, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(label(
            "This replaces the repository's main branch contents. Only upload ZIP files you trust. The ZIP must contain .github/workflows/… to run its own build workflow.",
            12f, 0xFFFFD28A.toInt()
        ))
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    @Deprecated("Deprecated in Android API, kept for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001 && resultCode == RESULT_OK) {
            zipUri = data?.data
            zipName = zipUri?.lastPathSegment ?: "ZIP selected"
            status.text = "Selected: $zipName"
            // Update the selected-file label by rebuilding its visible text in the status area.
        }
    }

    private fun log(message: String) {
        runOnUiThread { status.append("\n$message") }
    }

    private fun startUpload() {
        val token = tokenInput.text.toString().trim()
        val uri = zipUri
        if (token.isBlank()) { status.text = "Enter a GitHub token first."; return }
        if (uri == null) { status.text = "Select a ZIP file first."; return }
        uploadButton.isEnabled = false
        status.text = "Reading ZIP..."
        Thread {
            try {
                val entries = readZip(uri)
                if (entries.isEmpty()) error("ZIP contains no files.")
                if (entries.none { it.key.startsWith(".github/workflows/") }) {
                    error("No .github/workflows/ file found in ZIP. Add a GitHub Actions workflow first.")
                }
                log("Found ${entries.size} files. Checking GitHub access...")
                val pushedCommit = uploadTree(token, entries)
                log("Source uploaded. Waiting for GitHub Actions...")
                val run = waitForRun(token, pushedCommit)
                if (run == null) {
                    log("No matching workflow run found. Check that the ZIP workflow triggers on push to main.")
                } else {
                    val conclusion = run.optString("conclusion", "")
                    if (conclusion != "success") {
                        log("Build ended: ${run.optString("status")} / $conclusion")
                        log("Open Actions: https://github.com/$owner/$repo/actions")
                    } else {
                        log("Build succeeded. Downloading APK artifact...")
                        val apk = downloadArtifact(token, run.getLong("id"))
                        if (apk != null) {
                            val saved = saveApk(apk.first, apk.second)
                            log("APK saved to Downloads: $saved")
                        } else {
                            log("Build succeeded, but no APK artifact was found. Check workflow artifact name/path.")
                        }
                    }
                }
            } catch (e: Exception) {
                log("ERROR: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                runOnUiThread {
                    tokenInput.text.clear()
                    uploadButton.isEnabled = true
                }
            }
        }.start()
    }

    private fun readZip(uri: Uri): LinkedHashMap<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        var total = 0L
        contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Cannot open selected ZIP." }
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val path = entry.name.replace('\\', '/')
                        if (path.startsWith("/") || path.split("/").any { it == ".." }) {
                            error("Unsafe ZIP path: $path")
                        }
                        if (!path.startsWith(".git/") && path != ".git") {
                            val out = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val n = zip.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                total += n
                                if (out.size() > 45 * 1024 * 1024) error("File too large for GitHub API: $path")
                                if (total > 150L * 1024 * 1024) error("ZIP expands beyond 150 MB limit.")
                            }
                            result[path] = out.toByteArray()
                            if (result.size > 3000) error("Too many files in ZIP.")
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
        return result
    }

    private fun api(token: String, method: String, path: String, body: JSONObject? = null): JSONObject {
        val url = "https://api.github.com$path"
        val requestBody = body?.toString()?.toRequestBody("application/json".toMediaType())
        val builder = Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post(requestBody ?: "{}".toRequestBody())
            "PATCH" -> builder.patch(requestBody ?: "{}".toRequestBody())
            else -> error("Unsupported HTTP method")
        }
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = try { JSONObject(text).optString("message", text) } catch (_: Exception) { text }
                error("GitHub API ${response.code}: $message")
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    private fun uploadTree(token: String, files: LinkedHashMap<String, ByteArray>): String {
        val ref = api(token, "GET", "/repos/$owner/$repo/git/ref/heads/$branch")
        val oldCommit = ref.getJSONObject("object").getString("sha")
        val oldCommitData = api(token, "GET", "/repos/$owner/$repo/git/commits/$oldCommit")
        val tree = JSONArray()
        var count = 0
        for ((path, bytes) in files) {
            val b64 = Base64.getEncoder().encodeToString(bytes)
            val blobBody = JSONObject().put("content", b64).put("encoding", "base64")
            val blob = api(token, "POST", "/repos/$owner/$repo/git/blobs", blobBody)
            tree.put(JSONObject()
                .put("path", path)
                .put("mode", "100644")
                .put("type", "blob")
                .put("sha", blob.getString("sha")))
            count++
            if (count % 10 == 0) log("Uploaded $count/${files.size} files to GitHub...")
        }
        val newTree = api(token, "POST", "/repos/$owner/$repo/git/trees",
            JSONObject().put("tree", tree))
        val commit = api(token, "POST", "/repos/$owner/$repo/git/commits",
            JSONObject()
                .put("message", "Upload project ZIP from FTC ZIP Uploader")
                .put("tree", newTree.getString("sha"))
                .put("parents", JSONArray().put(oldCommit)))
        api(token, "PATCH", "/repos/$owner/$repo/git/refs/heads/$branch",
            JSONObject().put("sha", commit.getString("sha")).put("force", true))
        log("GitHub main branch replaced with ${files.size} ZIP files.")
        return commit.getString("sha")
    }

    private fun waitForRun(token: String, commitSha: String): JSONObject? {
        val deadline = System.currentTimeMillis() + 12 * 60 * 1000
        while (System.currentTimeMillis() < deadline) {
            val data = api(token, "GET", "/repos/$owner/$repo/actions/runs?branch=$branch&per_page=10")
            val runs = data.optJSONArray("workflow_runs") ?: JSONArray()
            for (i in 0 until runs.length()) {
                val run = runs.getJSONObject(i)
                if (!run.optString("head_sha").equals(commitSha, ignoreCase = true)) continue
                val statusValue = run.optString("status")
                log("Actions: $statusValue")
                if (statusValue == "completed") return run
            }
            Thread.sleep(10000)
        }
        log("Wait timed out after 12 minutes.")
        return null
    }

    private fun downloadArtifact(token: String, runId: Long): Pair<ByteArray, String>? {
        val data = api(token, "GET", "/repos/$owner/$repo/actions/runs/$runId/artifacts?per_page=20")
        val artifacts = data.optJSONArray("artifacts") ?: return null
        for (i in 0 until artifacts.length()) {
            val item = artifacts.getJSONObject(i)
            if (item.optBoolean("expired")) continue
            val name = item.optString("name")
            if (!name.contains("apk", true) && !name.contains("project", true)) continue
            val id = item.getLong("id")
            val request = Request.Builder()
                .url("https://api.github.com/repos/$owner/$repo/actions/artifacts/$id/zip")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Artifact download failed: HTTP ${response.code}")
                val bytes = response.body?.bytes() ?: error("Empty artifact archive")
                val zis = ZipInputStream(ByteArrayInputStream(bytes))
                zis.use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (!entry.isDirectory && entry.name.endsWith(".apk", true)) {
                            val out = ByteArrayOutputStream()
                            zip.copyTo(out)
                            return out.toByteArray() to entry.name.substringAfterLast('/')
                        }
                    }
                }
            }
        }
        return null
    }

    private fun saveApk(bytes: ByteArray, fileName: String): String {
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .let { if (it.endsWith(".apk", true)) it else "FTC-Build.apk" }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/FTC ZIP Uploader")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Cannot create APK in Downloads.")
        contentResolver.openOutputStream(uri).use { stream ->
            requireNotNull(stream) { "Cannot write APK." }
            stream.write(bytes)
        }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return "Download/FTC ZIP Uploader/$safeName"
    }
}
