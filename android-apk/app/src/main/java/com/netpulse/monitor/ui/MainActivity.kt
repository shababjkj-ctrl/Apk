package com.netpulse.monitor.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.netpulse.monitor.BuildConfig
import com.netpulse.monitor.crypto.PacketDecoder
import com.netpulse.monitor.model.*
import com.netpulse.monitor.service.CaptureForegroundService
import com.netpulse.monitor.service.NetTraceVpnService
import com.netpulse.monitor.service.OverlayService
import com.netpulse.monitor.storage.LogStorage
import com.netpulse.monitor.storage.PinManager
import com.netpulse.monitor.storage.RetroactiveRedecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

private data class AiMessageSegment(
    val isCode: Boolean,
    val content: String,
    val label: String = "TEXT"
)

/** Splits an AI reply into ordinary text and fenced Markdown code blocks. */
private fun parseAiMessageSegments(message: String): List<AiMessageSegment> {
    val segments = mutableListOf<AiMessageSegment>()
    val codeFence = Regex("""```([^\n`]*)\n?([\s\S]*?)```""")
    var cursor = 0
    for (match in codeFence.findAll(message)) {
        val before = message.substring(cursor, match.range.first)
        if (before.isNotEmpty()) segments += AiMessageSegment(isCode = false, content = before)
        val language = match.groupValues[1].trim().ifBlank { "CODE" }
        val code = match.groupValues[2].trimEnd('\n', '\r')
        segments += AiMessageSegment(isCode = true, content = code, label = language.uppercase())
        cursor = match.range.last + 1
    }
    val remainder = message.substring(cursor)
    if (remainder.isNotEmpty()) segments += AiMessageSegment(isCode = false, content = remainder)
    if (segments.isEmpty()) segments += AiMessageSegment(isCode = false, content = message)
    return segments
}

private val BgCanvas = Color(0xFF070A12)
private val SurfaceCard = Color(0xFF0F1623)
private val SurfaceElevated = Color(0xFF151E30)
private val BorderSubtle = Color(0xFF1E293B)
private val AccentEmerald = Color(0xFF10B981)
private val AccentAmber = Color(0xFFF59E0B)
private val AccentSky = Color(0xFF38BDF8)
private val AccentViolet = Color(0xFFA78BFA)
private val AccentRose = Color(0xFFF43F5E)
private val TextPrimary = Color(0xFFF8FAFC)
private val TextSecondary = Color(0xFF94A3B8)

class MainActivity : ComponentActivity() {

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val overlayImagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            saveCustomOverlayImage(uri)
        }
    }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startNetTraceVpnService()
        } else {
            Toast.makeText(this, "VPN permission is required for passive UDP/TCP capture", Toast.LENGTH_LONG).show()
        }
    }

    private fun startNetTraceVpnService() {
        runCatching {
            val prefs = getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
            val autoStop = prefs.getBoolean("vpn_auto_stop_on_exit", true)
            val intent = Intent(this, NetTraceVpnService::class.java).apply {
                action = NetTraceVpnService.ACTION_START_VPN
                putExtra(NetTraceVpnService.EXTRA_AUTO_STOP, autoStop)
            }
            ContextCompat.startForegroundService(this, intent)
        }.onFailure { err ->
            Toast.makeText(this, "NetTrace VPN start failed: ${err.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        CaptureBus.updateStats {
            it.copy(usageAccessGranted = NetTraceVpnService.hasUsageAccess(this))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        PinManager.ensureLoaded(this)
        val logStorage = LogStorage(this)
        val prefs = getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
        val savedIconPath = prefs.getString("overlay_icon_path", null)?.takeIf { File(it).exists() }
        val savedCircleShape = prefs.getBoolean("overlay_circle_shape", true)
        val savedHttp = prefs.getBoolean(CaptureForegroundService.EXTRA_CAPTURE_HTTP, true)
        val savedTcp = prefs.getBoolean(CaptureForegroundService.EXTRA_CAPTURE_TCP, true)
        val savedUdp = prefs.getBoolean(CaptureForegroundService.EXTRA_CAPTURE_UDP, true)
        val savedVpnAutoStop = prefs.getBoolean("vpn_auto_stop_on_exit", true)

        CaptureBus.updateStats {
            it.copy(
                logDirectoryPath = logStorage.logDir.absolutePath,
                customOverlayIconPath = savedIconPath,
                overlayCircleShape = savedCircleShape,
                captureHttp = savedHttp,
                captureTcp = savedTcp,
                captureUdp = savedUdp,
                vpnAutoStopOnExit = savedVpnAutoStop,
                usageAccessGranted = NetTraceVpnService.hasUsageAccess(this)
            )
        }

        AppUpdateController.ensureInitializedAndAutoCheck(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = BgCanvas,
                    surface = SurfaceCard,
                    primary = AccentEmerald,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                NetPulseApp(
                    logStorage = logStorage,
                    onToggleVpn = { enable ->
                        if (enable) {
                            val prep = runCatching { VpnService.prepare(this) }.getOrNull()
                            if (prep != null) {
                                vpnPermissionLauncher.launch(prep)
                            } else {
                                startNetTraceVpnService()
                            }
                        } else {
                            runCatching {
                                startService(Intent(this, NetTraceVpnService::class.java).apply {
                                    action = NetTraceVpnService.ACTION_STOP_VPN
                                })
                            }
                        }
                    },
                    onToggleVpnAutoStop = { enabled ->
                        prefs.edit().putBoolean("vpn_auto_stop_on_exit", enabled).apply()
                        CaptureBus.updateStats { it.copy(vpnAutoStopOnExit = enabled) }
                        if (CaptureBus.stats.value.isVpnActive) {
                            runCatching {
                                startService(Intent(this, NetTraceVpnService::class.java).apply {
                                    action = NetTraceVpnService.ACTION_SET_AUTO_STOP
                                    putExtra(NetTraceVpnService.EXTRA_AUTO_STOP, enabled)
                                })
                            }
                        }
                    },
                    onToggleCapture = { enable ->
                        runCatching {
                            val cur = CaptureBus.stats.value
                            val intent = Intent(this, CaptureForegroundService::class.java).apply {
                                action = if (enable) CaptureForegroundService.ACTION_START else CaptureForegroundService.ACTION_STOP
                                if (enable) {
                                    putExtra(CaptureForegroundService.EXTRA_CAPTURE_HTTP, cur.captureHttp)
                                    putExtra(CaptureForegroundService.EXTRA_CAPTURE_TCP, cur.captureTcp)
                                    putExtra(CaptureForegroundService.EXTRA_CAPTURE_UDP, cur.captureUdp)
                                }
                            }
                            if (enable) {
                                ContextCompat.startForegroundService(this, intent)
                            } else {
                                stopService(intent)
                            }
                        }.onFailure { err ->
                            Toast.makeText(this, "Capture start failed: ${err.message}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onUpdateProtocolFilters = { http, tcp, udp ->
                        prefs.edit()
                            .putBoolean(CaptureForegroundService.EXTRA_CAPTURE_HTTP, http)
                            .putBoolean(CaptureForegroundService.EXTRA_CAPTURE_TCP, tcp)
                            .putBoolean(CaptureForegroundService.EXTRA_CAPTURE_UDP, udp)
                            .apply()
                        CaptureBus.updateStats {
                            it.copy(captureHttp = http, captureTcp = tcp, captureUdp = udp)
                        }
                        if (CaptureBus.stats.value.isCapturing) {
                            runCatching {
                                startService(Intent(this, CaptureForegroundService::class.java).apply {
                                    action = CaptureForegroundService.ACTION_UPDATE_FILTERS
                                    putExtra(CaptureForegroundService.EXTRA_CAPTURE_HTTP, http)
                                    putExtra(CaptureForegroundService.EXTRA_CAPTURE_TCP, tcp)
                                    putExtra(CaptureForegroundService.EXTRA_CAPTURE_UDP, udp)
                                })
                            }
                        }
                    },
                    onSendTestProbe = {
                        runCatching {
                            val intent = Intent(this, CaptureForegroundService::class.java).apply {
                                action = CaptureForegroundService.ACTION_TEST_HTTP_PROBE
                            }
                            startService(intent)
                            Toast.makeText(this, "Sent HTTP test probe via 127.0.0.1:3030", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onSendTcpUdpProbe = {
                        runCatching {
                            val intent = Intent(this, CaptureForegroundService::class.java).apply {
                                action = CaptureForegroundService.ACTION_TEST_TCP_UDP_PROBE
                            }
                            startService(intent)
                            Toast.makeText(this, "Tested TCP :7090 + UDP :5080 relay", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onHotspotTapped = { show ->
                        if (show && !Settings.canDrawOverlays(this)) {
                            requestOverlayPermission()
                        } else {
                            runCatching {
                                val intent = Intent(this, OverlayService::class.java).apply {
                                    action = if (show) OverlayService.ACTION_SHOW_BUTTON else OverlayService.ACTION_HIDE
                                }
                                startService(intent)
                            }
                        }
                    },
                    onToggleEdgeHotspot = { show ->
                        if (show && !Settings.canDrawOverlays(this)) {
                            requestOverlayPermission()
                        } else {
                            runCatching {
                                val intent = Intent(this, OverlayService::class.java).apply {
                                    action = if (show) OverlayService.ACTION_SHOW_EDGE_HOTSPOT else OverlayService.ACTION_HIDE_EDGE_HOTSPOT
                                }
                                startService(intent)
                            }
                        }
                    },
                    onPickOverlayImage = {
                        runCatching { overlayImagePickerLauncher.launch("image/*") }
                    },
                    onResetOverlayImage = {
                        clearCustomOverlayImage()
                    },
                    onToggleOverlayShape = {
                        toggleOverlayShape()
                    }
                )
            }
        }
    }

    private fun saveCustomOverlayImage(uri: Uri) {
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            var sampleSize = 1
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxDim / sampleSize > 1024) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return
            val size = 256
            val minSide = minOf(decoded.width, decoded.height)
            if (minSide <= 0) return
            val cropX = (decoded.width - minSide) / 2
            val cropY = (decoded.height - minSide) / 2
            val square = Bitmap.createBitmap(decoded, cropX, cropY, minSide, minSide)
            val scaled = Bitmap.createScaledBitmap(square, size, size, true)

            val outFile = File(filesDir, "overlay_icon.png")
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.PNG, 95, fos)
            }
            if (square !== decoded) square.recycle()
            if (scaled !== square) scaled.recycle()

            getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("overlay_icon_path", outFile.absolutePath)
                .apply()

            CaptureBus.updateStats { it.copy(customOverlayIconPath = outFile.absolutePath) }
            runCatching {
                startService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_REFRESH_ICON
                })
            }
            Toast.makeText(this, "Overlay image updated!", Toast.LENGTH_SHORT).show()
        } catch (e: Throwable) {
            Toast.makeText(this, "Failed to load image: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearCustomOverlayImage() {
        runCatching { File(filesDir, "overlay_icon.png").delete() }
        getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
            .edit()
            .remove("overlay_icon_path")
            .apply()
        CaptureBus.updateStats { it.copy(customOverlayIconPath = null) }
        runCatching {
            startService(Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_REFRESH_ICON
            })
        }
        Toast.makeText(this, "Restored default LIVE LOG button", Toast.LENGTH_SHORT).show()
    }

    private fun toggleOverlayShape() {
        val next = !CaptureBus.stats.value.overlayCircleShape
        getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("overlay_circle_shape", next)
            .apply()
        CaptureBus.updateStats { it.copy(overlayCircleShape = next) }
        runCatching {
            startService(Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_REFRESH_ICON
            })
        }
    }

    private fun requestOverlayPermission() {
        Toast.makeText(this, "Grant 'Display over other apps' permission to enable Overlay", Toast.LENGTH_LONG).show()
        runCatching {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(permIntent)
        }
    }
}

@Composable
private fun NetPulseApp(
    logStorage: LogStorage,
    onToggleVpn: (Boolean) -> Unit,
    onToggleVpnAutoStop: (Boolean) -> Unit,
    onToggleCapture: (Boolean) -> Unit,
    onUpdateProtocolFilters: (Boolean, Boolean, Boolean) -> Unit,
    onSendTestProbe: () -> Unit,
    onSendTcpUdpProbe: () -> Unit,
    onHotspotTapped: (Boolean) -> Unit,
    onToggleEdgeHotspot: (Boolean) -> Unit,
    onPickOverlayImage: () -> Unit,
    onResetOverlayImage: () -> Unit,
    onToggleOverlayShape: () -> Unit
) {
    var activeTab by remember { mutableIntStateOf(0) }
    var selectedEvent by remember { mutableStateOf<CaptureEvent?>(null) }
    var showQuickUpdateDialog by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = BgCanvas,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BgCanvas)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "FTC CAPTURE",
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                TopBarStatus(onOpenUpdate = { showQuickUpdateDialog = true })
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = SurfaceCard,
                tonalElevation = 0.dp
            ) {
                NavigationBarItem(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    icon = { Icon(Icons.Outlined.Sensors, contentDescription = null) },
                    label = { Text("Capture", fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    icon = { Icon(Icons.Outlined.Terminal, contentDescription = null) },
                    label = { Text("Logs", fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = activeTab == 2,
                    onClick = { activeTab = 2 },
                    icon = { Icon(Icons.Outlined.Code, contentDescription = null) },
                    label = { Text("Decoder", fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = activeTab == 3,
                    onClick = { activeTab = 3 },
                    icon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                    label = { Text("Files", fontSize = 11.sp) }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (activeTab) {
                0 -> CaptureDashboardScreen(
                    logStorage = logStorage,
                    onToggleVpn = onToggleVpn,
                    onToggleVpnAutoStop = onToggleVpnAutoStop,
                    onToggleCapture = onToggleCapture,
                    onUpdateProtocolFilters = onUpdateProtocolFilters,
                    onSendTestProbe = onSendTestProbe,
                    onSendTcpUdpProbe = onSendTcpUdpProbe,
                    onHotspotTapped = onHotspotTapped,
                    onToggleEdgeHotspot = onToggleEdgeHotspot,
                    onPickOverlayImage = onPickOverlayImage,
                    onResetOverlayImage = onResetOverlayImage,
                    onToggleOverlayShape = onToggleOverlayShape,
                    onSelectEvent = { selectedEvent = it }
                )
                1 -> LiveLogsScreen(
                    logStorage = logStorage,
                    onSelectEvent = { selectedEvent = it },
                    onClear = { CaptureBus.clearLogs() }
                )
                2 -> HexDecoderScreen(logStorage = logStorage)
                3 -> FileLogsScreen(logStorage = logStorage)
            }
        }
    }

    selectedEvent?.let { ev ->
        PacketDetailDialog(
            event = ev,
            logStorage = logStorage,
            onDismiss = { selectedEvent = null }
        )
    }

    if (showQuickUpdateDialog) {
        AppUpdateDialog(onDismiss = { showQuickUpdateDialog = false })
    }
}

@Composable
private fun TopBarStatus(onOpenUpdate: () -> Unit) {
    val stats by CaptureBus.stats.collectAsState()
    val updateState by AppUpdateController.state.collectAsState()

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (updateState.updateAvailable) AccentEmerald.copy(alpha = 0.2f) else SurfaceElevated
                )
                .border(
                    1.dp,
                    if (updateState.updateAvailable) AccentEmerald else BorderSubtle,
                    RoundedCornerShape(8.dp)
                )
                .clickable(onClick = onOpenUpdate)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = when {
                    updateState.downloading -> "${updateState.progressPct}%"
                    updateState.updateAvailable -> "Update"
                    else -> "v${BuildConfig.VERSION_NAME}"
                },
                color = if (updateState.updateAvailable || updateState.downloading) AccentEmerald else TextSecondary,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (updateState.updateAvailable) FontWeight.Bold else FontWeight.Normal
            )
        }

        val anyActive = stats.isCapturing || stats.isVpnActive
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (anyActive) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                stats.isPaused -> AccentAmber
                                stats.isVpnActive -> AccentSky
                                else -> AccentEmerald
                            }
                        )
                )
            }
            Text(
                text = when {
                    !anyActive -> "Standby"
                    stats.isPaused -> "Paused"
                    stats.isVpnActive && stats.isCapturing -> "VPN + HTTP"
                    stats.isVpnActive -> "VPN Active"
                    else -> "HTTP Live"
                },
                color = when {
                    !anyActive -> TextSecondary
                    stats.isPaused -> AccentAmber
                    stats.isVpnActive -> AccentSky
                    else -> AccentEmerald
                },
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun AppUpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val updateState by AppUpdateController.state.collectAsState()
    var repoDraft by remember(updateState.githubRepo) { mutableStateOf(updateState.githubRepo) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = {
            Text(
                text = "App Auto-Updater",
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Installed: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = updateState.statusText,
                    color = if (updateState.updateAvailable) AccentEmerald else TextPrimary,
                    fontSize = 12.5.sp
                )
                updateState.errorText?.let { err ->
                    Text(text = err, color = AccentRose, fontSize = 11.5.sp)
                }
                if (updateState.downloading) {
                    LinearProgressIndicator(
                        progress = { updateState.progressPct / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = AccentEmerald,
                        trackColor = SurfaceElevated
                    )
                }
                OutlinedTextField(
                    value = repoDraft,
                    onValueChange = { repoDraft = it },
                    label = { Text("GitHub Repo (owner/repo)", fontSize = 11.sp) },
                    placeholder = { Text("username/ftc-capture", fontSize = 12.sp) },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            if (updateState.updateAvailable || updateState.apkDownloadUrl != null) {
                Button(
                    onClick = {
                        AppUpdateController.downloadAndInstall(context) {
                            Toast.makeText(
                                context,
                                "আপডেট ইনস্টল করতে 'Allow from this source' অন করুন",
                                Toast.LENGTH_LONG
                            ).show()
                            AppUpdateController.openInstallPermissionSettings(context)
                        }
                    },
                    enabled = !updateState.downloading
                ) {
                    Text(
                        text = if (updateState.updateAvailable) "Update Now" else "Download Latest",
                        color = BgCanvas,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            } else {
                Button(
                    onClick = {
                        AppUpdateController.saveGithubRepo(context, repoDraft)
                        AppUpdateController.checkForUpdate(context, manual = true)
                    },
                    enabled = !updateState.checking && !updateState.downloading
                ) {
                    Text(
                        text = if (updateState.checking) "Checking..." else "Check Update",
                        color = BgCanvas,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (updateState.updateAvailable || updateState.apkDownloadUrl != null) {
                    TextButton(
                        onClick = {
                            AppUpdateController.saveGithubRepo(context, repoDraft)
                            AppUpdateController.checkForUpdate(context, manual = true)
                        },
                        enabled = !updateState.checking && !updateState.downloading
                    ) {
                        Text("Recheck", color = AccentSky)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Close", color = TextSecondary)
                }
            }
        }
    )
}

@Composable
private fun CaptureDashboardScreen(
    logStorage: LogStorage,
    onToggleVpn: (Boolean) -> Unit,
    onToggleVpnAutoStop: (Boolean) -> Unit,
    onToggleCapture: (Boolean) -> Unit,
    onUpdateProtocolFilters: (Boolean, Boolean, Boolean) -> Unit,
    onSendTestProbe: () -> Unit,
    onSendTcpUdpProbe: () -> Unit,
    onHotspotTapped: (Boolean) -> Unit,
    onToggleEdgeHotspot: (Boolean) -> Unit,
    onPickOverlayImage: () -> Unit,
    onResetOverlayImage: () -> Unit,
    onToggleOverlayShape: () -> Unit,
    onSelectEvent: (CaptureEvent) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stats by CaptureBus.stats.collectAsState()
    val logs by CaptureBus.recentLogs.collectAsState()
    val updateState by AppUpdateController.state.collectAsState()
    var uptimeSec by remember { mutableLongStateOf(0L) }
    var vpnUptimeSec by remember { mutableLongStateOf(0L) }
    var showRepoEditor by remember { mutableStateOf(false) }
    var showKeyImportDialog by remember { mutableStateOf(false) }
    var repoInput by remember(updateState.githubRepo) { mutableStateOf(updateState.githubRepo) }

    LaunchedEffect(stats.isCapturing, stats.captureStartTimeMs) {
        if (!stats.isCapturing || stats.captureStartTimeMs == 0L) {
            uptimeSec = 0L
        } else {
            while (stats.isCapturing) {
                uptimeSec = (System.currentTimeMillis() - stats.captureStartTimeMs).coerceAtLeast(0L) / 1000L
                delay(1000L)
            }
        }
    }

    LaunchedEffect(stats.isVpnActive, stats.vpnStartTimeMs) {
        if (!stats.isVpnActive || stats.vpnStartTimeMs == 0L) {
            vpnUptimeSec = 0L
        } else {
            while (stats.isVpnActive) {
                vpnUptimeSec = (System.currentTimeMillis() - stats.vpnStartTimeMs).coerceAtLeast(0L) / 1000L
                delay(1000L)
            }
        }
    }

    val heroBorderColor by animateColorAsState(
        targetValue = if (stats.isCapturing) AccentEmerald.copy(alpha = 0.7f) else BorderSubtle,
        label = "heroBorder"
    )
    val vpnBorderColor by animateColorAsState(
        targetValue = if (stats.isVpnActive) AccentSky.copy(alpha = 0.75f) else BorderSubtle,
        label = "vpnBorder"
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        if (updateState.updateAvailable || updateState.downloading) {
            item(key = "update_banner") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(AccentEmerald.copy(alpha = 0.14f))
                        .border(1.dp, AccentEmerald.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "নতুন APK আপডেট পাওয়া গেছে (${updateState.remoteVersionName})",
                                color = AccentEmerald,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = updateState.statusText,
                                color = TextPrimary,
                                fontSize = 11.5.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                AppUpdateController.downloadAndInstall(context) {
                                    Toast.makeText(
                                        context,
                                        "আপডেট ইনস্টল করতে 'Allow from this source' অন করুন",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    AppUpdateController.openInstallPermissionSettings(context)
                                }
                            },
                            enabled = !updateState.downloading,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (updateState.downloading) "${updateState.progressPct}%" else "Update Now",
                                color = BgCanvas,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (updateState.downloading) {
                        LinearProgressIndicator(
                            progress = { updateState.progressPct / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = AccentEmerald,
                            trackColor = SurfaceElevated
                        )
                    }
                }
            }
        }

        item(key = "nettrace_vpn_card") {
            // NetTrace Zero-Lag Passive VpnService Card (UDP + TCP scoped to Free Fire & MAX only)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                if (stats.isVpnActive) Color(0xFF0C1F33) else SurfaceElevated,
                                SurfaceCard
                            )
                        )
                    )
                    .border(1.dp, vpnBorderColor, RoundedCornerShape(16.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (stats.isVpnActive) "NetTrace VPN Active" else "NetTrace Passive VPN",
                            color = TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = "com.dts.freefireth & max · Passive · Zero MITM",
                            color = AccentSky,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        if (stats.isVpnActive) {
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "VPN ${formatDuration(vpnUptimeSec)} · UDP ${stats.udpCount} · TCP ${stats.tcpCount} · TLS ${stats.tlsHttpsCount}",
                                color = AccentEmerald,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    Switch(
                        checked = stats.isVpnActive,
                        onCheckedChange = onToggleVpn,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = BgCanvas,
                            checkedTrackColor = AccentSky
                        )
                    )
                }

                HorizontalDivider(color = BorderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-Stop on Leave Free Fire",
                            color = TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (stats.usageAccessGranted) {
                                "Usage Access granted · instant auto-stop on game exit"
                            } else {
                                "12s idle fallback active · grant Usage Access for instant stop"
                            },
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = stats.vpnAutoStopOnExit,
                        onCheckedChange = onToggleVpnAutoStop,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = BgCanvas,
                            checkedTrackColor = AccentEmerald
                        )
                    )
                }

                if (!stats.usageAccessGranted) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Outlined.Security, contentDescription = null, modifier = Modifier.size(14.dp), tint = AccentAmber)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Grant Usage Access (Optional)", color = AccentAmber, fontSize = 11.5.sp)
                    }
                }
            }
        }

        item {
            // Hero Capture Engine Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                if (stats.isCapturing) Color(0xFF0E231D) else SurfaceElevated,
                                SurfaceCard
                            )
                        )
                    )
                    .border(1.dp, heroBorderColor, RoundedCornerShape(16.dp))
                    .padding(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (stats.isCapturing) "FTC CAPTURE Active" else "FTC CAPTURE Ready",
                            color = TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        val activePortsText = buildList {
                            if (stats.captureHttp) add("HTTP :3030")
                            if (stats.captureTcp) add("TCP :7090/7080")
                            if (stats.captureUdp) add("UDP :5080")
                        }.joinToString(" · ").ifEmpty { "কোনো প্রোটোকল সিলেক্ট করা নেই" }
                        Text(
                            text = activePortsText,
                            color = if (!stats.captureHttp && !stats.captureTcp && !stats.captureUdp) AccentRose else TextSecondary,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (stats.isCapturing) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Uptime ${formatDuration(uptimeSec)} · ${formatBytes(stats.totalBytes)}",
                                color = AccentEmerald,
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    Switch(
                        checked = stats.isCapturing,
                        onCheckedChange = onToggleCapture,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = BgCanvas,
                            checkedTrackColor = AccentEmerald
                        )
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = BorderSubtle)
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "Protocol Mode (আলাদা বা একসাথে ক্যাপচার করুন)",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProtocolToggleCard(
                        label = "HTTP",
                        portHint = ":3030",
                        enabled = stats.captureHttp,
                        accent = AccentEmerald,
                        modifier = Modifier.weight(1f),
                        onClick = { onUpdateProtocolFilters(!stats.captureHttp, stats.captureTcp, stats.captureUdp) }
                    )
                    ProtocolToggleCard(
                        label = "TCP",
                        portHint = ":7090",
                        enabled = stats.captureTcp,
                        accent = AccentAmber,
                        modifier = Modifier.weight(1f),
                        onClick = { onUpdateProtocolFilters(stats.captureHttp, !stats.captureTcp, stats.captureUdp) }
                    )
                    ProtocolToggleCard(
                        label = "UDP",
                        portHint = ":5080",
                        enabled = stats.captureUdp,
                        accent = AccentSky,
                        modifier = Modifier.weight(1f),
                        onClick = { onUpdateProtocolFilters(stats.captureHttp, stats.captureTcp, !stats.captureUdp) }
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val isAll = stats.captureHttp && stats.captureTcp && stats.captureUdp
                    val isOnlyHttp = stats.captureHttp && !stats.captureTcp && !stats.captureUdp
                    val isOnlyTcp = !stats.captureHttp && stats.captureTcp && !stats.captureUdp
                    val isOnlyUdp = !stats.captureHttp && !stats.captureTcp && stats.captureUdp
                    QuickProtocolPresetButton("All", isAll, Modifier.weight(1f)) {
                        onUpdateProtocolFilters(true, true, true)
                    }
                    QuickProtocolPresetButton("HTTP Only", isOnlyHttp, Modifier.weight(1f)) {
                        onUpdateProtocolFilters(true, false, false)
                    }
                    QuickProtocolPresetButton("TCP Only", isOnlyTcp, Modifier.weight(1f)) {
                        onUpdateProtocolFilters(false, true, false)
                    }
                    QuickProtocolPresetButton("UDP Only", isOnlyUdp, Modifier.weight(1f)) {
                        onUpdateProtocolFilters(false, false, true)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = BorderSubtle)
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricItem("HTTP", stats.httpCount.toString(), AccentEmerald)
                    MetricItem("TCP", stats.tcpCount.toString(), AccentAmber)
                    MetricItem("UDP", stats.udpCount.toString(), AccentSky)
                    MetricItem("DECODED", (stats.udpDecodedCount + stats.keysCount).toString(), AccentViolet)
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onSendTestProbe,
                        enabled = stats.isCapturing,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Outlined.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Test HTTP", fontSize = 11.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onSendTcpUdpProbe,
                        enabled = stats.isCapturing,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Outlined.Sensors, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("TCP/UDP", fontSize = 11.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            val cfg = """{"serverLoginUrl":"http://127.0.0.1:3030/","serverUrl":"http://127.0.0.1:3030/","loginServerUrl":"http://127.0.0.1:3030/","contentServerUrl":"http://127.0.0.1:3030/","serverUrlDebug":"http://127.0.0.1:3030/","url":"http://127.0.0.1:3030/","login_url":"http://127.0.0.1:3030/","server_url":"http://127.0.0.1:3030/","server_login_url":"http://127.0.0.1:3030/","content_server_url":"http://127.0.0.1:3030/","resetGuest":false}"""
                            safeCopyToClipboard(context, "localconfig.json", cfg, "Copied full localconfig.json (127.0.0.1:3030)")
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Config", fontSize = 11.sp, maxLines = 1)
                    }
                }
            }
        }

        item {
            // Designated Overlay Trigger Hotspot + Always-on Edge Hotspot
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceCard)
                    .border(
                        1.dp,
                        if (stats.overlayVisible) AccentEmerald else BorderSubtle,
                        RoundedCornerShape(16.dp)
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(SurfaceElevated)
                        .border(
                            1.dp,
                            if (stats.overlayVisible) AccentEmerald.copy(alpha = 0.6f) else BorderSubtle,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { onHotspotTapped(!stats.overlayVisible) }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Overlay Trigger Zone",
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = if (stats.overlayVisible) {
                                "Floating LIVE LOG button is visible. Tap here to hide it."
                            } else {
                                "Tap this designated hotspot to show the floating LIVE LOG button."
                            },
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Icon(
                        imageVector = if (stats.overlayVisible) Icons.Outlined.LayersClear else Icons.Outlined.Layers,
                        contentDescription = null,
                        tint = if (stats.overlayVisible) AccentEmerald else TextSecondary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Screen-Edge Quick Hotspot",
                            color = TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Keep a subtle edge tab over other apps to summon live logs anytime",
                            color = TextSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                    Switch(
                        checked = stats.edgeHotspotVisible,
                        onCheckedChange = onToggleEdgeHotspot,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = BgCanvas,
                            checkedTrackColor = AccentSky
                        )
                    )
                }

                HorizontalDivider(color = BorderSubtle)

                // Custom Overlay Button Image Picker & Shape Control (decoded safely on IO thread)
                val customBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = stats.customOverlayIconPath) {
                    value = withContext(Dispatchers.IO) {
                        stats.customOverlayIconPath?.let { path ->
                            runCatching {
                                val f = File(path)
                                if (!f.exists()) return@let null
                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeFile(path, bounds)
                                var sample = 1
                                val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                                while (maxDim / sample > 256) {
                                    sample *= 2
                                }
                                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                                BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
                            }.getOrNull()
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(if (stats.overlayCircleShape) CircleShape else RoundedCornerShape(10.dp))
                            .background(SurfaceElevated)
                            .border(
                                1.5.dp,
                                AccentEmerald,
                                if (stats.overlayCircleShape) CircleShape else RoundedCornerShape(10.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        val resolvedCustomBitmap = customBitmap
                        if (resolvedCustomBitmap != null) {
                            Image(
                                bitmap = resolvedCustomBitmap,
                                contentDescription = "Overlay Button Image",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = "LOG",
                                color = AccentEmerald,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Custom Overlay Image",
                            color = TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (customBitmap != null) "Custom photo active on overlay button" else "Attach any image instead of default button",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onPickOverlayImage,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(Icons.Outlined.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Pick Image", fontSize = 11.5.sp)
                    }
                    OutlinedButton(
                        onClick = onToggleOverlayShape,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(if (stats.overlayCircleShape) "Circle" else "Square", fontSize = 11.5.sp)
                    }
                    if (stats.customOverlayIconPath != null) {
                        TextButton(onClick = onResetOverlayImage) {
                            Text("Reset", color = AccentRose, fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }

        item {
            // Optional Battery Optimization Bypass (only needed if OEM kills background sockets mid-match)
            val pm = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
            var batteryUnrestricted by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName)) }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceCard)
                    .border(
                        1.dp,
                        if (batteryUnrestricted) AccentEmerald.copy(alpha = 0.55f) else BorderSubtle,
                        RoundedCornerShape(14.dp)
                    )
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (batteryUnrestricted) "Low-Ping Socket Mode: Active" else "Low-Ping Mode (Optional)",
                        color = if (batteryUnrestricted) AccentEmerald else TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (batteryUnrestricted) {
                            "Only prevents socket sleep while Capture is ON. Zero battery impact when OFF."
                        } else {
                            "Safe to keep OFF. Only enable if Xiaomi/Oppo/Vivo throttles ping mid-match."
                        },
                        color = TextSecondary,
                        fontSize = 11.5.sp
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                OutlinedButton(
                    onClick = {
                        batteryUnrestricted = pm.isIgnoringBatteryOptimizations(context.packageName)
                        if (!batteryUnrestricted) {
                            runCatching {
                                val intent = Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            }
                        } else {
                            Toast.makeText(context, "Already enabled", Toast.LENGTH_SHORT).show()
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (batteryUnrestricted) "Active" else "Optional",
                        fontSize = 11.5.sp
                    )
                }
            }
        }

        item {
            // Active Relays, TLS_HTTPS & Session Keys Manager
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceCard)
                    .border(1.dp, BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Keys Manager & TLS Status",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Zero MITM",
                        color = AccentSky,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                TelemetryLine("Online TCP", stats.activeOnlineTarget)
                TelemetryLine("Chat TCP", stats.activeChatTarget)
                TelemetryLine("Match UDP", stats.activeMatchTarget)
                val udpKeyHex = stats.activeUdpKeyHex
                val sessionKeyHex = stats.activeSessionKeyHex
                TelemetryLine(
                    "UDP Key / Mask",
                    if (udpKeyHex != null) "${udpKeyHex.take(12)}… · ${stats.activeUdpMask ?: "auto"}" else "Waiting"
                )
                TelemetryLine(
                    "Session AES",
                    if (sessionKeyHex != null) "${sessionKeyHex.take(16)}…" else "Static Fallback"
                )
                TelemetryLine(
                    "TLS_HTTPS",
                    if (stats.tlsHttpsCount > 0) "${stats.tlsHttpsCount} · ${stats.lastTlsSni ?: "TLS"}" else "Passive SNI"
                )

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showKeyImportDialog = true },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(14.dp), tint = AccentViolet)
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Import Keys", color = AccentViolet, fontSize = 11.5.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    RetroactiveRedecoder.redecodeAll(context, logStorage)
                                }
                                Toast.makeText(
                                    context,
                                    "Re-decoded TCP=${res.tcpDecoded}, UDP=${res.udpDecoded}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(14.dp), tint = AccentEmerald)
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Re-Decode All", color = AccentEmerald, fontSize = 11.5.sp, maxLines = 1)
                    }
                }
            }
        }

        item {
            // 1-Tap GitHub Release APK Auto-Updater Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceCard)
                    .border(
                        1.dp,
                        if (updateState.updateAvailable) AccentEmerald.copy(alpha = 0.65f) else BorderSubtle,
                        RoundedCornerShape(14.dp)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "App Updates (1-Tap APK)",
                            color = TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = updateState.statusText,
                            color = if (updateState.updateAvailable) AccentEmerald else TextSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                    TextButton(
                        onClick = { showRepoEditor = !showRepoEditor },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(if (showRepoEditor) "Hide" else "Repo", color = AccentSky, fontSize = 11.5.sp)
                    }
                }

                if (showRepoEditor || updateState.githubRepo.isBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = repoInput,
                            onValueChange = { repoInput = it },
                            label = { Text("GitHub Repo (owner/repo)", fontSize = 11.sp) },
                            placeholder = { Text("username/ftc-capture", fontSize = 11.5.sp) },
                            singleLine = true,
                            textStyle = LocalTextStyle.current.copy(fontSize = 11.5.sp, fontFamily = FontFamily.Monospace),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                AppUpdateController.saveGithubRepo(context, repoInput)
                                AppUpdateController.checkForUpdate(context, manual = true)
                                showRepoEditor = false
                            },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Save", color = AccentEmerald, fontSize = 11.5.sp)
                        }
                    }
                }

                updateState.errorText?.let { err ->
                    Text(text = err, color = AccentRose, fontSize = 11.sp)
                }

                if (updateState.downloading) {
                    LinearProgressIndicator(
                        progress = { updateState.progressPct / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = AccentEmerald,
                        trackColor = SurfaceElevated
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            if (repoInput.isNotBlank() && repoInput != updateState.githubRepo) {
                                AppUpdateController.saveGithubRepo(context, repoInput)
                            }
                            AppUpdateController.checkForUpdate(context, manual = true)
                        },
                        enabled = !updateState.checking && !updateState.downloading,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = if (updateState.checking) "Checking..." else "Check Update",
                            fontSize = 11.5.sp
                        )
                    }
                    if (updateState.updateAvailable || updateState.apkDownloadUrl != null) {
                        Button(
                            onClick = {
                                AppUpdateController.downloadAndInstall(context) {
                                    Toast.makeText(
                                        context,
                                        "আপডেট ইনস্টল করতে 'Allow from this source' অন করুন",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    AppUpdateController.openInstallPermissionSettings(context)
                                }
                            },
                            enabled = !updateState.downloading,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = when {
                                    updateState.downloading -> "${updateState.progressPct}%"
                                    updateState.updateAvailable -> "Update Now"
                                    else -> "Install Latest"
                                },
                                color = BgCanvas,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Recent Packets (${logs.size})",
                color = TextSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        if (logs.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(SurfaceCard)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Turn on Capture and tap 'Test HTTP' or route traffic to :3030 / :5080.",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            items(logs.take(15), key = { it.id }) { event ->
                PacketLogRow(event = event, pinnedCmds = PinManager.pins.collectAsState().value, onClick = { onSelectEvent(event) })
            }
        }
    }

    if (showKeyImportDialog) {
        SessionKeyImportDialog(
            logStorage = logStorage,
            onDismiss = { showKeyImportDialog = false }
        )
    }
}

@Composable
private fun SessionKeyImportDialog(
    logStorage: LogStorage,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var keyInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = {
            Text(
                text = "Import session_keys.json",
                color = TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Paste session_keys.json (Hex or Base64 key/iv). Existing Lobby TCP & UDP logs will be re-decoded automatically.",
                    color = TextSecondary,
                    fontSize = 11.5.sp
                )
                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text("JSON or key:iv (Hex/Base64)", fontSize = 11.sp) },
                    minLines = 4,
                    maxLines = 8,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && keyInput.isNotBlank(),
                onClick = {
                    busy = true
                    scope.launch {
                        val imported = PacketDecoder.parseAndApplySessionKeys(keyInput)
                        if (imported.isEmpty()) {
                            busy = false
                            Toast.makeText(context, "No valid 16B/32B Hex or Base64 key found", Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        val redecoded = withContext(Dispatchers.IO) {
                            imported.forEach { pair ->
                                val kHex = pair.key.joinToString("") { "%02x".format(it) }
                                val ivHex = pair.iv?.joinToString("") { "%02x".format(it) }.orEmpty()
                                logStorage.appendEntry(
                                    LogStorage.SESSION_KEYS_FILE,
                                    JSONObject().apply {
                                        put("type", "imported_session_key")
                                        put("source", pair.source)
                                        put("key_hex", kHex)
                                        if (ivHex.isNotEmpty()) put("iv_hex", ivHex)
                                    }
                                )
                            }
                            logStorage.flushPending(force = true)
                            RetroactiveRedecoder.redecodeAll(context, logStorage)
                        }
                        CaptureBus.updateStats { st ->
                            st.copy(
                                keysCount = st.keysCount + imported.size,
                                activeSessionKeyHex = PacketDecoder.sessionKey?.joinToString("") { "%02X".format(it) } ?: st.activeSessionKeyHex,
                                activeUdpKeyHex = PacketDecoder.activeUdpKey?.joinToString("") { "%02X".format(it) } ?: st.activeUdpKeyHex
                            )
                        }
                        busy = false
                        Toast.makeText(
                            context,
                            "Applied ${imported.size} key(s) · Re-decoded TCP=${redecoded.tcpDecoded}, UDP=${redecoded.udpDecoded}",
                            Toast.LENGTH_LONG
                        ).show()
                        onDismiss()
                    }
                }
            ) {
                Text(if (busy) "Decoding..." else "Apply & Re-Decode", color = BgCanvas, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )
}

@Composable
private fun TelemetryLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = TextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        Text(
            text = value,
            color = TextPrimary,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MetricItem(label: String, value: String, color: Color) {
    Column {
        Text(text = label, color = TextSecondary, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            color = color,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun ProtocolToggleCard(
    label: String,
    portHint: String,
    enabled: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) accent.copy(alpha = 0.14f) else SurfaceElevated)
            .border(1.dp, if (enabled) accent.copy(alpha = 0.65f) else BorderSubtle, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                color = if (enabled) accent else TextSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (enabled) "ON" else "OFF",
                color = if (enabled) accent else TextSecondary.copy(alpha = 0.7f),
                fontSize = 9.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            text = portHint,
            color = TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun QuickProtocolPresetButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) AccentEmerald.copy(alpha = 0.18f) else SurfaceElevated)
            .border(1.dp, if (selected) AccentEmerald.copy(alpha = 0.6f) else BorderSubtle, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) AccentEmerald else TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LiveLogsScreen(
    logStorage: LogStorage,
    onSelectEvent: (CaptureEvent) -> Unit,
    onClear: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stats by CaptureBus.stats.collectAsState()
    val liveLogs by CaptureBus.recentLogs.collectAsState()
    val pinnedCmds by PinManager.pins.collectAsState()
    var filterTab by remember { mutableStateOf(PacketFilterTab.ALL) }
    var search by remember { mutableStateOf("") }
    var isFrozen by remember { mutableStateOf(false) }
    var frozenSnapshot by remember { mutableStateOf<List<CaptureEvent>>(emptyList()) }
    val listState = rememberLazyListState()

    val sourceLogs = if (isFrozen) frozenSnapshot else liveLogs
    val filtered = remember(sourceLogs, filterTab, pinnedCmds, search) {
        sourceLogs.filter { ev ->
            ev.matchesFilterTab(filterTab, pinnedCmds) &&
                (search.isBlank() ||
                    ev.summary.contains(search, true) ||
                    ev.endpoint.contains(search, true) ||
                    ev.hexPreview.contains(search, true) ||
                    ev.decryptedHex.contains(search, true) ||
                    (ev.actionTag?.contains(search, true) == true) ||
                    (ev.cmdName?.contains(search, true) == true) ||
                    (ev.cmdId?.toString()?.contains(search) == true) ||
                    (ev.decodedMethod?.contains(search, true) == true))
        }
    }

    // Strictly ZERO auto-scroll here so user reading/inspecting position never jumps.

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        // Scrollable category tabs: All, HTTP, Move, Fire, Damage, Zone, Events, Lobby, Ctrl, UDP, TCP, Decoded
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PacketFilterTab.entries.forEach { tab ->
                val active = filterTab == tab
                val tabAccent = when (tab) {
                    PacketFilterTab.HTTP -> AccentEmerald
                    PacketFilterTab.MOVE -> AccentSky
                    PacketFilterTab.FIRE -> AccentAmber
                    PacketFilterTab.DAMAGE -> AccentRose
                    PacketFilterTab.ZONE -> AccentViolet
                    PacketFilterTab.LOBBY -> AccentSky
                    PacketFilterTab.DECODED -> AccentEmerald
                    else -> AccentEmerald
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) tabAccent else SurfaceCard)
                        .border(1.dp, if (active) tabAccent else BorderSubtle, RoundedCornerShape(8.dp))
                        .clickable { filterTab = tab }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = tab.label,
                        color = if (active) BgCanvas else TextPrimary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isFrozen) AccentAmber.copy(alpha = 0.2f) else AccentEmerald.copy(alpha = 0.16f))
                        .border(1.dp, if (isFrozen) AccentAmber else AccentEmerald, RoundedCornerShape(8.dp))
                        .clickable {
                            if (!isFrozen) {
                                frozenSnapshot = liveLogs
                                isFrozen = true
                            } else {
                                isFrozen = false
                                frozenSnapshot = emptyList()
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (isFrozen) "HOLD (${frozenSnapshot.size})" else "LIVE",
                        color = if (isFrozen) AccentAmber else AccentEmerald,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }

                IconButton(
                    onClick = { CaptureBus.updateStats { it.copy(isPaused = !it.isPaused) } },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (stats.isPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                        contentDescription = null,
                        tint = if (stats.isPaused) AccentAmber else TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        PinManager.resetDefaultPins(context)
                        scope.launch(Dispatchers.IO) {
                            RetroactiveRedecoder.refreshPinCategoriesInLogs(context, logStorage)
                        }
                        Toast.makeText(context, "Pins reset to default (101/102/849)", Toast.LENGTH_SHORT).show()
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("Reset Pins (${pinnedCmds.size})", color = AccentViolet, fontSize = 11.sp)
                }
                TextButton(
                    onClick = {
                        frozenSnapshot = emptyList()
                        isFrozen = false
                        onClear()
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("Clear", color = AccentRose, fontSize = 11.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Filter host, path, cmd, tag, hex...", fontSize = 12.5.sp) },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(10.dp))

        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            items(filtered, key = { it.id }) { event ->
                PacketLogRow(event = event, pinnedCmds = pinnedCmds, onClick = { onSelectEvent(event) })
            }
        }
    }
}

@Composable
private fun PacketLogRow(
    event: CaptureEvent,
    pinnedCmds: Map<Int, String> = emptyMap(),
    onClick: () -> Unit
) {
    val effCat = event.effectiveCategory(pinnedCmds)
    val pinTag = event.cmdId?.let { pinnedCmds[it] }
    val protoColor = when {
        effCat == "DAMAGE" -> AccentRose
        effCat == "FIRE" -> AccentAmber
        effCat == "ZONE" -> AccentViolet
        event.protocol == ProtocolType.HTTP -> AccentEmerald
        event.protocol == ProtocolType.TCP -> AccentAmber
        event.protocol == ProtocolType.UDP -> AccentSky
        else -> AccentViolet
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(SurfaceCard)
            .border(1.dp, if (pinTag != null) protoColor.copy(alpha = 0.45f) else BorderSubtle, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = buildString {
                    append("${event.protocol} · ${event.direction} · #${event.seq} · ${event.lengthBytes}B")
                    if (!event.decodedMethod.isNullOrBlank()) append(" · ${event.decodedMethod}")
                },
                color = protoColor,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(protoColor.copy(alpha = 0.16f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = pinTag?.let { "PIN:$it" } ?: (event.actionTag ?: effCat),
                    color = protoColor,
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = event.summary,
            color = TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HexDecoderScreen(logStorage: LogStorage) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hexInput by remember { mutableStateOf("089601120E3132372E302E302E313A353038301A105967267463254445756836255A635E38") }
    var sessionKeyPaste by remember { mutableStateOf("") }
    var showKeyBox by remember { mutableStateOf(false) }
    var decodedFields by remember { mutableStateOf<List<ProtobufField>>(emptyList()) }
    var statusText by remember { mutableStateOf("Paste raw hex bytes and tap Decode.") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Offline Hex & Protobuf Decoder",
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            TextButton(
                onClick = { showKeyBox = !showKeyBox },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(if (showKeyBox) "Hide Keys" else "Session Keys", color = AccentViolet, fontSize = 11.5.sp)
            }
        }

        if (showKeyBox) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(SurfaceCard)
                    .border(1.dp, AccentViolet.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = sessionKeyPaste,
                    onValueChange = { sessionKeyPaste = it },
                    label = { Text("Paste session_keys.json (Hex/B64)", fontSize = 11.sp) },
                    minLines = 2,
                    maxLines = 4,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val imported = PacketDecoder.parseAndApplySessionKeys(sessionKeyPaste)
                        if (imported.isEmpty()) {
                            Toast.makeText(context, "No valid 16B/32B key found", Toast.LENGTH_SHORT).show()
                        } else {
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    RetroactiveRedecoder.redecodeAll(context, logStorage)
                                }
                                Toast.makeText(
                                    context,
                                    "Applied ${imported.size} key(s) · Re-decoded TCP=${res.tcpDecoded}, UDP=${res.udpDecoded}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("Apply & Re-Decode Logs", color = BgCanvas, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { hexInput = "089601120E3132372E302E302E313A353038301A105967267463254445756836255A635E38" },
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Proto Sample", fontSize = 11.5.sp)
            }
            OutlinedButton(
                onClick = { hexInput = "0300000018080112143134382E3232322E36362E32393A3130303031" },
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("0300 Frame", fontSize = 11.5.sp)
            }
        }

        OutlinedTextField(
            value = hexInput,
            onValueChange = { hexInput = it },
            label = { Text("Packet Hex Bytes", fontSize = 12.sp) },
            minLines = 3,
            maxLines = 6,
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
                val clean = hexInput.replace(Regex("[^0-9a-fA-F]"), "")
                if (clean.length < 2 || clean.length % 2 != 0) {
                    statusText = "Invalid hex length."
                    decodedFields = emptyList()
                } else {
                    val bytes = PacketDecoder.hexToBytes(clean)
                    val tcpRes = PacketDecoder.decodeTcpFrame(bytes)
                    val udpRes = PacketDecoder.decodeUdpPacket(bytes)
                    when {
                        tcpRes.tree.isNotEmpty() || !tcpRes.plainText.isNullOrBlank() -> {
                            decodedFields = tcpRes.tree
                            val extra = if (!tcpRes.plainText.isNullOrBlank()) "\n${tcpRes.plainText.take(600)}" else ""
                            statusText = "TCP via ${tcpRes.method ?: "Protobuf"} (${bytes.size}B)$extra"
                        }
                        udpRes.decoded -> {
                            decodedFields = udpRes.tree
                            val orderStr = udpRes.orderId?.let { " · ord=$it" } ?: ""
                            val flagStr = udpRes.flags?.let { " · flags=$it" } ?: ""
                            val extra = if (!udpRes.plainText.isNullOrBlank()) "\n${udpRes.plainText.take(600)}" else ""
                            statusText = "UDP ${udpRes.cmdName} (${udpRes.cmd})$orderStr$flagStr · layout=${udpRes.layout} · CRC7=${if (udpRes.crc7Ok) "OK" else "BAD"} · ${udpRes.method}$extra"
                        }
                        PacketDecoder.isStrictProto(bytes) || PacketDecoder.looksLikeProto(bytes) -> {
                            decodedFields = PacketDecoder.decodeProtobufRecursive(bytes)
                            statusText = "Raw Protobuf (${bytes.size}B)"
                        }
                        PacketDecoder.isPrintableUtf8(bytes, 0.90) -> {
                            decodedFields = emptyList()
                            statusText = "UTF-8/JSON (${bytes.size}B):\n${bytes.toString(Charsets.UTF_8).take(800)}"
                        }
                        else -> {
                            decodedFields = emptyList()
                            statusText = "CRC7=${if (bytes.size >= 8 && (bytes[1].toInt() and 0x7F) == PacketDecoder.crc7(bytes, 2)) "OK" else "N/A"} · Raw ${bytes.size}B"
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text("Decode Packet", color = BgCanvas, fontWeight = FontWeight.SemiBold)
        }

        Text(
            text = statusText,
            color = AccentSky,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace
        )

        if (decodedFields.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceCard)
                    .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ProtobufTreeView(decodedFields)
            }
        }
    }
}

@Composable
private fun ProtobufTreeView(fields: List<ProtobufField>, depth: Int = 0) {
    fields.forEach { f ->
        Text(
            text = "${"  ".repeat(depth)}field ${f.fieldNumber}  ${f.wireType}  ${f.value}",
            color = if (f.wireType == "STRING") AccentEmerald else TextPrimary,
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace
        )
        if (f.nested.isNotEmpty()) {
            ProtobufTreeView(f.nested, depth + 1)
        }
    }
}

private fun safeCopyToClipboard(context: Context, label: String, text: String, toastMessage: String) {
    val safeText = if (text.length > 260_000) text.substring(0, 260_000) else text
    val ok = runCatching {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText(label, safeText))
    }.isSuccess
    Toast.makeText(
        context,
        if (ok) toastMessage else "Clipboard copy failed (too large)",
        Toast.LENGTH_SHORT
    ).show()
}

private class AndroidFtcBridge(private val getBundleFn: () -> String) {
    @JavascriptInterface
    fun getCapturedFilesJson(): String = runCatching { getBundleFn() }.getOrDefault("[]")
}

private class WebViewHolder {
    var instance: WebView? = null
    @Volatile var isReleased: Boolean = false
    @Volatile var authVerifiedOnce: Boolean = false
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SilentAiCookieRefresher(
    serverUrl: String,
    onRefreshed: () -> Unit,
    onFailed: () -> Unit
) {
    val holder = remember { WebViewHolder() }
    val latestOnRefreshed by rememberUpdatedState(onRefreshed)
    val latestOnFailed by rememberUpdatedState(onFailed)
    val cleanBase = serverUrl.trim().trimEnd('/')
    val probeUrl = if (cleanBase.isNotEmpty()) "$cleanBase/api/ai/files-summary" else ""

    LaunchedEffect(probeUrl) {
        if (probeUrl.isEmpty()) {
            latestOnFailed()
            return@LaunchedEffect
        }
        delay(7500L)
        if (!holder.isReleased && !holder.authVerifiedOnce) {
            latestOnFailed()
        }
    }

    if (probeUrl.isNotEmpty()) {
        AndroidView(
            modifier = Modifier
                .size(1.dp)
                .alpha(0f),
            factory = { ctx ->
                runCatching<android.view.View> {
                    WebView(ctx).apply {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.userAgentString = settings.userAgentString
                            .replace("; wv)", ")")
                            .replace("Version/4.0 ", "")
                        webViewClient = object : WebViewClient() {
                            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                holder.isReleased = true
                                holder.instance = null
                                latestOnFailed()
                                return true
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (holder.isReleased || holder.authVerifiedOnce) return
                                if (url != null && url.startsWith(cleanBase) && !url.contains("__cookie_check")) {
                                    runCatching {
                                        view?.evaluateJavascript(
                                            "(function(){try{var t=(document.body&&document.body.innerText)||document.documentElement.textContent||'';return t.indexOf('\"files\"')>=0?'AUTH_OK':'WAIT';}catch(e){return 'WAIT';}})();"
                                        ) { res ->
                                            if (!holder.isReleased && !holder.authVerifiedOnce && res?.contains("AUTH_OK") == true) {
                                                holder.authVerifiedOnce = true
                                                runCatching { cm.flush() }
                                                view?.post {
                                                    if (!holder.isReleased) latestOnRefreshed()
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        holder.isReleased = false
                        holder.authVerifiedOnce = false
                        holder.instance = this
                        loadUrl(probeUrl)
                    }
                }.getOrElse {
                    latestOnFailed()
                    android.widget.FrameLayout(ctx)
                }
            },
            onRelease = { view ->
                holder.isReleased = true
                if (holder.instance === view) holder.instance = null
                (view as? WebView)?.let { wv ->
                    runCatching {
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        wv.stopLoading()
                        wv.loadUrl("about:blank")
                        wv.clearHistory()
                        wv.removeAllViews()
                        wv.destroy()
                    }
                }
            }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun InAppAiWebView(
    serverUrl: String,
    logStorage: LogStorage,
    signInOnlyHint: Boolean,
    onCookiesSynced: () -> Unit,
    onAuthVerified: () -> Unit,
    onSwitchToNative: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val holder = remember { WebViewHolder() }
    var rendererCrashed by remember { mutableStateOf(false) }
    var webViewInitFailed by remember { mutableStateOf(false) }
    var isLoadingPage by remember { mutableStateOf(true) }
    var pageStatusText by remember { mutableStateOf("Connecting...") }
    var blankScreenHint by remember { mutableStateOf<String?>(null) }
    val cleanBase = serverUrl.trim().trimEnd('/')
    val targetUrl = when {
        cleanBase.isEmpty() -> ""
        signInOnlyHint -> "$cleanBase/api/ai/files-summary"
        else -> "$cleanBase/?tab=ai&embed=1"
    }

    val pushBundleToWebView: (WebView?) -> Unit = { targetWv ->
        if (targetWv != null && !signInOnlyHint && !holder.isReleased) {
            scope.launch {
                val bundleStr = withContext(Dispatchers.IO) {
                    runCatching { AiChatController.buildLocalCapturePayload(logStorage).toString() }.getOrDefault("[]")
                }
                if (holder.isReleased || holder.instance !== targetWv) return@launch
                val escaped = JSONObject.quote(bundleStr)
                val js = """
                    (function() {
                      try {
                        var raw = $escaped;
                        try { localStorage.setItem('ftc_apk_bundle', raw); } catch (qe) {}
                        window.postMessage({ type: 'FTC_LOAD_APK_FILES', bundle: raw }, '*');
                      } catch (e) {}
                    })();
                """.trimIndent()
                runCatching {
                    if (!holder.isReleased && holder.instance === targetWv) {
                        targetWv.evaluateJavascript(js, null)
                    }
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(SurfaceCard)
                .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (signInOnlyHint) "Google Sign-In (Auto-returns to Chat)" else "Web AI View",
                    color = AccentSky,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = pageStatusText,
                    color = TextSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(
                    onClick = onSwitchToNative,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("← Chat", color = AccentEmerald, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
                TextButton(
                    onClick = {
                        rendererCrashed = false
                        blankScreenHint = null
                        val wv = holder.instance
                        if (wv != null && targetUrl.isNotEmpty() && !holder.isReleased) {
                            runCatching { wv.loadUrl(targetUrl) }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("Reload", color = TextSecondary, fontSize = 11.sp)
                }
                if (targetUrl.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            runCatching {
                                val openUrl = if (cleanBase.isNotEmpty()) "$cleanBase/?tab=ai" else targetUrl
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(openUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("Browser", color = AccentSky, fontSize = 11.sp)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (targetUrl.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceCard)
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("Tap 'URL' above and set your FTC Studio URL first.", color = TextSecondary, fontSize = 12.5.sp)
            }
        } else if (webViewInitFailed || rendererCrashed) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceCard)
                    .padding(16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (webViewInitFailed) {
                        "এই ফোনের Android WebView চালু হতে সমস্যা হচ্ছে। Browser-এ Sign-In করুন অথবা Chat-এ ফিরে যান।"
                    } else {
                        "WebView renderer reset due to memory."
                    },
                    color = AccentAmber,
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = {
                        webViewInitFailed = false
                        rendererCrashed = false
                        blankScreenHint = null
                    }) {
                        Text("Reload", color = BgCanvas)
                    }
                    OutlinedButton(onClick = onSwitchToNative) {
                        Text("Back to Chat", color = AccentEmerald)
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceCard)
                    .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        runCatching<android.view.View> {
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                setBackgroundColor(0xFF0F1623.toInt())
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, true)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                settings.setSupportMultipleWindows(false)
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.cacheMode = WebSettings.LOAD_DEFAULT
                                settings.userAgentString = settings.userAgentString
                                    .replace("; wv)", ")")
                                    .replace("Version/4.0 ", "")
                                if (!signInOnlyHint) {
                                    addJavascriptInterface(
                                        AndroidFtcBridge {
                                            runCatching { AiChatController.buildLocalCapturePayload(logStorage).toString() }
                                                .getOrDefault("[]")
                                        },
                                        "AndroidFtcBridge"
                                    )
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onCloseWindow(window: WebView?) {
                                        if (!holder.isReleased && targetUrl.isNotEmpty()) {
                                            runCatching { loadUrl(targetUrl) }
                                        }
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                        val u = request?.url ?: return false
                                        val scheme = (u.scheme ?: "").lowercase()
                                        if (scheme == "http" || scheme == "https") {
                                            return false
                                        }
                                        if (scheme == "intent") {
                                            runCatching {
                                                val parsed = Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME)
                                                val fallbackUrl = parsed.getStringExtra("browser_fallback_url")
                                                if (!fallbackUrl.isNullOrBlank()) {
                                                    view?.loadUrl(fallbackUrl)
                                                } else {
                                                    parsed.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    ctx.startActivity(parsed)
                                                }
                                            }
                                            return true
                                        }
                                        runCatching {
                                            ctx.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        }
                                        return true
                                    }

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        super.onPageStarted(view, url, favicon)
                                        if (holder.isReleased) return
                                        isLoadingPage = true
                                        blankScreenHint = null
                                        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: ""
                                        pageStatusText = if (host.isNotEmpty()) "Loading $host..." else "Loading..."
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?
                                    ) {
                                        super.onReceivedError(view, request, error)
                                        if (!holder.isReleased && request?.isForMainFrame == true) {
                                            isLoadingPage = false
                                            blankScreenHint = "Network/Page error: ${error?.description ?: "Failed to load"}"
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        errorResponse: WebResourceResponse?
                                    ) {
                                        super.onReceivedHttpError(view, request, errorResponse)
                                        if (!holder.isReleased && request?.isForMainFrame == true && (errorResponse?.statusCode ?: 200) >= 500) {
                                            isLoadingPage = false
                                            blankScreenHint = "Server returned HTTP ${errorResponse?.statusCode}"
                                        }
                                    }

                                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                        holder.isReleased = true
                                        holder.instance = null
                                        rendererCrashed = true
                                        return true
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        if (holder.isReleased) return
                                        isLoadingPage = false
                                        runCatching { cm.flush() }
                                        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: ""
                                        pageStatusText = if (host.isNotEmpty()) "Loaded: $host" else "Ready"
                                        if (url != null && cleanBase.isNotEmpty()) {
                                            if (url.contains("__auto_close=1")) {
                                                scope.launch {
                                                    delay(450L)
                                                    if (holder.isReleased) return@launch
                                                    runCatching { cm.flush() }
                                                    runCatching { holder.instance?.loadUrl(targetUrl) }
                                                }
                                                return
                                            }
                                            if (!signInOnlyHint && (url == cleanBase || url == "$cleanBase/" || url == "$cleanBase/?tab=ai")) {
                                                runCatching { view?.loadUrl(targetUrl) }
                                                return
                                            }
                                            if (url.startsWith(cleanBase) && !url.contains("__cookie_check")) {
                                                onCookiesSynced()
                                                if (signInOnlyHint) {
                                                    runCatching {
                                                        view?.evaluateJavascript(
                                                            "(function(){try{var t=(document.body&&document.body.innerText)||document.documentElement.textContent||'';return t.indexOf('\"files\"')>=0?'AUTH_OK':'WAIT';}catch(e){return 'WAIT';}})();"
                                                        ) { authRes ->
                                                            if (!holder.isReleased && !holder.authVerifiedOnce && authRes?.contains("AUTH_OK") == true) {
                                                                holder.authVerifiedOnce = true
                                                                runCatching { cm.flush() }
                                                                onCookiesSynced()
                                                                view?.post {
                                                                    if (!holder.isReleased) onAuthVerified()
                                                                }
                                                            }
                                                        }
                                                    }
                                                } else {
                                                    pushBundleToWebView(view)
                                                    scope.launch {
                                                        delay(1800L)
                                                        val wv2 = holder.instance ?: return@launch
                                                        if (holder.isReleased) return@launch
                                                        runCatching {
                                                            wv2.evaluateJavascript(
                                                                "(function(){try{var r=document.getElementById('root');if(r&&r.children.length>0){return 'OK';}var t=(document.body&&document.body.innerText)||'';return t.trim().length>0?'TEXT':'EMPTY';}catch(e){return 'OK';}})();"
                                                            ) { res ->
                                                                if (!holder.isReleased && (res == "\"EMPTY\"" || res == "EMPTY")) {
                                                                    blankScreenHint = "ওয়েব পেজ লোড হয়নি। নিচে Native Chat-এ ফিরে যান অথবা Reload দিন।"
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                holder.isReleased = false
                                holder.authVerifiedOnce = false
                                holder.instance = this
                                loadUrl(targetUrl)
                            }
                        }.getOrElse {
                            webViewInitFailed = true
                            android.widget.FrameLayout(ctx)
                        }
                    },
                    onRelease = { view ->
                        holder.isReleased = true
                        if (holder.instance === view) holder.instance = null
                        (view as? WebView)?.let { wv ->
                            runCatching {
                                (wv.parent as? ViewGroup)?.removeView(wv)
                                wv.stopLoading()
                                wv.removeJavascriptInterface("AndroidFtcBridge")
                                wv.loadUrl("about:blank")
                                wv.clearHistory()
                                wv.removeAllViews()
                                wv.destroy()
                            }
                        }
                    }
                )

                if (isLoadingPage) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter),
                        color = AccentEmerald,
                        trackColor = SurfaceCard
                    )
                }

                if (blankScreenHint != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(BgCanvas.copy(alpha = 0.94f))
                            .padding(20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = blankScreenHint ?: "",
                            color = AccentAmber,
                            fontSize = 12.5.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = onSwitchToNative) {
                                Text("Native Chat-এ যান", color = BgCanvas, fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = {
                                blankScreenHint = null
                                if (targetUrl.isNotEmpty() && !holder.isReleased) {
                                    runCatching { holder.instance?.loadUrl(targetUrl) }
                                }
                            }) {
                                Text("Reload", color = AccentSky, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AiAssistantScreen(logStorage: LogStorage) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val aiState by AiChatController.state.collectAsState()
    val messages = aiState.messages
    val isSending = aiState.isSending
    val streamingMsgId = aiState.streamingMsgId
    val errorText = aiState.errorText
    val needsGoogleSignIn = aiState.needsGoogleSignIn
    val serverUrl = aiState.serverUrl

    var useInAppWebAi by remember { mutableStateOf(false) }
    var signInRequested by remember { mutableStateOf(false) }
    var showServerEditor by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf<List<LogFileInfo>>(emptyList()) }
    var promptInput by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        AiChatController.ensureInitialized(context)
        files = withContext(Dispatchers.IO) { logStorage.listFiles() }
    }

    val copyFilesBundle: () -> Unit = {
        scope.launch {
            val bundle = withContext(Dispatchers.IO) {
                AiChatController.buildLocalCapturePayload(logStorage).toString(2)
            }
            if (bundle.length > 350_000) {
                withContext(Dispatchers.IO) { logStorage.exportAllToDownloads() }
                Toast.makeText(context, "Files too large for clipboard — exported to Downloads/NetPulseLogs!", Toast.LENGTH_LONG).show()
            } else {
                safeCopyToClipboard(context, "FTC_Capture_Bundle", bundle, "Copied 6 capture files bundle")
            }
        }
    }

    val sendPrompt: (String) -> Unit = { text ->
        val clean = text.trim()
        if (clean.isNotEmpty() && !isSending) {
            promptInput = ""
            AiChatController.sendPrompt(context, logStorage, clean)
        }
    }

    LaunchedEffect(messages.size, isSending) {
        val count = messages.size + if (isSending && streamingMsgId == null) 1 else 0
        if (count > 0) {
            runCatching { listState.scrollToItem(count - 1) }
        }
    }

    LaunchedEffect(isSending) {
        while (isSending) {
            delay(450L)
            val cur = AiChatController.state.value
            val count = cur.messages.size + if (cur.streamingMsgId == null) 1 else 0
            if (count > 0) {
                runCatching { listState.scrollToItem(count - 1) }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "FTC AI File Analyst",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Background-persistent chat · survives tab switch",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }
            Row {
                TextButton(
                    onClick = { showServerEditor = !showServerEditor },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("URL", color = TextSecondary, fontSize = 11.sp)
                }
                TextButton(
                    onClick = {
                        if (serverUrl.trim().isBlank()) {
                            showServerEditor = true
                            Toast.makeText(context, "প্রথমে AI সার্ভারের URL দিন", Toast.LENGTH_SHORT).show()
                        } else {
                            signInRequested = !useInAppWebAi
                            useInAppWebAi = !useInAppWebAi
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(if (useInAppWebAi) "Chat" else "Sign In", color = AccentSky, fontSize = 11.sp)
                }
                if (messages.isNotEmpty()) {
                    TextButton(
                        onClick = { AiChatController.clearHistory(context) },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("Clear", color = AccentRose, fontSize = 11.sp)
                    }
                }
                TextButton(
                    onClick = {
                        scope.launch {
                            files = withContext(Dispatchers.IO) { logStorage.listFiles() }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("Refresh", color = AccentEmerald, fontSize = 11.sp)
                }
            }
        }

        if (showServerEditor) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { AiChatController.updateServerUrl(context, it) },
                    label = { Text("Published Studio / Local Server URL", fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontSize = 11.5.sp, fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (aiState.silentAuthRefreshRequested && !useInAppWebAi) {
            SilentAiCookieRefresher(
                serverUrl = serverUrl,
                onRefreshed = { AiChatController.onSilentRefreshSucceeded(context, logStorage) },
                onFailed = { AiChatController.onSilentRefreshFailed() }
            )
        }

        if (useInAppWebAi) {
            InAppAiWebView(
                serverUrl = serverUrl,
                logStorage = logStorage,
                signInOnlyHint = signInRequested,
                onCookiesSynced = { AiChatController.clearAuthError() },
                onAuthVerified = {
                    Toast.makeText(context, "Google Sign-In সম্পন্ন! AI চ্যাট চালু হয়েছে", Toast.LENGTH_SHORT).show()
                    useInAppWebAi = false
                    signInRequested = false
                    AiChatController.retryPendingPromptIfAny(context, logStorage)
                },
                onSwitchToNative = {
                    useInAppWebAi = false
                    signInRequested = false
                }
            )
        } else {

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            files.forEach { info ->
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(SurfaceCard)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = info.fileName.substringBefore("."),
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = info.entryCount.toString(),
                        color = if (info.entryCount > 0) AccentEmerald else TextSecondary,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "এই ফাইলগুলো দিয়ে কী কী বানানো যাবে?",
                "সব ফাইলের বিস্তারিত বিশ্লেষণ দাও",
                "ডিকোড করা ফাইল দেখে সম্পূর্ণ Python স্ক্রিপ্ট বানাও",
                "UDP & TCP প্যাকেট স্ট্রাকচার বুঝিয়ে বলো"
            ).forEach { quick ->
                OutlinedButton(
                    onClick = { sendPrompt(quick) },
                    enabled = !isSending,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(text = quick, fontSize = 11.sp, color = TextPrimary)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (errorText != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(AccentRose.copy(alpha = 0.14f))
                    .border(1.dp, AccentRose.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = errorText,
                    color = AccentRose,
                    fontSize = 11.5.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (needsGoogleSignIn) {
                        Button(
                            onClick = {
                                signInRequested = true
                                useInAppWebAi = true
                            },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "Google Sign-In করুন",
                                color = BgCanvas,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    } else {
                        val lastUserMsg = messages.lastOrNull { it.role == "user" }?.text
                        if (!lastUserMsg.isNullOrBlank()) {
                            Button(
                                onClick = {
                                    AiChatController.clearAuthError()
                                    AiChatController.sendPrompt(context, logStorage, lastUserMsg)
                                },
                                enabled = !isSending,
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "Retry",
                                    color = BgCanvas,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = { copyFilesBundle() },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Copy Files", color = AccentSky, fontSize = 11.sp)
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 6.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SurfaceCard)
                            .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "সবগুলো ক্যাপচার ফাইল AI পড়ে বিশ্লেষণ করতে প্রস্তুত",
                            color = AccentEmerald,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "অন্য ট্যাবে গেলেও AI রিপ্লাই চলতে থাকবে এবং সব চ্যাট হিস্টোরি সেভ থাকবে।",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                items(messages, key = { it.id }) { msg ->
                    val isUser = msg.role == "user"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth(if (isUser) 0.85f else 0.96f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isUser) AccentEmerald.copy(alpha = 0.16f) else SurfaceCard)
                                .border(
                                    1.dp,
                                    if (isUser) AccentEmerald.copy(alpha = 0.45f) else BorderSubtle,
                                    RoundedCornerShape(12.dp)
                                )
                                .padding(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (isUser) "YOU" else "FTC AI",
                                    color = if (isUser) AccentEmerald else AccentSky,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                                if (!isUser) {
                                    Text(
                                        text = "Copy All",
                                        color = TextSecondary,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.clickable {
                                            safeCopyToClipboard(context, "FTC_AI_Reply", msg.text, "Copied full AI reply")
                                        }
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            val showCursor = streamingMsgId == msg.id
                            if (isUser) {
                                Text(
                                    text = msg.text,
                                    color = TextPrimary,
                                    fontSize = 12.5.sp
                                )
                            } else {
                                val segments = remember(msg.text) { parseAiMessageSegments(msg.text) }
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    segments.forEachIndexed { segIdx, seg ->
                                        if (!seg.isCode) {
                                            val suffix = if (showCursor && segIdx == segments.lastIndex) " ▍" else ""
                                            Text(
                                                text = "${seg.content}$suffix",
                                                color = TextPrimary,
                                                fontSize = 12.5.sp
                                            )
                                        } else {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(BgCanvas)
                                                    .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(SurfaceElevated)
                                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = seg.label,
                                                        color = AccentAmber,
                                                        fontSize = 11.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(AccentEmerald.copy(alpha = 0.18f))
                                                            .border(1.dp, AccentEmerald.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                                            .clickable {
                                                                safeCopyToClipboard(
                                                                    context,
                                                                    seg.label,
                                                                    seg.content,
                                                                    "শুধু ${seg.label} কোড কপি হয়েছে!"
                                                                )
                                                            }
                                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                                    ) {
                                                        Text(
                                                            text = "Copy Code",
                                                            color = AccentEmerald,
                                                            fontSize = 10.5.sp,
                                                            fontFamily = FontFamily.Monospace,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .horizontalScroll(rememberScrollState())
                                                        .padding(10.dp)
                                                ) {
                                                    val codeSuffix = if (showCursor && segIdx == segments.lastIndex) "\n▍" else ""
                                                    Text(
                                                        text = "${seg.content}$codeSuffix",
                                                        color = TextPrimary,
                                                        fontSize = 11.sp,
                                                        fontFamily = FontFamily.Monospace
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (isSending && streamingMsgId == null) {
                    item(key = "typing_indicator") {
                        var dotCount by remember { mutableIntStateOf(1) }
                        LaunchedEffect(Unit) {
                            while (true) {
                                delay(350L)
                                dotCount = (dotCount % 3) + 1
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Start
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(SurfaceCard)
                                    .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = (if (aiState.silentAuthRefreshRequested) "Session refreshing" else "FTC AI is typing") + ".".repeat(dotCount),
                                    color = AccentEmerald,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = promptInput,
                onValueChange = { promptInput = it },
                placeholder = { Text("ফাইলগুলো সম্পর্কে প্রশ্ন করুন...", fontSize = 12.5.sp) },
                maxLines = 3,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = { sendPrompt(promptInput) },
                enabled = !isSending && promptInput.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
            ) {
                if (isSending) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BgCanvas)
                } else {
                    Icon(Icons.Outlined.Send, contentDescription = "Send", tint = BgCanvas, modifier = Modifier.size(18.dp))
                }
            }
        }
        }
    }
}

@Composable
private fun FileLogsScreen(logStorage: LogStorage) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<LogFileInfo>>(emptyList()) }
    var viewingFileName by remember { mutableStateOf<String?>(null) }
    var viewingContent by remember { mutableStateOf("") }
    var jsonSearch by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        files = withContext(Dispatchers.IO) { logStorage.listFiles() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Saved JSON Logs",
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row {
                TextButton(onClick = {
                    scope.launch {
                        val count = withContext(Dispatchers.IO) { logStorage.exportAllToDownloads() }
                        Toast.makeText(context, "Exported $count files to Downloads/NetPulseLogs", Toast.LENGTH_LONG).show()
                    }
                }) {
                    Text("Export All", color = AccentSky, fontSize = 12.sp)
                }
                TextButton(onClick = {
                    scope.launch {
                        files = withContext(Dispatchers.IO) { logStorage.listFiles() }
                    }
                }) {
                    Text("Refresh", color = AccentEmerald, fontSize = 12.sp)
                }
            }
        }

        Text(
            text = logStorage.logDir.absolutePath,
            color = TextSecondary,
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(12.dp))

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            items(files, key = { it.fileName }) { info ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(SurfaceCard)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                        .clickable {
                            scope.launch {
                                val raw = withContext(Dispatchers.IO) {
                                    logStorage.readRawJson(info.fileName).take(120_000)
                                }
                                viewingFileName = info.fileName
                                viewingContent = raw
                                jsonSearch = ""
                            }
                        }
                        .padding(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = info.fileName,
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "${info.entryCount} entries · ${formatBytes(info.sizeBytes)}",
                                color = TextSecondary,
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = TextSecondary)
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = BorderSubtle)
                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TextButton(onClick = {
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) { logStorage.exportToDownloads(info.fileName) }
                                }.onSuccess { dest ->
                                    Toast.makeText(context, "Saved to $dest", Toast.LENGTH_SHORT).show()
                                }.onFailure { err ->
                                    Toast.makeText(context, "Export failed: ${err.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) {
                            Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(15.dp), tint = AccentEmerald)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save", color = AccentEmerald, fontSize = 11.5.sp)
                        }

                        TextButton(onClick = {
                            runCatching {
                                val uri = logStorage.getShareUri(info.fileName)
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/json"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share ${info.fileName}"))
                            }
                        }) {
                            Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(15.dp), tint = AccentSky)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Share", color = AccentSky, fontSize = 11.5.sp)
                        }

                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { logStorage.clearFile(info.fileName) }
                                files = withContext(Dispatchers.IO) { logStorage.listFiles() }
                            }
                        }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(15.dp), tint = AccentRose)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Clear", color = AccentRose, fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }
    }

    viewingFileName?.let { fileName ->
        val displayContent = remember(viewingContent, jsonSearch) {
            if (jsonSearch.isBlank()) viewingContent.take(18000)
            else viewingContent.lines().filter { it.contains(jsonSearch, ignoreCase = true) }.joinToString("\n").ifBlank { "No matches for '$jsonSearch'" }
        }
        AlertDialog(
            onDismissRequest = { viewingFileName = null },
            containerColor = SurfaceCard,
            title = {
                Text(text = fileName, color = TextPrimary, fontFamily = FontFamily.Monospace, fontSize = 15.sp)
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = jsonSearch,
                        onValueChange = { jsonSearch = it },
                        placeholder = { Text("Search inside JSON...", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = displayContent,
                            color = TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    safeCopyToClipboard(context, fileName, viewingContent, "Copied $fileName")
                }) {
                    Text("Copy JSON", color = AccentEmerald)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewingFileName = null }) {
                    Text("Close", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun PacketDetailDialog(
    event: CaptureEvent,
    logStorage: LogStorage,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pinnedCmds by PinManager.pins.collectAsState()
    var detailTab by remember { mutableIntStateOf(0) }
    var customPinTag by remember { mutableStateOf("") }
    val effCat = event.effectiveCategory(pinnedCmds)
    val currentPin = event.cmdId?.let { pinnedCmds[it] }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceCard,
        title = {
            Text(
                text = "${event.protocol} #${event.seq} · ${event.direction} (${event.actionTag ?: effCat})",
                color = TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "Overview", 1 to "Hex & Decrypted", 2 to "Raw JSON").forEach { (idx, title) ->
                        val active = detailTab == idx
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (active) AccentEmerald else SurfaceElevated)
                                .clickable { detailTab = idx }
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = title,
                                color = if (active) BgCanvas else TextPrimary,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (detailTab) {
                        0 -> {
                            Text(text = event.summary, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = "Endpoint: ${event.endpoint} · Source: ${event.captureSource}",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Length: ${event.lengthBytes}B · Category: $effCat · Time: ${event.timestamp}",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            event.cmdId?.let { cmd ->
                                Text(
                                    text = "CMD: $cmd (${event.cmdName ?: "cmd_$cmd"})${currentPin?.let { " · Pinned: $it" } ?: ""}",
                                    color = AccentSky,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            event.crc7Ok?.let { ok ->
                                Text(
                                    text = "CRC7 Checksum: ${if (ok) "OK" else "Mismatch"}",
                                    color = if (ok) AccentEmerald else AccentAmber,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            if (event.cmdId != null) {
                                val cmd = event.cmdId
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(SurfaceElevated)
                                        .padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "Pin UDP CMD $cmd:",
                                        color = AccentViolet,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        PinManager.PRESET_TAGS.forEach { tag ->
                                            val isSelected = currentPin == tag
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(if (isSelected) AccentViolet else SurfaceCard)
                                                    .border(1.dp, if (isSelected) AccentViolet else BorderSubtle, RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        PinManager.pinCmd(context, cmd, tag)
                                                        scope.launch(Dispatchers.IO) {
                                                            RetroactiveRedecoder.refreshPinCategoriesInLogs(context, logStorage)
                                                        }
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                Text(
                                                    text = tag,
                                                    color = if (isSelected) BgCanvas else TextPrimary,
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                        if (currentPin != null) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(AccentRose.copy(alpha = 0.2f))
                                                    .clickable {
                                                        PinManager.unpinCmd(context, cmd)
                                                        scope.launch(Dispatchers.IO) {
                                                            RetroactiveRedecoder.refreshPinCategoriesInLogs(context, logStorage)
                                                        }
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                Text("Unpin", color = AccentRose, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                            }
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = customPinTag,
                                            onValueChange = { customPinTag = it },
                                            placeholder = { Text("Custom tag (e.g. KILL_EVT)", fontSize = 10.5.sp) },
                                            singleLine = true,
                                            textStyle = LocalTextStyle.current.copy(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = {
                                                if (customPinTag.isNotBlank()) {
                                                    PinManager.pinCmd(context, cmd, customPinTag)
                                                    customPinTag = ""
                                                    scope.launch(Dispatchers.IO) {
                                                        RetroactiveRedecoder.refreshPinCategoriesInLogs(context, logStorage)
                                                    }
                                                }
                                            }
                                        ) {
                                            Text("Pin", color = AccentEmerald, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                            if (event.protobufTree.isNotEmpty()) {
                                Text("Decoded Protobuf Fields (IEEE-754 f32 hints)", color = AccentAmber, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                ProtobufTreeView(event.protobufTree)
                            }
                        }
                        1 -> {
                            val wire = event.wireHex.ifBlank { event.hexPreview }
                            if (wire.isNotBlank()) {
                                Text("Wire Hex", color = AccentSky, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(text = wire, color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                            if (event.decryptedHex.isNotBlank()) {
                                Text("Decrypted / Plain Hex", color = AccentViolet, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(text = event.decryptedHex, color = TextPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                            if (event.asciiPreview.isNotBlank()) {
                                Text("ASCII / Plain Text Preview", color = AccentEmerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(text = event.asciiPreview, color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                        2 -> {
                            Text(
                                text = event.rawJson.ifBlank { "{}" },
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                safeCopyToClipboard(context, "Packet", event.rawJson.ifBlank { event.wireHex.ifBlank { event.hexPreview } }, "Copied packet data")
            }) {
                Text("Copy", color = AccentSky)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = AccentEmerald)
            }
        }
    )
}

private fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return "%02d:%02d:%02d".format(h, m, s)
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes < 1024 -> "${bytes}B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "%.2f MB".format(bytes / (1024.0 * 1024.0))
    }
}
