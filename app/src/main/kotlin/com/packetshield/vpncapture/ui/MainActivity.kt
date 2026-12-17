package com.packetshield.vpncapture.ui

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.packetshield.vpncapture.R
import com.packetshield.vpncapture.storage.CaptureLogger
import com.packetshield.vpncapture.storage.LivePacketRow
import com.packetshield.vpncapture.vpn.CaptureVpnService

class MainActivity : AppCompatActivity() {
    private lateinit var logger: CaptureLogger
    private lateinit var etTargets: EditText
    private lateinit var tvStats: TextView
    private lateinit var btnToggle: Button
    private lateinit var btnBatteryFix: Button
    private lateinit var adapter: PacketAdapter
    private var protoFilter = "ALL"

    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        proceedVpnPrepare()
    }

    private val vpnPermLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) startVpnService()
        else Toast.makeText(this, "VPN permission is required for non-root capture", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.rootContainer)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        logger = CaptureLogger.get(this)

        etTargets = findViewById(R.id.etTargetPackages)
        tvStats = findViewById(R.id.tvStats)
        btnToggle = findViewById(R.id.btnToggleVpn)
        btnBatteryFix = findViewById(R.id.btnBatteryFix)

        adapter = PacketAdapter()
        val rv = findViewById<RecyclerView>(R.id.rvPackets)
        rv.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rv.adapter = adapter

        btnToggle.setOnClickListener {
            if (CaptureVpnService.isRunning) {
                startService(Intent(this, CaptureVpnService::class.java).setAction(CaptureVpnService.ACTION_STOP))
                btnToggle.text = "Start VPN"
                refreshList()
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    proceedVpnPrepare()
                }
            }
        }

        btnBatteryFix.setOnClickListener { requestBatteryExemption() }
        findViewById<Button>(R.id.btnMarkAction).setOnClickListener { showBurstDialog() }
        findViewById<Button>(R.id.btnExport).setOnClickListener { exportCaptures() }
        findViewById<Button>(R.id.btnFilterAll).setOnClickListener { protoFilter = "ALL"; refreshList() }
        findViewById<Button>(R.id.btnFilterHttp).setOnClickListener { protoFilter = "HTTP"; refreshList() }
        findViewById<Button>(R.id.btnFilterTcp).setOnClickListener { protoFilter = "TCP"; refreshList() }
        findViewById<Button>(R.id.btnFilterUdp).setOnClickListener { protoFilter = "UDP"; refreshList() }

        logger.onUpdate = { runOnUiThread { refreshList() } }
        refreshList()
    }

    override fun onResume() {
        super.onResume()
        btnToggle.text = if (CaptureVpnService.isRunning) "Stop VPN" else "Start VPN"
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        btnBatteryFix.text = if (pm.isIgnoringBatteryOptimizations(packageName)) "Battery OK" else "Battery"
        refreshList()
    }

    private fun proceedVpnPrepare() {
        val intent = VpnService.prepare(this)
        if (intent != null) vpnPermLauncher.launch(intent) else startVpnService()
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Battery Saver already disabled for VPN", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {}
        }
    }

    private fun showBurstDialog() {
        val hits = logger.findBurstCandidates("ACTION")
        val msg = if (hits.isEmpty()) "No unusual burst detected in last 2.5s."
        else hits.joinToString("\n") { "${it.first} (count=${it.second})" }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 20, 40, 0) }
        val etCmd = EditText(this).apply { hint = "Optional Pin UDP CMD (e.g. 108)" }
        val etTag = EditText(this).apply { hint = "Tag Name (e.g. SKILL_USE)" }
        box.addView(TextView(this).apply { text = msg; textSize = 12f })
        box.addView(etCmd)
        box.addView(etTag)

        AlertDialog.Builder(this)
            .setTitle("Burst Action Finder & Pin CMD")
            .setView(box)
            .setPositiveButton("Pin CMD") { _, _ ->
                val cid = etCmd.text.toString().trim().toIntOrNull()
                val tag = etTag.text.toString().trim()
                if (cid != null && tag.isNotEmpty()) {
                    logger.pinUdpCmd(cid, tag)
                    Toast.makeText(this, "Pinned CMD $cid as $tag", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun startVpnService() {
        val intent = Intent(this, CaptureVpnService::class.java).apply {
            action = CaptureVpnService.ACTION_START
            putExtra(CaptureVpnService.EXTRA_TARGET_PACKAGES, etTargets.text.toString())
        }
        startForegroundService(intent)
        btnToggle.text = "Stop VPN"
        refreshList()
    }

    private fun refreshList() {
        val rows = logger.feedSnapshot().filter { protoFilter == "ALL" || it.proto == protoFilter }
        adapter.submit(rows)
        val status = if (CaptureVpnService.isRunning) "Capturing (${CaptureVpnService.activeRouteLabel})" else "Idle"
        tvStats.text = "Status: $status\nHTTP=${logger.httpCount.get()} · TCP=${logger.tcpCount.get()} · UDP=${logger.udpCount.get()}\nSave: ${logger.captureDir.absolutePath}"
    }

    private fun exportCaptures() {
        Thread {
            val zipFile = logger.createExportZip()
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        val cv = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, zipFile.name)
                            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PacketShield")
                        }
                        val dlUri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                        if (dlUri != null) {
                            contentResolver.openOutputStream(dlUri)?.use { out -> zipFile.inputStream().use { it.copyTo(out) } }
                            Toast.makeText(this, "Saved to Downloads/PacketShield/${zipFile.name}", Toast.LENGTH_LONG).show()
                        }
                    } catch (_: Exception) {}
                }
                val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", zipFile)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share Capture ZIP"))
            }
        }.start()
    }

    private class PacketAdapter : RecyclerView.Adapter<PacketAdapter.VH>() {
        private var items: List<LivePacketRow> = emptyList()
        fun submit(list: List<LivePacketRow>) { items = list; notifyDataSetChanged() }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val h: TextView = v.findViewById(R.id.tvRowHeader)
            val r: TextView = v.findViewById(R.id.tvRowRole)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_packet_row, parent, false))

        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.h.text = "[${item.proto} #${item.seq}] ${item.direction} ${item.length}B · [${item.category}] ${item.actionTag}"
            holder.r.text = "${item.endpoint} — ${item.role}"
        }
    }
}
