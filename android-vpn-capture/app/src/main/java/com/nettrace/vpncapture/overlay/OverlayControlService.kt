package com.nettrace.vpncapture.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nettrace.vpncapture.MainActivity
import com.nettrace.vpncapture.R
import com.nettrace.vpncapture.model.DecodedPacket
import com.nettrace.vpncapture.model.Direction
import com.nettrace.vpncapture.model.ProtoField
import com.nettrace.vpncapture.model.ProtocolType
import com.nettrace.vpncapture.storage.CaptureStore
import com.nettrace.vpncapture.vpn.NetTraceVpnService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

class OverlayControlService : Service() {

    companion object {
        const val ACTION_SHOW = "com.nettrace.vpncapture.OVERLAY_SHOW"
        const val ACTION_HIDE = "com.nettrace.vpncapture.OVERLAY_HIDE"
        const val EXTRA_AUTO_START_VPN = "extra_auto_start_vpn"

        private const val NOTIF_ID = 7072
        private const val CHANNEL_ID = "nettrace_overlay_channel"

        fun applyActionBadgeStyle(tv: TextView, tag: String) {
            tv.text = tag
            val (bgHex, fgHex) = when {
                tag == "MOVE" || tag == "C2S_MOVE?" || tag.startsWith("S2C_SYNC") -> "#064E3B" to "#6EE7B7"
                tag == "FIRE" || tag == "C2S_ACT" || tag.startsWith("C2S_") -> "#7C2D12" to "#FDBA74"
                tag == "DAMAGE" || tag.startsWith("DMG") -> "#7F1D1D" to "#FCA5A5"
                tag == "SESSION_KEY" -> "#065F46" to "#FDE047"
                tag == "TLS_HTTPS" -> "#334155" to "#FCD34D"
                tag == "SAFEZONE" || tag == "ZONE" || tag.startsWith("ZONE_") ||
                    tag == "WORLD_SYNC" || tag == "SERVER_STATE" || tag == "BULK_SYNC" -> "#4C1D95" to "#DDD6FE"
                tag == "S2C_EVT" || tag == "S2C_MSG" -> "#1E3A5F" to "#93C5FD"
                tag.startsWith("MATCH") -> "#78350F" to "#FDE68A"
                tag.startsWith("LOBBY") || tag.startsWith("HTTP") -> "#0C4A6E" to "#7DD3FC"
                CaptureStore.isNoiseTag(tag) || tag == "HANDSHAKE" -> "#1E293B" to "#94A3B8"
                else -> "#1E293B" to "#E2E8F0"
            }
            tv.backgroundTintList = ColorStateList.valueOf(Color.parseColor(bgHex))
            tv.setTextColor(Color.parseColor(fgHex))
        }
    }

    private enum class OvFilter { ALL, MOVE, FIRE, DAMAGE, ZONE, EVENTS, LOBBY, CONTROL, UDP, TCP, DECODED }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var collapsedContainer: LinearLayout? = null
    private var expandedContainer: LinearLayout? = null
    private var tvTitle: TextView? = null
    private var tvCount: TextView? = null
    private var viewDot: View? = null

    private var viewExpDot: View? = null
    private var tvExpTitle: TextView? = null
    private var tvExpStats: TextView? = null
    private var btnExpVpnToggle: TextView? = null
    private var btnOvFreeze: TextView? = null
    private var tabAll: TextView? = null
    private var tabMove: TextView? = null
    private var tabFire: TextView? = null
    private var tabDmg: TextView? = null
    private var tabZone: TextView? = null
    private var tabEvt: TextView? = null
    private var tabLobby: TextView? = null
    private var tabCtrl: TextView? = null
    private var tabUdp: TextView? = null
    private var tabTcp: TextView? = null
    private var tabDec: TextView? = null
    private var rvPackets: RecyclerView? = null
    private var layoutManager: LinearLayoutManager? = null
    private var detailBox: LinearLayout? = null
    private var ovTagBar: LinearLayout? = null
    private var tvOvTagCmdLabel: TextView? = null
    private var tvDetailBody: TextView? = null

    private var currentFilter = OvFilter.ALL
    private var frozen = false
    private var lastSubmittedSize = 0
    private var selectedPacket: DecodedPacket? = null
    private val adapter = OverlayPacketAdapter { pkt -> showOverlayDetail(pkt) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        if (overlayView == null) {
            createOverlayBubble()
            CaptureStore.isOverlayRunning.value = true
            observeState()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 220
        }

        collapsedContainer = view.findViewById(R.id.overlayCollapsed)
        expandedContainer = view.findViewById(R.id.overlayExpanded)
        tvTitle = view.findViewById(R.id.tvOverlayTitle)
        tvCount = view.findViewById(R.id.tvOverlayCount)
        viewDot = view.findViewById(R.id.viewOverlayDot)

        viewExpDot = view.findViewById(R.id.viewExpDot)
        tvExpTitle = view.findViewById(R.id.tvExpTitle)
        tvExpStats = view.findViewById(R.id.tvExpStats)
        btnExpVpnToggle = view.findViewById(R.id.btnExpVpnToggle)
        btnOvFreeze = view.findViewById(R.id.btnOvFreeze)
        tabAll = view.findViewById(R.id.tabOvAll)
        tabMove = view.findViewById(R.id.tabOvMove)
        tabFire = view.findViewById(R.id.tabOvFire)
        tabDmg = view.findViewById(R.id.tabOvDmg)
        tabZone = view.findViewById(R.id.tabOvZone)
        tabEvt = view.findViewById(R.id.tabOvEvt)
        tabLobby = view.findViewById(R.id.tabOvLobby)
        tabCtrl = view.findViewById(R.id.tabOvCtrl)
        tabUdp = view.findViewById(R.id.tabOvUdp)
        tabTcp = view.findViewById(R.id.tabOvTcp)
        tabDec = view.findViewById(R.id.tabOvDec)
        rvPackets = view.findViewById(R.id.rvOverlayPackets)
        detailBox = view.findViewById(R.id.overlayDetailBox)
        ovTagBar = view.findViewById(R.id.ovTagBar)
        tvOvTagCmdLabel = view.findViewById(R.id.tvOvTagCmdLabel)
        tvDetailBody = view.findViewById(R.id.tvOvDetailBody)

        layoutManager = LinearLayoutManager(this)
        rvPackets?.layoutManager = layoutManager
        rvPackets?.itemAnimator = null
        rvPackets?.adapter = adapter

        val btnCollapsedToggle = view.findViewById<View>(R.id.btnCollapsedToggle)
        attachDragAndClick(btnCollapsedToggle, params, view) { toggleVpnFromOverlay() }

        val dragHeader = view.findViewById<View>(R.id.overlayDragHeader)
        attachDragAndClick(dragHeader, params, view) { /* drag only */ }

        view.findViewById<View>(R.id.btnOverlayExpand).setOnClickListener {
            collapsedContainer?.visibility = View.GONE
            expandedContainer?.visibility = View.VISIBLE
            updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
        }
        view.findViewById<View>(R.id.btnExpCollapse).setOnClickListener {
            selectedPacket = null
            detailBox?.visibility = View.GONE
            rvPackets?.visibility = View.VISIBLE
            expandedContainer?.visibility = View.GONE
            collapsedContainer?.visibility = View.VISIBLE
        }
        view.findViewById<View>(R.id.btnOverlayClose).setOnClickListener { stopSelf() }
        view.findViewById<View>(R.id.btnExpClose).setOnClickListener { stopSelf() }
        btnExpVpnToggle?.setOnClickListener { toggleVpnFromOverlay() }

        view.findViewById<View>(R.id.btnOvDetailBack).setOnClickListener {
            selectedPacket = null
            detailBox?.visibility = View.GONE
            rvPackets?.visibility = View.VISIBLE
        }

        // 1-tap CMD quick taggers inside overlay detail panel
        view.findViewById<View>(R.id.btnOvTagMove).setOnClickListener { quickTagSelected("MOVE") }
        view.findViewById<View>(R.id.btnOvTagFire).setOnClickListener { quickTagSelected("FIRE") }
        view.findViewById<View>(R.id.btnOvTagDmg).setOnClickListener { quickTagSelected("DAMAGE") }
        view.findViewById<View>(R.id.btnOvTagZone).setOnClickListener { quickTagSelected("SAFEZONE") }
        view.findViewById<View>(R.id.btnOvTagReset).setOnClickListener {
            val cmd = selectedPacket?.udpHeader?.cmd ?: return@setOnClickListener
            CaptureStore.removeCmdLabel(this, cmd)
            CaptureStore.packetFeed.value.firstOrNull { it.seq == selectedPacket?.seq }?.let {
                showOverlayDetail(it)
            }
        }

        btnOvFreeze?.setOnClickListener {
            frozen = !frozen
            btnOvFreeze?.text = if (frozen) "LIVE" else "HOLD"
            btnOvFreeze?.setTextColor(
                if (frozen) Color.parseColor("#34D399") else Color.parseColor("#FBBF24")
            )
            if (!frozen) {
                updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
            }
        }

        tabAll?.setOnClickListener { setFilter(OvFilter.ALL) }
        tabMove?.setOnClickListener { setFilter(OvFilter.MOVE) }
        tabFire?.setOnClickListener { setFilter(OvFilter.FIRE) }
        tabDmg?.setOnClickListener { setFilter(OvFilter.DAMAGE) }
        tabZone?.setOnClickListener { setFilter(OvFilter.ZONE) }
        tabEvt?.setOnClickListener { setFilter(OvFilter.EVENTS) }
        tabLobby?.setOnClickListener { setFilter(OvFilter.LOBBY) }
        tabCtrl?.setOnClickListener { setFilter(OvFilter.CONTROL) }
        tabUdp?.setOnClickListener { setFilter(OvFilter.UDP) }
        tabTcp?.setOnClickListener { setFilter(OvFilter.TCP) }
        tabDec?.setOnClickListener { setFilter(OvFilter.DECODED) }

        overlayView = view
        layoutParams = params
        windowManager?.addView(view, params)
        refreshUi(CaptureStore.stats.value)
    }

    private fun quickTagSelected(label: String) {
        val cmd = selectedPacket?.udpHeader?.cmd ?: return
        CaptureStore.setCmdLabel(this, cmd, label)
        CaptureStore.packetFeed.value.firstOrNull { it.seq == selectedPacket?.seq }?.let {
            showOverlayDetail(it)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragAndClick(
        handle: View,
        params: WindowManager.LayoutParams,
        rootView: View,
        onClick: () -> Unit
    ) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        handle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        params.x = initX + dx
                        params.y = initY + dy
                        try {
                            windowManager?.updateViewLayout(rootView, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick()
                    true
                }
                else -> false
            }
        }
    }

    private fun setFilter(filter: OvFilter) {
        currentFilter = filter
        val mutedCol = Color.parseColor("#94A3B8")
        tabAll?.setTextColor(if (filter == OvFilter.ALL) Color.parseColor("#34D399") else mutedCol)
        tabMove?.setTextColor(if (filter == OvFilter.MOVE) Color.parseColor("#6EE7B7") else mutedCol)
        tabFire?.setTextColor(if (filter == OvFilter.FIRE) Color.parseColor("#FDBA74") else mutedCol)
        tabDmg?.setTextColor(if (filter == OvFilter.DAMAGE) Color.parseColor("#FCA5A5") else mutedCol)
        tabZone?.setTextColor(if (filter == OvFilter.ZONE) Color.parseColor("#DDD6FE") else mutedCol)
        tabEvt?.setTextColor(if (filter == OvFilter.EVENTS) Color.parseColor("#93C5FD") else mutedCol)
        tabLobby?.setTextColor(if (filter == OvFilter.LOBBY) Color.parseColor("#7DD3FC") else mutedCol)
        tabCtrl?.setTextColor(if (filter == OvFilter.CONTROL) Color.parseColor("#FDE68A") else mutedCol)
        tabUdp?.setTextColor(if (filter == OvFilter.UDP) Color.parseColor("#34D399") else mutedCol)
        tabTcp?.setTextColor(if (filter == OvFilter.TCP) Color.parseColor("#38BDF8") else mutedCol)
        tabDec?.setTextColor(if (filter == OvFilter.DECODED) Color.parseColor("#FBBF24") else mutedCol)
        updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
    }

    private fun toggleVpnFromOverlay() {
        if (CaptureStore.isVpnRunning) {
            val stopIntent = Intent(this, NetTraceVpnService::class.java).apply {
                action = NetTraceVpnService.ACTION_STOP
            }
            startService(stopIntent)
        } else {
            val prep = VpnService.prepare(this)
            if (prep == null) {
                val startIntent = Intent(this, NetTraceVpnService::class.java).apply {
                    action = NetTraceVpnService.ACTION_START
                }
                ContextCompat.startForegroundService(this, startIntent)
            } else {
                val mainIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(EXTRA_AUTO_START_VPN, true)
                }
                startActivity(mainIntent)
            }
        }
    }

    private fun observeState() {
        scope.launch {
            CaptureStore.vpnRunningState.collectLatest {
                refreshUi(CaptureStore.stats.value)
            }
        }
        scope.launch {
            CaptureStore.stats.collectLatest { stats ->
                refreshUi(stats)
            }
        }
        scope.launch {
            CaptureStore.packetFeed.collectLatest { feed ->
                if (!frozen && expandedContainer?.visibility == View.VISIBLE) {
                    updatePacketList(feed, forceUpdate = false)
                }
            }
        }
        scope.launch {
            CaptureStore.cmdLabelsFlow.collectLatest {
                if (expandedContainer?.visibility == View.VISIBLE) {
                    updatePacketList(CaptureStore.packetFeed.value, forceUpdate = false)
                }
            }
        }
    }

    private fun updatePacketList(feed: List<DecodedPacket>, forceUpdate: Boolean) {
        val filtered = when (currentFilter) {
            OvFilter.ALL -> feed
            OvFilter.MOVE -> feed.filter { it.category == "MOVE" }
            OvFilter.FIRE -> feed.filter { it.category == "FIRE" }
            OvFilter.DAMAGE -> feed.filter { it.category == "DAMAGE" }
            OvFilter.ZONE -> feed.filter { it.category == "ZONE" }
            OvFilter.EVENTS -> feed.filter { it.category == "GAME_EVENT" }
            OvFilter.LOBBY -> feed.filter { it.category == "LOBBY_TCP" }
            OvFilter.CONTROL -> feed.filter { it.category == "MATCH_CONTROL" || it.category == "NOISE_CONTROL" }
            OvFilter.UDP -> feed.filter { it.protocol == ProtocolType.UDP }
            OvFilter.TCP -> feed.filter { it.protocol == ProtocolType.TCP }
            OvFilter.DECODED -> feed.filter { it.decoded }
        }.take(200)

        val lm = layoutManager
        val firstPos = lm?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
        val firstView = if (firstPos != RecyclerView.NO_POSITION) lm?.findViewByPosition(firstPos) else null
        val topOffset = firstView?.top ?: 0
        val addedCount = (filtered.size - lastSubmittedSize).coerceAtLeast(0)

        adapter.submit(filtered)

        // Strictly NO AUTO-SCROLL: preserve user's scroll position when reading packets
        if (!forceUpdate && firstPos > 0 && lm != null) {
            lm.scrollToPositionWithOffset((firstPos + addedCount).coerceAtMost(filtered.lastIndex.coerceAtLeast(0)), topOffset)
        }
        lastSubmittedSize = filtered.size
    }

    private fun showOverlayDetail(pkt: DecodedPacket) {
        selectedPacket = pkt
        val hdr = pkt.udpHeader
        if (hdr != null) {
            ovTagBar?.visibility = View.VISIBLE
            val pinned = CaptureStore.getCmdLabel(hdr.cmd)
            tvOvTagCmdLabel?.text = if (pinned != null) "CMD ${hdr.cmd} [PIN]:" else "CMD ${hdr.cmd}:"
        } else {
            ovTagBar?.visibility = View.GONE
        }

        val sb = StringBuilder()
        sb.appendLine("#${pkt.seq} · [${pkt.actionTag}] · ${pkt.protocol} ${pkt.direction} · ${pkt.payloadLength}B")
        sb.appendLine("Category: ${pkt.category} (${pkt.labelSource})")
        if (pkt.actionDetail.isNotBlank()) {
            sb.appendLine("Type: ${pkt.actionDetail}")
        }
        sb.appendLine("${pkt.srcIp}:${pkt.srcPort} -> ${pkt.dstIp}:${pkt.dstPort}")
        sb.appendLine("Method: ${pkt.decodeMethod}")
        hdr?.let { h ->
            sb.appendLine("\n[RUDP Header]")
            sb.appendLine("cmd=${h.cmd} (${h.cmdName}) opt=${h.sendOption} ord=${h.orderId ?: "-"}")
            sb.appendLine("flags=${h.flags} layout=${h.layout} crc7=${if (h.crc7Ok) "OK" else "BAD"}")
        }
        pkt.protobufTree?.let { tree ->
            sb.appendLine("\n[Protobuf]")
            formatProto(tree, "  ", sb)
        }
        pkt.plainHex?.let {
            sb.appendLine("\n[Plain Hex]")
            sb.appendLine(it.chunked(28).joinToString("\n"))
        }
        sb.appendLine("\n[Wire Hex]")
        sb.appendLine(pkt.payloadHex.chunked(28).joinToString("\n"))

        tvDetailBody?.text = sb.toString()
        rvPackets?.visibility = View.GONE
        detailBox?.visibility = View.VISIBLE
    }

    private fun formatProto(fields: List<ProtoField>, indent: String, out: StringBuilder) {
        for (f in fields) {
            if (f.wireType == "MESSAGE" && f.nested != null) {
                out.appendLine("${indent}f${f.fieldNumber} MSG(${f.value})")
                formatProto(f.nested, "$indent  ", out)
            } else {
                out.appendLine("${indent}f${f.fieldNumber} ${f.wireType}: ${f.value}")
            }
        }
    }

    private fun refreshUi(stats: CaptureStore.CaptureStats) {
        val active = CaptureStore.isVpnRunning
        if (active) {
            collapsedContainer?.setBackgroundResource(R.drawable.bg_overlay_active)
            viewDot?.setBackgroundResource(R.drawable.dot_active)
            viewExpDot?.setBackgroundResource(R.drawable.dot_active)
            tvTitle?.text = "VPN ON"
            tvTitle?.setTextColor(Color.parseColor("#34D399"))
            tvCount?.text = "U:${stats.udpCount} T:${stats.tcpCount}"
            tvCount?.setTextColor(Color.parseColor("#CBD5E1"))
            btnExpVpnToggle?.text = "STOP VPN"
            btnExpVpnToggle?.setTextColor(Color.parseColor("#FCA5A5"))
        } else {
            collapsedContainer?.setBackgroundResource(R.drawable.bg_overlay_idle)
            viewDot?.setBackgroundResource(R.drawable.dot_idle)
            viewExpDot?.setBackgroundResource(R.drawable.dot_idle)
            tvTitle?.text = "VPN OFF"
            tvTitle?.setTextColor(Color.parseColor("#F8FAFC"))
            tvCount?.text = "Tap to Start"
            tvCount?.setTextColor(Color.parseColor("#94A3B8"))
            btnExpVpnToggle?.text = "START VPN"
            btnExpVpnToggle?.setTextColor(Color.parseColor("#34D399"))
        }
        tvExpStats?.text = "UDP ${stats.udpCount} · TCP ${stats.tcpCount} · DECODED ${stats.decodedCount}"
    }

    override fun onDestroy() {
        CaptureStore.isOverlayRunning.value = false
        scope.cancel()
        overlayView?.let { v ->
            try {
                windowManager?.removeView(v)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Floating VPN Monitor",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val hideIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, OverlayControlService::class.java).apply { action = ACTION_HIDE },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("NetTrace Overlay Active")
            .setContentText("Tap bubble to toggle VPN or inspect Move/Fire/Dmg/Zone packets")
            .setContentIntent(openIntent)
            .addAction(0, "Hide", hideIntent)
            .setOngoing(true)
            .build()
    }

    private class OverlayPacketAdapter(
        private val onClick: (DecodedPacket) -> Unit
    ) : RecyclerView.Adapter<OverlayPacketAdapter.VH>() {

        private var items: List<DecodedPacket> = emptyList()

        fun submit(newItems: List<DecodedPacket>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_overlay_packet, parent, false)
            return VH(v, onClick)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
        override fun getItemCount(): Int = items.size

        class VH(itemView: View, private val onClick: (DecodedPacket) -> Unit) : RecyclerView.ViewHolder(itemView) {
            private val tvProto: TextView = itemView.findViewById(R.id.tvOvProto)
            private val tvAction: TextView = itemView.findViewById(R.id.tvOvAction)
            private val tvEndpoint: TextView = itemView.findViewById(R.id.tvOvEndpoint)
            private val tvSize: TextView = itemView.findViewById(R.id.tvOvSize)
            private val tvSummary: TextView = itemView.findViewById(R.id.tvOvSummary)

            fun bind(item: DecodedPacket) {
                tvProto.text = "${item.protocol} ${item.direction}"
                if (item.protocol == ProtocolType.UDP) {
                    tvProto.setBackgroundResource(R.drawable.bg_tag_udp)
                    tvProto.setTextColor(Color.parseColor("#34D399"))
                } else {
                    tvProto.setBackgroundResource(R.drawable.bg_tag_tcp)
                    tvProto.setTextColor(Color.parseColor("#38BDF8"))
                }
                applyActionBadgeStyle(tvAction, item.actionTag)
                tvEndpoint.text = if (item.direction == Direction.C2S) {
                    "→ ${item.dstIp}:${item.dstPort}"
                } else {
                    "← ${item.srcIp}:${item.srcPort}"
                }
                tvSize.text = "${item.payloadLength}B"
                tvSummary.text = item.summary
                tvSummary.setTextColor(
                    if (item.decoded) Color.parseColor("#FBBF24") else Color.parseColor("#64748B")
                )
                itemView.setOnClickListener { onClick(item) }
            }
        }
    }
}
