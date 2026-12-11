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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

private val BgCanvas = Color(0xFF04070D)
private val SurfaceCard = Color(0xFF080F1C)
private val SurfaceElevated = Color(0xFF0D1729)
private val BorderSubtle = Color(0xFF16263F)
private val AccentEmerald = Color(0xFF00E676)
private val AccentAmber = Color(0xFFFFB300)
private val AccentSky = Color(0xFF00E5FF)
private val AccentViolet = Color(0xFFA78BFA)
private val AccentRose = Color(0xFFFF2E5B)
private val TextPrimary = Color(0xFFF1F6FC)
private val TextSecondary = Color(0xFF7F93B0)
private val HudShape = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp)

private fun Modifier.hudFrame(
    accent: Color,
    cutDp: Float = 12f,
    topColor: Color = Color(0xFF0B1526),
    bottomColor: Color = SurfaceCard
): Modifier = this.drawBehind {
    val cut = cutDp * density
    val w = size.width
    val h = size.height
    val path = Path().apply {
        moveTo(cut, 0f)
        lineTo(w, 0f)
        lineTo(w, h - cut)
        lineTo(w - cut, h)
        lineTo(0f, h)
        lineTo(0f, cut)
        close()
    }
    drawPath(path, Brush.verticalGradient(listOf(topColor, bottomColor)))
    drawPath(path, accent.copy(alpha = 0.34f), style = Stroke(width = 1.dp.toPx()))
    // Subtle luminous top beam
    drawLine(
        brush = Brush.horizontalGradient(
            listOf(accent.copy(alpha = 0.08f), accent.copy(alpha = 0.85f), accent.copy(alpha = 0.14f))
        ),
        start = Offset(cut, 0.5f),
        end = Offset(w, 0.5f),
        strokeWidth = 1.4.dp.toPx()
    )
    val arm = 10.dp.toPx()
    val sw = 1.7.dp.toPx()
    val bc = accent.copy(alpha = 0.92f)
    // Top-left bevel
    drawLine(bc, Offset(cut + arm, 0f), Offset(cut, 0f), sw)
    drawLine(bc, Offset(cut, 0f), Offset(0f, cut), sw)
    drawLine(bc, Offset(0f, cut), Offset(0f, cut + arm), sw)
    // Top-right corner
    drawLine(bc, Offset(w - arm, 0f), Offset(w, 0f), sw)
    drawLine(bc, Offset(w, 0f), Offset(w, arm), sw)
    // Bottom-right bevel
    drawLine(bc, Offset(w, h - cut - arm), Offset(w, h - cut), sw)
    drawLine(bc, Offset(w, h - cut), Offset(w - cut, h), sw)
    drawLine(bc, Offset(w - cut, h), Offset(w - cut - arm, h), sw)
    // Bottom-left corner
    drawLine(bc, Offset(0f, h - arm), Offset(0f, h), sw)
    drawLine(bc, Offset(0f, h), Offset(arm, h), sw)
}

@Composable
private fun TelemetryGridBackdrop() {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val step = 28.dp.toPx()
        val lineColor = Color(0xFF00E5FF).copy(alpha = 0.035f)
        var x = 0f
        while (x < size.width) {
            drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            x += step
        }
        var y = 0f
        while (y < size.height) {
            drawLine(lineColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            y += step
        }
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF00E5FF).copy(alpha = 0.08f), Color.Transparent),
                center = Offset(size.width * 0.85f, size.height * 0.06f),
                radius = size.width * 0.7f
            ),
            center = Offset(size.width * 0.85f, size.height * 0.06f),
            radius = size.width * 0.7f
        )
    }
}

@Composable
private fun NetTraceLogoMark(accent: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val c = Offset(w / 2f, h / 2f)
        val r = w * 0.42f
        drawCircle(accent.copy(alpha = 0.35f), r, c, style = Stroke(width = 1.4.dp.toPx()))
        drawArc(
            color = accent,
            startAngle = -55f,
            sweepAngle = 115f,
            useCenter = false,
            topLeft = Offset(c.x - r, c.y - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        )
        drawCircle(accent.copy(alpha = 0.55f), r * 0.52f, c, style = Stroke(width = 1.dp.toPx()))
        drawCircle(accent, r * 0.2f, c)
    }
}

@Composable
private fun LiveRadarPowerCore(
    active: Boolean,
    accent: Color,
    pps: Int,
    onClick: () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "radarCore")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweep"
    )
    Box(
        modifier = Modifier
            .size(82.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension / 2f - 4.dp.toPx()
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        if (active) accent.copy(alpha = 0.22f) else SurfaceElevated,
                        BgCanvas
                    ),
                    center = c,
                    radius = r
                ),
                radius = r,
                center = c
            )
            drawCircle(accent.copy(alpha = if (active) 0.32f else 0.2f), r, c, style = Stroke(1.2.dp.toPx()))
            val innerR = r - 7.dp.toPx()
            rotate(if (active) -angle * 0.5f else 0f, c) {
                drawCircle(
                    color = accent.copy(alpha = if (active) 0.4f else 0.16f),
                    radius = innerR,
                    center = c,
                    style = Stroke(
                        width = 1.2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    )
                )
            }
            if (active) {
                rotate(angle, c) {
                    drawArc(
                        color = accent,
                        startAngle = -90f,
                        sweepAngle = 92f,
                        useCenter = false,
                        topLeft = Offset(c.x - r, c.y - r),
                        size = Size(r * 2f, r * 2f),
                        style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        color = accent.copy(alpha = 0.5f),
                        startAngle = 90f,
                        sweepAngle = 55f,
                        useCenter = false,
                        topLeft = Offset(c.x - r, c.y - r),
                        size = Size(r * 2f, r * 2f),
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Outlined.PowerSettingsNew,
                contentDescription = if (active) "Stop VPN" else "Start VPN",
                tint = if (active) accent else TextSecondary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = if (active) "$pps/s" else "START",
                color = if (active) TextPrimary else TextSecondary,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun LiveThroughputWave(
    samples: List<Int>,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.fillMaxWidth().height(36.dp)) {
        val n = samples.size.coerceAtLeast(1)
        val gap = 3.dp.toPx()
        val barW = ((size.width - gap * (n - 1)) / n).coerceAtLeast(2f)
        val baseline = size.height - 2.dp.toPx()
        val usable = (size.height - 4.dp.toPx()).coerceAtLeast(2f)
        drawLine(BorderSubtle.copy(alpha = 0.8f), Offset(0f, baseline), Offset(size.width, baseline), 1f)
        drawLine(BorderSubtle.copy(alpha = 0.4f), Offset(0f, baseline - usable * 0.5f), Offset(size.width, baseline - usable * 0.5f), 1f)
        val maxVal = (samples.maxOrNull() ?: 0).coerceAtLeast(8).toFloat()
        val brush = Brush.verticalGradient(listOf(accent.copy(alpha = 0.85f), accent.copy(alpha = 0.14f)))
        samples.forEachIndexed { idx, v ->
            val x = idx * (barW + gap)
            if (v <= 0) {
                drawRect(accent.copy(alpha = 0.2f), Offset(x, baseline - 1.5.dp.toPx()), Size(barW, 1.5.dp.toPx()))
            } else {
                val h = usable * (v / maxVal).coerceIn(0.12f, 1f)
                val top = baseline - h
                drawRect(brush, Offset(x, top), Size(barW, h))
                drawRect(accent, Offset(x, top), Size(barW, 1.8.dp.toPx().coerceAtMost(h)))
            }
        }
    }
}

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
            val autoStop = prefs.getBoolean("vpn_auto_stop_on_exit", false)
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
        val savedVpnAutoStop = prefs.getBoolean("vpn_auto_stop_on_exit", false)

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

    val shellStats by CaptureBus.stats.collectAsState()
    val shellAccent = when {
        shellStats.isVpnActive -> AccentSky
        shellStats.isCapturing -> AccentEmerald
        else -> AccentSky.copy(alpha = 0.7f)
    }

    Scaffold(
        containerColor = BgCanvas,
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().background(Color(0xF004070D))) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        NetTraceLogoMark(accent = shellAccent)
                        Text(
                            text = "FTC CAPTURE",
                            color = TextPrimary,
                            fontSize = 16.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.6.sp
                        )
                    }
                    TopBarStatus(onOpenUpdate = { showQuickUpdateDialog = true })
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, shellAccent.copy(alpha = 0.55f), BorderSubtle)
                            )
                        )
                )
            }
        },
        bottomBar = {
            val navItems = listOf(
                Triple(0, "Capture", Icons.Outlined.Sensors),
                Triple(1, "Logs", Icons.Outlined.Terminal),
                Triple(2, "Decoder", Icons.Outlined.Code),
                Triple(3, "Files", Icons.Outlined.FolderOpen)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xF5050A14))
                    .navigationBarsPadding()
            ) {
                HorizontalDivider(color = BorderSubtle, thickness = 1.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    navItems.forEach { (idx, label, icon) ->
                        val selected = activeTab == idx
                        val tint = if (selected) AccentSky else TextSecondary
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable { activeTab = idx },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(if (selected) 34.dp else 0.dp)
                                    .height(2.dp)
                                    .background(if (selected) AccentSky else Color.Transparent)
                            )
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = label,
                                    color = tint,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(BgCanvas)
                .padding(padding)
        ) {
            TelemetryGridBackdrop()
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

    var ppsHistory by remember { mutableStateOf(List(28) { 0 }) }
    var livePps by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        var prevTotal = -1L
        var prevMs = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            val cur = CaptureBus.stats.value
            val total = cur.httpCount.toLong() + cur.tcpCount.toLong() + cur.udpCount.toLong()
            val rate = if (prevTotal >= 0L && total >= prevTotal) {
                val dt = (now - prevMs).coerceAtLeast(150L)
                (((total - prevTotal) * 1000L) / dt).toInt()
            } else 0
            prevTotal = total
            prevMs = now
            livePps = rate
            ppsHistory = ppsHistory.drop(1) + rate
            delay(420L)
        }
    }

    val heroBorderColor by animateColorAsState(
        targetValue = if (stats.isCapturing) AccentEmerald else BorderSubtle,
        label = "heroBorder"
    )
    val vpnBorderColor by animateColorAsState(
        targetValue = if (stats.isVpnActive) AccentSky else BorderSubtle,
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
            Spacer(modifier = Modifier.height(6.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .hudFrame(
                        accent = if (stats.isVpnActive) AccentSky else Color(0xFF28436B),
                        cutDp = 14f,
                        topColor = if (stats.isVpnActive) Color(0xFF071B2E) else Color(0xFF0A1424),
                        bottomColor = SurfaceCard
                    )
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = if (stats.isVpnActive) "● VPN TUNNEL LOCKED" else "○ PASSIVE VPN CORE",
                            color = if (stats.isVpnActive) AccentSky else TextSecondary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (stats.isVpnActive) "NetTrace Active" else "NetTrace VPN",
                            color = TextPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = "freefireth · freefiremax · Zero MITM",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = if (stats.isVpnActive) {
                                "Uptime ${formatDuration(vpnUptimeSec)} · TLS ${stats.tlsHttpsCount} · ${formatBytes(stats.totalBytes)}"
                            } else {
                                "Tap core ring to arm UDP & TCP capture"
                            },
                            color = if (stats.isVpnActive) AccentEmerald else TextSecondary.copy(alpha = 0.85f),
                            fontSize = 10.8.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    LiveRadarPowerCore(
                        active = stats.isVpnActive,
                        accent = if (stats.isVpnActive) AccentSky else Color(0xFF3E6396),
                        pps = livePps,
                        onClick = { onToggleVpn(!stats.isVpnActive) }
                    )
                }

                // Live real-packet oscilloscope waveform
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Throughput",
                            color = TextSecondary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "$livePps pkt/s",
                            color = if (livePps > 0) AccentSky else TextSecondary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    LiveThroughputWave(
                        samples = ppsHistory,
                        accent = if (stats.isVpnActive) AccentSky else if (stats.isCapturing) AccentEmerald else Color(0xFF36547D)
                    )
                }

                HorizontalDivider(color = BorderSubtle)

                // Clean unboxed 4-column tabular telemetry strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    listOf(
                        Triple("HTTP", stats.httpCount, AccentEmerald),
                        Triple("TCP", stats.tcpCount, AccentAmber),
                        Triple("UDP", stats.udpCount, AccentSky),
                        Triple("DECODED", stats.udpDecodedCount + stats.keysCount, AccentViolet)
                    ).forEach { (lbl, value, col) ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = lbl,
                                color = TextSecondary,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "$value",
                                color = col,
                                fontSize = 16.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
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
                                "60s idle fallback active · optional, off by default"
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
            // Hero HTTP Proxy Capture Engine Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .hudFrame(
                        accent = if (stats.isCapturing) AccentEmerald else Color(0xFF28436B),
                        cutDp = 12f,
                        topColor = if (stats.isCapturing) Color(0xFF061E17) else Color(0xFF0A1424),
                        bottomColor = SurfaceCard
                    )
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
    val cmdStats by CaptureBus.cmdStats.collectAsState()
    val cmdBaseline by CaptureBus.cmdBaseline.collectAsState()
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

        if (filterTab == PacketFilterTab.DAMAGE) {
            val candidates = remember(cmdStats, cmdBaseline, pinnedCmds) {
                val base = cmdBaseline
                cmdStats.values
                    .filter { it.cmdId >= 6 && pinnedCmds[it.cmdId] != "DAMAGE" }
                    .mapNotNull { st ->
                        val delta = if (base != null) st.count - (base[st.cmdId] ?: 0) else st.count
                        if (base != null && delta <= 0) null else (st to delta)
                    }
                    .sortedWith(
                        compareByDescending<Pair<UdpCmdStat, Int>> {
                            it.first.category == "EVENTS" || it.first.category == "FIRE"
                        }.thenBy { it.second }.thenByDescending { it.first.lastSeenMs }
                    )
                    .take(8)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1A1020))
                    .border(1.dp, Color(0xFF4C1D35), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "DAMAGE CMD FINDER",
                        color = AccentRose,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(AccentRose)
                                .clickable { CaptureBus.markCmdBaseline() }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (cmdBaseline == null) "MARK" else "RE-MARK",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (cmdBaseline != null) {
                            Text(
                                text = "Reset",
                                color = TextSecondary,
                                fontSize = 10.sp,
                                modifier = Modifier.clickable { CaptureBus.clearCmdBaseline() }
                            )
                        }
                    }
                }
                Text(
                    text = when {
                        cmdStats.isEmpty() -> "Damage ট্যাবে শুধু আপনার পিন করা আসল CMD দেখায়। ম্যাচে ঢুকে ডেমেজ দিলে এখানে CMD আসবে।"
                        cmdBaseline == null -> "আগে MARK চাপুন → এনিমিকে ডেমেজ দিন → নতুন যে CMD (+Δ) আসবে সেটার +DMG ট্যাপ করুন।"
                        else -> "MARK চালু আছে — এখন ডেমেজ দিন; নতুন আসা CMD গুলো উপরে (+Δ) দেখাবে।"
                    },
                    color = TextSecondary,
                    fontSize = 11.sp
                )
                candidates.forEach { (st, delta) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(SurfaceCard)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${st.cmdName} · ${st.direction} · ${st.lastLen}B · ${if (cmdBaseline != null) "+$delta" else "×${st.count}"}",
                            color = if (cmdBaseline != null) AccentAmber else TextPrimary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(AccentRose)
                                .clickable {
                                    PinManager.pinCmd(context, st.cmdId, "DAMAGE")
                                    scope.launch(Dispatchers.IO) {
                                        RetroactiveRedecoder.refreshPinCategoriesInLogs(context, logStorage)
                                    }
                                    Toast.makeText(context, "Pinned ${st.cmdName} as DAMAGE", Toast.LENGTH_SHORT).show()
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "+DMG",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (filtered.isEmpty()) {
            val pinnedDmg = pinnedCmds.filterValues { it == "DAMAGE" }.keys
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 28.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = when {
                        filterTab == PacketFilterTab.DAMAGE && pinnedDmg.isEmpty() ->
                            "এখনো কোনো DAMAGE CMD পিন করা হয়নি — উপরের +DMG দিয়ে পিন করুন।"
                        filterTab == PacketFilterTab.DAMAGE ->
                            "পিন করা CMD (${pinnedDmg.joinToString(", ")}) — পরবর্তী ডেমেজ প্যাকেটের অপেক্ষায়..."
                        else -> "No ${filterTab.label} packets captured yet."
                    },
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            }
        } else {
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
