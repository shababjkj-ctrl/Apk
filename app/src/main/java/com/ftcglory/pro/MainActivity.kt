package com.ftcglory.pro

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.media.AudioManager
import android.media.ToneGenerator
import android.animation.ObjectAnimator
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AlertDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_NAME = "cloud_vault_prefs"
        private const val KEY_DEPLOYED_URL = "deployed_url"
        private const val KEY_RAILWAY_TOKEN = "railway_token"
    }

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var cloudSetupOverlay: View
    private lateinit var tokenInput: EditText
    private lateinit var pasteTokenBtn: ImageButton
    private lateinit var toggleTokenVisibilityBtn: ImageButton
    private lateinit var customUrlToggle: TextView
    private lateinit var customUrlInput: EditText
    private lateinit var verifySetupBtn: Button
    private lateinit var createApiBtn: Button
    private lateinit var setupErrorText: TextView

    private lateinit var confirmOverlay: LinearLayout
    private lateinit var confirmButton: Button
    private lateinit var processingOverlay: LinearLayout
    private lateinit var processingStatusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var deploymentProgressBar: ProgressBar
    private lateinit var deploymentPercentText: TextView
    private lateinit var liveLogButton: Button
    private lateinit var errorView: LinearLayout
    private lateinit var retryButton: Button

    private val backgroundExecutor = Executors.newSingleThreadExecutor()
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var primaryHost: String? = null
    private var initialLoadComplete = false
    private var hasLoadError = false
    private var isTokenVisible = false
    private var deploymentPercent = 0
    private var latestDeploymentStatus = "Waiting for Railway activity…"
    private var toneGenerator: ToneGenerator? = null

    @Volatile
    private var isCancelled = false

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback ?: return@registerForActivityResult
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        callback.onReceiveValue(uris)
        filePathCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Screen capture allowed

        setContentView(R.layout.activity_main)
        configureSystemBars()
        bindViews()
        setupWebView()
        registerBackNavigation()

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
            cloudSetupOverlay.visibility = View.GONE
            confirmOverlay.visibility = View.GONE
            processingOverlay.visibility = View.GONE
            webView.visibility = View.VISIBLE
            initialLoadComplete = true
            checkFirebaseAppConfig { config ->
                if (config?.enabled == true) showFirebaseUpdateNotice(config)
            }
            return
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedUrl = prefs.getString(KEY_DEPLOYED_URL, null)
        checkFirebaseAppConfig { config ->
            if (config?.enabled == true) {
                showFirebaseUpdateNotice(config) { continueInitialStartup(savedUrl) }
            } else {
                continueInitialStartup(savedUrl)
            }
        }
    }

    private fun checkFirebaseAppConfig(onResult: (FirebaseAppConfig?) -> Unit) {
        backgroundExecutor.execute {
            val config = FirebaseRtdbClient.fetchAppConfig()
            runOnUiThread { if (!isFinishing && !isDestroyed) onResult(config) }
        }
    }

    private fun continueInitialStartup(savedUrl: String?) {
        if (isFinishing || isDestroyed) return
        if (!savedUrl.isNullOrBlank()) {
            launchUrlWithProcessing(savedUrl)
        } else {
            cloudSetupOverlay.visibility = View.VISIBLE
            liveLogButton.visibility = View.GONE
            confirmOverlay.visibility = View.GONE
            processingOverlay.visibility = View.GONE
        }
    }

    private fun showFirebaseUpdateNotice(
        config: FirebaseAppConfig,
        onClosed: (() -> Unit)? = null
    ) {
        val builder = AlertDialog.Builder(this)
            .setTitle(config.title.ifBlank { "UPDATE AVAILABLE" })
            .setMessage(config.message)
            .setCancelable(true)

        val updateUrl = config.updateUrl.trim()
        val channelUrl = config.channelUrl.trim()
        if (updateUrl.startsWith("https://", true)) {
            builder.setPositiveButton("Update Now") { _, _ -> openFirebaseLink(updateUrl) }
        } else {
            builder.setPositiveButton("OK", null)
        }
        if (channelUrl.startsWith("https://", true)) {
            builder.setNeutralButton("Telegram Channel") { _, _ -> openFirebaseLink(channelUrl) }
        }
        if (updateUrl.startsWith("https://", true) || channelUrl.startsWith("https://", true)) {
            builder.setNegativeButton("Later", null)
        }
        val dialog = builder.create()
        dialog.setOnDismissListener { onClosed?.invoke() }
        dialog.show()
    }

    private fun openFirebaseLink(link: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) } catch (_: Exception) {
            android.widget.Toast.makeText(this, "Unable to open link", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun bindViews() {
        webView = findViewById(R.id.webView)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        cloudSetupOverlay = findViewById(R.id.cloudSetupOverlay)
        tokenInput = findViewById(R.id.tokenInput)
        pasteTokenBtn = findViewById(R.id.pasteTokenBtn)
        toggleTokenVisibilityBtn = findViewById(R.id.toggleTokenVisibilityBtn)
        customUrlToggle = findViewById(R.id.customUrlToggle)
        customUrlInput = findViewById(R.id.customUrlInput)
        verifySetupBtn = findViewById(R.id.verifySetupBtn)
        createApiBtn = findViewById(R.id.createApiBtn)
        setupErrorText = findViewById(R.id.setupErrorText)

        confirmOverlay = findViewById(R.id.confirmOverlay)
        confirmButton = findViewById(R.id.confirmButton)
        processingOverlay = findViewById(R.id.processingOverlay)
        processingStatusText = findViewById(R.id.processingStatusText)
        progressBar = findViewById(R.id.progressBar)
        deploymentProgressBar = findViewById(R.id.deploymentProgressBar)
        deploymentPercentText = findViewById(R.id.deploymentPercentText)
        liveLogButton = findViewById(R.id.liveLogButton)
        errorView = findViewById(R.id.errorView)
        retryButton = findViewById(R.id.retryButton)

        swipeRefresh.isEnabled = true
        swipeRefresh.setOnRefreshListener {
            if (initialLoadComplete) {
                webView.reload()
            }
        }

        pasteTokenBtn.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
            if (!clipText.isNullOrEmpty()) {
                tokenInput.setText(clipText)
                tokenInput.setSelection(clipText.length)
                setupErrorText.visibility = View.GONE
            }
        }

        toggleTokenVisibilityBtn.setOnClickListener {
            isTokenVisible = !isTokenVisible
            tokenInput.transformationMethod = if (isTokenVisible) {
                HideReturnsTransformationMethod.getInstance()
            } else {
                PasswordTransformationMethod.getInstance()
            }
            tokenInput.setSelection(tokenInput.text?.length ?: 0)
        }

        customUrlToggle.setOnClickListener {
            customUrlInput.visibility = if (customUrlInput.visibility == View.VISIBLE) {
                View.GONE
            } else {
                View.VISIBLE
            }
        }

        createApiBtn.setOnClickListener {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://railway.com/account/tokens"))
            startActivity(intent)
        }

        liveLogButton.text = "Dashboard Overlay"
        liveLogButton.setOnClickListener {
            enableDashboardOverlay()
        }

        verifySetupBtn.setOnClickListener {
            handleVerifyAndSetup()
        }

        confirmButton.setOnClickListener {
            startRelayOrDirectLaunch()
        }

        retryButton.setOnClickListener {
            val savedUrl = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_DEPLOYED_URL, null)
            if (true && savedUrl.isNullOrBlank()) {
                errorView.visibility = View.GONE
                cloudSetupOverlay.visibility = View.VISIBLE
            } else if (true && !savedUrl.isNullOrBlank()) {
                launchUrlWithProcessing(savedUrl)
            } else {
                startRelayOrDirectLaunch()
            }
        }
    }

    private fun enableDashboardOverlay() {
        val savedUrl = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEPLOYED_URL, null)
        if (savedUrl.isNullOrBlank()) {
            AlertDialog.Builder(this)
                .setTitle("Dashboard not ready")
                .setMessage("Deploy your website first. Then the complete website dashboard can open in a floating window outside the app.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("Allow floating dashboard")
                .setMessage("Allow FTC GLORY PRO to display over other apps. A floating FTC button will then stay available, and tapping it opens the complete website dashboard without opening the app.")
                .setPositiveButton("Allow") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val serviceIntent = Intent(this, DashboardOverlayService::class.java)
            .putExtra(DashboardOverlayService.EXTRA_URL, savedUrl)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent) else startService(serviceIntent)
        android.widget.Toast.makeText(this, "Floating dashboard enabled", android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val url = prefs.getString(KEY_DEPLOYED_URL, null)
        if (!url.isNullOrBlank() && Settings.canDrawOverlays(this)) {
            val intent = Intent(this, DashboardOverlayService::class.java)
                .putExtra(DashboardOverlayService.EXTRA_URL, url)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        }
    }

    private fun handleVerifyAndSetup() {
        val customUrl = customUrlInput.text.toString().trim()
        val token = tokenInput.text.toString().trim()

        if (customUrl.isNotEmpty()) {
            val normalized = if (customUrl.startsWith("http")) customUrl else "https://$customUrl"
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DEPLOYED_URL, normalized)
                .apply()
            launchUrlWithProcessing(normalized)
            return
        }

        if (token.isEmpty()) {
            setupErrorText.text = getString(R.string.token_required_error)
            setupErrorText.visibility = View.VISIBLE
            return
        }

        if (!isNetworkAvailable()) {
            setupErrorText.text = getString(R.string.offline_message)
            setupErrorText.visibility = View.VISIBLE
            return
        }

        setupErrorText.visibility = View.GONE
        cloudSetupOverlay.visibility = View.GONE
        processingOverlay.alpha = 1f
        processingOverlay.visibility = View.VISIBLE
        liveLogButton.visibility = View.VISIBLE
        deploymentPercent = 1
        deploymentProgressBar.progress = 1
        deploymentPercentText.text = "1%"
        latestDeploymentStatus = getString(R.string.processing_label)
        processingStatusText.text = latestDeploymentStatus

        backgroundExecutor.execute {
            try {
                val slug = "ftc-glory-pro-" + (System.currentTimeMillis() % 100000)
                val result = RailwayCloudClient.provisionAndDeploy(
                    token = token,
                    projectName = slug,
                    onProgress = { msg ->
                        runOnUiThread {
                            if (!isCancelled) updateDeploymentProgress(msg)
                        }
                    }
                )

                FirebaseRtdbClient.logDeploymentEvent(
                    appName = getString(R.string.app_name),
                    mode = "railway_cloud",
                    status = "DEPLOYED",
                    domain = result.domainUrl
                )

                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_RAILWAY_TOKEN, token)
                    .putString(KEY_DEPLOYED_URL, result.domainUrl)
                    .apply()

                runOnUiThread {
                    if (!isCancelled) {
                        updateDeploymentProgress("Deployment successful — opening your FTC GLORY PRO dashboard.")
                        primaryHost = Uri.parse(result.domainUrl).host
                        webView.loadUrl(result.domainUrl)
                        if (Settings.canDrawOverlays(this)) {
                            val overlayIntent = Intent(this, DashboardOverlayService::class.java)
                                .putExtra(DashboardOverlayService.EXTRA_URL, result.domainUrl)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(overlayIntent) else startService(overlayIntent)
                        }
                    }
                }
            } catch (err: Exception) {
                FirebaseRtdbClient.logDeploymentEvent(
                    appName = getString(R.string.app_name),
                    mode = "railway_cloud",
                    status = "FAILED",
                    domain = err.message ?: "error"
                )
                runOnUiThread {
                    if (!isCancelled) {
                        processingOverlay.visibility = View.GONE
                        liveLogButton.visibility = View.GONE
                        cloudSetupOverlay.visibility = View.VISIBLE
                        setupErrorText.text = err.message ?: "Setup failed. Please verify your token."
                        setupErrorText.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun updateDeploymentProgress(message: String) {
        latestDeploymentStatus = message
        processingStatusText.text = message
        val lower = message.lowercase()
        val next = when {
            "verifying" in lower -> 8
            "creating railway cloud project" in lower -> 22
            "deploying module" in lower -> 38
            "provisioning cloud domain" in lower -> 52
            "building" in lower -> maxOf(deploymentPercent, 65)
            "deploying live" in lower -> maxOf(deploymentPercent, 82)
            "connected" in lower || "successful" in lower -> 100
            "preparing cloud" in lower -> maxOf(deploymentPercent, 58)
            else -> minOf(95, maxOf(deploymentPercent, deploymentPercent + 2))
        }
        if (next > deploymentPercent) {
            val previous = deploymentPercent
            deploymentPercent = next
            ObjectAnimator.ofInt(deploymentProgressBar, "progress", previous, next).apply {
                duration = 650L
                interpolator = DecelerateInterpolator()
                start()
            }
            deploymentPercentText.text = "$next%"
            try {
                if (toneGenerator == null) toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55)
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
            } catch (_: Exception) { }
        }
    }

    private fun launchUrlWithProcessing(url: String) {
        if (!isNetworkAvailable()) {
            showOfflineState()
            return
        }
        errorView.visibility = View.GONE
        cloudSetupOverlay.visibility = View.GONE
        confirmOverlay.visibility = View.GONE
        processingOverlay.alpha = 1f
        processingOverlay.visibility = View.VISIBLE
        processingStatusText.text = getString(R.string.opening_label)
        primaryHost = Uri.parse(url).host
        webView.loadUrl(url)
    }

    private fun startRelayOrDirectLaunch() {
        if (!isNetworkAvailable()) {
            showOfflineState()
            return
        }

        errorView.visibility = View.GONE
        confirmOverlay.visibility = View.GONE
        processingOverlay.alpha = 1f
        processingOverlay.visibility = View.VISIBLE
        processingStatusText.text = getString(R.string.processing_label)

        val endpoint = ConfigVault.resolveEndpoint().trimEnd('/')
        primaryHost = Uri.parse(endpoint).host

        if (!false) {
            webView.loadUrl(endpoint)
            return
        }

        backgroundExecutor.execute {
            try {
                val confirmJson = postJson(
                    "$endpoint/__relay/confirm",
                    "{\"redeploy\":true}"
                )
                if (confirmJson.optBoolean("ready", false)) {
                    runOnUiThread {
                        if (!isCancelled) {
                            processingStatusText.text = getString(R.string.opening_label)
                            webView.loadUrl(endpoint)
                        }
                    }
                    return@execute
                }

                var attempts = 0
                while (!isCancelled && attempts < 90) {
                    attempts++
                    val statusJson = getJson("$endpoint/__relay/status")
                    val ready = statusJson.optBoolean("ready", false)
                    val phase = statusJson.optString("phase", "processing")

                    runOnUiThread {
                        processingStatusText.text = when (phase) {
                            "building" -> getString(R.string.building_label)
                            "deploying" -> getString(R.string.deploying_label)
                            "ready" -> getString(R.string.opening_label)
                            else -> getString(R.string.processing_label)
                        }
                    }

                    if (ready) {
                        runOnUiThread {
                            if (!isCancelled) {
                                webView.loadUrl(endpoint)
                            }
                        }
                        return@execute
                    }

                    if (phase == "error") {
                        runOnUiThread { showOfflineState() }
                        return@execute
                    }

                    Thread.sleep(2500L)
                }

                runOnUiThread { showOfflineState() }
            } catch (_: Exception) {
                runOnUiThread { showOfflineState() }
            }
        }
    }

    private fun configureSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars())
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = true
        settings.loadsImagesAutomatically = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(false)

        val defaultUa = settings.userAgentString
        settings.userAgentString = defaultUa.replace("; wv", "")

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return false

                if (scheme == "tel" || scheme == "mailto" || scheme == "sms") {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    return true
                }

                if (scheme != "http" && scheme != "https") {
                    return true
                }

                val host = uri.host?.lowercase()
                val allowed = primaryHost?.lowercase()
                if (allowed != null && host != null && !host.endsWith(allowed)) {
                    view?.loadUrl(uri.toString())
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                hasLoadError = false
                errorView.visibility = View.GONE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                swipeRefresh.isRefreshing = false
                if (!hasLoadError) {
                    webView.visibility = View.VISIBLE
                    liveLogButton.visibility = View.VISIBLE
                    if (!initialLoadComplete) {
                        initialLoadComplete = true
                        hideProcessingSmoothly()
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    hasLoadError = true
                    swipeRefresh.isRefreshing = false
                    showOfflineState()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: return false
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }
    }

    private fun postJson(targetUrl: String, jsonBody: String): JSONObject {
        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        OutputStreamWriter(conn.outputStream).use { it.write(jsonBody) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        conn.disconnect()
        return JSONObject(text)
    }

    private fun getJson(targetUrl: String): JSONObject {
        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
        }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        conn.disconnect()
        return JSONObject(text)
    }

    private fun showOfflineState() {
        cloudSetupOverlay.visibility = View.GONE
        confirmOverlay.visibility = View.GONE
        processingOverlay.visibility = View.GONE
        liveLogButton.visibility = View.GONE
        webView.visibility = View.GONE
        errorView.visibility = View.VISIBLE
        liveLogButton.visibility = View.GONE
    }

    private fun hideProcessingSmoothly() {
        processingOverlay.animate()
            .alpha(0f)
            .setDuration(240L)
            .withEndAction { processingOverlay.visibility = View.GONE }
            .start()
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        @Suppress("DEPRECATION")
        return cm.activeNetworkInfo?.isConnected == true
    }

    private fun registerBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        isCancelled = true
        backgroundExecutor.shutdownNow()
        try { toneGenerator?.release() } catch (_: Exception) { }
        toneGenerator = null
        super.onDestroy()
    }
}
