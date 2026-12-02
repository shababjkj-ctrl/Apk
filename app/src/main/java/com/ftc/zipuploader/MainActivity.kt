package com.ftc.zipuploader

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputType
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class MainActivity : Activity() {
    private val owner = "shababjkj-ctrl"
    private val repo = "Apk"
    private val branch = "main"
    private val prefs by lazy { getSharedPreferences("ftc_secure_settings", MODE_PRIVATE) }
    private val keyAlias = "ftc_zip_uploader_token_key"
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private lateinit var tokenInput: EditText
    private lateinit var status: TextView
    private lateinit var uploadButton: Button
    private lateinit var selectedLabel: TextView
    private lateinit var rememberToken: CheckBox
    private var zipUri: Uri? = null
    private var zipName = "No ZIP selected"

    private val bg = Color.rgb(10, 14, 24)
    private val panel = Color.rgb(20, 28, 44)
    private val muted = Color.rgb(157, 171, 196)
    private val white = Color.rgb(239, 244, 255)
    private val cyan = Color.rgb(76, 220, 211)
    private val gold = Color.rgb(255, 202, 119)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        loadRememberedToken()
    }

    private fun rounded(color: Int, stroke: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(14).toFloat()
            if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun addGap(parent: LinearLayout, height: Int = 10) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = rounded(panel, Color.rgb(39, 54, 76))
        }
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(13) })
        return box
    }

    private fun makeButton(caption: String, primary: Boolean = false): Button = Button(this).apply {
        text = caption
        isAllCaps = false
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(if (primary) bg else white)
        background = rounded(if (primary) cyan else Color.rgb(42, 55, 76))
        stateListAnimator = null
        minHeight = dp(50)
        setPadding(dp(12), 0, dp(12), 0)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }
        content.addView(text("FTC", 13f, cyan, true))
        content.addView(text("ZIP UPLOADER", 29f, white, true))
        content.addView(text("ZIP  →  GITHUB  →  ACTIONS  →  APK", 12f, muted, true))
        addGap(content, 18)

        val tokenCard = card(content)
        tokenCard.addView(text("01  ·  GITHUB TOKEN", 13f, gold, true))
        tokenInput = EditText(this).apply {
            hint = "github_pat_…  or  ghp_…"
            setHintTextColor(muted)
            setTextColor(white)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setPadding(dp(13), dp(8), dp(13), dp(8))
            background = rounded(Color.rgb(12, 19, 32), Color.rgb(53, 72, 99))
        }
        tokenCard.addView(tokenInput, LinearLayout.LayoutParams(-1, dp(52)))
        addGap(tokenCard, 8)
        rememberToken = CheckBox(this).apply {
            text = "Remember token securely on this device"
            textSize = 13f
            setTextColor(white)
            buttonTintList = android.content.res.ColorStateList.valueOf(cyan)
            isChecked = true
        }
        rememberToken.setOnCheckedChangeListener { _, checked ->
            if (!checked) prefs.edit().remove("token_cipher").apply()
        }
        tokenCard.addView(rememberToken)
        tokenCard.addView(text("Encrypted with Android Keystore. Uncheck to delete the saved token.", 11f, muted))
        tokenCard.addView(text("Fine-grained PAT: select repository Apk; Contents = Read and write; Actions = Read-only; Metadata = Read-only.", 11f, gold))

        val zipCard = card(content)
        zipCard.addView(text("02  ·  PROJECT ZIP", 13f, gold, true))
        val choose = makeButton("＋  Select project ZIP")
        zipCard.addView(choose, LinearLayout.LayoutParams(-1, dp(48)))
        selectedLabel = text(zipName, 12f, muted)
        zipCard.addView(selectedLabel)
        choose.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
            }
            startActivityForResult(intent, 1001)
        }

        val targetCard = card(content)
        targetCard.addView(text("03  ·  TARGET REPOSITORY", 13f, gold, true))
        targetCard.addView(text("$owner/$repo", 18f, cyan, true))
        targetCard.addView(text("Branch: $branch  ·  Main branch contents will be replaced", 11f, muted))

        uploadButton = makeButton("UPLOAD ZIP  &  START BUILD", true)
        content.addView(uploadButton, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(14) })
        uploadButton.setOnClickListener { startUpload() }

        val logCard = card(content)
        logCard.addView(text("BUILD STATUS / LOG", 13f, gold, true))
        status = TextView(this).apply {
            text = "Ready. Add your GitHub token and select a project ZIP."
            textSize = 12f
            setTextColor(white)
            setPadding(dp(13), dp(13), dp(13), dp(13))
            background = rounded(Color.rgb(9, 15, 26))
            minHeight = dp(125)
            typeface = Typeface.MONOSPACE
        }
        logCard.addView(status, LinearLayout.LayoutParams(-1, -2))
        val footer = text("FTC GAMER  •  Keep your token private. Only upload ZIP files you trust.", 11f, muted)
        footer.gravity = Gravity.CENTER
        content.addView(footer)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun loadRememberedToken() {
        val saved = prefs.getString("token_cipher", null) ?: return
        try {
            tokenInput.setText(decryptToken(saved))
            rememberToken.isChecked = true
        } catch (_: Exception) {
            prefs.edit().remove("token_cipher").apply()
            log("Saved token could not be decrypted. Please enter it again.")
        }
    }

    private fun saveToken(token: String) {
        if (rememberToken.isChecked) prefs.edit().putString("token_cipher", encryptToken(token)).apply()
        else prefs.edit().remove("token_cipher").apply()
    }

    private fun getSecretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    private fun encryptToken(token: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey())
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(cipher.iv + encrypted)
    }

    private fun decryptToken(value: String): String {
        val raw = Base64.getDecoder().decode(value)
        require(raw.size > 12) { "Invalid saved token" }
        val iv = raw.copyOfRange(0, 12)
        val payload = raw.copyOfRange(12, raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getSecretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(payload), Charsets.UTF_8)
    }

    @Deprecated("Deprecated API retained for Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001 && resultCode == RESULT_OK) {
            zipUri = data?.data
            zipName = zipUri?.lastPathSegment?.substringAfterLast('/') ?: "ZIP selected"
            selectedLabel.text = zipName
            status.text = "Selected: $zipName\nReady to upload."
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
        try { saveToken(token) } catch (e: Exception) {
            status.text = "Could not securely save token: ${e.message}"; return
        }
        uploadButton.isEnabled = false
        status.text = "Reading ZIP..."
        Thread {
            try {
                val entries = readZip(uri)
                if (entries.isEmpty()) error("ZIP contains no files.")
                if (entries.none { it.key.contains(".github/workflows/") }) {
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
                        } else log("Build succeeded, but no APK artifact was found. Check workflow artifact name/path.")
                    }
                }
            } catch (e: Exception) {
                log("ERROR: ${e.message ?: e.javaClass.simpleName}")
                if (e.message.orEmpty().contains("403")) {
                    log("FIX: Check token repository selection and Contents: Read and write; Actions: Read-only is enough to list/download runs and artifacts.")
                }
            } finally {
                runOnUiThread { uploadButton.isEnabled = true }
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
                        if (path.startsWith("/") || path.split("/").any { it == ".." }) error("Unsafe ZIP path: $path")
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
        // ZIPs exported by file managers often wrap the project in one parent folder.
        // Strip that wrapper only when the workflow is found one level below it.
        if (result.keys.none { it.startsWith(".github/workflows/") }) {
            val firstParts = result.keys.map { it.substringBefore('/') }.distinct()
            if (firstParts.size == 1) {
                val prefix = firstParts[0] + "/"
                val nested = linkedMapOf<String, ByteArray>()
                result.forEach { (path, bytes) ->
                    if (path.startsWith(prefix)) nested[path.removePrefix(prefix)] = bytes
                }
                if (nested.keys.any { it.startsWith(".github/workflows/") }) {
                    result.clear()
                    result.putAll(nested)
                    log("Detected project folder wrapper; using its contents as repository root.")
                }
            }
        }
        return result
    }

    private fun api(token: String, method: String, path: String, body: JSONObject? = null): JSONObject {
        val requestBody = body?.toString()?.toRequestBody("application/json".toMediaType())
        val builder = Request.Builder().url("https://api.github.com$path")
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
            val responseText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = try { JSONObject(responseText).optString("message", responseText) } catch (_: Exception) { responseText }
                error("GitHub API ${response.code} at $path: $message")
            }
            return if (responseText.isBlank()) JSONObject() else JSONObject(responseText)
        }
    }

    private fun uploadTree(token: String, files: LinkedHashMap<String, ByteArray>): String {
        val ref = api(token, "GET", "/repos/$owner/$repo/git/ref/heads/$branch")
        val oldCommit = ref.getJSONObject("object").getString("sha")
        val tree = JSONArray()
        var count = 0
        for ((path, bytes) in files) {
            val blobBody = JSONObject().put("content", Base64.getEncoder().encodeToString(bytes)).put("encoding", "base64")
            val blob = api(token, "POST", "/repos/$owner/$repo/git/blobs", blobBody)
            tree.put(JSONObject().put("path", path).put("mode", "100644").put("type", "blob").put("sha", blob.getString("sha")))
            count++
            if (count % 5 == 0 || count == files.size) log("Uploaded $count/${files.size} files...")
        }
        val newTree = api(token, "POST", "/repos/$owner/$repo/git/trees", JSONObject().put("tree", tree))
        val commit = api(token, "POST", "/repos/$owner/$repo/git/commits",
            JSONObject().put("message", "Upload project ZIP from FTC ZIP Uploader")
                .put("tree", newTree.getString("sha")).put("parents", JSONArray().put(oldCommit)))
        api(token, "PATCH", "/repos/$owner/$repo/git/refs/heads/$branch", JSONObject().put("sha", commit.getString("sha")))
        log("GitHub main branch updated with ${files.size} files.")
        return commit.getString("sha")
    }

    private fun waitForRun(token: String, commitSha: String): JSONObject? {
        val deadline = System.currentTimeMillis() + 12 * 60 * 1000
        while (System.currentTimeMillis() < deadline) {
            val data = api(token, "GET", "/repos/$owner/$repo/actions/runs?branch=$branch&per_page=10")
            val runs = data.optJSONArray("workflow_runs") ?: JSONArray()
            for (i in 0 until runs.length()) {
                val run = runs.getJSONObject(i)
                if (!run.optString("head_sha").equals(commitSha, true)) continue
                val state = run.optString("status")
                log("Actions: $state")
                if (state == "completed") return run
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
            val request = Request.Builder().url("https://api.github.com/repos/$owner/$repo/actions/artifacts/$id/zip")
                .header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28").get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Artifact download failed: HTTP ${response.code}")
                val archive = response.body?.bytes() ?: error("Empty artifact archive")
                ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (!entry.isDirectory && entry.name.endsWith(".apk", true)) {
                            val out = ByteArrayOutputStream(); zip.copyTo(out)
                            return out.toByteArray() to entry.name.substringAfterLast('/')
                        }
                    }
                }
            }
        }
        return null
    }

    private fun saveApk(bytes: ByteArray, fileName: String): String {
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.endsWith(".apk", true)) it else "FTC-Build.apk" }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/FTC ZIP Uploader")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create APK in Downloads.")
        contentResolver.openOutputStream(uri).use { stream -> requireNotNull(stream) { "Cannot write APK." }; stream.write(bytes) }
        values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return "Download/FTC ZIP Uploader/$safeName"
    }
}
