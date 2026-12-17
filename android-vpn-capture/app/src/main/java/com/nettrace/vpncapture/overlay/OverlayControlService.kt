package com.nettrace.vpncapture.overlay

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nettrace.vpncapture.MainActivity
import com.nettrace.vpncapture.R
import com.nettrace.vpncapture.decoder.ProtocolDecoder
import com.nettrace.vpncapture.model.DecodedPacket
import com.nettrace.vpncapture.model.Direction
import com.nettrace.vpncapture.model.ProtoField
import com.nettrace.vpncapture.model.ProtocolType
import com.nettrace.vpncapture.storage.CaptureStore
import com.nettrace.vpncapture.ui.TelemetryScopeView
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
                tag == "SKILL" || tag.startsWith("SKILL_") || tag == "ABILITY" -> "#581C87" to "#F0ABFC"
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

        fun formatIdentityBadge(uid: String?, nickname: String?): SpannableStringBuilder {
            val ssb = SpannableStringBuilder()
            if (!uid.isNullOrBlank()) {
                val labelStart = ssb.length
                ssb.append("UID ")
                ssb.setSpan(ForegroundColorSpan(Color.parseColor("#22D3EE")), labelStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), labelStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

                val valStart = ssb.length
                ssb.append(uid)
                ssb.setSpan(ForegroundColorSpan(Color.parseColor("#FDE047")), valStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), valStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (!uid.isNullOrBlank() && !nickname.isNullOrBlank()) {
                val sepStart = ssb.length
                ssb.append("  ·  ")
                ssb.setSpan(ForegroundColorSpan(Color.parseColor("#64748B")), sepStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (!nickname.isNullOrBlank()) {
                val labelStart = ssb.length
                ssb.append("NICK ")
                ssb.setSpan(ForegroundColorSpan(Color.parseColor("#F472B6")), labelStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), labelStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

                val valStart = ssb.length
                ssb.append(nickname)
                ssb.setSpan(ForegroundColorSpan(Color.parseColor("#A7F3D0")), valStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), valStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return ssb
        }

        fun highlightDetailIdentities(
            raw: String,
            uid: String?,
            nickname: String?
        ): SpannableStringBuilder {
            val ssb = SpannableStringBuilder(raw)

            fun highlightAllTokens(tokenList: String?, fgHex: String, bgHex: String) {
                if (tokenList.isNullOrBlank()) return
                val fg = Color.parseColor(fgHex)
                val bg = Color.parseColor(bgHex)
                for (rawTok in tokenList.split(",")) {
                    val tok = rawTok.trim()
                    if (tok.length < 2) continue
                    var idx = raw.indexOf(tok)
                    while (idx >= 0) {
                        val end = idx + tok.length
                        ssb.setSpan(BackgroundColorSpan(bg), idx, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(ForegroundColorSpan(fg), idx, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(StyleSpan(Typeface.BOLD), idx, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        idx = raw.indexOf(tok, end)
                    }
                }
            }

            fun highlightPrefix(prefix: String, fgHex: String) {
                val fg = Color.parseColor(fgHex)
                var idx = raw.indexOf(prefix)
                while (idx >= 0) {
                    val end = idx + prefix.length
                    ssb.setSpan(ForegroundColorSpan(fg), idx, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(StyleSpan(Typeface.BOLD), idx, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    idx = raw.indexOf(prefix, end)
                }
            }

            highlightPrefix("UID:", "#22D3EE")
            highlightPrefix("NICK:", "#F472B6")
            highlightAllTokens(uid, "#FDE047", "#1E3A5F")
            highlightAllTokens(nickname, "#F472B6", "#3B0764")
            return ssb
        }
    }

    private enum class OvFilter { ALL, MOVE, FIRE, DAMAGE, SKILL, ZONE, EVENTS, LOBBY, CONTROL, UDP, TCP, HTTP, DECODED }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var collapsedContainer: LinearLayout? = null
    private var expandedContainer: LinearLayout? = null
    private var ovCompactScope: TelemetryScopeView? = null
    private var ovLiveScope: TelemetryScopeView? = null
    private var tvTitle: TextView? = null
    private var tvCount: TextView? = null
    private var viewDot: View? = null

    private var viewExpDot: View? = null
    private var tvExpTitle: TextView? = null
    private var tvExpStats: TextView? = null
    private var btnExpVpnToggle: TextView? = null
    private var btnOvSpot: TextView? = null
    private var btnOvFreeze: TextView? = null
    private var tabAll: TextView? = null
    private var tabMove: TextView? = null
    private var tabFire: TextView? = null
    private var tabDmg: TextView? = null
    private var tabSkill: TextView? = null
    private var tabZone: TextView? = null
    private var tabEvt: TextView? = null
    private var tabLobby: TextView? = null
    private var tabCtrl: TextView? = null
    private var tabUdp: TextView? = null
    private var tabTcp: TextView? = null
    private var tabHttp: TextView? = null
    private var tabDec: TextView? = null
    private var rvPackets: RecyclerView? = null
    private var layoutManager: LinearLayoutManager? = null
    private var detailBox: LinearLayout? = null
    private var ovDetailScroll: ScrollView? = null
    private var btnOvDetailCopy: TextView? = null
    private var ovTagBar: LinearLayout? = null
    private var btnOvTagSkill: View? = null
    private var tvOvTagCmdLabel: TextView? = null
    private var tvDetailBody: TextView? = null

    private var currentFilter = OvFilter.ALL
    private var frozen = false
    private var spotWindowStartMs = 0L
    private var spotWindowEndMs = 0L
    private var spotCountdownJob: Job? = null
    private var isRvTouching = false
    private var isRvScrolling = false
    private var pendingFeedUpdate: List<DecodedPacket>? = null
    private var selectedPacket: DecodedPacket? = null
    private val adapter = OverlayPacketAdapter { pkt -> showOverlayDetail(pkt) }

    private var dotPulseAnimator: ObjectAnimator? = null
    private var expDotPulseAnimator: ObjectAnimator? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        try {
            startForeground(NOTIF_ID, buildNotification())
        } catch (_: Exception) {
        }
        if (intent?.action == ACTION_HIDE || !Settings.canDrawOverlays(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (overlayView == null) {
            createOverlayBubble()
            if (overlayView != null) {
                CaptureStore.isOverlayRunning.value = true
                observeState()
            }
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
        ovCompactScope = view.findViewById<TelemetryScopeView>(R.id.ovCompactScope)?.apply {
            mode = TelemetryScopeView.Mode.COMPACT_RADAR
        }
        ovLiveScope = view.findViewById<TelemetryScopeView>(R.id.ovLiveScope)?.apply {
            mode = TelemetryScopeView.Mode.HUD_SCOPE
        }
        tvTitle = view.findViewById(R.id.tvOverlayTitle)
        tvCount = view.findViewById(R.id.tvOverlayCount)
        viewDot = view.findViewById(R.id.viewOverlayDot)

        viewExpDot = view.findViewById(R.id.viewExpDot)
        tvExpTitle = view.findViewById(R.id.tvExpTitle)
        tvExpStats = view.findViewById(R.id.tvExpStats)
        btnExpVpnToggle = view.findViewById(R.id.btnExpVpnToggle)
        btnOvSpot = view.findViewById(R.id.btnOvSpot)
        btnOvFreeze = view.findViewById(R.id.btnOvFreeze)
        tabAll = view.findViewById(R.id.tabOvAll)
        tabMove = view.findViewById(R.id.tabOvMove)
        tabFire = view.findViewById(R.id.tabOvFire)
        tabDmg = view.findViewById(R.id.tabOvDmg)
        tabSkill = view.findViewById(R.id.tabOvSkill)
        tabZone = view.findViewById(R.id.tabOvZone)
        tabEvt = view.findViewById(R.id.tabOvEvt)
        tabLobby = view.findViewById(R.id.tabOvLobby)
        tabCtrl = view.findViewById(R.id.tabOvCtrl)
        tabUdp = view.findViewById(R.id.tabOvUdp)
        tabTcp = view.findViewById(R.id.tabOvTcp)
        tabHttp = view.findViewById(R.id.tabOvHttp)
        tabDec = view.findViewById(R.id.tabOvDec)
        rvPackets = view.findViewById(R.id.rvOverlayPackets)
        detailBox = view.findViewById(R.id.overlayDetailBox)
        ovDetailScroll = view.findViewById(R.id.ovDetailScroll)
        btnOvDetailCopy = view.findViewById(R.id.btnOvDetailCopy)
        ovTagBar = view.findViewById(R.id.ovTagBar)
        btnOvTagSkill = view.findViewById(R.id.btnOvTagSkill)
        tvOvTagCmdLabel = view.findViewById(R.id.tvOvTagCmdLabel)
        tvDetailBody = view.findViewById(R.id.tvOvDetailBody)

        layoutManager = LinearLayoutManager(this)
        rvPackets?.layoutManager = layoutManager
        rvPackets?.itemAnimator = null
        rvPackets?.setHasFixedSize(false)
        rvPackets?.isNestedScrollingEnabled = false
        rvPackets?.adapter = adapter

        rvPackets?.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> isRvTouching = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isRvTouching = false
                    flushPendingOverlayFeed()
                }
            }
            false
        }
        rvPackets?.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                isRvScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                if (!isRvScrolling) {
                    flushPendingOverlayFeed()
                }
            }
        })

        val btnCollapsedToggle = view.findViewById<View>(R.id.btnCollapsedToggle)
        attachDragAndClick(btnCollapsedToggle, params, view) { toggleVpnFromOverlay() }

        val dragHeader = view.findViewById<View>(R.id.overlayDragHeader)
        attachDragAndClick(dragHeader, params, view) { /* drag only */ }

        view.findViewById<View>(R.id.btnOverlayExpand).setOnClickListener {
            collapsedContainer?.visibility = View.GONE
            expandedContainer?.visibility = View.VISIBLE
            expandedContainer?.alpha = 0.85f
            expandedContainer?.scaleX = 0.96f
            expandedContainer?.scaleY = 0.96f
            expandedContainer?.animate()
                ?.alpha(1f)
                ?.scaleX(1f)
                ?.scaleY(1f)
                ?.setDuration(170L)
                ?.setInterpolator(DecelerateInterpolator())
                ?.start()
            updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
        }
        view.findViewById<View>(R.id.btnExpCollapse).setOnClickListener {
            selectedPacket = null
            detailBox?.visibility = View.GONE
            rvPackets?.visibility = View.VISIBLE
            expandedContainer?.visibility = View.GONE
            collapsedContainer?.visibility = View.VISIBLE
            pendingFeedUpdate = null
        }
        view.findViewById<View>(R.id.btnOverlayClose).setOnClickListener { stopSelf() }
        view.findViewById<View>(R.id.btnExpClose).setOnClickListener { stopSelf() }
        btnExpVpnToggle?.setOnClickListener { toggleVpnFromOverlay() }

        view.findViewById<View>(R.id.btnOvDetailBack).setOnClickListener {
            selectedPacket = null
            detailBox?.visibility = View.GONE
            rvPackets?.visibility = View.VISIBLE
            flushPendingOverlayFeed(force = true)
        }

        btnOvDetailCopy?.setOnClickListener {
            val txt = tvDetailBody?.text?.toString().orEmpty()
            if (txt.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("NetTrace Packet", txt))
                btnOvDetailCopy?.text = "COPIED"
                Toast.makeText(this, "Packet copied", Toast.LENGTH_SHORT).show()
                scope.launch {
                    delay(1200L)
                    btnOvDetailCopy?.text = "COPY"
                }
            }
        }

        // 1-tap CMD quick taggers inside overlay detail panel
        view.findViewById<View>(R.id.btnOvTagMove).setOnClickListener { quickTagSelected("MOVE") }
        view.findViewById<View>(R.id.btnOvTagFire).setOnClickListener { quickTagSelected("FIRE") }
        view.findViewById<View>(R.id.btnOvTagDmg).setOnClickListener { quickTagSelected("DAMAGE") }
        btnOvTagSkill?.setOnClickListener { quickTagSelected("SKILL") }
        view.findViewById<View>(R.id.btnOvTagZone).setOnClickListener { quickTagSelected("SAFEZONE") }
        view.findViewById<View>(R.id.btnOvTagReset).setOnClickListener {
            val cmd = selectedPacket?.udpHeader?.cmd ?: return@setOnClickListener
            CaptureStore.removeCmdLabel(this, cmd)
            CaptureStore.packetFeed.value.firstOrNull { it.seq == selectedPacket?.seq }?.let {
                showOverlayDetail(it)
            }
        }

        btnOvSpot?.setOnClickListener {
            if (spotWindowStartMs > 0L) {
                spotCountdownJob?.cancel()
                spotWindowStartMs = 0L
                spotWindowEndMs = 0L
                frozen = false
                updateSpotAndFreezeUi()
                updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
            } else {
                spotCountdownJob?.cancel()
                spotWindowStartMs = System.currentTimeMillis()
                spotWindowEndMs = 0L
                frozen = false
                updateSpotAndFreezeUi()
                updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
                spotCountdownJob = scope.launch {
                    delay(2500L)
                    spotWindowEndMs = System.currentTimeMillis()
                    frozen = true
                    updateSpotAndFreezeUi()
                    updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
                }
            }
        }

        btnOvFreeze?.setOnClickListener {
            frozen = !frozen
            if (!frozen && spotWindowStartMs > 0L && spotWindowEndMs > 0L) {
                spotWindowStartMs = 0L
                spotWindowEndMs = 0L
            }
            updateSpotAndFreezeUi()
            if (!frozen) {
                updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
            }
        }

        tabAll?.setOnClickListener { setFilter(OvFilter.ALL) }
        tabMove?.setOnClickListener { setFilter(OvFilter.MOVE) }
        tabFire?.setOnClickListener { setFilter(OvFilter.FIRE) }
        tabDmg?.setOnClickListener { setFilter(OvFilter.DAMAGE) }
        tabSkill?.setOnClickListener { setFilter(OvFilter.SKILL) }
        tabZone?.setOnClickListener { setFilter(OvFilter.ZONE) }
        tabEvt?.setOnClickListener { setFilter(OvFilter.EVENTS) }
        tabLobby?.setOnClickListener { setFilter(OvFilter.LOBBY) }
        tabCtrl?.setOnClickListener { setFilter(OvFilter.CONTROL) }
        tabUdp?.setOnClickListener { setFilter(OvFilter.UDP) }
        tabTcp?.setOnClickListener { setFilter(OvFilter.TCP) }
        tabHttp?.setOnClickListener { setFilter(OvFilter.HTTP) }
        tabDec?.setOnClickListener { setFilter(OvFilter.DECODED) }

        try {
            windowManager?.addView(view, params)
            overlayView = view
            layoutParams = params
            refreshUi(CaptureStore.stats.value, CaptureStore.liveRate.value)
        } catch (_: Exception) {
            overlayView = null
            layoutParams = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun quickTagSelected(label: String) {
        val cmd = selectedPacket?.udpHeader?.cmd ?: return
        if (cmd in ProtocolDecoder.NON_SKILL_CMDS && CaptureStore.resolveCategory(label) == "SKILL") {
            Toast.makeText(this, "CMD $cmd is blocked from SKILL tag", Toast.LENGTH_SHORT).show()
            return
        }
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
        fun styleTab(tab: TextView?, active: Boolean, activeHex: String) {
            tab?.setBackgroundResource(if (active) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected)
            tab?.setTextColor(if (active) Color.parseColor(activeHex) else mutedCol)
        }
        styleTab(tabAll, filter == OvFilter.ALL, "#22D3EE")
        styleTab(tabMove, filter == OvFilter.MOVE, "#6EE7B7")
        styleTab(tabFire, filter == OvFilter.FIRE, "#FDBA74")
        styleTab(tabDmg, filter == OvFilter.DAMAGE, "#FCA5A5")
        styleTab(tabSkill, filter == OvFilter.SKILL, "#F0ABFC")
        styleTab(tabZone, filter == OvFilter.ZONE, "#DDD6FE")
        styleTab(tabEvt, filter == OvFilter.EVENTS, "#93C5FD")
        styleTab(tabLobby, filter == OvFilter.LOBBY, "#7DD3FC")
        styleTab(tabCtrl, filter == OvFilter.CONTROL, "#FDE68A")
        styleTab(tabUdp, filter == OvFilter.UDP, "#34D399")
        styleTab(tabTcp, filter == OvFilter.TCP, "#38BDF8")
        styleTab(tabHttp, filter == OvFilter.HTTP, "#F472B6")
        styleTab(tabDec, filter == OvFilter.DECODED, "#FBBF24")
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
                refreshUi(CaptureStore.stats.value, CaptureStore.liveRate.value)
            }
        }
        scope.launch {
            CaptureStore.stats.collectLatest { stats ->
                refreshUi(stats, CaptureStore.liveRate.value)
            }
        }
        scope.launch {
            CaptureStore.liveRate.collectLatest { rate ->
                ovLiveScope?.updateRate(rate.pps, rate.kbPerSec)
                refreshUi(CaptureStore.stats.value, rate)
            }
        }
        scope.launch {
            CaptureStore.packetPulseFlow.collect { pulse ->
                ovCompactScope?.pushPacketPulse(pulse.isUdp, pulse.isC2s, pulse.length, pulse.decoded)
                ovLiveScope?.pushPacketPulse(pulse.isUdp, pulse.isC2s, pulse.length, pulse.decoded)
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

    private fun updateDotPulse(active: Boolean) {
        if (active) {
            if (dotPulseAnimator == null) {
                dotPulseAnimator = viewDot?.let { createPulseAnimator(it) }
                dotPulseAnimator?.start()
            }
            if (expDotPulseAnimator == null) {
                expDotPulseAnimator = viewExpDot?.let { createPulseAnimator(it) }
                expDotPulseAnimator?.start()
            }
        } else {
            dotPulseAnimator?.cancel()
            dotPulseAnimator = null
            expDotPulseAnimator?.cancel()
            expDotPulseAnimator = null
            viewDot?.apply { alpha = 1f; scaleX = 1f; scaleY = 1f }
            viewExpDot?.apply { alpha = 1f; scaleX = 1f; scaleY = 1f }
        }
    }

    private fun createPulseAnimator(target: View): ObjectAnimator {
        val sx = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.85f, 1.3f)
        val sy = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.85f, 1.3f)
        val a = PropertyValuesHolder.ofFloat(View.ALPHA, 0.55f, 1f)
        return ObjectAnimator.ofPropertyValuesHolder(target, sx, sy, a).apply {
            duration = 760L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
        }
    }

    private fun flushPendingOverlayFeed(force: Boolean = false) {
        if (frozen || expandedContainer?.visibility != View.VISIBLE) return
        if (isRvTouching || isRvScrolling || detailBox?.visibility == View.VISIBLE) return
        val pending = pendingFeedUpdate
        if (pending != null) {
            pendingFeedUpdate = null
            updatePacketList(pending, forceUpdate = force)
        } else if (force) {
            updatePacketList(CaptureStore.packetFeed.value, forceUpdate = true)
        }
    }

    private fun updateSpotAndFreezeUi() {
        btnOvFreeze?.text = if (frozen) "LIVE" else "HOLD"
        btnOvFreeze?.setBackgroundResource(
            if (frozen) R.drawable.bg_tab_selected else R.drawable.bg_tab_unselected
        )
        btnOvFreeze?.setTextColor(
            if (frozen) Color.parseColor("#34D399") else Color.parseColor("#FBBF24")
        )
        when {
            spotWindowStartMs > 0L && spotWindowEndMs == 0L -> {
                btnOvSpot?.text = "REC.."
                btnOvSpot?.setBackgroundResource(R.drawable.bg_tab_selected)
                btnOvSpot?.setTextColor(Color.parseColor("#F472B6"))
            }
            spotWindowStartMs > 0L && spotWindowEndMs > 0L -> {
                btnOvSpot?.text = "SPOT✕"
                btnOvSpot?.setBackgroundResource(R.drawable.bg_tab_selected)
                btnOvSpot?.setTextColor(Color.parseColor("#F0ABFC"))
            }
            else -> {
                btnOvSpot?.text = "SPOT"
                btnOvSpot?.setBackgroundResource(R.drawable.bg_tab_unselected)
                btnOvSpot?.setTextColor(Color.parseColor("#F472B6"))
            }
        }
    }

    private fun updatePacketList(feed: List<DecodedPacket>, forceUpdate: Boolean) {
        if (!forceUpdate && (isRvTouching || isRvScrolling || detailBox?.visibility == View.VISIBLE)) {
            pendingFeedUpdate = feed
            return
        }
        pendingFeedUpdate = null

        val scopedFeed = if (spotWindowStartMs > 0L) {
            val endCap = if (spotWindowEndMs > 0L) spotWindowEndMs else Long.MAX_VALUE
            feed.filter { pkt ->
                pkt.timestampMs in spotWindowStartMs..endCap &&
                    pkt.category != "MOVE" &&
                    pkt.category != "NOISE_CONTROL"
            }
        } else {
            feed
        }

        val filtered = when (currentFilter) {
            OvFilter.ALL -> scopedFeed
            OvFilter.MOVE -> scopedFeed.filter { it.category == "MOVE" }
            OvFilter.FIRE -> scopedFeed.filter { it.category == "FIRE" }
            OvFilter.DAMAGE -> scopedFeed.filter { it.category == "DAMAGE" }
            OvFilter.SKILL -> scopedFeed.filter { it.category == "SKILL" }
            OvFilter.ZONE -> scopedFeed.filter { it.category == "ZONE" }
            OvFilter.EVENTS -> scopedFeed.filter { it.category == "GAME_EVENT" }
            OvFilter.LOBBY -> scopedFeed.filter { it.category == "LOBBY_TCP" }
            OvFilter.CONTROL -> scopedFeed.filter { it.category == "MATCH_CONTROL" || it.category == "NOISE_CONTROL" }
            OvFilter.UDP -> scopedFeed.filter { it.protocol == ProtocolType.UDP }
            OvFilter.TCP -> scopedFeed.filter { it.protocol == ProtocolType.TCP }
            OvFilter.HTTP -> scopedFeed.filter { it.protocol == ProtocolType.HTTP }
            OvFilter.DECODED -> scopedFeed.filter { it.decoded }
        }.take(200)

        val lm = layoutManager
        val firstPos = lm?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
        val firstView = if (firstPos != RecyclerView.NO_POSITION) lm?.findViewByPosition(firstPos) else null
        val topOffset = firstView?.top ?: 0

        adapter.submit(filtered)

        // Keep pinned at top ONLY if user was resting at exact index 0; otherwise DiffUtil preserves reading offset smoothly
        if ((forceUpdate || (firstPos == 0 && topOffset == 0)) && filtered.isNotEmpty() && lm != null) {
            lm.scrollToPositionWithOffset(0, 0)
        }
    }

    private fun showOverlayDetail(pkt: DecodedPacket) {
        selectedPacket = pkt
        val hdr = pkt.udpHeader
        if (hdr != null) {
            ovTagBar?.visibility = View.VISIBLE
            btnOvTagSkill?.visibility = if (hdr.cmd in ProtocolDecoder.NON_SKILL_CMDS) View.GONE else View.VISIBLE
            val pinned = CaptureStore.getCmdLabel(hdr.cmd)
            tvOvTagCmdLabel?.text = if (pinned != null) "CMD ${hdr.cmd} [PIN]:" else "CMD ${hdr.cmd}:"
        } else {
            ovTagBar?.visibility = View.GONE
        }

        val sb = StringBuilder()
        sb.appendLine("#${pkt.seq} · [${pkt.actionTag}] · ${pkt.protocol} ${pkt.direction} · ${pkt.payloadLength}B")
        pkt.capturedUid?.let { sb.appendLine("UID: $it") }
        pkt.capturedNickname?.let { sb.appendLine("NICK: $it") }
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
        pkt.decodedText?.let { txt ->
            sb.appendLine("\n[Decoded Body]")
            sb.appendLine(txt)
        }
        pkt.httpHeaders?.let { hdrs ->
            sb.appendLine("\n[HTTP Headers]")
            sb.appendLine(hdrs)
        }
        pkt.plainHex?.let {
            sb.appendLine("\n[Plain Hex]")
            sb.appendLine(it.chunked(28).joinToString("\n"))
        }
        sb.appendLine("\n[Wire Hex]")
        sb.appendLine(pkt.payloadHex.chunked(28).joinToString("\n"))

        btnOvDetailCopy?.text = "COPY"
        tvDetailBody?.text = highlightDetailIdentities(sb.toString(), pkt.capturedUid, pkt.capturedNickname)
        rvPackets?.visibility = View.GONE
        detailBox?.visibility = View.VISIBLE
        ovDetailScroll?.post { ovDetailScroll?.scrollTo(0, 0) }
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

    private fun refreshUi(stats: CaptureStore.CaptureStats, rate: CaptureStore.LiveRate) {
        val active = CaptureStore.isVpnRunning
        ovCompactScope?.setCapturing(active)
        ovLiveScope?.setCapturing(active)
        updateDotPulse(active)

        if (active) {
            collapsedContainer?.setBackgroundResource(R.drawable.bg_overlay_active)
            viewDot?.setBackgroundResource(R.drawable.dot_active)
            viewExpDot?.setBackgroundResource(R.drawable.dot_active)
            tvTitle?.text = "LIVE HUD"
            tvTitle?.setTextColor(Color.parseColor("#22D3EE"))
            tvCount?.text = "${rate.pps}/s · U:${stats.udpCount} T:${stats.tcpCount} H:${stats.httpCount}"
            tvCount?.setTextColor(Color.parseColor("#6EE7B7"))
            btnExpVpnToggle?.text = "STOP VPN"
            btnExpVpnToggle?.setTextColor(Color.parseColor("#FCA5A5"))
        } else {
            collapsedContainer?.setBackgroundResource(R.drawable.bg_overlay_idle)
            viewDot?.setBackgroundResource(R.drawable.dot_idle)
            viewExpDot?.setBackgroundResource(R.drawable.dot_idle)
            tvTitle?.text = "STANDBY"
            tvTitle?.setTextColor(Color.parseColor("#E2E8F0"))
            tvCount?.text = "TAP TO CAPTURE"
            tvCount?.setTextColor(Color.parseColor("#94A3B8"))
            btnExpVpnToggle?.text = "START VPN"
            btnExpVpnToggle?.setTextColor(Color.parseColor("#34D399"))
        }
        tvExpStats?.text = "UDP ${stats.udpCount} · TCP ${stats.tcpCount} · HTTP ${stats.httpCount} · DEC ${stats.decodedCount}"
    }

    override fun onDestroy() {
        CaptureStore.isOverlayRunning.value = false
        dotPulseAnimator?.cancel()
        expDotPulseAnimator?.cancel()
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
            .setContentTitle("NetTrace HUD Active")
            .setContentText("Live radar & packet telemetry monitor running")
            .setContentIntent(openIntent)
            .addAction(0, "Hide", hideIntent)
            .setOngoing(true)
            .build()
    }

    private class OverlayPacketAdapter(
        private val onClick: (DecodedPacket) -> Unit
    ) : RecyclerView.Adapter<OverlayPacketAdapter.VH>() {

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
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_overlay_packet, parent, false)
            return VH(v, onClick)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
        override fun getItemCount(): Int = items.size

        class VH(itemView: View, private val onClick: (DecodedPacket) -> Unit) : RecyclerView.ViewHolder(itemView) {
            private val strip: View = itemView.findViewById(R.id.viewOvStrip)
            private val tvProto: TextView = itemView.findViewById(R.id.tvOvProto)
            private val tvAction: TextView = itemView.findViewById(R.id.tvOvAction)
            private val tvEndpoint: TextView = itemView.findViewById(R.id.tvOvEndpoint)
            private val tvSize: TextView = itemView.findViewById(R.id.tvOvSize)
            private val tvSummary: TextView = itemView.findViewById(R.id.tvOvSummary)
            private val tvIdentity: TextView = itemView.findViewById(R.id.tvOvIdentity)

            fun bind(item: DecodedPacket) {
                tvProto.text = "${item.protocol} ${item.direction}"
                when (item.protocol) {
                    ProtocolType.UDP -> {
                        tvProto.setBackgroundResource(R.drawable.bg_tag_udp)
                        tvProto.setTextColor(Color.parseColor("#34D399"))
                    }
                    ProtocolType.HTTP -> {
                        tvProto.setBackgroundResource(R.drawable.bg_tag_tcp)
                        tvProto.setTextColor(Color.parseColor("#F472B6"))
                    }
                    ProtocolType.TCP -> {
                        tvProto.setBackgroundResource(R.drawable.bg_tag_tcp)
                        tvProto.setTextColor(Color.parseColor("#38BDF8"))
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
                strip.setBackgroundColor(Color.parseColor(stripColor))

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
                if (hasIdentity) {
                    tvIdentity.visibility = View.VISIBLE
                    tvIdentity.text = formatIdentityBadge(item.capturedUid, item.capturedNickname)
                } else {
                    tvIdentity.visibility = View.GONE
                }
                itemView.setOnClickListener { onClick(item) }
            }
        }
    }
}
