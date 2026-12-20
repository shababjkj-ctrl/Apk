package com.nettrace.vpncapture

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.Manifest
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.nettrace.vpncapture.databinding.ActivityMainBinding
import com.nettrace.vpncapture.databinding.ItemPacketBinding
import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.model.DecodedPacket
import com.nettrace.vpncapture.model.DecoderConfig
import com.nettrace.vpncapture.model.Direction
import com.nettrace.vpncapture.model.ProtoField
import com.nettrace.vpncapture.model.ProtocolType
import com.nettrace.vpncapture.overlay.OverlayControlService
import com.nettrace.vpncapture.root.RootCaManager
import com.nettrace.vpncapture.root.RootTlsMitmProxy
import com.nettrace.vpncapture.shizuku.ShizukuBridge
import com.nettrace.vpncapture.storage.CaptureStore
import com.nettrace.vpncapture.ui.TelemetryScopeView
import com.nettrace.vpncapture.vpn.NetTraceVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var layoutManager: LinearLayoutManager
    private val adapter = PacketAdapter { showPacketDetails(it) }
    private var currentFilter = FilterMode.ALL
    private var searchQuery = ""
    private val baselineCmdCounts = HashMap<String, Int>()
    private var feedFrozen = false
    private var isRvTouching = false
    private var isRvScrolling = false
    private var isDetailDialogOpen = false
    private var pendingFeedUpdate: List<DecodedPacket>? = null
    private var pendingDownloadFile: File? = null
    private var pendingInstallApk: File? = null
    private var activeInstallApk: File? = null
    private var installReceiverRegistered = false
    private var statusPulseAnim: ObjectAnimator? = null

    private val updaterPrefs by lazy {
        getSharedPreferences("nettrace_updater", Context.MODE_PRIVATE)
    }

    private fun isUiAlive(): Boolean = !isFinishing && !isDestroyed

    private companion object {
        const val ACTION_APK_INSTALL_STATUS = "com.nettrace.vpncapture.ACTION_APK_INSTALL_STATUS"
    }

    private val apkInstallReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_APK_INSTALL_STATUS) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    if (confirmIntent != null) {
                        try {
                            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(confirmIntent)
                        } catch (_: Exception) {
                            activeInstallApk?.let { launchLegacyApkInstallerIntent(it) }
                        }
                    } else {
                        activeInstallApk?.let { launchLegacyApkInstallerIntent(it) }
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    activeInstallApk = null
                    Toast.makeText(this@MainActivity, "Update installed successfully!", Toast.LENGTH_LONG).show()
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    activeInstallApk = null
                    Toast.makeText(this@MainActivity, "Update installation cancelled", Toast.LENGTH_SHORT).show()
                }
                PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                    activeInstallApk = null
                    showSignatureConflictDialog(msg)
                }
                else -> {
                    val fallbackApk = activeInstallApk
                    activeInstallApk = null
                    if (fallbackApk != null && fallbackApk.exists()) {
                        Toast.makeText(
                            this@MainActivity,
                            "Retrying with system package installer...",
                            Toast.LENGTH_SHORT
                        ).show()
                        launchLegacyApkInstallerIntent(fallbackApk)
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "Install failed${if (msg.isNotBlank()) ": $msg" else ""}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private enum class FilterMode(val label: String) {
        ALL("All"),
        MOVE("Move"),
        FIRE("Fire"),
        DAMAGE("Damage"),
        SKILL("Skill"),
        ZONE("Zone"),
        EVENTS("Events"),
        LOBBY("Lobby"),
        CONTROL("Control"),
        UDP("UDP"),
        TCP("TCP"),
        HTTP("HTTP"),
        DECODED("Decoded")
    }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            startVpnService()
        } else {
            Toast.makeText(this, "VPN permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            startOverlayService()
        } else {
            Toast.makeText(this, "Overlay permission is needed for floating monitor", Toast.LENGTH_SHORT).show()
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* continue regardless */ }

    private val legacyStorageLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val single = pendingDownloadFile
            if (single != null) {
                downloadSingleFile(single)
            } else {
                downloadAllFiles()
            }
        } else {
            Toast.makeText(this, "Storage permission needed to save to Downloads", Toast.LENGTH_SHORT).show()
        }
        pendingDownloadFile = null
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val src = pendingDownloadFile
        pendingDownloadFile = null
        if (uri != null && src != null && src.exists()) {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            src.inputStream().use { inp -> inp.copyTo(out) }
                        }
                        true
                    } catch (_: Exception) {
                        false
                    }
                }
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "Saved ${src.name}" else "Could not write file",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        consumePendingApkAndInstall(showDeniedToast = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CaptureStore.init(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        registerInstallStatusReceiver()
        cleanupOldUpdateFilesOnLaunch()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        layoutManager = LinearLayoutManager(this)
        binding.rvPackets.layoutManager = layoutManager
        binding.rvPackets.itemAnimator = null
        binding.rvPackets.setHasFixedSize(false)
        binding.rvPackets.adapter = adapter

        binding.rvPackets.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> isRvTouching = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isRvTouching = false
                    flushPendingMainFeed()
                }
            }
            false
        }
        binding.rvPackets.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                isRvScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                if (!isRvScrolling) {
                    flushPendingMainFeed()
                }
            }
        })

        binding.btnToggleVpn.setOnClickListener {
            if (CaptureStore.isVpnRunning) {
                stopVpnService()
            } else {
                maybePromptAutoStopThenStartVpn()
            }
        }

        binding.btnUpdateApp.setOnClickListener { handleUpdateAppClick() }
        binding.btnRootSetup.setOnClickListener { showRootSetupDialog() }
        binding.btnOverlay.setOnClickListener { toggleOverlayButton() }
        binding.btnSavedFiles.setOnClickListener { showCaptureFilesDialog() }
        binding.btnDownloadAll.setOnClickListener { showCaptureFilesDialog() }
        binding.btnAutoStop.setOnClickListener { handleAutoStopSetup() }
        binding.btnKeys.setOnClickListener { showKeysDialog() }
        binding.btnClear.setOnClickListener {
            val pinCount = CaptureStore.cmdLabelsFlow.value.size
            if (pinCount == 0) {
                CaptureStore.clear()
                ProtocolDecoder.resetSessionHints()
                pendingFeedUpdate = null
                Toast.makeText(this, "Cleared all capture files", Toast.LENGTH_SHORT).show()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Clear Captures")
                    .setMessage("You currently have $pinCount pinned CMD tag(s). Resetting pins removes any manual DAMAGE/FIRE/MOVE/ZONE labels.")
                    .setPositiveButton("Clear Captures Only") { _, _ ->
                        CaptureStore.clear()
                        ProtocolDecoder.resetSessionHints()
                        pendingFeedUpdate = null
                        Toast.makeText(this, "Cleared capture files", Toast.LENGTH_SHORT).show()
                    }
                    .setNeutralButton("Clear + Reset Pins") { _, _ ->
                        CaptureStore.clearCmdLabels(this)
                        CaptureStore.clear()
                        ProtocolDecoder.resetSessionHints()
                        pendingFeedUpdate = null
                        Toast.makeText(this, "Cleared captures and pinned CMD tags", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }

        binding.btnFeedHold.setOnClickListener {
            feedFrozen = !feedFrozen
            binding.btnFeedHold.text = if (feedFrozen) "LIVE" else "HOLD"
            binding.btnFeedHold.setBackgroundResource(
                if (feedFrozen) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected
            )
            binding.btnFeedHold.setTextColor(
                if (feedFrozen) Color.parseColor("#34D399") else Color.parseColor("#FBBF24")
            )
            if (!feedFrozen) {
                applyFilter(CaptureStore.packetFeed.value, forceReset = true)
            }
        }

        binding.btnCmdHunter.setOnClickListener { showCmdHunterDialog() }
        binding.btnClearSearch.setOnClickListener {
            binding.etSearchPacket.setText("")
        }
        binding.etSearchPacket.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                binding.btnClearSearch.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                applyFilter(CaptureStore.packetFeed.value, forceReset = true)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.mainTelemetryScope.mode = TelemetryScopeView.Mode.HUD_SCOPE

        binding.filterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val selectedId = checkedIds.firstOrNull() ?: R.id.chipAll
            currentFilter = when (selectedId) {
                R.id.chipMove -> FilterMode.MOVE
                R.id.chipFire -> FilterMode.FIRE
                R.id.chipDamage -> FilterMode.DAMAGE
                R.id.chipSkill -> FilterMode.SKILL
                R.id.chipZone -> FilterMode.ZONE
                R.id.chipEvents -> FilterMode.EVENTS
                R.id.chipLobby -> FilterMode.LOBBY
                R.id.chipControl -> FilterMode.CONTROL
                R.id.chipUdp -> FilterMode.UDP
                R.id.chipTcp -> FilterMode.TCP
                R.id.chipHttp -> FilterMode.HTTP
                R.id.chipDecoded -> FilterMode.DECODED
                else -> FilterMode.ALL
            }
            updateFilterChipStyles(selectedId)
            applyFilter(CaptureStore.packetFeed.value, forceReset = true)
        }
        updateFilterChipStyles(R.id.chipAll)

        lifecycleScope.launch {
            CaptureStore.vpnRunningState.collectLatest {
                updateToggleUi()
            }
        }

        lifecycleScope.launch {
            CaptureStore.liveRate.collectLatest { rate ->
                binding.mainTelemetryScope.updateRate(rate.pps, rate.kbPerSec)
            }
        }

        lifecycleScope.launch {
            CaptureStore.packetPulseFlow.collect { pulse ->
                binding.mainTelemetryScope.pushPacketPulse(pulse.isUdp, pulse.isC2s, pulse.length, pulse.decoded)
            }
        }

        lifecycleScope.launch {
            CaptureStore.packetFeed.collectLatest { list ->
                if (!feedFrozen) {
                    applyFilter(list, forceReset = false)
                }
            }
        }

        lifecycleScope.launch {
            CaptureStore.cmdLabelsFlow.collectLatest {
                applyFilter(CaptureStore.packetFeed.value, forceReset = false)
            }
        }

        lifecycleScope.launch {
            CaptureStore.stats.collectLatest { s ->
                binding.tvStatUdp.text = s.udpCount.toString()
                binding.tvStatTcp.text = s.tcpCount.toString()
                binding.tvStatHttp.text = s.httpCount.toString()
                binding.tvStatDecoded.text = s.decodedCount.toString()
                binding.tvStatBytes.text = "%.1f KB".format(s.totalBytes / 1024.0)
            }
        }

        lifecycleScope.launch {
            CaptureStore.isOverlayRunning.collectLatest {
                updateOverlayButtonUi()
            }
        }

        lifecycleScope.launch {
            CaptureStore.isRootActive.collectLatest {
                updateRootButtonUi()
            }
        }

        lifecycleScope.launch {
            CaptureStore.isLocalConfigActive.collectLatest {
                updateRootButtonUi()
            }
        }

        lifecycleScope.launch {
            CaptureStore.mitmDecryptCount.collectLatest {
                updateRootButtonUi()
            }
        }

        lifecycleScope.launch {
            CaptureStore.lastError.collectLatest { err ->
                if (!err.isNullOrBlank()) {
                    Toast.makeText(this@MainActivity, err, Toast.LENGTH_LONG).show()
                }
            }
        }

        lifecycleScope.launch {
            CaptureStore.sessionKeyCount.collectLatest { updateKeysButtonUi() }
        }
        lifecycleScope.launch {
            CaptureStore.udpKeyCount.collectLatest { updateKeysButtonUi() }
        }
        lifecycleScope.launch {
            CaptureStore.tlsFlowCount.collectLatest { updateKeysButtonUi() }
        }

        updateToggleUi()
        updateAutoStopUi()
        updateOverlayButtonUi()
        updateRootButtonUi()
        probeRootStatusAsync()
        ShizukuBridge.registerBinderObserver {
            if (isUiAlive()) {
                updateRootButtonUi()
            }
        }

        if (intent?.getBooleanExtra(OverlayControlService.EXTRA_AUTO_START_VPN, false) == true) {
            requestAndStartVpn()
        }
    }

    private fun probeRootStatusAsync() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    RootCaManager.inspectRootStatus(this@MainActivity)
                } catch (_: Exception) {
                }
            }
            if (isUiAlive()) {
                updateRootButtonUi()
                updateAutoStopUi()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(OverlayControlService.EXTRA_AUTO_START_VPN, false) && !CaptureStore.isVpnRunning) {
            requestAndStartVpn()
        }
    }

    override fun onResume() {
        super.onResume()
        updateToggleUi()
        updateAutoStopUi()
        updateOverlayButtonUi()
        updateRootButtonUi()
        probeRootStatusAsync()
        updateKeysButtonUi()
        consumePendingApkAndInstall(showDeniedToast = false)
    }

    override fun onDestroy() {
        ShizukuBridge.unregisterBinderObserver()
        statusPulseAnim?.cancel()
        statusPulseAnim = null
        if (installReceiverRegistered) {
            try {
                unregisterReceiver(apkInstallReceiver)
            } catch (_: Exception) {
            }
            installReceiverRegistered = false
        }
        super.onDestroy()
    }

    private fun updateKeysButtonUi() {
        val sk = CaptureStore.sessionKeyCount.value
        val uk = CaptureStore.udpKeyCount.value
        if (sk > 0 || uk > 0) {
            binding.btnKeys.text = "KEYS (S:$sk U:$uk)"
            binding.btnKeys.setTextColor(
                if (sk > 0) Color.parseColor("#34D399") else Color.parseColor("#FBBF24")
            )
        } else {
            binding.btnKeys.text = "KEYS"
            binding.btnKeys.setTextColor(Color.parseColor("#E2E8F0"))
        }
    }

    private fun updateFilterChipStyles(selectedId: Int) {
        val chips = listOf(
            binding.chipAll, binding.chipMove, binding.chipFire, binding.chipDamage,
            binding.chipSkill, binding.chipZone, binding.chipEvents, binding.chipLobby,
            binding.chipControl, binding.chipUdp, binding.chipTcp, binding.chipHttp,
            binding.chipDecoded
        )
        for (chip in chips) {
            val active = chip.id == selectedId
            chip.chipStrokeColor = ColorStateList.valueOf(
                Color.parseColor(if (active) "#22D3EE" else "#162C4A")
            )
            chip.chipBackgroundColor = ColorStateList.valueOf(
                Color.parseColor(if (active) "#0C2A38" else "#060D1A")
            )
            chip.setTextColor(Color.parseColor(if (active) "#22D3EE" else "#94A3B8"))
        }
    }

    private fun flushPendingMainFeed(force: Boolean = false) {
        if (feedFrozen || isRvTouching || isRvScrolling || isDetailDialogOpen) return
        val pending = pendingFeedUpdate
        if (pending != null) {
            pendingFeedUpdate = null
            applyFilter(pending, forceReset = force)
        } else if (force) {
            applyFilter(CaptureStore.packetFeed.value, forceReset = true)
        }
    }

    private fun applyFilter(list: List<DecodedPacket>, forceReset: Boolean) {
        if (!forceReset && (isRvTouching || isRvScrolling || isDetailDialogOpen)) {
            pendingFeedUpdate = list
            return
        }
        pendingFeedUpdate = null

        val byTab = when (currentFilter) {
            FilterMode.ALL -> list
            FilterMode.MOVE -> list.filter { it.category == "MOVE" }
            FilterMode.FIRE -> list.filter { it.category == "FIRE" }
            FilterMode.DAMAGE -> list.filter { it.category == "DAMAGE" }
            FilterMode.SKILL -> list.filter { it.category == "SKILL" }
            FilterMode.ZONE -> list.filter { it.category == "ZONE" }
            FilterMode.EVENTS -> list.filter { it.category == "GAME_EVENT" }
            FilterMode.LOBBY -> list.filter { it.category == "LOBBY_TCP" }
            FilterMode.CONTROL -> list.filter { it.category == "MATCH_CONTROL" || it.category == "NOISE_CONTROL" }
            FilterMode.UDP -> list.filter { it.protocol == ProtocolType.UDP }
            FilterMode.TCP -> list.filter { it.protocol == ProtocolType.TCP }
            FilterMode.HTTP -> list.filter { it.protocol == ProtocolType.HTTP }
            FilterMode.DECODED -> list.filter { it.decoded }
        }
        val filtered = if (searchQuery.isBlank()) {
            byTab
        } else {
            byTab.filter { matchesSearchQuery(it, searchQuery) }
        }
        binding.tvEmptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        if (filtered.isEmpty()) {
            binding.tvEmptyState.text = when {
                searchQuery.isNotBlank() ->
                    "No packets matching \"$searchQuery\" in ${currentFilter.label}.\nTap ✕ to clear search or switch to All."
                currentFilter == FilterMode.ALL ->
                    "No Free Fire packets captured yet.\nTap Start Capture to inspect live UDP, TCP & HTTP traffic via VPN."
                else ->
                    "No ${currentFilter.label} packets captured yet.\nSwitch tabs or play in a Free Fire match while VPN is active."
            }
        }

        val firstPos = layoutManager.findFirstVisibleItemPosition()
        val firstView = if (firstPos != RecyclerView.NO_POSITION) layoutManager.findViewByPosition(firstPos) else null
        val topOffset = firstView?.top ?: 0

        adapter.submit(filtered)

        if ((forceReset || (firstPos == 0 && topOffset == 0)) && filtered.isNotEmpty()) {
            layoutManager.scrollToPositionWithOffset(0, 0)
        }
    }

    private fun toggleOverlayButton() {
        if (CaptureStore.isOverlayRunning.value) {
            stopService(Intent(this, OverlayControlService::class.java).apply {
                action = OverlayControlService.ACTION_HIDE
            })
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            if (RootCaManager.cachedHasRoot()) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        RootCaManager.grantAppPermissionsViaRoot(this@MainActivity)
                    }
                    if (!isUiAlive()) return@launch
                    if (Settings.canDrawOverlays(this@MainActivity)) {
                        Toast.makeText(this@MainActivity, "HUD Overlay granted via Root (su)!", Toast.LENGTH_SHORT).show()
                        startOverlayService()
                        return@launch
                    }
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    overlayPermissionLauncher.launch(intent)
                }
                return
            }
            if (ShizukuBridge.isShizukuReady(this)) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        ShizukuBridge.grantOverlayViaShizuku(this@MainActivity)
                    }
                    if (!isUiAlive()) return@launch
                    if (Settings.canDrawOverlays(this@MainActivity)) {
                        Toast.makeText(this@MainActivity, "HUD Overlay granted via Shizuku!", Toast.LENGTH_SHORT).show()
                        startOverlayService()
                    } else {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                        overlayPermissionLauncher.launch(intent)
                    }
                }
                return
            }
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
        } else {
            startOverlayService()
        }
    }

    private fun startOverlayService() {
        val intent = Intent(this, OverlayControlService::class.java).apply {
            action = OverlayControlService.ACTION_SHOW
        }
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Could not start HUD: ${e.message ?: "Restricted"}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateOverlayButtonUi() {
        if (CaptureStore.isOverlayRunning.value) {
            binding.btnOverlay.text = "HUD ON"
            binding.btnOverlay.setTextColor(Color.parseColor("#34D399"))
            binding.btnOverlay.setBackgroundResource(R.drawable.bg_tab_selected)
        } else {
            binding.btnOverlay.text = "HUD"
            binding.btnOverlay.setTextColor(Color.parseColor("#22D3EE"))
            binding.btnOverlay.setBackgroundResource(R.drawable.bg_cyber_outline)
        }
    }

    private fun updateRootButtonUi() {
        val sysCa = try {
            RootCaManager.isSystemCaPresentOnDevice(this)
        } catch (_: Exception) {
            false
        }
        val userCa = try {
            !sysCa && RootCaManager.isUserCaInstalled(this)
        } catch (_: Exception) {
            false
        }
        val anyCa = sysCa || userCa
        val mitmActive = CaptureStore.isRootActive.value
        val localCfgActive = CaptureStore.isLocalConfigActive.value
        val localCfgEnabled = RootCaManager.isLocalConfigRelayEnabled(this)
        val enabled = RootCaManager.isRootHttpsEnabled(this)
        val shizukuAlive = ShizukuBridge.isBinderAlive()
        val shizukuReady = ShizukuBridge.isShizukuReady(this)
        val hasRoot = RootCaManager.cachedHasRoot()
        when {
            localCfgActive && mitmActive -> {
                val count = CaptureStore.mitmDecryptCount.value
                binding.btnRootSetup.text = if (count > 0) "RELAY+TLS:$count" else "RELAY+TLS ●"
                binding.btnRootSetup.setTextColor(Color.parseColor("#34D399"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_tab_selected)
            }
            localCfgActive -> {
                binding.btnRootSetup.text = "LOCAL RELAY ●"
                binding.btnRootSetup.setTextColor(Color.parseColor("#34D399"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_tab_selected)
            }
            mitmActive -> {
                val count = CaptureStore.mitmDecryptCount.value
                val prefix = when {
                    sysCa || hasRoot -> "ROOT TLS"
                    userCa -> "VPN TLS"
                    else -> "SNI+HTTP"
                }
                binding.btnRootSetup.text = if (count > 0) "$prefix:$count" else "$prefix ●"
                binding.btnRootSetup.setTextColor(Color.parseColor(if (anyCa) "#34D399" else "#22D3EE"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_tab_selected)
            }
            sysCa && enabled -> {
                binding.btnRootSetup.text = "ROOT CA ●"
                binding.btnRootSetup.setTextColor(Color.parseColor("#34D399"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_tab_selected)
            }
            hasRoot -> {
                binding.btnRootSetup.text = "ROOT READY"
                binding.btnRootSetup.setTextColor(Color.parseColor("#34D399"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_cyber_outline)
            }
            shizukuReady && userCa && enabled -> {
                binding.btnRootSetup.text = "SHIZUKU+CA ●"
                binding.btnRootSetup.setTextColor(Color.parseColor("#22D3EE"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_tab_selected)
            }
            shizukuReady -> {
                binding.btnRootSetup.text = "SHIZUKU VPN ●"
                binding.btnRootSetup.setTextColor(Color.parseColor("#22D3EE"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_tab_selected)
            }
            shizukuAlive && !shizukuReady -> {
                binding.btnRootSetup.text = "SHIZUKU ?"
                binding.btnRootSetup.setTextColor(Color.parseColor("#FBBF24"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_cyber_outline)
            }
            userCa && enabled -> {
                binding.btnRootSetup.text = "USER CA ●"
                binding.btnRootSetup.setTextColor(Color.parseColor("#22D3EE"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_tab_selected)
            }
            localCfgEnabled -> {
                binding.btnRootSetup.text = "LEGACY CFG ●"
                binding.btnRootSetup.setTextColor(Color.parseColor("#FBBF24"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_cyber_outline)
            }
            anyCa -> {
                binding.btnRootSetup.text = if (sysCa) "ROOT OFF" else "USER OFF"
                binding.btnRootSetup.setTextColor(Color.parseColor("#FBBF24"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_cyber_outline)
            }
            else -> {
                binding.btnRootSetup.text = "ROOT / CA"
                binding.btnRootSetup.setTextColor(Color.parseColor("#F472B6"))
                binding.btnRootSetup.setBackgroundResource(R.drawable.bg_cyber_outline)
            }
        }
    }

    private fun showRootSetupDialog() {
        val dp = resources.displayMetrics.density
        val pad = (14 * dp).toInt()
        val gap = (8 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#0B1324"))
        }

        val tvStatus = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Color.parseColor("#93C5FD"))
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            setBackgroundResource(R.drawable.bg_stat_tile)
            text = "Checking Pure VPN, Shizuku (Non-Root) & CA status..."
        }
        root.addView(tvStatus)

        val swRootHttps = SwitchMaterial(this).apply {
            text = "Port 443 TLS MITM (Root CA or optional Non-Root User CA)"
            isChecked = RootCaManager.isRootHttpsEnabled(this@MainActivity)
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            setPadding(0, gap, 0, (4 * dp).toInt())
        }
        root.addView(swRootHttps)

        val swAutoBypass = SwitchMaterial(this).apply {
            text = "Auto-Bypass SSL-Pinned Hosts (keeps game online)"
            isChecked = RootCaManager.isAutoBypassPinnedEnabled(this@MainActivity)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            setPadding(0, 0, 0, (4 * dp).toInt())
        }
        root.addView(swAutoBypass)

        val swLocalConfig = SwitchMaterial(this).apply {
            text = "Shizuku LocalConfig Relay (redirects supported login/HTTP APIs without CA)"
            isChecked = RootCaManager.isLocalConfigRelayEnabled(this@MainActivity)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            setPadding(0, 0, 0, gap)
        }
        root.addView(swLocalConfig)

        fun refreshStatusAsync() {
            lifecycleScope.launch {
                val (st, shizukuSt) = withContext(Dispatchers.IO) {
                    RootCaManager.inspectRootStatus(this@MainActivity) to
                        ShizukuBridge.inspectStatus(this@MainActivity)
                }
                if (!isUiAlive()) return@launch
                val mitmCount = CaptureStore.mitmDecryptCount.value
                val pinned = RootTlsMitmProxy.getPinnedBypassList()
                val lcLive = CaptureStore.isLocalConfigActive.value
                val lcSummary = CaptureStore.localConfigSummary.value
                val usageGranted = hasUsageAccess()
                val overlayGranted = Settings.canDrawOverlays(this@MainActivity)
                val batteryOk = ShizukuBridge.isIgnoringBatteryOptimizations(this@MainActivity)
                val shizukuText = when {
                    shizukuSt.binderAlive && shizukuSt.permissionGranted ->
                        "GRANTED (UID ${shizukuSt.uid} · Pure VPN Helper)"
                    shizukuSt.binderAlive ->
                        "RUNNING (Tap GRANT SHIZUKU below)"
                    shizukuSt.installed ->
                        "Installed (Start Shizuku via Wireless Debugging)"
                    else ->
                        "Not installed (Optional on Non-Root)"
                }
                tvStatus.text = buildString {
                    appendLine("Capture Engine : Pure VPN TUN (Zero Game File Edits)")
                    appendLine("Non-Root VPN   : Match UDP + TCP Relay + TLS SNI + HTTP")
                    appendLine("Shizuku Mode   : $shizukuText")
                    appendLine("VPN Helpers    : Auto-Stop=${if (usageGranted) "ON" else "OFF"} · HUD=${if (overlayGranted) "ON" else "OFF"} · No-Kill=${if (batteryOk) "ON" else "OFF"}")
                    appendLine("User CA Store  : ${if (st.userCaInstalled) "INSTALLED (Non-Root HTTPS MITM)" else "Not installed (SNI + UDP/TCP work without CA)"}")
                    appendLine("Root Shell (su): ${if (st.hasRoot) "GRANTED (${st.suDetail})" else "NOT DETECTED (Non-Root phone)"}")
                    if (st.hasRoot || st.systemCaInstalled || st.apexCaInstalled) {
                        appendLine("/system CA     : ${if (st.systemCaInstalled) "INSTALLED" else "Not installed"}")
                    }
                    if (st.hasRoot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        appendLine("Conscrypt APEX : ${if (st.apexCaInstalled) "MOUNTED (Android 14+)" else "Not mounted"}")
                    }
                    if (st.magiskModuleInstalled) {
                        appendLine("Magisk/KSU Mod : ACTIVE (Persists on reboot)")
                    }
                    if (lcLive || RootCaManager.isLocalConfigRelayEnabled(this@MainActivity)) {
                        appendLine("LocalConfig Relay: ${if (lcLive) "LIVE ($lcSummary)" else "ARMED (Starts with VPN)"}")
                    }
                    val mitmMode = when {
                        !CaptureStore.isRootActive.value -> "Standby"
                        st.systemCaInstalled || st.apexCaInstalled -> "LIVE · Full System CA MITM"
                        st.userCaInstalled -> "LIVE · Non-Root User CA MITM + SNI"
                        else -> "LIVE · SNI + HTTP Inspect (Install User CA for MITM)"
                    }
                    appendLine("TLS MITM Flows : $mitmCount decrypted ($mitmMode)")
                    if (pinned.isNotEmpty()) {
                        append("Pinned Bypassed: ${pinned.joinToString(", ")}")
                    } else {
                        append("Pinned Bypassed: 0 hosts")
                    }
                }
                swLocalConfig.isChecked = RootCaManager.isLocalConfigRelayEnabled(this@MainActivity)
                updateRootButtonUi()
                updateAutoStopUi()
            }
        }

        fun makeActionBtn(label: String, textHex: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                typeface = Typeface.MONOSPACE
                textSize = 10f
                setTextColor(Color.parseColor(textHex))
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_cyber_outline)
                setPadding((8 * dp).toInt(), (9 * dp).toInt(), (8 * dp).toInt(), (9 * dp).toInt())
                setOnClickListener { onClick() }
            }
        }

        // Row 0: Non-Root Shizuku Pure VPN Helper controls (zero game-file modifications)
        val row0 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (6 * dp).toInt())
        }
        val btnGrantShizuku = makeActionBtn("GRANT SHIZUKU (NON-ROOT)", "#22D3EE") {
            val st = ShizukuBridge.inspectStatus(this)
            when {
                !st.binderAlive -> {
                    if (st.installed) {
                        ShizukuBridge.openShizukuApp(this)
                        Toast.makeText(
                            this,
                            "Start Shizuku via Wireless Debugging, then come back & tap GRANT SHIZUKU",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        Toast.makeText(
                            this,
                            "Install the Shizuku app first, start it with Wireless Debugging, then tap GRANT SHIZUKU",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                st.permissionGranted -> {
                    tvStatus.text = "Granting Auto-Stop, Floating HUD & Battery No-Kill via Shizuku UID 2000..."
                    lifecycleScope.launch {
                        val res = withContext(Dispatchers.IO) {
                            ShizukuBridge.grantVpnHelperPermissions(this@MainActivity)
                        }
                        if (!isUiAlive()) return@launch
                        val uid = ShizukuBridge.getShizukuUid()
                        Toast.makeText(
                            this@MainActivity,
                            "Shizuku UID $uid ready! Auto-Stop=${if (usageGrantedOrOk(res.usageOk)) "ON" else "OFF"}, HUD=${if (overlayGrantedOrOk(res.overlayOk)) "ON" else "OFF"}, No-Kill=${if (res.batteryOk) "ON" else "OFF"}",
                            Toast.LENGTH_LONG
                        ).show()
                        refreshStatusAsync()
                    }
                }
                else -> {
                    tvStatus.text = "Requesting Shizuku permission..."
                    ShizukuBridge.requestPermission { granted ->
                        if (!isUiAlive()) return@requestPermission
                        if (granted) {
                            lifecycleScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    ShizukuBridge.grantVpnHelperPermissions(this@MainActivity)
                                }
                                if (!isUiAlive()) return@launch
                                val uid = ShizukuBridge.getShizukuUid()
                                Toast.makeText(
                                    this@MainActivity,
                                    "Shizuku UID $uid granted! Auto-Stop=${if (usageGrantedOrOk(res.usageOk)) "ON" else "OFF"}, HUD=${if (overlayGrantedOrOk(res.overlayOk)) "ON" else "OFF"}, No-Kill=${if (res.batteryOk) "ON" else "OFF"}",
                                    Toast.LENGTH_LONG
                                ).show()
                                refreshStatusAsync()
                            }
                        } else {
                            Toast.makeText(this, "Shizuku permission denied", Toast.LENGTH_SHORT).show()
                            refreshStatusAsync()
                        }
                    }
                }
            }
        }
        val btnOpenShizuku = makeActionBtn("OPEN SHIZUKU", "#A78BFA") {
            if (!ShizukuBridge.openShizukuApp(this)) {
                Toast.makeText(this, "Shizuku app is not installed on this phone", Toast.LENGTH_LONG).show()
            }
        }
        row0.addView(btnGrantShizuku, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f).apply {
            marginEnd = (6 * dp).toInt()
        })
        row0.addView(btnOpenShizuku, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f))
        root.addView(row0)

        val btnRootAutoSetup = makeActionBtn("ROOT AUTO SETUP (SU: CA + PERMS + GAME RESTART)", "#34D399") {
            tvStatus.text = "Running Root Auto-Setup (System/APEX CA + Magisk Module + Permissions)..."
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    RootCaManager.ensureRootReady(this@MainActivity, restartGameIfMounted = true)
                }
                if (!isUiAlive()) return@launch
                if (res.success) {
                    swRootHttps.isChecked = true
                    RootTlsMitmProxy.clearPinnedBypass()
                }
                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                refreshStatusAsync()
            }
        }
        val rowRootTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (6 * dp).toInt())
            addView(btnRootAutoSetup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(rowRootTop)

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (6 * dp).toInt())
        }
        val btnInstallCa = makeActionBtn("MOUNT SYSTEM CA (SU)", "#22D3EE") {
            tvStatus.text = "Requesting su & mounting System/APEX CA store..."
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    RootCaManager.installCaToSystemStore(this@MainActivity)
                }
                if (!isUiAlive()) return@launch
                if (res.success) {
                    RootCaManager.setRootHttpsEnabled(this@MainActivity, true)
                    swRootHttps.isChecked = true
                    RootTlsMitmProxy.clearPinnedBypass()
                }
                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                refreshStatusAsync()
            }
        }
        val btnRemoveCa = makeActionBtn("REMOVE SYSTEM CA", "#FCA5A5") {
            tvStatus.text = "Removing NetTrace System CA & module..."
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    RootCaManager.removeCaFromSystemStore(this@MainActivity)
                }
                if (!isUiAlive()) return@launch
                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                refreshStatusAsync()
            }
        }
        row1.addView(btnInstallCa, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
            marginEnd = (6 * dp).toInt()
        })
        row1.addView(btnRemoveCa, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f))
        root.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (4 * dp).toInt())
        }
        val btnExportCrt = makeActionBtn("EXPORT CA (.CRT)", "#22D3EE") {
            lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    RootCaManager.exportCaToDownloads(this@MainActivity)
                }
                Toast.makeText(
                    this@MainActivity,
                    if (saved != null) "Saved $saved" else "Failed to export NetTrace_RootCA.crt",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        val btnClearPinned = makeActionBtn("RESET PINNED CACHE", "#FBBF24") {
            RootTlsMitmProxy.clearPinnedBypass()
            Toast.makeText(this, "Pinned bypass list cleared — next HTTPS retries MITM", Toast.LENGTH_SHORT).show()
            refreshStatusAsync()
        }
        row2.addView(btnExportCrt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = (6 * dp).toInt()
        })
        row2.addView(btnClearPinned, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row2)

        val btnInstallUserCa = makeActionBtn("INSTALL USER CA (NON-ROOT VPN)", "#60A5FA") {
            lifecycleScope.launch {
                val savedPath = withContext(Dispatchers.IO) {
                    RootCaManager.exportCaToDownloads(this@MainActivity)
                }
                RootCaManager.setRootHttpsEnabled(this@MainActivity, true)
                swRootHttps.isChecked = true
                try {
                    startActivity(RootCaManager.buildUserCaInstallIntent(this@MainActivity))
                    Toast.makeText(
                        this@MainActivity,
                        if (savedPath != null) "Select CA certificate (${savedPath})" else "Confirm User CA install",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    } catch (_: Exception) {
                    }
                    Toast.makeText(
                        this@MainActivity,
                        if (savedPath != null) "Open Security > Install CA Certificate > select $savedPath" else "Open Security Settings to install CA",
                        Toast.LENGTH_LONG
                    ).show()
                }
                refreshStatusAsync()
            }
        }
        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (2 * dp).toInt(), 0, (4 * dp).toInt())
            addView(btnInstallUserCa, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(row3)

        val scroll = ScrollView(this).apply { addView(root) }

        AlertDialog.Builder(this)
            .setTitle("Pure VPN · Shizuku & CA Setup")
            .setView(scroll)
            .setPositiveButton("Save Settings") { _, _ ->
                RootCaManager.setLocalConfigRelayEnabled(this, swLocalConfig.isChecked)
                RootCaManager.setRootHttpsEnabled(this, swRootHttps.isChecked)
                RootCaManager.setAutoBypassPinnedEnabled(this, swAutoBypass.isChecked)
                updateRootButtonUi()
                Toast.makeText(
                    this,
                    if (CaptureStore.isVpnRunning) "Saved (restart capture to apply toggle)" else "Capture settings saved",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Close", null)
            .show()

        refreshStatusAsync()
    }

    private fun usageGrantedOrOk(cmdOk: Boolean): Boolean = cmdOk || hasUsageAccess()

    private fun overlayGrantedOrOk(cmdOk: Boolean): Boolean = cmdOk || Settings.canDrawOverlays(this)

    private fun maybePromptAutoStopThenStartVpn() {
        val prefs = getSharedPreferences("nettrace_prefs", MODE_PRIVATE)
        lifecycleScope.launch {
            val rootCheck = withContext(Dispatchers.IO) {
                try {
                    val st = RootCaManager.inspectRootStatus(this@MainActivity)
                    if (!st.hasRoot) {
                        Pair<Boolean, String?>(false, null)
                    } else {
                        val needsMount = !st.systemCaInstalled && !st.apexCaInstalled
                        val needsPerms = !hasUsageAccess() ||
                            !Settings.canDrawOverlays(this@MainActivity) ||
                            !ShizukuBridge.isIgnoringBatteryOptimizations(this@MainActivity)
                        if (needsPerms) {
                            RootCaManager.grantAppPermissionsViaRoot(this@MainActivity)
                        }
                        var msg: String? = null
                        if (needsMount) {
                            val res = RootCaManager.installCaToSystemStore(this@MainActivity)
                            if (res.success) {
                                RootCaManager.setRootHttpsEnabled(this@MainActivity, true)
                                RootTlsMitmProxy.clearPinnedBypass()
                                RootCaManager.forceStopGameViaRoot()
                                msg = "Root System CA mounted & permissions granted! Starting capture..."
                            }
                        } else if (!RootCaManager.isRootHttpsEnabled(this@MainActivity)) {
                            RootCaManager.setRootHttpsEnabled(this@MainActivity, true)
                        }
                        Pair<Boolean, String?>(true, msg)
                    }
                } catch (_: Exception) {
                    Pair<Boolean, String?>(false, null)
                }
            }
            if (!isUiAlive()) return@launch
            if (rootCheck.first) {
                updateAutoStopUi()
                updateRootButtonUi()
                rootCheck.second?.let {
                    Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show()
                }
                requestAndStartVpn()
                return@launch
            }
            continueNonRootStartFlow(prefs)
        }
    }

    private fun continueNonRootStartFlow(prefs: android.content.SharedPreferences) {
        if (!hasUsageAccess() || !ShizukuBridge.isIgnoringBatteryOptimizations(this)) {
            if (ShizukuBridge.isShizukuReady(this)) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        ShizukuBridge.grantVpnHelperPermissions(this@MainActivity)
                    }
                    if (!isUiAlive()) return@launch
                    updateAutoStopUi()
                    maybeWarnNonRootCaThenStartVpn(prefs)
                }
                return
            }
            if (!hasUsageAccess() && !prefs.getBoolean("usage_prompt_dismissed", false)) {
                AlertDialog.Builder(this)
                    .setTitle("Enable Auto Game-Exit Stop?")
                    .setMessage("Grant Usage Access (or tap ROOT / CA to auto-grant via Root/Shizuku) so NetTrace VPN automatically stops after you exit Free Fire.")
                    .setPositiveButton("Enable Auto-Stop") { _, _ ->
                        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }
                    .setNegativeButton("Continue Anyway") { _, _ ->
                        prefs.edit().putBoolean("usage_prompt_dismissed", true).apply()
                        maybeWarnNonRootCaThenStartVpn(prefs)
                    }
                    .show()
                return
            }
        }
        maybeWarnNonRootCaThenStartVpn(prefs)
    }

    private fun maybeWarnNonRootCaThenStartVpn(prefs: android.content.SharedPreferences) {
        lifecycleScope.launch {
            val anyCa = withContext(Dispatchers.IO) {
                try {
                    RootCaManager.isAnyCaInstalled(this@MainActivity)
                } catch (_: Exception) {
                    false
                }
            }
            if (!isUiAlive()) return@launch
            if (!anyCa && !prefs.getBoolean("nonroot_ca_hint_dismissed", false)) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Pure Non-Root VPN Capture Ready")
                    .setMessage(
                        "Pure VPN captures Free Fire Match UDP, Online Lobby/Relay TCP, DNS hosts, and HTTPS SNI domains immediately without Root.\n\n" +
                            "Want to also decrypt HTTPS API bodies (e.g. /GetAccountInfo, /MajorLogin)? Tap Setup User CA (Non-Root) or continue directly."
                    )
                    .setPositiveButton("Start Pure VPN Now") { _, _ ->
                        prefs.edit().putBoolean("nonroot_ca_hint_dismissed", true).apply()
                        requestAndStartVpn()
                    }
                    .setNeutralButton("Setup Root / User CA") { _, _ ->
                        showRootSetupDialog()
                    }
                    .show()
            } else {
                requestAndStartVpn()
            }
        }
    }

    private fun requestAndStartVpn() {
        val prep = VpnService.prepare(this)
        if (prep != null) {
            vpnPermissionLauncher.launch(prep)
        } else {
            startVpnService()
        }
    }

    private fun startVpnService() {
        val intent = Intent(this, NetTraceVpnService::class.java).apply {
            action = NetTraceVpnService.ACTION_START
            putExtra(NetTraceVpnService.EXTRA_FREEFIRE_ONLY, true)
        }
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (e: Exception) {
            Toast.makeText(this, "VPN start blocked: ${e.message ?: "Try again"}", Toast.LENGTH_SHORT).show()
        }
        binding.btnToggleVpn.postDelayed({ if (isUiAlive()) updateToggleUi() }, 250)
    }

    private fun stopVpnService() {
        val intent = Intent(this, NetTraceVpnService::class.java).apply {
            action = NetTraceVpnService.ACTION_STOP
        }
        try {
            startService(intent)
        } catch (_: Exception) {
        }
        binding.btnToggleVpn.postDelayed({ if (isUiAlive()) updateToggleUi() }, 250)
    }

    private fun updateToggleUi() {
        val active = CaptureStore.isVpnRunning
        binding.mainTelemetryScope.setCapturing(active)
        if (active) {
            binding.btnToggleVpn.text = getString(R.string.stop_capture)
            binding.btnToggleVpn.setBackgroundResource(R.drawable.bg_cyber_btn_stop)
            binding.btnToggleVpn.setTextColor(Color.WHITE)
            binding.viewStatusDot.setBackgroundResource(R.drawable.dot_active)
            binding.tvStatusLabel.text = "LIVE STREAM // CAPTURING"
            binding.tvStatusLabel.setTextColor(Color.parseColor("#22D3EE"))
            if (statusPulseAnim == null) {
                val sx = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.85f, 1.3f)
                val sy = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.85f, 1.3f)
                val a = PropertyValuesHolder.ofFloat(View.ALPHA, 0.55f, 1f)
                statusPulseAnim = ObjectAnimator.ofPropertyValuesHolder(binding.viewStatusDot, sx, sy, a).apply {
                    duration = 750L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
        } else {
            binding.btnToggleVpn.text = getString(R.string.start_capture)
            binding.btnToggleVpn.setBackgroundResource(R.drawable.bg_cyber_btn_start)
            binding.btnToggleVpn.setTextColor(Color.parseColor("#021F1A"))
            binding.viewStatusDot.setBackgroundResource(R.drawable.dot_idle)
            binding.tvStatusLabel.text = "STANDBY · LINK READY"
            binding.tvStatusLabel.setTextColor(Color.parseColor("#E2E8F0"))
            statusPulseAnim?.cancel()
            statusPulseAnim = null
            binding.viewStatusDot.apply { alpha = 1f; scaleX = 1f; scaleY = 1f }
        }
    }

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun updateAutoStopUi() {
        if (hasUsageAccess()) {
            binding.btnAutoStop.text = "AUTO-STOP: ON"
            binding.btnAutoStop.setTextColor(Color.parseColor("#34D399"))
        } else {
            binding.btnAutoStop.text = "AUTO-STOP: SETUP"
            binding.btnAutoStop.setTextColor(Color.parseColor("#FBBF24"))
        }
    }

    private fun handleAutoStopSetup() {
        if (hasUsageAccess()) {
            Toast.makeText(
                this,
                "Auto-Stop active: VPN stops automatically when you exit Free Fire.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (RootCaManager.cachedHasRoot()) {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    RootCaManager.grantAppPermissionsViaRoot(this@MainActivity).success
                }
                if (!isUiAlive()) return@launch
                updateAutoStopUi()
                if (ok && hasUsageAccess()) {
                    Toast.makeText(this@MainActivity, "Auto-Stop granted via Root (su)!", Toast.LENGTH_SHORT).show()
                } else {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }
            }
            return
        }
        if (ShizukuBridge.isShizukuReady(this)) {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    ShizukuBridge.grantUsageAccessViaShizuku(this@MainActivity)
                }
                if (!isUiAlive()) return@launch
                updateAutoStopUi()
                if (ok && hasUsageAccess()) {
                    Toast.makeText(this@MainActivity, "Auto-Stop granted via Shizuku!", Toast.LENGTH_SHORT).show()
                } else {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }
            }
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Auto-Stop When Leaving Free Fire")
            .setMessage("Grant Usage Access to NetTrace VPN so capture stops immediately when you exit Free Fire.")
            .setPositiveButton("Open Settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showKeysDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_keys, null)
        val tvStatus = view.findViewById<TextView>(R.id.tvKeysStatus)
        val etJsonPaste = view.findViewById<EditText>(R.id.etSessionJsonPaste)
        val etTea = view.findViewById<EditText>(R.id.etTeaKeyHex)
        val etMask = view.findViewById<EditText>(R.id.etUdpMask)
        val etAesKey = view.findViewById<EditText>(R.id.etAesKeyHex)
        val etAesIv = view.findViewById<EditText>(R.id.etAesIvHex)
        val swAuto = view.findViewById<SwitchMaterial>(R.id.switchAutoExtract)

        val sessionKeys = CaptureStore.getCapturedSessionKeys()
        val udpKeys = CaptureStore.getCapturedUdpKeys()
        val tlsCount = CaptureStore.tlsFlowCount.value

        val statusSb = StringBuilder()
        if (sessionKeys.isNotEmpty()) {
            val latest = sessionKeys.last()
            statusSb.appendLine("SESSION KEY LOADED (${sessionKeys.size}) · ${latest.source}")
            statusSb.appendLine("KEY: ${latest.keyHex}")
            statusSb.appendLine("IV : ${latest.ivHex}")
        } else {
            val modeTxt = when {
                CaptureStore.isLocalConfigActive.value -> "LocalConfig Relay LIVE"
                CaptureStore.isRootActive.value -> "Root HTTPS LIVE"
                ShizukuBridge.isShizukuReady(this) -> "Pure VPN + Shizuku Ready · Paste Session Key or use CA"
                else -> "Pure VPN Mode · Paste Session Key or tap SHIZUKU / CA"
            }
            statusSb.appendLine("SESSION KEY: 0 loaded ($modeTxt · /MajorLogin auto-extracts Session Key + IV)")
        }

        if (udpKeys.isNotEmpty()) {
            val latestU = udpKeys.last()
            statusSb.appendLine()
            statusSb.appendLine("UDP KEY (${udpKeys.size}) · ${latestU.source}")
            statusSb.appendLine("TEA : ${latestU.keyHex} · Mask: ${latestU.mask}")
        }
        tvStatus.text = statusSb.toString().trim()

        val current = ProtocolDecoder.getConfig()
        etTea.setText(current.teaKeyHex)
        etMask.setText(current.udpMask)
        etAesKey.setText(current.aesKeyHex)
        etAesIv.setText(current.aesIvHex)
        swAuto.isChecked = current.autoDetectRudp

        val pinCount = CaptureStore.cmdLabelsFlow.value.size
        AlertDialog.Builder(this)
            .setTitle("Session & UDP Keys")
            .setView(view)
            .setPositiveButton("Apply & Decode") { _, _ ->
                var aesKeyText = etAesKey.text.toString().trim()
                var aesIvText = etAesIv.text.toString().trim()
                val pastedJson = etJsonPaste.text.toString().trim()
                if (pastedJson.isNotEmpty()) {
                    extractKeyIvFromJsonText(pastedJson)?.let { (k, v) ->
                        aesKeyText = k
                        aesIvText = v
                    }
                }
                ProtocolDecoder.updateConfig(
                    DecoderConfig(
                        teaKeyHex = etTea.text.toString().trim(),
                        udpMask = etMask.text.toString().trim(),
                        aesKeyHex = aesKeyText,
                        aesIvHex = aesIvText,
                        autoDetectRudp = swAuto.isChecked
                    )
                )
                updateKeysButtonUi()
                lifecycleScope.launch {
                    val decodedCount = withContext(Dispatchers.Default) {
                        CaptureStore.redecodeAllPending { ProtocolDecoder.redecodeCapturedPacket(it) }
                    }
                    Toast.makeText(
                        this@MainActivity,
                        if (decodedCount > 0) "Keys applied · Decoded $decodedCount captured packets"
                        else "Session / UDP keys updated",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNeutralButton("Pinned CMDs ($pinCount)") { _, _ ->
                showPinnedCmdsDialog()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun extractKeyIvFromJsonText(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        try {
            val obj = when {
                trimmed.startsWith("[") -> {
                    val arr = org.json.JSONArray(trimmed)
                    if (arr.length() > 0) arr.optJSONObject(arr.length() - 1) else null
                }
                trimmed.startsWith("{") -> org.json.JSONObject(trimmed)
                else -> null
            }
            if (obj != null) {
                val k = obj.optString("key_hex").ifBlank { obj.optString("key_b64") }
                val v = obj.optString("iv_hex").ifBlank { obj.optString("iv_b64") }
                if (k.isNotBlank() && v.isNotBlank()) return k to v
            }
        } catch (_: Exception) {
        }
        val keyHex = Regex(""""key_hex"\s*:\s*"([^"]+)"""").find(trimmed)?.groupValues?.getOrNull(1)
            ?: Regex(""""key_b64"\s*:\s*"([^"]+)"""").find(trimmed)?.groupValues?.getOrNull(1)
        val ivHex = Regex(""""iv_hex"\s*:\s*"([^"]+)"""").find(trimmed)?.groupValues?.getOrNull(1)
            ?: Regex(""""iv_b64"\s*:\s*"([^"]+)"""").find(trimmed)?.groupValues?.getOrNull(1)
        if (!keyHex.isNullOrBlank() && !ivHex.isNullOrBlank()) {
            return keyHex to ivHex
        }
        return null
    }

    private fun matchesSearchQuery(pkt: DecodedPacket, query: String): Boolean {
        val q = query.trim()
        val numQ = q.removePrefix("#")
        if (pkt.seq.toString() == numQ) return true
        val cmd = pkt.udpHeader?.cmd
        if (cmd != null) {
            if (cmd.toString() == numQ || "cmd $cmd".contains(q, ignoreCase = true) || "cmd_$cmd".contains(q, ignoreCase = true)) {
                return true
            }
        }
        if (pkt.actionTag.contains(q, ignoreCase = true)) return true
        if (pkt.category.contains(q, ignoreCase = true)) return true
        if (pkt.actionDetail.contains(q, ignoreCase = true)) return true
        if (pkt.summary.contains(q, ignoreCase = true)) return true
        if ((pkt.capturedUid ?: "").contains(q, ignoreCase = true)) return true
        if ((pkt.capturedNickname ?: "").contains(q, ignoreCase = true)) return true
        if (pkt.srcIp.contains(q, ignoreCase = true) || pkt.dstIp.contains(q, ignoreCase = true)) return true
        return false
    }

    private fun showCmdHunterDialog() {
        val feed = CaptureStore.packetFeed.value
        data class CmdGroup(
            val key: String,
            val dir: Direction,
            val cmd: Int,
            var count: Int,
            var sizeSum: Long,
            var lastTag: String,
            var lastCategory: String
        )

        val grouped = LinkedHashMap<String, CmdGroup>()
        for (pkt in feed) {
            val hdr = pkt.udpHeader ?: continue
            val k = "${pkt.direction.name}:${hdr.cmd}"
            val g = grouped[k]
            if (g == null) {
                grouped[k] = CmdGroup(
                    key = k,
                    dir = pkt.direction,
                    cmd = hdr.cmd,
                    count = 1,
                    sizeSum = pkt.payloadLength.toLong(),
                    lastTag = pkt.actionTag,
                    lastCategory = pkt.category
                )
            } else {
                g.count++
                g.sizeSum += pkt.payloadLength
            }
        }

        if (grouped.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("CMD Hunter (Baseline Diff)")
                .setMessage("No UDP CMDs captured yet. Start VPN capture and enter a Free Fire match first.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val hasBaseline = baselineCmdCounts.isNotEmpty()
        val rows = grouped.values.sortedWith(
            compareByDescending<CmdGroup> {
                val base = baselineCmdCounts[it.key] ?: 0
                hasBaseline && base == 0
            }.thenByDescending {
                val base = baselineCmdCounts[it.key] ?: 0
                hasBaseline && it.count > base && it.lastCategory != "MOVE" && it.lastCategory != "NOISE_CONTROL"
            }.thenBy {
                it.lastCategory == "MOVE" || it.lastCategory == "NOISE_CONTROL"
            }.thenBy {
                it.count
            }
        )

        val labels = rows.map { g ->
            val avg = (g.sizeSum / g.count.coerceAtLeast(1)).toInt()
            val base = baselineCmdCounts[g.key]
            val badge = when {
                hasBaseline && base == null -> "★ NEW"
                hasBaseline && g.count > (base ?: 0) -> "+${g.count - (base ?: 0)}"
                else -> "IDLE"
            }
            val prefix = if (hasBaseline) "[$badge] " else ""
            "$prefix${g.dir} CMD ${g.cmd} (${g.count}x) · ~${avg}B · [${g.lastTag}]"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle(
                if (hasBaseline) "CMD Hunter (Baseline Active · ${rows.size} CMDs)"
                else "CMD Hunter (${rows.size} Unique CMDs)"
            )
            .setItems(labels) { _, idx ->
                val chosen = rows[idx]
                binding.chipAll.isChecked = true
                binding.etSearchPacket.setText(chosen.cmd.toString())
                Toast.makeText(this, "Filtered to CMD ${chosen.cmd}", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Set Idle Baseline") { _, _ ->
                baselineCmdCounts.clear()
                for (g in grouped.values) {
                    baselineCmdCounts[g.key] = g.count
                }
                Toast.makeText(
                    this,
                    "Idle baseline saved (${grouped.size} CMDs). Now press Skill/Fire once, then reopen CMDS!",
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNeutralButton("Reset Baseline") { _, _ ->
                baselineCmdCounts.clear()
                Toast.makeText(this, "Baseline cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showPinnedCmdsDialog() {
        val pins = CaptureStore.cmdLabelsFlow.value.toSortedMap()
        if (pins.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Pinned CMD Tags")
                .setMessage("No custom CMD tags pinned. Tap any UDP packet to pin its CMD as MOVE, FIRE, DAMAGE, or SAFEZONE.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val entries = pins.entries.toList()
        val items = entries.map { (cmd, tag) -> "CMD $cmd  →  $tag (tap to remove)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pinned CMD Tags (Tap to Unpin)")
            .setItems(items) { _, idx ->
                val cmd = entries[idx].key
                CaptureStore.removeCmdLabel(this, cmd)
                Toast.makeText(this, "Removed pin for CMD $cmd", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Clear All Pins") { _, _ ->
                CaptureStore.clearCmdLabels(this)
                Toast.makeText(this, "All pinned CMD tags cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showCaptureFilesDialog() {
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) {
                CaptureStore.getCaptureFiles(this@MainActivity)
            }
            if (!isUiAlive()) return@launch
            val labels = entries.map { e ->
                val kb = e.file.length() / 1024.0
                "${e.label} (${e.fileName}) · ${e.itemCount} items · %.1f KB".format(kb)
            }.toTypedArray()

            try {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Captured Files (Tap File to Download / Delete)")
                    .setItems(labels) { _, idx ->
                        val chosen = entries[idx]
                        showSingleFileActionDialog(chosen)
                    }
                    .setPositiveButton("Download All (${entries.size})") { _, _ ->
                        requestDownloadAll()
                    }
                    .setNeutralButton("Delete All") { _, _ ->
                        lifecycleScope.launch {
                            val count = withContext(Dispatchers.IO) {
                                CaptureStore.deleteAllCaptureFiles(this@MainActivity)
                            }
                            ProtocolDecoder.resetSessionHints()
                            pendingFeedUpdate = null
                            if (isUiAlive()) {
                                Toast.makeText(this@MainActivity, "Deleted $count capture files", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .setNegativeButton("Close", null)
                    .show()
            } catch (_: Exception) {
            }
        }
    }

    private fun showSingleFileActionDialog(entry: CaptureStore.CaptureFileEntry) {
        if (!isUiAlive()) return
        try {
            AlertDialog.Builder(this)
                .setTitle(entry.fileName)
                .setMessage("${entry.label}\nEntries: ${entry.itemCount}\nSize: ${entry.file.length()} bytes")
                .setPositiveButton("Download") { _, _ ->
                    requestDownloadSingle(entry.file)
                }
                .setNeutralButton("Share") { _, _ ->
                    try {
                        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", entry.file)
                        val i = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(i, "Share ${entry.fileName}"))
                    } catch (e: Exception) {
                        Toast.makeText(this, "Could not share file: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Delete") { _, _ ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            CaptureStore.deleteSingleCaptureFile(this@MainActivity, entry.fileName)
                        }
                        if (isUiAlive()) {
                            Toast.makeText(this@MainActivity, "Deleted ${entry.fileName}", Toast.LENGTH_SHORT).show()
                            showCaptureFilesDialog()
                        }
                    }
                }
                .show()
        } catch (_: Exception) {
        }
    }

    private fun cleanupOldUpdateFilesOnLaunch() {
        lifecycleScope.launch(Dispatchers.IO) {
            val pendingPath = updaterPrefs.getString("pending_apk_path", null)
            val prevCode = updaterPrefs.getInt("last_version_code", -1)
            val didUpgrade = prevCode != -1 && prevCode < BuildConfig.VERSION_CODE

            val updatesDir = File(cacheDir, "updates")
            if (updatesDir.exists()) {
                updatesDir.listFiles()?.forEach { f ->
                    val keepPending = !didUpgrade && pendingPath != null && f.absolutePath == pendingPath
                    if (!keepPending && f.name.endsWith(".apk", ignoreCase = true)) {
                        f.delete()
                    }
                }
            }
            val exportsDir = File(cacheDir, "exports")
            if (exportsDir.exists()) {
                exportsDir.listFiles()?.forEach { f ->
                    if (f.name.endsWith(".apk", ignoreCase = true)) {
                        f.delete()
                    }
                }
            }
            if (didUpgrade) {
                updaterPrefs.edit()
                    .putInt("last_version_code", BuildConfig.VERSION_CODE)
                    .remove("pending_apk_path")
                    .apply()
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "Updated to v${BuildConfig.VERSION_NAME} · Permissions preserved",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } else if (prevCode == -1) {
                updaterPrefs.edit().putInt("last_version_code", BuildConfig.VERSION_CODE).apply()
            }
        }
    }

    private fun registerInstallStatusReceiver() {
        if (installReceiverRegistered) return
        try {
            ContextCompat.registerReceiver(
                this,
                apkInstallReceiver,
                IntentFilter(ACTION_APK_INSTALL_STATUS),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            installReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun consumePendingApkAndInstall(showDeniedToast: Boolean) {
        val pendingFile = pendingInstallApk
        val pendingPath = updaterPrefs.getString("pending_apk_path", null)
        val apk = when {
            pendingFile != null && pendingFile.exists() -> pendingFile
            !pendingPath.isNullOrBlank() -> File(pendingPath)
            else -> null
        } ?: return

        if (!apk.exists() || apk.length() < 100_000L) {
            pendingInstallApk = null
            updaterPrefs.edit().remove("pending_apk_path").apply()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            updaterPrefs.edit().remove("pending_apk_path").apply()
            launchApkInstaller(apk)
        } else if (showDeniedToast) {
            Toast.makeText(this, "Enable 'Install unknown apps' to install updates", Toast.LENGTH_LONG).show()
        }
    }

    private fun normalizeGithubRepo(raw: String): String? {
        val s = raw.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .removeSuffix(".git")
            .trim('/')
        val parts = s.split("/").filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[0]}/${parts[1]}" else null
    }

    private fun handleUpdateAppClick() {
        val rawSaved = updaterPrefs.getString("github_repo", null)
        val normalized = rawSaved?.let { normalizeGithubRepo(it) }
        if (normalized.isNullOrBlank()) {
            showGithubRepoInputDialog()
        } else {
            if (normalized != rawSaved) {
                updaterPrefs.edit().putString("github_repo", normalized).apply()
            }
            checkGithubUpdate(normalized)
        }
    }

    private fun showGithubRepoInputDialog() {
        val current = updaterPrefs.getString("github_repo", null)
            .takeUnless { it.isNullOrBlank() } ?: "shababjkj-ctrl/Apk"
        val input = EditText(this).apply {
            hint = "username/repo (or full GitHub URL)"
            setText(current)
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("GitHub Repo for 1-Click Update")
            .setMessage("Current: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})\n\nEnter your GitHub repository where Actions builds NetTrace-VPN.apk:")
            .setView(input)
            .setPositiveButton("Check Update") { _, _ ->
                val normalized = normalizeGithubRepo(input.text.toString())
                if (normalized == null) {
                    Toast.makeText(this, "Invalid format. Use username/repo", Toast.LENGTH_SHORT).show()
                } else {
                    updaterPrefs.edit().putString("github_repo", normalized).apply()
                    checkGithubUpdate(normalized)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun checkGithubUpdate(repo: String) {
        val checkingDialog = AlertDialog.Builder(this)
            .setTitle("Checking GitHub ($repo)")
            .setMessage("Checking latest NetTrace-VPN.apk on GitHub Releases...\nCurrent: v${BuildConfig.VERSION_NAME} (#${BuildConfig.VERSION_CODE})")
            .setNeutralButton("Change Repo") { d, _ ->
                d.dismiss()
                showGithubRepoInputDialog()
            }
            .setNegativeButton("Cancel", null)
            .show()

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                fetchLatestGithubRelease(repo)
            }
            if (!isUiAlive()) return@launch
            try {
                if (checkingDialog.isShowing) checkingDialog.dismiss()
            } catch (_: Exception) {
            }

            result.onSuccess { rel ->
                val isNewer = rel.remoteBuild > BuildConfig.VERSION_CODE
                val statusLine = when {
                    isNewer -> "New update available!"
                    rel.remoteBuild == 0 -> "Latest NetTrace-VPN.apk found on GitHub!"
                    else -> "You are already on the latest version (or reinstall anyway)."
                }
                try {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(rel.title)
                        .setMessage(
                            "$statusLine\n\n" +
                                "Installed: v${BuildConfig.VERSION_NAME} (#${BuildConfig.VERSION_CODE})\n" +
                                "GitHub: ${rel.title} (${rel.sizeMb})\n\n" +
                                "Note: Updating in-place keeps Overlay & VPN permissions (if package fails with signature conflict once, uninstall old debug APK once and install this signed release)."
                        )
                        .setPositiveButton(if (isNewer || rel.remoteBuild == 0) "Update Now" else "Reinstall APK") { _, _ ->
                            downloadAndInstallApk(rel.downloadUrl)
                        }
                        .setNeutralButton("Change Repo") { _, _ ->
                            showGithubRepoInputDialog()
                        }
                        .setNegativeButton("Close", null)
                        .show()
                } catch (_: Exception) {
                }
            }.onFailure { err ->
                try {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Update Check Failed")
                        .setMessage(
                            "Repo: $repo\nError: ${err.message}\n\n" +
                                "Make sure the GitHub repository is public and 'Build Android VPN APK' workflow has published the 'latest' release."
                        )
                        .setPositiveButton("Try Direct Download") { _, _ ->
                            downloadAndInstallApk("https://github.com/$repo/releases/latest/download/NetTrace-VPN.apk")
                        }
                        .setNeutralButton("Change Repo") { _, _ ->
                            showGithubRepoInputDialog()
                        }
                        .setNegativeButton("Close", null)
                        .show()
                } catch (_: Exception) {
                }
            }
        }
    }

    private data class ReleaseInfo(
        val title: String,
        val downloadUrl: String,
        val remoteBuild: Int,
        val sizeMb: String
    )

    private fun openHttpFollowingRedirects(
        startUrl: String,
        method: String = "GET",
        accept: String? = null
    ): HttpURLConnection {
        var currentUrl = startUrl
        for (hop in 0 until 6) {
            val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 15000
                readTimeout = 25000
                setRequestProperty("User-Agent", "NetTraceVPN-Updater")
                setRequestProperty("Cache-Control", "no-cache")
                if (!accept.isNullOrBlank() && currentUrl.contains("api.github.com")) {
                    setRequestProperty("Accept", accept)
                }
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location header")
                currentUrl = URL(URL(currentUrl), loc).toString()
                continue
            }
            return c
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun fetchLatestGithubRelease(repo: String): Result<ReleaseInfo> {
        val ts = System.currentTimeMillis()
        // 1. Direct release asset check with explicit redirect handling & cache-buster
        try {
            val verUrl = "https://github.com/$repo/releases/latest/download/nettrace-version.json?t=$ts"
            val vcConn = openHttpFollowingRedirects(verUrl, method = "GET")
            val vcCode = vcConn.responseCode
            val vcBody = if (vcCode in 200..299) vcConn.inputStream.bufferedReader().use { it.readText() } else ""
            vcConn.disconnect()
            if (vcCode in 200..299 && vcBody.isNotBlank()) {
                val obj = JSONObject(vcBody)
                val vCode = obj.optInt("versionCode", 0)
                val vName = obj.optString("versionName", "1.0.$vCode")
                val apkName = obj.optString("apkName", "NetTrace-VPN.apk")
                val directApkUrl = "https://github.com/$repo/releases/latest/download/$apkName"
                return Result.success(
                    ReleaseInfo(
                        title = "NetTrace VPN v$vName (#$vCode)",
                        downloadUrl = directApkUrl,
                        remoteBuild = vCode,
                        sizeMb = "Direct Release APK"
                    )
                )
            }
        } catch (_: Exception) {
        }

        // 2. GitHub Releases REST API fallback
        try {
            val conn = openHttpFollowingRedirects(
                "https://api.github.com/repos/$repo/releases/latest",
                method = "GET",
                accept = "application/vnd.github+json"
            )
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bodyText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code in 200..299) {
                val obj = JSONObject(bodyText)
                val assets = obj.optJSONArray("assets")
                var apkAsset: JSONObject? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val name = a.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkAsset = a
                            if (name.equals("NetTrace-VPN.apk", ignoreCase = true)) break
                        }
                    }
                }
                if (apkAsset != null) {
                    val title = obj.optString("name", obj.optString("tag_name", "Latest"))
                    val body = obj.optString("body", "")
                    val remoteBuild = Regex("""1\.0\.(\d+)""").find(title)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        ?: Regex("""#(\d+)""").find(body)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        ?: 0
                    val sizeBytes = apkAsset.optLong("size", 0L)
                    val sizeMb = if (sizeBytes > 0L) "%.2f MB".format(sizeBytes / (1024.0 * 1024.0)) else "APK"
                    return Result.success(
                        ReleaseInfo(
                            title = title,
                            downloadUrl = apkAsset.getString("browser_download_url"),
                            remoteBuild = remoteBuild,
                            sizeMb = sizeMb
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        // 3. Direct APK URL probe fallback (works even if GitHub API hits 403 rate limit on mobile CGNAT)
        return try {
            val directApkUrl = "https://github.com/$repo/releases/latest/download/NetTrace-VPN.apk"
            val c = openHttpFollowingRedirects("$directApkUrl?t=$ts", method = "HEAD")
            val finalCode = c.responseCode
            val len = c.contentLengthLong
            c.disconnect()
            if (finalCode in 200..299) {
                val sizeMb = if (len > 0L) "%.2f MB".format(len / (1024.0 * 1024.0)) else "Direct APK"
                Result.success(
                    ReleaseInfo(
                        title = "NetTrace-VPN.apk (Latest)",
                        downloadUrl = directApkUrl,
                        remoteBuild = 0,
                        sizeMb = sizeMb
                    )
                )
            } else {
                Result.failure(IllegalStateException("Release APK not reachable (HTTP $finalCode)"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun downloadAndInstallApk(downloadUrl: String) {
        val statusTv = TextView(this).apply {
            text = "Preparing download & clearing old update files..."
            setPadding(48, 28, 48, 20)
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Downloading Update")
            .setView(statusTv)
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                try {
                    val dir = File(cacheDir, "updates").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() }
                    val outFile = File(dir, "NetTrace-VPN-update.apk")

                    val activeConn = openHttpFollowingRedirects(downloadUrl, method = "GET")
                    if (activeConn.responseCode !in 200..299) {
                        val rc = activeConn.responseCode
                        activeConn.disconnect()
                        throw IllegalStateException("Download HTTP $rc")
                    }
                    val total = activeConn.contentLengthLong.coerceAtLeast(1L)
                    activeConn.inputStream.use { inp ->
                        FileOutputStream(outFile).use { out ->
                            val buf = ByteArray(16 * 1024)
                            var readSum = 0L
                            var lastUiMs = 0L
                            while (true) {
                                val n = inp.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                readSum += n
                                val now = System.currentTimeMillis()
                                if (now - lastUiMs > 180L) {
                                    lastUiMs = now
                                    val pct = ((readSum * 100) / total).toInt().coerceIn(0, 100)
                                    val mb = readSum / (1024.0 * 1024.0)
                                    withContext(Dispatchers.Main) {
                                        if (isUiAlive() && dlg.isShowing) {
                                            statusTv.text = "Downloading NetTrace-VPN.apk... $pct% (%.2f MB)".format(mb)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    activeConn.disconnect()
                    if (!outFile.exists() || outFile.length() < 100_000L) {
                        throw IllegalStateException("Downloaded APK is incomplete (${outFile.length()}B)")
                    }
                    Result.success(outFile)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            if (!isUiAlive()) return@launch
            try {
                if (dlg.isShowing) dlg.dismiss()
            } catch (_: Exception) {
            }

            res.onSuccess { apkFile ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                    pendingInstallApk = apkFile
                    updaterPrefs.edit().putString("pending_apk_path", apkFile.absolutePath).apply()
                    Toast.makeText(
                        this@MainActivity,
                        "Allow 'Install unknown apps' once — installer will open automatically when you return!",
                        Toast.LENGTH_LONG
                    ).show()
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                    unknownSourcesLauncher.launch(permIntent)
                } else {
                    launchApkInstaller(apkFile)
                }
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "Download failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        if (!apkFile.exists() || apkFile.length() < 100_000L) {
            Toast.makeText(this, "Update APK missing, please tap UPD again", Toast.LENGTH_LONG).show()
            return
        }
        registerInstallStatusReceiver()
        activeInstallApk = apkFile
        Toast.makeText(this, "Starting Android installer...", Toast.LENGTH_SHORT).show()

        lifecycleScope.launch {
            val committed = withContext(Dispatchers.IO) {
                var session: PackageInstaller.Session? = null
                try {
                    val installer = packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        setSize(apkFile.length())
                        setAppPackageName(packageName)
                    }
                    val sessionId = installer.createSession(params)
                    session = installer.openSession(sessionId)
                    session.openWrite("nettrace_update.apk", 0L, apkFile.length()).use { out ->
                        apkFile.inputStream().use { inp -> inp.copyTo(out) }
                        session.fsync(out)
                    }
                    val statusIntent = Intent(ACTION_APK_INSTALL_STATUS).apply {
                        setPackage(packageName)
                    }
                    val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                    val sender = PendingIntent.getBroadcast(
                        this@MainActivity,
                        sessionId,
                        statusIntent,
                        piFlags
                    ).intentSender
                    session.commit(sender)
                    true
                } catch (_: Exception) {
                    try {
                        session?.abandon()
                    } catch (_: Exception) {
                    }
                    false
                }
            }
            if (!committed) {
                activeInstallApk = null
                launchLegacyApkInstallerIntent(apkFile)
            }
        }
    }

    private fun launchLegacyApkInstallerIntent(apkFile: File) {
        if (!apkFile.exists() || apkFile.length() < 100_000L) return
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", apkFile)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(viewIntent)
        } catch (_: Exception) {
            try {
                @Suppress("DEPRECATION")
                val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    data = uri
                    clipData = ClipData.newRawUri("apk", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                }
                startActivity(installIntent)
            } catch (e: Exception) {
                Toast.makeText(this, "Could not open Android installer: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showSignatureConflictDialog(detailMsg: String) {
        AlertDialog.Builder(this)
            .setTitle("Signature Conflict (One-Time Replace)")
            .setMessage(
                "The currently installed APK was signed with a different key than GitHub Releases.\n\n" +
                    "Uninstall the old build once and install this NetTrace-VPN.apk release — future UPD clicks will update in-place and keep all permissions." +
                    if (detailMsg.isNotBlank()) "\n\nDetails: $detailMsg" else ""
            )
            .setPositiveButton("Uninstall Old App") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    )
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun requestDownloadSingle(file: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadFile = file
            legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        downloadSingleFile(file)
    }

    private fun requestDownloadAll() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadFile = null
            legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        downloadAllFiles()
    }

    private fun downloadSingleFile(file: File) {
        lifecycleScope.launch {
            val savedPath = withContext(Dispatchers.IO) {
                CaptureStore.saveSingleFileToDownloads(this@MainActivity, file)
            }
            if (savedPath != null) {
                Toast.makeText(this@MainActivity, "Saved to $savedPath", Toast.LENGTH_LONG).show()
            } else {
                pendingDownloadFile = file
                createDocumentLauncher.launch(file.name)
            }
        }
    }

    private fun downloadAllFiles() {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                CaptureStore.saveAllFilesToDownloads(this@MainActivity)
            }
            Toast.makeText(
                this@MainActivity,
                if (saved.isNotEmpty()) "Saved ${saved.size} files to Downloads/NetTraceVPN/" else "No files to save",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showPacketDetails(pkt: DecodedPacket) {
        val sb = StringBuilder()
        sb.appendLine("#${pkt.seq} · [${pkt.actionTag}] · ${pkt.protocol} ${pkt.direction}")
        pkt.capturedUid?.let { sb.appendLine("UID: $it") }
        pkt.capturedNickname?.let { sb.appendLine("NICK: $it") }
        sb.appendLine("Category: ${pkt.category} (${pkt.labelSource})")
        if (pkt.actionDetail.isNotBlank()) {
            sb.appendLine("Detected: ${pkt.actionDetail}")
        }
        sb.appendLine("${pkt.srcIp}:${pkt.srcPort} -> ${pkt.dstIp}:${pkt.dstPort}")
        sb.appendLine("Method: ${pkt.decodeMethod} · Length: ${pkt.payloadLength}B")
        pkt.udpHeader?.let { h ->
            sb.appendLine("\n[RUDP Header]")
            sb.appendLine("cmd=${h.cmd} (${h.cmdName}) sendOpt=${h.sendOption} orderId=${h.orderId ?: "-"}")
            sb.appendLine("flags=${h.flags} layout=${h.layout} (${h.mode}) crc7=${if (h.crc7Ok) "OK" else "BAD"}")
        }
        pkt.error?.let { sb.appendLine("\nNote: $it") }
        pkt.protobufTree?.let { tree ->
            sb.appendLine("\n[Protobuf Fields]")
            formatProto(tree, "  ", sb)
        }
        pkt.decodedText?.let { txt ->
            sb.appendLine("\n[Decoded Body / Text]")
            sb.appendLine(txt)
        }
        pkt.httpHeaders?.let { hdrs ->
            sb.appendLine("\n[HTTP Headers]")
            sb.appendLine(hdrs)
        }
        pkt.plainHex?.let {
            sb.appendLine("\n[Decrypted Hex]")
            sb.appendLine(it.chunked(32).joinToString("\n"))
        }
        sb.appendLine("\n[Wire Hex]")
        sb.appendLine(pkt.payloadHex.chunked(32).joinToString("\n"))

        val detailSpannable = OverlayControlService.highlightDetailIdentities(
            sb.toString(),
            pkt.capturedUid,
            pkt.capturedNickname
        )
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val detailTv = TextView(this).apply {
            text = detailSpannable
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            setLineSpacing(0f, 1.2f)
            setPadding(pad, (10 * dp).toInt(), pad, pad)
        }
        val detailScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            addView(detailTv)
        }

        isDetailDialogOpen = true
        val builder = AlertDialog.Builder(this)
            .setTitle("[${pkt.actionTag}] ${pkt.protocol} #${pkt.seq}")
            .setView(detailScroll)
            .setPositiveButton("Close", null)
            .setNegativeButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("NetTrace Packet #${pkt.seq}", sb.toString()))
                Toast.makeText(this, "Packet #${pkt.seq} copied", Toast.LENGTH_SHORT).show()
            }

        pkt.udpHeader?.let { hdr ->
            builder.setNeutralButton("Tag CMD ${hdr.cmd}") { _, _ ->
                showTagCmdDialog(hdr.cmd)
            }
        }
        val dialog = builder.create()
        dialog.setOnDismissListener {
            isDetailDialogOpen = false
            flushPendingMainFeed()
        }
        dialog.show()
    }

    private fun showTagCmdDialog(cmd: Int) {
        val isNonSkill = cmd in ProtocolDecoder.NON_SKILL_CMDS
        val tagEntries = mutableListOf(
            "MOVE (Movement / Joystick)" to "MOVE",
            "FIRE (Shoot / Weapon Action)" to "FIRE",
            "DAMAGE (HP Loss / Hit)" to "DAMAGE"
        )
        if (!isNonSkill) {
            tagEntries.add("SKILL (Character Skill / Ability)" to "SKILL")
        }
        tagEntries.add("SAFEZONE (Zone / Circle State)" to "SAFEZONE")
        tagEntries.add("LOOT (Item / Pickup)" to "LOOT")
        tagEntries.add("EMOTE (Emote / Social)" to "EMOTE")

        val options = (tagEntries.map { it.first } + listOf("Custom Label...", "Clear Custom Label")).toTypedArray()
        val tags = tagEntries.map { it.second }
        val customIdx = tags.size
        val clearIdx = tags.size + 1

        AlertDialog.Builder(this)
            .setTitle("Pin Label for CMD $cmd")
            .setItems(options) { _, which ->
                when {
                    which in tags.indices -> {
                        CaptureStore.setCmdLabel(this, cmd, tags[which])
                        Toast.makeText(this, "CMD $cmd tagged as ${tags[which]}", Toast.LENGTH_SHORT).show()
                    }
                    which == customIdx -> {
                        val input = EditText(this).apply {
                            hint = "e.g. RELOAD, GLOO_WALL, REVIVE"
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Custom Tag for CMD $cmd")
                            .setView(input)
                            .setPositiveButton("Save") { _, _ ->
                                val txt = input.text.toString().trim()
                                if (txt.isNotEmpty()) {
                                    if (isNonSkill && CaptureStore.resolveCategory(txt) == "SKILL") {
                                        Toast.makeText(
                                            this,
                                            "CMD $cmd is confirmed non-skill and cannot be tagged as SKILL",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    } else {
                                        CaptureStore.setCmdLabel(this, cmd, txt)
                                    }
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    which == clearIdx -> {
                        CaptureStore.removeCmdLabel(this, cmd)
                        Toast.makeText(this, "Custom label cleared for CMD $cmd", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun formatProto(fields: List<ProtoField>, indent: String, out: StringBuilder) {
        for (f in fields) {
            if (f.wireType == "MESSAGE" && f.nested != null) {
                out.appendLine("${indent}field ${f.fieldNumber} MESSAGE (${f.value})")
                formatProto(f.nested, "$indent  ", out)
            } else {
                out.appendLine("${indent}field ${f.fieldNumber} ${f.wireType}: ${f.value}")
            }
        }
    }

    private class PacketAdapter(
        private val onClick: (DecodedPacket) -> Unit
    ) : RecyclerView.Adapter<PacketAdapter.VH>() {

        private var items: List<DecodedPacket> = emptyList()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = items[position].seq

        fun submit(newItems: List<DecodedPacket>) {
            val oldItems = items
            if (oldItems === newItems) return
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldItems.size
                override fun getNewListSize(): Int = newItems.size
                override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                    oldItems[oldPos].seq == newItems[newPos].seq
                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                    val o = oldItems[oldPos]
                    val n = newItems[newPos]
                    return o.actionTag == n.actionTag &&
                        o.category == n.category &&
                        o.decoded == n.decoded &&
                        o.labelSource == n.labelSource &&
                        o.summary == n.summary &&
                        o.capturedUid == n.capturedUid &&
                        o.capturedNickname == n.capturedNickname
                }
            }, false)
            items = newItems
            diff.dispatchUpdatesTo(this)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemPacketBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b, onClick)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
        override fun getItemCount(): Int = items.size

        class VH(
            private val b: ItemPacketBinding,
            private val onClick: (DecodedPacket) -> Unit
        ) : RecyclerView.ViewHolder(b.root) {
            fun bind(item: DecodedPacket) {
                b.tvProtoDir.text = "${item.protocol} ${item.direction}"
                when (item.protocol) {
                    ProtocolType.UDP -> {
                        b.tvProtoDir.setBackgroundResource(R.drawable.bg_tag_udp)
                        b.tvProtoDir.setTextColor(Color.parseColor("#34D399"))
                    }
                    ProtocolType.HTTP -> {
                        b.tvProtoDir.setBackgroundResource(R.drawable.bg_tag_tcp)
                        b.tvProtoDir.setTextColor(Color.parseColor("#F472B6"))
                    }
                    ProtocolType.TCP -> {
                        b.tvProtoDir.setBackgroundResource(R.drawable.bg_tag_tcp)
                        b.tvProtoDir.setTextColor(Color.parseColor("#38BDF8"))
                    }
                }
                val hasIdentity = !item.capturedUid.isNullOrBlank() || !item.capturedNickname.isNullOrBlank()
                val stripColor = when {
                    hasIdentity -> "#EC4899"
                    item.protocol == ProtocolType.HTTP -> "#F472B6"
                    item.category == "FIRE" -> "#F97316"
                    item.category == "DAMAGE" -> "#EF4444"
                    item.category == "SKILL" -> "#E879F9"
                    item.category == "ZONE" -> "#A855F7"
                    item.category == "LOBBY_TCP" -> "#22D3EE"
                    else -> if (item.protocol == ProtocolType.UDP) "#10B981" else "#38BDF8"
                }
                b.viewRowStrip.setBackgroundColor(Color.parseColor(stripColor))
                OverlayControlService.applyActionBadgeStyle(b.tvActionTag, item.actionTag)
                b.tvEndpoint.text = if (item.direction == Direction.C2S) {
                    "→ ${item.dstIp}:${item.dstPort}"
                } else {
                    "← ${item.srcIp}:${item.srcPort}"
                }
                b.tvMethodTag.text = "#${item.seq}"
                b.tvSize.text = "${item.payloadLength}B"
                b.tvDecodeSummary.text = item.summary
                b.tvDecodeSummary.setTextColor(
                    if (item.decoded) Color.parseColor("#FBBF24")
                    else Color.parseColor("#64748B")
                )
                if (hasIdentity) {
                    b.tvIdentityBadge.visibility = View.VISIBLE
                    b.tvIdentityBadge.text = OverlayControlService.formatIdentityBadge(
                        item.capturedUid,
                        item.capturedNickname
                    )
                } else {
                    b.tvIdentityBadge.visibility = View.GONE
                }
                b.root.setOnClickListener { onClick(item) }
            }
        }
    }
}
