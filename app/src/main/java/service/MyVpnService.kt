package com.example.matinvpn.service
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.Context
import android.net.VpnService
import android.net.TrafficStats
import android.content.pm.ServiceInfo
import android.os.Build
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import Models.AppUsageAccess
import Models.AppUpdateRepository
import Models.MembershipRepository
import Models.TelemetryReportRepository
import Models.SubscriptionManager
import Models.XrayConfigBuilder
import Models.XrayCoreEnvironment
import Models.XrayDiagnostics
import hev.htproxy.TProxyService as HevSocks5Tunnel
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File

@SuppressLint("VpnServicePolicy")
/** Android foreground service that owns TUN, Xray, tunnel state, and the connection notification. */
class MyVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    @Volatile
    private var isRunning = false
    @Volatile
    private var connectionStarting = false
    private var foregroundNotificationStarted = false
    private var tun2SocksStarted = false
    private var coreController: CoreController? = null
    private var currentConfigLink: String? = null
    @Volatile
    private var trafficMonitorRunning = false
    private var trafficMonitorThread: Thread? = null
    @Volatile
    private var uploadBytesPerSecond = 0L
    @Volatile
    private var downloadBytesPerSecond = 0L

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            handleStartCommand(intent)
        } catch (error: Exception) {
            try {
                TelemetryReportRepository.recordError(this, error)
            } catch (reportError: Exception) {
                Log.w("APP_TELEMETRY", "Could not queue service error summary", reportError)
            }
            Log.e("VPN_DIAG", "VPN service command failed safely", error)
            try {
                stopVpnConnection()
            } catch (cleanupError: Exception) {
                Log.e("VPN_DIAG", "VPN cleanup after command failure failed", cleanupError)
            }
            try {
                reportVpnState("failed", "service_command")
            } catch (reportError: Exception) {
                Log.e("VPN_DIAG", "Could not report VPN command failure", reportError)
            }
            START_NOT_STICKY
        }
    }

    private fun handleStartCommand(intent: Intent?): Int {
        if (intent?.action == ACTION_STOP_VPN) {
            Log.i("VPN_DIAG", "VPN disconnect requested from notification")
            stopVpnConnection()
            return START_NOT_STICKY
        }

        if (AppUpdateRepository.isUpdateRequired(this)) {
            Log.w("VPN_DIAG", "VPN connection denied: an app update is required")
            if (isRunning || connectionStarting) {
                stopVpnConnection(
                    stopService = false,
                    reportDisconnected = true,
                    removeForeground = false
                )
            }
            reportVpnState("failed", "required_update")
            stopSelf()
            return START_NOT_STICKY
        }

        if (AppUpdateRepository.isCheckPending(this)) {
            Log.i("VPN_DIAG", "VPN start deferred until GitHub update check completes")
            if (isRunning) return START_STICKY
            reportVpnState("failed", "update_check_pending")
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_CONNECT_VPN) {
            val savedConfig = getSavedConfigLink()
            if (savedConfig.isNullOrBlank()) {
                Log.e("VPN_DIAG", "Notification connect requested but no saved server is available")
                showVpnNotification(connected = false)
                return START_NOT_STICKY
            }
            if (!MembershipRepository.isVerified(this) &&
                !MembershipRepository.isBootstrapConfigAllowed(this, savedConfig)
            ) {
                Log.w("VPN_MEMBERSHIP", "Notification reconnect rejected before membership verification")
                reportVpnState("failed", "membership_required")
                return START_NOT_STICKY
            }
            if (isRunning) {
                stopVpnConnection(
                    stopService = false,
                    reportDisconnected = false,
                    removeForeground = false
                )
            }
            connectionStarting = true
            reportVpnState("connecting")
            showVpnNotification(connected = false)
            startVpnConnection(savedConfig)
            return START_STICKY
        }

        val configLink = intent?.getStringExtra("CONFIG_LINK")
            ?: if (intent == null) getSavedConfigLink() else null

        if (configLink.isNullOrEmpty()) {
            Log.e("VPN_DIAG", "VPN start rejected: config link is empty")
            if (intent == null && !getSavedConfigLink().isNullOrBlank()) {
                showVpnNotification(connected = false)
                return START_STICKY
            }
            reportVpnState("failed", "empty_config")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!MembershipRepository.isVerified(this) &&
            !MembershipRepository.isBootstrapConfigAllowed(this, configLink)
        ) {
            Log.w("VPN_MEMBERSHIP", "VPN start rejected before Telegram membership verification")
            reportVpnState("failed", "membership_required")
            stopSelf()
            return START_NOT_STICKY
        }

        saveConfigLink(configLink)
        connectionStarting = true
        reportVpnState("connecting")
        try {
            showVpnNotification(connected = false)
            startVpnConnection(configLink)
        } catch (e: Exception) {
            Log.e("VPN_DIAG", "VPN foreground notification failed (${e.javaClass.simpleName})")
            stopVpnConnection()
            reportVpnState("failed", "foreground_notification")
        }

        return START_STICKY
    }

    override fun onRevoke() {
        Log.d("VPN_SERVICE", "مجوز VPN توسط اندروید لغو شد.")
        stopVpnSafely("VPN permission revoked")
    }

    /** Starts Xray before the TUN bridge so upstream sockets are ready when packets arrive. */
    private fun startVpnConnection(configLink: String) {
        if (isRunning) {
            if (currentConfigLink?.let(SubscriptionManager::configIdentity) ==
                SubscriptionManager.configIdentity(configLink)
            ) {
                Log.i("VPN_DIAG", "VPN start ignored: requested server is already active")
                connectionStarting = false
                reportVpnState("connected")
                return
            }

            Log.i("VPN_DIAG", "Switching VPN server")
            stopVpnConnection(
                stopService = false,
                reportDisconnected = false,
                removeForeground = false
            )
        }

        connectionStarting = true
        try {
            val jsonConfig = buildJsonFromLink(configLink)
            createXrayConfigFile(jsonConfig)
            setupTunInterface()
            startXrayCore(jsonConfig)
            startTun2Socks()
            isRunning = true
            connectionStarting = false
            currentConfigLink = configLink
            startTrafficMonitor()
            showVpnNotification(connected = true)
            Log.i("VPN_DIAG", "VPN startup completed: TUN, Xray, and SOCKS bridge are active")
            reportVpnState("connected")

        } catch (e: Exception) {
            connectionStarting = false
            val error = XrayDiagnostics.errorCategory(e)
            Log.e("VPN_DIAG", "VPN startup failed error=$error")
            try {
                TelemetryReportRepository.recordError(this, e)
            } catch (reportError: Exception) {
                Log.w("APP_TELEMETRY", "Could not queue VPN error summary", reportError)
            }
            stopVpnConnection()
            reportVpnState("failed", error)
        }
    }

    /** Routes both IP families through the tunnel and sends DNS to Hev's mapped-DNS listener. */
    private fun setupTunInterface() {
        val builder = Builder()
            .setSession("MyKotlinVpn")
            .addAddress("26.26.26.1", 24)
            .addAddress("fd00:1:2:3:4:5:6:7", 128)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDnsServer(MAPPED_DNS_ADDRESS)
            .setMtu(TUN_MTU)

        builder.addDisallowedApplication(packageName)
        vpnInterface = builder.establish()
            ?: throw IllegalStateException("اندروید نتوانست رابط TUN را ایجاد کند.")
        Log.i("VPN_DIAG", "Android TUN interface established")
    }

    /** Forwards packets read from Android's TUN descriptor to Xray's local SOCKS inbound. */
    private fun startTun2Socks() {
        val tun = vpnInterface
            ?: throw IllegalStateException("رابط TUN آماده نیست.")
        val config = """
            tunnel:
              mtu: $TUN_MTU
              ipv4: 26.26.26.1
              ipv6: 'fd00:1:2:3:4:5:6:7'
            socks5:
              address: 127.0.0.1
              port: 10808
              domain-address-type: unspec
              udp: 'udp'
            mapdns:
              address: $MAPPED_DNS_ADDRESS
              port: 53
              network: $MAPPED_DNS_NETWORK
              netmask: $MAPPED_DNS_NETMASK
              cache-size: 10000
            misc:
              log-level: warn
        """.trimIndent()
        val configFile = File(applicationContext.filesDir, "hev-socks5-tunnel.yaml")
        configFile.writeText(config)

        if (!HevSocks5Tunnel.TProxyStartService(configFile.absolutePath, tun.fd)) {
            throw IllegalStateException("پل TUN به SOCKS شروع نشد.")
        }
        tun2SocksStarted = true
        Log.i("VPN_DIAG", "TUN-to-SOCKS bridge started")
    }

    private fun startXrayCore(config: String) {
        XrayCoreEnvironment.initialize(applicationContext)

        val callback = object : CoreCallbackHandler {
            override fun onEmitStatus(p0: Long, p1: String?): Long {
                Log.i("VPN_DIAG", "Xray status changed code=$p0")
                return 0
            }

            override fun shutdown(): Long {
                Log.w("VPN_DIAG", "Xray core shutdown callback received")
                return 0
            }

            override fun startup(): Long {
                Log.i("VPN_DIAG", "Xray core startup callback received")
                return 0
            }
        }

        coreController = Libv2ray.newCoreController(callback)
        val controller = coreController
            ?: throw IllegalStateException("ساخت کنترلر Xray ناموفق بود.")
        controller.startLoop(config)
        if (!controller.isRunning) {
            throw IllegalStateException("Xray core did not enter the running state")
        }
        Log.i("VPN_DIAG", "Xray core is running")
    }

    private fun createXrayConfigFile(jsonConfig: String): File {
        val file = File(applicationContext.filesDir, "config.json")
        file.writeText(jsonConfig)
        return file
    }

    private fun buildJsonFromLink(link: String): String {
        val protocol = link.substringBefore("://").lowercase()
        Log.i("VPN_DIAG", "Building Xray config protocol=$protocol")
        return try {
            XrayConfigBuilder.build(link).also {
                Log.i("VPN_DIAG", "Xray config built protocol=$protocol")
            }
        } catch (e: Exception) {
            Log.e("VPN_DIAG", "Xray config rejected protocol=$protocol error=${e.javaClass.simpleName}")
            throw e
        }
    }

    /** Stops tunnel components in dependency order and persists the resulting state. */
    private fun stopVpnConnection(
        stopService: Boolean = true,
        reportDisconnected: Boolean = true,
        removeForeground: Boolean = true
    ) {
        stopTrafficMonitor()
        if (tun2SocksStarted) {
            try {
                HevSocks5Tunnel.TProxyStopService()
            } catch (e: Exception) {
                Log.e("VPN_DIAG", "TUN-to-SOCKS stop failed (${e.javaClass.simpleName})")
            }
            tun2SocksStarted = false
        }

        try {
            coreController?.stopLoop()
        } catch (e: Exception) {
            Log.e("VPN_DIAG", "Xray stop failed (${e.javaClass.simpleName})")
        }
        coreController = null

        try {
            vpnInterface?.close()
        } catch (e: Exception) {
            Log.e("VPN_DIAG", "TUN close failed (${e.javaClass.simpleName})")
        }
        vpnInterface = null
        isRunning = false
        connectionStarting = false
        currentConfigLink = null
        if (removeForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundNotificationStarted = false
        }
        Log.i("VPN_DIAG", "VPN stopped")
        if (reportDisconnected) reportVpnState("disconnected")
        if (stopService) stopSelf()
    }

    private fun stopVpnSafely(reason: String) {
        try {
            stopVpnConnection()
        } catch (error: Exception) {
            Log.e("VPN_DIAG", "$reason cleanup failed", error)
            isRunning = false
            connectionStarting = false
            stopSelf()
        }
    }

    private fun startTrafficMonitor() {
        if (trafficMonitorThread?.isAlive == true) return

        val targets = setOf("org.telegram.messenger", "com.instagram.android")
        val usageStatsManager = getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
        trafficMonitorRunning = true
        trafficMonitorThread = Thread({
            var lastQueryTime = System.currentTimeMillis() - 5_000
            var foregroundTarget: String? = null
            var lastTrafficLogTime = 0L
            var previousTx = TrafficStats.getUidTxBytes(Process.myUid())
            var previousRx = TrafficStats.getUidRxBytes(Process.myUid())
            var previousTotalTx = TrafficStats.getTotalTxBytes()
            var previousTotalRx = TrafficStats.getTotalRxBytes()
            var usageAccessWarningLogged = false
            Log.i("VPN_TRAFFIC", "Monitoring Telegram/Instagram foreground events; Usage Access may be required")

            while (trafficMonitorRunning && !Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(2_000)
                } catch (_: InterruptedException) {
                    break
                }
                if (!isRunning) continue

                try {
                val totalTx = TrafficStats.getTotalTxBytes()
                val totalRx = TrafficStats.getTotalRxBytes()
                uploadBytesPerSecond = if (totalTx >= 0L && previousTotalTx >= 0L) {
                    (totalTx - previousTotalTx).coerceAtLeast(0L) / 2L
                } else {
                    0L
                }
                downloadBytesPerSecond = if (totalRx >= 0L && previousTotalRx >= 0L) {
                    (totalRx - previousTotalRx).coerceAtLeast(0L) / 2L
                } else {
                    0L
                }
                if (totalTx >= 0L) previousTotalTx = totalTx
                if (totalRx >= 0L) previousTotalRx = totalRx
                showVpnNotification(connected = true)

                if (!AppUsageAccess.isGranted(applicationContext)) {
                    if (!usageAccessWarningLogged) {
                        Log.w("VPN_TRAFFIC", "Usage Access is off; app foreground events are not available")
                        usageAccessWarningLogged = true
                    }
                    lastQueryTime = System.currentTimeMillis()
                    val tx = TrafficStats.getUidTxBytes(Process.myUid())
                    val rx = TrafficStats.getUidRxBytes(Process.myUid())
                    if (tx >= 0) previousTx = tx
                    if (rx >= 0) previousRx = rx
                    continue
                }
                usageAccessWarningLogged = false

                val now = System.currentTimeMillis()
                val events = usageStatsManager.queryEvents(lastQueryTime, now)
                val event = UsageEvents.Event()
                while (events.hasNextEvent()) {
                    events.getNextEvent(event)
                    val isForegroundEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
                    } else {
                        event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                    }
                    if (isForegroundEvent) {
                        foregroundTarget = event.packageName?.takeIf { it in targets }
                        lastTrafficLogTime = 0
                    }
                }
                lastQueryTime = now

                if (foregroundTarget != null && now - lastTrafficLogTime >= 5_000) {
                    val tx = TrafficStats.getUidTxBytes(Process.myUid())
                    val rx = TrafficStats.getUidRxBytes(Process.myUid())
                    val txDelta = if (tx >= 0 && previousTx >= 0) (tx - previousTx).coerceAtLeast(0) else -1
                    val rxDelta = if (rx >= 0 && previousRx >= 0) (rx - previousRx).coerceAtLeast(0) else -1
                    Log.i(
                        "VPN_TRAFFIC",
                        "foreground=$foregroundTarget vpnActive=$isRunning xrayActive=${coreController?.isRunning == true} processTxBytes=$txDelta processRxBytes=$rxDelta"
                    )
                    lastTrafficLogTime = now
                }
                val currentTx = TrafficStats.getUidTxBytes(Process.myUid())
                val currentRx = TrafficStats.getUidRxBytes(Process.myUid())
                if (currentTx >= 0) previousTx = currentTx
                if (currentRx >= 0) previousRx = currentRx
                } catch (error: Exception) {
                    Log.e(
                        "VPN_TRAFFIC",
                        "Traffic monitor iteration failed; VPN remains active",
                        error
                    )
                }
            }
        }, "vpn-app-traffic-monitor").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopTrafficMonitor() {
        trafficMonitorRunning = false
        trafficMonitorThread?.interrupt()
        trafficMonitorThread = null
    }

    private fun showVpnNotification(connected: Boolean) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "اتصال VPN",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "وضعیت اتصال، سرعت و کنترل VPN"
                    setShowBadge(false)
                }
            )
        }

        val updateBlocked = Models.AppUpdateRepository.isVpnBlocked(this)
        val connectPendingIntent = if (!updateBlocked) {
            val connectIntent = Intent(this, MyVpnService::class.java).apply {
                action = ACTION_CONNECT_VPN
            }
            PendingIntent.getService(
                this,
                NOTIFICATION_CONNECT_REQUEST,
                connectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            val openAppIntent = Intent(this, com.example.matinvpn.MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            PendingIntent.getActivity(
                this,
                NOTIFICATION_CONNECT_REQUEST,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val stopIntent = Intent(this, MyVpnService::class.java).apply {
            action = ACTION_STOP_VPN
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            NOTIFICATION_STOP_REQUEST,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openAppIntent = Intent(this, com.example.matinvpn.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_CONTENT_REQUEST,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val serverName = (currentConfigLink ?: getSavedConfigLink())
            ?.let { link ->
                runCatching { SubscriptionManager.extractServerTitle(link, 1) }
                    .getOrNull()
            }
            ?.takeIf { it.isNotBlank() }
            ?: "سرور انتخاب‌شده"
        val transferRates =
            "↑ ${formatRate(uploadBytesPerSecond)}  ↓ ${formatRate(downloadBytesPerSecond)}"
        val statusText = when {
            connected -> "متصل · $transferRates"
            connectionStarting -> "در حال اتصال به $serverName…"
            else -> "قطع · $serverName"
        }
        val details = when {
            connected -> "سرور: $serverName\nمتصل · سرعت ارسال/دریافت دستگاه: $transferRates"
            connectionStarting -> "در حال اتصال به سرور: $serverName"
            else -> "سرور: $serverName · اتصال VPN قطع است"
        }
        val notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("MATIN VPN · $serverName")
            .setContentText(statusText)
            .setContentIntent(contentPendingIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(details))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                android.R.drawable.ic_media_play,
                if (updateBlocked) "بروزرسانی اجباری"
                else if (connected) "اتصال مجدد" else "اتصال",
                connectPendingIntent
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "قطع اتصال",
                stopPendingIntent
            )
            .build()

        if (foregroundNotificationStarted) {
            manager.notify(NOTIFICATION_ID, notification)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
            )
            foregroundNotificationStarted = true
        } else {
            startForeground(NOTIFICATION_ID, notification)
            foregroundNotificationStarted = true
        }
    }

    private fun saveConfigLink(link: String) {
        getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
            .edit()
            .putString(LAST_CONFIG_LINK, link)
            .apply()
    }

    private fun getSavedConfigLink(): String? =
        getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
            .getString(LAST_CONFIG_LINK, null)

    private fun formatRate(bytesPerSecond: Long): String = when {
        bytesPerSecond >= 1024L * 1024L ->
            String.format("%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0))
        bytesPerSecond >= 1024L ->
            String.format("%.0f KB/s", bytesPerSecond / 1024.0)
        else -> "$bytesPerSecond B/s"
    }

    private fun reportVpnState(state: String, error: String? = null) {
        getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
            .edit()
            .putString(VPN_STATE, state)
            .apply()
        Intent(ACTION_VPN_STATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATE, state)
            error?.let { putExtra(EXTRA_ERROR, it) }
            sendBroadcast(this)
        }
    }

    override fun onDestroy() {
        try {
            stopVpnSafely("VPN service destruction")
        } finally {
            if (activeInstance === this) activeInstance = null
            super.onDestroy()
        }
    }

    companion object {
        const val ACTION_VPN_STATE = "com.example.matinvpn.VPN_STATE"
        const val EXTRA_STATE = "state"
        const val EXTRA_ERROR = "error"
        const val EXTRA_BOOTSTRAP = "bootstrap_connection"
        const val ACTION_STOP_VPN = "com.example.matinvpn.STOP_VPN"
        const val ACTION_CONNECT_VPN = "com.example.matinvpn.CONNECT_VPN"
        private const val VPN_STATE = "vpn_state"
        private const val PREFERENCES_NAME = "vpn_service_preferences"
        private const val LAST_CONFIG_LINK = "last_config_link"
        private const val NOTIFICATION_CHANNEL_ID = "matin_vpn_status"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_STOP_REQUEST = 1002
        private const val NOTIFICATION_CONNECT_REQUEST = 1003
        private const val NOTIFICATION_CONTENT_REQUEST = 1004
        private const val TUN_MTU = 1280
        private const val MAPPED_DNS_ADDRESS = "26.26.26.2"
        private const val MAPPED_DNS_NETWORK = "198.18.0.0"
        private const val MAPPED_DNS_NETMASK = "255.255.0.0"
        @Volatile
        private var activeInstance: MyVpnService? = null

        fun currentState(context: Context): String {
            val storedState = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .getString(VPN_STATE, "disconnected")
                .orEmpty()
            val service = activeInstance ?: return "disconnected"
            return when {
                service.isRunning -> "connected"
                service.connectionStarting -> "connecting"
                else -> {
                    if (storedState != "disconnected") {
                        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putString(VPN_STATE, "disconnected")
                            .apply()
                    }
                    "disconnected"
                }
            }
        }
    }
}