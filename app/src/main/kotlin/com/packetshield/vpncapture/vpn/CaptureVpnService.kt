package com.packetshield.vpncapture.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import com.packetshield.vpncapture.CaptureConfig
import com.packetshield.vpncapture.proxy.LocalHttpProxyServer
import com.packetshield.vpncapture.storage.CaptureLogger
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors

class CaptureVpnService : VpnService() {
    companion object {
        const val ACTION_START = "com.packetshield.vpncapture.START_VPN"
        const val ACTION_STOP = "com.packetshield.vpncapture.STOP_VPN"
        const val EXTRA_TARGET_PACKAGES = "target_packages"
        @Volatile var isRunning = false
        @Volatile var activeRouteLabel = "Idle"
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunOut: FileOutputStream? = null
    private var udpEngine: UdpNatEngine? = null
    private var tcpEngine: TcpNatEngine? = null
    private var httpProxy: LocalHttpProxyServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TunReader").apply { priority = Thread.NORM_PRIORITY + 2 }
    }
    private val writeLock = Any()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }
        val targets = intent?.getStringExtra(EXTRA_TARGET_PACKAGES).orEmpty()
        startVpn(targets)
        return START_STICKY
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "com.packetshield.vpncapture:VpnWakeLock").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {}
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "com.packetshield.vpncapture:VpnWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}
    }

    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
        wakeLock = null
        wifiLock = null
    }

    private fun startVpn(targetCsv: String) {
        if (isRunning) return
        startForeground(101, buildNotification())
        acquireLocks()

        val builder = Builder()
            .setSession("PacketShield VPN")
            .addAddress("10.8.0.2", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")
            .setMtu(1500)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val packages = targetCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val matched = mutableListOf<String>()
        for (pkgName in packages) {
            try {
                builder.addAllowedApplication(pkgName)
                matched.add(pkgName)
            } catch (_: Exception) {}
        }
        if (matched.isEmpty() && CaptureConfig.EXCLUDE_SELF) {
            try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        }
        activeRouteLabel = if (matched.isNotEmpty()) matched.joinToString(",") else "All Apps (except self)"

        val pfd = builder.establish() ?: run {
            releaseLocks()
            stopSelf()
            return
        }
        vpnInterface = pfd
        isRunning = true

        val logger = CaptureLogger.get(applicationContext)
        val out = FileOutputStream(pfd.fileDescriptor)
        tunOut = out

        val writeToTun: (ByteArray) -> Unit = { pkt ->
            synchronized(writeLock) {
                try { out.write(pkt) } catch (_: Exception) {}
            }
        }

        udpEngine = UdpNatEngine(this, writeToTun, logger)
        tcpEngine = TcpNatEngine(this, writeToTun, logger)
        if (CaptureConfig.ENABLE_LOCAL_PROXY) {
            httpProxy = LocalHttpProxyServer(logger).also { it.start() }
        }

        if (ioExecutor.isShutdown) {
            ioExecutor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "TunReader").apply { priority = Thread.NORM_PRIORITY + 2 }
            }
        }
        ioExecutor.execute {
            val inp = FileInputStream(pfd.fileDescriptor)
            val buffer = ByteBuffer.allocate(32768)
            while (isRunning) {
                try {
                    val len = inp.read(buffer.array())
                    if (len <= 0) continue
                    val pkt = IpPacketParser.parse(buffer.array(), len) ?: continue
                    if (pkt.isUdp) udpEngine?.handleOutbound(pkt)
                    else if (pkt.isTcp) tcpEngine?.handleOutbound(pkt)
                } catch (_: Exception) {
                    if (!isRunning) break
                }
            }
        }
    }

    private fun stopVpn() {
        if (!isRunning && vpnInterface == null) return
        isRunning = false
        activeRouteLabel = "Idle"
        udpEngine?.shutdown()
        tcpEngine?.shutdown()
        httpProxy?.stop()
        udpEngine = null
        tcpEngine = null
        httpProxy = null
        try { vpnInterface?.close() } catch (_: Exception) {}
        vpnInterface = null
        releaseLocks()
        CaptureLogger.get(applicationContext).flushSummary()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val chId = "packetshield_vpn"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(chId, "PacketShield VPN Capture", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        return Notification.Builder(this, chId)
            .setContentTitle("PacketShield VPN")
            .setContentText("Pure VPN Capture active · Zero-Lag TCP / UDP / HTTP")
            .setSmallIcon(android.R.drawable.stat_sys_vp_phone_call)
            .setOngoing(true)
            .build()
    }
}
