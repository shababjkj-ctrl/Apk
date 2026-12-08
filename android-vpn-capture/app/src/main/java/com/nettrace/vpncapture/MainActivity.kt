package com.nettrace.vpncapture

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.nettrace.vpncapture.databinding.ActivityMainBinding
import com.nettrace.vpncapture.databinding.ItemPacketBinding
import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.model.DecodedPacket
import com.nettrace.vpncapture.model.DecoderConfig
import com.nettrace.vpncapture.model.ProtoField
import com.nettrace.vpncapture.model.ProtocolType
import com.nettrace.vpncapture.storage.CaptureStore
import com.nettrace.vpncapture.vpn.NetTraceVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val adapter = PacketAdapter { showPacketDetails(it) }
    private var currentFilter = FilterMode.ALL

    private enum class FilterMode { ALL, UDP, TCP, DECODED }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            startVpnService()
        } else {
            Toast.makeText(this, "VPN permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    private var pendingSaveSession: CaptureStore.SavedSessionInfo? = null

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* continue regardless */ }

    private val legacyStorageLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            performSaveToDownloads(pendingSaveSession)
        } else {
            Toast.makeText(this, "Storage permission needed to save to Downloads", Toast.LENGTH_SHORT).show()
        }
        pendingSaveSession = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CaptureStore.init(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        binding.rvPackets.layoutManager = LinearLayoutManager(this)
        binding.rvPackets.adapter = adapter

        binding.btnToggleVpn.setOnClickListener {
            if (CaptureStore.isVpnRunning) {
                stopVpnService()
            } else {
                requestAndStartVpn()
            }
        }

        binding.btnSavedFiles.setOnClickListener { showSavedFilesDialog() }
        binding.btnKeys.setOnClickListener { showKeysDialog() }
        binding.btnClear.setOnClickListener {
            CaptureStore.clear()
            ProtocolDecoder.resetSessionHints()
        }
        binding.btnExportPcap.setOnClickListener { exportAndShare(isPcap = true) }
        binding.btnExportJson.setOnClickListener { exportAndShare(isPcap = false) }

        binding.filterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilter = when (checkedIds.firstOrNull()) {
                R.id.chipUdp -> FilterMode.UDP
                R.id.chipTcp -> FilterMode.TCP
                R.id.chipDecoded -> FilterMode.DECODED
                else -> FilterMode.ALL
            }
            applyFilter(CaptureStore.packetFeed.value)
        }

        lifecycleScope.launch {
            CaptureStore.packetFeed.collectLatest { list ->
                applyFilter(list)
                updateToggleUi()
            }
        }

        lifecycleScope.launch {
            CaptureStore.stats.collectLatest { s ->
                val kb = s.totalBytes / 1024.0
                binding.tvStats.text = "TCP ${s.tcpCount} · UDP ${s.udpCount} · Decoded ${s.decodedCount} · %.1f KB".format(kb)
                updateToggleUi()
            }
        }

        lifecycleScope.launch {
            CaptureStore.lastError.collectLatest { err ->
                if (!err.isNullOrBlank()) {
                    Toast.makeText(this@MainActivity, err, Toast.LENGTH_LONG).show()
                }
            }
        }

        updateToggleUi()
    }

    private fun applyFilter(list: List<DecodedPacket>) {
        val filtered = when (currentFilter) {
            FilterMode.ALL -> list
            FilterMode.UDP -> list.filter { it.protocol == ProtocolType.UDP }
            FilterMode.TCP -> list.filter { it.protocol == ProtocolType.TCP }
            FilterMode.DECODED -> list.filter { it.decoded }
        }
        adapter.submit(filtered)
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
        ContextCompat.startForegroundService(this, intent)
        binding.btnToggleVpn.postDelayed({ updateToggleUi() }, 250)
    }

    private fun stopVpnService() {
        val intent = Intent(this, NetTraceVpnService::class.java).apply {
            action = NetTraceVpnService.ACTION_STOP
        }
        startService(intent)
        binding.btnToggleVpn.postDelayed({ updateToggleUi() }, 250)
    }

    private fun updateToggleUi() {
        if (CaptureStore.isVpnRunning) {
            binding.btnToggleVpn.text = getString(R.string.stop_capture)
            binding.btnToggleVpn.setBackgroundColor(Color.parseColor("#EF4444"))
            binding.btnToggleVpn.setTextColor(Color.WHITE)
        } else {
            binding.btnToggleVpn.text = getString(R.string.start_capture)
            binding.btnToggleVpn.setBackgroundColor(Color.parseColor("#10B981"))
            binding.btnToggleVpn.setTextColor(Color.parseColor("#022C22"))
        }
    }

    private fun showKeysDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_keys, null)
        val etTea = view.findViewById<EditText>(R.id.etTeaKeyHex)
        val etMask = view.findViewById<EditText>(R.id.etUdpMask)
        val etAesKey = view.findViewById<EditText>(R.id.etAesKeyHex)
        val etAesIv = view.findViewById<EditText>(R.id.etAesIvHex)
        val swAuto = view.findViewById<SwitchMaterial>(R.id.switchAutoExtract)

        val current = ProtocolDecoder.getConfig()
        etTea.setText(current.teaKeyHex)
        etMask.setText(current.udpMask)
        etAesKey.setText(current.aesKeyHex)
        etAesIv.setText(current.aesIvHex)
        swAuto.isChecked = current.autoDetectRudp

        AlertDialog.Builder(this)
            .setTitle("Session Decoder Keys")
            .setView(view)
            .setPositiveButton("Apply") { _, _ ->
                ProtocolDecoder.updateConfig(
                    DecoderConfig(
                        teaKeyHex = etTea.text.toString().trim(),
                        udpMask = etMask.text.toString().trim(),
                        aesKeyHex = etAesKey.text.toString().trim(),
                        aesIvHex = etAesIv.text.toString().trim(),
                        autoDetectRudp = swAuto.isChecked
                    )
                )
                Toast.makeText(this, "Decoder settings updated", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPacketDetails(pkt: DecodedPacket) {
        val sb = StringBuilder()
        sb.appendLine("#${pkt.seq} · ${pkt.protocol} ${pkt.direction}")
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
        pkt.plainHex?.let {
            sb.appendLine("\n[Decrypted Hex]")
            sb.appendLine(it.chunked(32).joinToString("\n"))
        }
        sb.appendLine("\n[Wire Hex]")
        sb.appendLine(pkt.payloadHex.chunked(32).joinToString("\n"))

        AlertDialog.Builder(this)
            .setTitle("${pkt.protocol} ${pkt.direction} #${pkt.seq}")
            .setMessage(sb.toString())
            .setPositiveButton("Close", null)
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

    private fun exportAndShare(isPcap: Boolean) {
        lifecycleScope.launch {
            val file: File = withContext(Dispatchers.IO) {
                if (isPcap) CaptureStore.exportPcap(this@MainActivity)
                else CaptureStore.exportJson(this@MainActivity)
            }
            val uri = FileProvider.getUriForFile(
                this@MainActivity,
                "${packageName}.fileprovider",
                file
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = if (isPcap) "application/vnd.tcpdump.pcap" else "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Share ${file.name}"))
        }
    }

    private fun showSavedFilesDialog() {
        lifecycleScope.launch {
            val sessions = withContext(Dispatchers.IO) {
                CaptureStore.flushToDisk()
                CaptureStore.listSavedSessions(this@MainActivity)
            }
            if (sessions.isEmpty()) {
                Toast.makeText(
                    this@MainActivity,
                    "No saved sessions yet. Start VPN capture first.",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            val labels = sessions.map { s ->
                val kb = s.totalBytes / 1024.0
                "${s.name} · ${s.filesCount} files · %.1f KB".format(kb)
            }.toTypedArray()

            AlertDialog.Builder(this@MainActivity)
                .setTitle("Saved Capture Sessions")
                .setItems(labels) { _, idx ->
                    showSessionActionsDialog(sessions[idx])
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun showSessionActionsDialog(session: CaptureStore.SavedSessionInfo) {
        val entries = CaptureStore.getSessionFileEntries(session.dir)
        if (entries.isEmpty()) {
            Toast.makeText(this, "Session folder is empty.", Toast.LENGTH_SHORT).show()
            return
        }

        val itemLabels = entries.map { entry ->
            val kb = entry.file.length() / 1024.0
            "${entry.label} · %.1f KB".format(kb)
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("${session.name} (Tap file to Download)")
            .setItems(itemLabels) { _, idx ->
                val chosen = entries[idx]
                showSingleFileActionDialog(session.name, chosen.label, chosen.file)
            }
            .setPositiveButton("Download All") { _, _ ->
                saveWithPermissionCheck(session)
            }
            .setNegativeButton("Delete Session") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    session.dir.deleteRecursively()
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "Deleted ${session.name}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNeutralButton("Close", null)
            .show()
    }

    private fun showSingleFileActionDialog(sessionName: String, label: String, file: File) {
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setMessage("$label\nSize: ${file.length()} bytes")
            .setPositiveButton("Download to Phone") { _, _ ->
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    pendingSaveSession = null
                    legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                } else {
                    lifecycleScope.launch {
                        val path = withContext(Dispatchers.IO) {
                            CaptureStore.saveSingleFileToDownloads(this@MainActivity, sessionName, file)
                        }
                        Toast.makeText(
                            this@MainActivity,
                            if (path != null) "Saved to $path" else "Failed to save file",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNeutralButton("Share") { _, _ ->
                val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
                val i = Intent(Intent.ACTION_SEND).apply {
                    type = if (file.name.endsWith(".pcap")) "application/vnd.tcpdump.pcap" else "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(i, "Share ${file.name}"))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveWithPermissionCheck(session: CaptureStore.SavedSessionInfo?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingSaveSession = session
            legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        performSaveToDownloads(session)
    }

    private fun performSaveToDownloads(session: CaptureStore.SavedSessionInfo?) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                CaptureStore.saveSessionToDownloads(this@MainActivity, session)
            }
            val msg = if (saved.isNotEmpty()) {
                "Saved ${saved.size} files to Downloads/NetTraceVPN/"
            } else {
                "No captured packets to save yet."
            }
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private class PacketAdapter(
        private val onClick: (DecodedPacket) -> Unit
    ) : RecyclerView.Adapter<PacketAdapter.VH>() {

        private var items: List<DecodedPacket> = emptyList()

        fun submit(newItems: List<DecodedPacket>) {
            items = newItems
            notifyDataSetChanged()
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
                b.tvProtoDir.setTextColor(
                    if (item.protocol == ProtocolType.UDP) Color.parseColor("#34D399")
                    else Color.parseColor("#38BDF8")
                )
                b.tvEndpoint.text = "${item.srcIp}:${item.srcPort} -> ${item.dstIp}:${item.dstPort}"
                b.tvSize.text = "${item.payloadLength}B"
                b.tvDecodeSummary.text = item.summary
                b.tvDecodeSummary.setTextColor(
                    if (item.decoded) Color.parseColor("#FBBF24")
                    else Color.parseColor("#64748B")
                )
                b.root.setOnClickListener { onClick(item) }
            }
        }
    }
}
