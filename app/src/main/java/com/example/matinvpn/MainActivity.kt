package com.example.matinvpn

import Models.SubscriptionManager
import Models.VpnServer
import Models.XrayConfigBuilder
import Models.ServerLocationFormatter
import Models.XrayDiagnostics
import Models.AppUpdateRepository
import Models.RequiredAppUpdate
import Models.AppUsageAccess
import Models.ProbeReportRepository
import Models.TelemetryReportRepository
import Models.TelemetryReportWorker
import Models.CommunityServerRanking
import Models.ProbeReportWorker
import Models.VpnUiPreferences
import Models.VerifiedServerStore
import Models.MembershipRepository
import Models.MembershipStatus
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.matinvpn.service.MyVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.window.DialogProperties
import java.util.concurrent.atomic.AtomicBoolean

/** Pages kept in the app's local back stack. */
private enum class VpnPage {
    HOME,
    SERVERS,
    SETTINGS
}

private enum class CommunityMark {
    ADMIN,
    TELEGRAM,
    INSTAGRAM
}

/** Hosts the Compose VPN screen and coordinates Android activity/service lifecycle events. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppUpdateRepository.setCheckPending(this, true)
        MembershipRepository.applyGateMigration(this)
        val suggestCommunityOnLaunch = savedInstanceState == null &&
            VpnUiPreferences.recordLaunchAndShouldSuggestMembership(this)
        setContent {
            com.example.matinvpn.ui.theme.MATINVPNTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    VpnScreen(suggestCommunityOnLaunch)
                }
            }
        }

    }
}

/** Renders the app pages and owns their navigation, server selection, and connection state. */
@Composable
fun VpnScreen(suggestCommunityOnLaunch: Boolean = false) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val subscriptionUrl = BuildConfig.VPN_SUBSCRIPTION_URL
    var requiredUpdate by remember {
        mutableStateOf(AppUpdateRepository.requiredUpdate(context))
    }
    var updateChecking by remember { mutableStateOf(true) }
    var updateCheckComplete by remember { mutableStateOf(false) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf("") }

    // متغیرهای وضعیت صفحه
    val persistedVpnState = remember { MyVpnService.currentState(context) }
    var isConnected by remember { mutableStateOf(persistedVpnState == "connected") }
    var isConnecting by remember { mutableStateOf(persistedVpnState == "connecting") }
    var isLoading by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var testProgress by remember { mutableStateOf("") }
    var scanTotal by remember { mutableIntStateOf(0) }
    var scanCompleted by remember { mutableIntStateOf(0) }
    var scanHealthy by remember { mutableIntStateOf(0) }
    var serversList by remember { mutableStateOf<List<VpnServer>>(emptyList()) }
    var selectedServer by remember { mutableStateOf<VpnServer?>(null) }
    var bootstrapServer by remember { mutableStateOf<VpnServer?>(null) }
    var configTestResult by remember { mutableStateOf("") }
    var isTestingSelectedConfig by remember { mutableStateOf(false) }
    var testingServerId by remember { mutableStateOf<String?>(null) }
    var serverPingResults by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var hasUsageAccess by remember { mutableStateOf(AppUsageAccess.isGranted(context)) }
    var manuallySelectedServer by remember { mutableStateOf(false) }
    var pendingConfigLink by remember { mutableStateOf<String?>(null) }
    var pendingBootstrapConnection by remember { mutableStateOf(false) }
    var shareReports by remember { mutableStateOf(ProbeReportRepository.sharingEnabled(context)) }
    var anonymousTelemetryEnabled by remember {
        mutableStateOf(TelemetryReportRepository.isEnabled(context))
    }
    var communityRankings by remember { mutableStateOf<Map<String, CommunityServerRanking>>(emptyMap()) }
    var reportSyncMessage by remember { mutableStateOf("") }
    var autoSelectEnabled by remember { mutableStateOf(VpnUiPreferences.autoSelectEnabled(context)) }
    var preferredCountry by remember { mutableStateOf(VpnUiPreferences.preferredCountry(context)) }
    var currentPage by remember { mutableStateOf(VpnPage.HOME) }
    var pageBackStack by remember { mutableStateOf(emptyList<VpnPage>()) }
    var countryMenuExpanded by remember { mutableStateOf(false) }
    var serverSearchQuery by remember { mutableStateOf("") }
    var scanRequest by remember { mutableIntStateOf(0) }
    var showScanPrompt by remember { mutableStateOf(false) }
    var showCommunityPrompt by remember { mutableStateOf(false) }
    var membershipVerified by remember { mutableStateOf(MembershipRepository.isVerified(context)) }
    var membershipChecking by remember { mutableStateOf(false) }
    var bootstrapChannelOpened by remember { mutableStateOf(false) }
    var membershipMessage by remember {
        mutableStateOf("برای دسترسی به تلگرام، ابتدا اتصال موقت VPN را برقرار کنید.")
    }
    var vpnUpdateChecked by remember { mutableStateOf(persistedVpnState == "connected") }
    val isServerTestInProgress =
        isLoading || isTesting || isTestingSelectedConfig || testingServerId != null

    LaunchedEffect(
        suggestCommunityOnLaunch,
        updateCheckComplete,
        requiredUpdate,
        isLoading,
        showScanPrompt
    ) {
        if (
            suggestCommunityOnLaunch &&
            updateCheckComplete &&
            requiredUpdate == null &&
            !isLoading &&
            !showScanPrompt
        ) {
            showCommunityPrompt = true
        }
    }

    suspend fun refreshAppUpdate(blockUntilChecked: Boolean) {
        if (blockUntilChecked) {
            updateChecking = true
            updateCheckComplete = false
        }
        if (!AppUpdateRepository.isCheckDue(context)) {
            requiredUpdate = AppUpdateRepository.requiredUpdate(context)
            AppUpdateRepository.setCheckPending(context, false)
            if (blockUntilChecked) {
                updateChecking = false
                updateCheckComplete = true
            }
            if (requiredUpdate != null && isConnected) {
                stopVpnService(context)
                isConnected = false
                isConnecting = false
            }
            return
        }
        AppUpdateRepository.setCheckPending(context, true)
        var updateDownloadedOverVpn = false
        try {
            requiredUpdate = withContext(Dispatchers.IO) {
                AppUpdateRepository.checkLatest(context)
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            TelemetryReportRepository.recordError(context, error)
            Log.e("APP_UPDATE", "GitHub release check failed", error)
            requiredUpdate = AppUpdateRepository.requiredUpdate(context)
            updateMessage = if (requiredUpdate == null) {
                "بررسی بروزرسانی ممکن نشد؛ فعلاً با نسخهٔ نصب‌شده ادامه می‌دهید."
            } else {
                "بروزرسانی اجباری است؛ اتصال اینترنت را برقرار و دانلود را دوباره امتحان کنید."
            }
        } finally {
            AppUpdateRepository.setCheckPending(context, false)
            if (blockUntilChecked) {
                updateChecking = false
                updateCheckComplete = true
            }
        }

        val update = requiredUpdate
        if (update != null && isConnected) {
            updateDownloading = true
            updateMessage = "نسخهٔ جدید پیدا شد؛ در حال دریافت APK از GitHub از طریق VPN…"
            try {
                withContext(Dispatchers.IO) {
                    AppUpdateRepository.downloadUpdate(context, update)
                }
                updateDownloadedOverVpn = true
                updateMessage = "APK دریافت شد؛ اکنون نصب نسخهٔ جدید را تأیید کنید."
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                TelemetryReportRepository.recordError(context, error)
                Log.e("APP_UPDATE", "Could not pre-download update through active VPN", error)
                updateMessage = "دریافت خودکار انجام نشد؛ اتصال اینترنت را نگه دارید و دانلود را دوباره بزنید."
            } finally {
                updateDownloading = false
            }
        }

        if (requiredUpdate != null) {
            if (!isConnected || updateDownloadedOverVpn) {
                stopVpnService(context)
                isConnected = false
                isConnecting = false
            }
        }
    }

    fun downloadAndInstallUpdate(update: RequiredAppUpdate) {
        if (updateDownloading || updateChecking) return
        coroutineScope.launch {
            updateDownloading = true
            updateMessage = "در حال دریافت APK از GitHub…"
            try {
                val apkFile = withContext(Dispatchers.IO) {
                    AppUpdateRepository.downloadUpdate(context, update)
                }
                stopVpnService(context)
                isConnected = false
                isConnecting = false
                if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !context.packageManager.canRequestPackageInstalls()
                ) {
                    updateMessage = "برای نصب، اجازهٔ نصب از این منبع را فعال کنید؛ سپس دوباره نصب را بزنید."
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                    return@launch
                }

                val apkUri = FileProvider.getUriForFile(
                    context,
                    "${BuildConfig.APPLICATION_ID}.fileprovider",
                    apkFile
                )
                context.startActivity(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(apkUri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
                updateMessage = "نصب نسخهٔ جدید را در پنجرهٔ اندروید تأیید کنید."
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                TelemetryReportRepository.recordError(context, error)
                Log.e("APP_UPDATE", "Could not download or install update", error)
                updateMessage = error.message ?: "دانلود یا اجرای نصب بروزرسانی ناموفق بود."
            } finally {
                updateDownloading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshAppUpdate(blockUntilChecked = true)
    }

    LaunchedEffect(isConnected) {
        if (!isConnected) {
            vpnUpdateChecked = false
        } else if (updateCheckComplete && !vpnUpdateChecked && requiredUpdate == null) {
            vpnUpdateChecked = true
            refreshAppUpdate(blockUntilChecked = false)
        }
    }

    /** Pushes a page so the system back action returns to the previous in-app screen. */
    fun navigateTo(page: VpnPage) {
        if (page != currentPage) {
            pageBackStack = pageBackStack + currentPage
            currentPage = page
        }
    }

    /** Pops the in-app page stack before allowing Android to close the activity. */
    fun navigateBack() {
        currentPage = pageBackStack.lastOrNull() ?: VpnPage.HOME
        pageBackStack = pageBackStack.dropLast(1)
    }

    BackHandler(enabled = currentPage != VpnPage.HOME) {
        navigateBack()
    }

    fun serverMatchesCountry(server: VpnServer, country: String): Boolean =
        country.isBlank() || ServerLocationFormatter.format(server.title).second == country

    /** Picks the lowest-latency verified server, respecting the selected country filter. */
    fun fastestServerInCountry(servers: List<VpnServer>, country: String): VpnServer? =
        servers.asSequence()
            .filter { serverMatchesCountry(it, country) }
            .minByOrNull { it.configPingMs ?: Long.MAX_VALUE }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            if (isServerTestInProgress) {
                pendingConfigLink = null
                pendingBootstrapConnection = false
                Toast.makeText(
                    context,
                    "تست Xray در حال انجام است؛ پس از پایان تست دوباره وصل شوید.",
                    Toast.LENGTH_SHORT
                ).show()
                return@rememberLauncherForActivityResult
            }
            startVpnService(
                context,
                pendingConfigLink ?: selectedServer?.configLink,
                pendingBootstrapConnection
            )
            isConnecting = true
        } else {
            Toast.makeText(context, "مجوز اتصال VPN تایید نشد.", Toast.LENGTH_SHORT).show()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (isServerTestInProgress) {
            pendingConfigLink = null
            pendingBootstrapConnection = false
            Toast.makeText(
                context,
                "تست Xray در حال انجام است؛ پس از پایان تست دوباره وصل شوید.",
                Toast.LENGTH_SHORT
            ).show()
            return@rememberLauncherForActivityResult
        }
        if (!granted) {
            Log.w("VPN_DIAG", "Notification permission denied; disconnect remains available in the app")
        }
        val permissionIntent = VpnService.prepare(context)
        if (permissionIntent != null) {
            vpnPermissionLauncher.launch(permissionIntent)
        } else {
            startVpnService(context, pendingConfigLink, pendingBootstrapConnection)
            isConnecting = true
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.getStringExtra(MyVpnService.EXTRA_STATE)) {
                    "connecting" -> {
                        isConnecting = true
                        isConnected = false
                    }
                    "connected" -> {
                        isConnecting = false
                        isConnected = true
                    }
                    "disconnected" -> {
                        isConnecting = false
                        isConnected = false
                        pendingConfigLink = null
                    }
                    "failed" -> {
                        isConnecting = false
                        isConnected = false
                        pendingConfigLink = null
                        val category = intent.getStringExtra(MyVpnService.EXTRA_ERROR) ?: "unknown"
                        configTestResult = "اتصال برقرار نشد ($category)؛ لاگ VPN_DIAG را بررسی کنید."
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(MyVpnService.ACTION_VPN_STATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    val usageSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        hasUsageAccess = AppUsageAccess.isGranted(context)
        Log.i("VPN_DIAG", "App-activity logging permission granted=$hasUsageAccess")
    }

    /** Requests Android VPN permission, then starts the service with the selected config. */
    fun requestVpnConnection(configLink: String?, bootstrap: Boolean = false) {
        if (isServerTestInProgress) {
            Toast.makeText(
                context,
                "تست Xray در حال انجام است؛ پس از پایان تست اتصال ممکن می‌شود.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (configLink.isNullOrBlank()) {
            Toast.makeText(context, "سرور اتصال اولیه در دسترس نیست.", Toast.LENGTH_SHORT).show()
            return
        }
        if (bootstrap && !membershipVerified) {
            MembershipRepository.allowBootstrapConfig(context, configLink)
        }
        pendingBootstrapConnection = bootstrap
        pendingConfigLink = configLink
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        val permissionIntent = VpnService.prepare(context)
        if (permissionIntent != null) {
            vpnPermissionLauncher.launch(permissionIntent)
        } else {
            startVpnService(context, configLink, bootstrap)
            isConnecting = true
        }
    }

    LaunchedEffect(isConnected, membershipVerified) {
        if (isConnected && !membershipVerified && !bootstrapChannelOpened) {
            bootstrapChannelOpened = true
            membershipMessage = "اتصال اولیه برقرار شد؛ اکنون عضو کانال شوید و عضویت را تأیید کنید."
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/vpn_free_iranin"))
                )
            }.onFailure { error ->
                Log.e("VPN_MEMBERSHIP", "Could not open Telegram channel after bootstrap connect", error)
            }
        }
    }

    /** Starts or stops the service only in response to an explicit user action. */
    fun toggleVpn() {
        if (selectedServer == null && !isConnected) {
            Toast.makeText(context, "لطفاً اول یک سرور از لیست انتخاب کنید.", Toast.LENGTH_SHORT).show()
            return
        }

        if (isConnected) {
            Log.i("VPN_DIAG", "Disconnect requested by user")
            stopVpnService(context)
            isConnected = false
            isConnecting = false
            pendingConfigLink = null
        } else {
            Log.i("VPN_DIAG", "Connect requested by user")
            requestVpnConnection(selectedServer?.configLink)
        }
    }

    LaunchedEffect(scanRequest, membershipVerified, updateCheckComplete, requiredUpdate) {
        if (!updateCheckComplete || requiredUpdate != null) return@LaunchedEffect
        try {
        if (!membershipVerified) {
            isLoading = true
            var bootstrapLoadError: String? = null
            try {
                bootstrapServer = withContext(Dispatchers.IO) {
                    val savedServers = VerifiedServerStore.load(context)
                        .filter { XrayConfigBuilder.endpoint(it.configLink) != null }
                    val cachedServer = savedServers.mapNotNull { server ->
                        XrayDiagnostics.cachedSuccess(context, server.configLink)?.let { result ->
                            server.copy(configPingMs = result.xrayDelayMs)
                        }
                    }.minByOrNull { it.configPingMs ?: Long.MAX_VALUE }
                    if (cachedServer != null) {
                        cachedServer
                    } else {
                        var candidates = savedServers
                        if (candidates.size < 4) {
                            var fetched = SubscriptionManager.fetchServers(
                                BuildConfig.VPN_VERIFIED_SUBSCRIPTION_URL
                            )
                            if (fetched.isEmpty() &&
                                BuildConfig.VPN_SUBSCRIPTION_URL != BuildConfig.VPN_VERIFIED_SUBSCRIPTION_URL
                            ) {
                                fetched = SubscriptionManager.fetchServers(subscriptionUrl)
                            }
                            candidates = (candidates + fetched)
                                .distinctBy { SubscriptionManager.configIdentity(it.configLink) }
                        }
                        val probeCandidates = candidates
                            .filter { XrayConfigBuilder.endpoint(it.configLink) != null }
                            .take(8)
                        val semaphore = Semaphore(4)
                        val fastestWorkingServer = coroutineScope {
                            probeCandidates.map { candidate ->
                                async(Dispatchers.IO) {
                                    semaphore.withPermit {
                                        candidate to XrayDiagnostics.testConfig(
                                            context,
                                            candidate.configLink,
                                            "membership_bootstrap"
                                        )
                                    }
                                }
                            }.awaitAll()
                        }.filter { (_, result) -> result.xrayDelayMs >= 0 }
                            .minByOrNull { (_, result) -> result.xrayDelayMs }
                            ?.let { (server, result) ->
                                server.copy(configPingMs = result.xrayDelayMs)
                            }
                        fastestWorkingServer ?: probeCandidates.firstOrNull()
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                TelemetryReportRepository.recordError(context, error)
                Log.e("VPN_DIAG", "Initial membership-gate server load failed", error)
                bootstrapServer = null
                bootstrapLoadError = error.message
            } finally {
                isLoading = false
            }
            membershipMessage = if (bootstrapServer == null) {
                bootstrapLoadError
                    ?: "سرور اتصال اولیه دریافت نشد؛ اتصال اینترنت یا فهرست سرورها را بررسی کنید."
            } else {
                "برای بازشدن تلگرام، ابتدا از اتصال موقت VPN استفاده کنید."
            }
            return@LaunchedEffect
        }
        ProbeReportWorker.schedule(
            context,
            shareReports && BuildConfig.VPN_REPORT_API_URL.isNotBlank()
        )
        if (scanRequest == 0 && VpnUiPreferences.initialScanAttempted(context)) {
            isLoading = true
            serversList = withContext(Dispatchers.IO) {
                VerifiedServerStore.load(context)
            }
            selectedServer = fastestServerInCountry(serversList, preferredCountry)
            communityRankings = withContext(Dispatchers.IO) {
                ProbeReportRepository.fetchRankings(context, BuildConfig.VPN_REPORT_API_URL)
            }
            configTestResult = if (serversList.isEmpty()) {
                "هنوز سرور تأییدشده‌ای ذخیره نشده؛ برای جستجو دکمهٔ تست سرورهای جدید را بزنید."
            } else {
                "فهرست سرورهای تأییدشده از ذخیرهٔ قبلی بارگذاری شد."
            }
            isLoading = false
            showScanPrompt = !isConnected
            return@LaunchedEffect
        }
        if (scanRequest == 0) {
            withContext(Dispatchers.IO) {
                VpnUiPreferences.markInitialScanAttempted(context)
            }
        }
        isLoading = true
        communityRankings = withContext(Dispatchers.IO) {
            ProbeReportRepository.fetchRankings(context, BuildConfig.VPN_REPORT_API_URL)
        }
        var fetchedServers = SubscriptionManager.fetchServers(
            BuildConfig.VPN_VERIFIED_SUBSCRIPTION_URL
        )
        if (fetchedServers.isEmpty() &&
            BuildConfig.VPN_SUBSCRIPTION_URL != BuildConfig.VPN_VERIFIED_SUBSCRIPTION_URL
        ) {
            Log.w("VPN_DIAG", "Verified backend feed unavailable; trying the general subscription feed")
            fetchedServers = SubscriptionManager.fetchServers(subscriptionUrl)
        }
        isLoading = false

        if (fetchedServers.isEmpty()) {
            Toast.makeText(context, "سروری یافت نشد!", Toast.LENGTH_SHORT).show()
            configTestResult = "فهرست سرورها دریافت نشد؛ اتصال اینترنت را بررسی و اسکن را دستی تکرار کنید."
            return@LaunchedEffect
        }

        isTesting = true
        // Community reports are untrusted; only measured local Xray latency may affect selection.
        val uniqueCandidates = fetchedServers.distinctBy {
            SubscriptionManager.configIdentity(it.configLink)
        }
        val cachedCandidates = uniqueCandidates.mapNotNull { server ->
            XrayDiagnostics.cachedSuccess(context, server.configLink)?.let { cached ->
                server.copy(configPingMs = cached.xrayDelayMs) to cached
            }
        }
        val cachedLinks = cachedCandidates.mapTo(mutableSetOf()) { it.first.configLink }
        val verifiedSoFar = cachedCandidates.toMutableList()
        val initialBest = fastestServerInCountry(
            verifiedSoFar.map { it.first },
            preferredCountry
        )
        serversList = verifiedSoFar.sortedBy { it.second.xrayDelayMs }.map { it.first }
        selectedServer = initialBest ?: fastestServerInCountry(serversList, preferredCountry)
        testProgress = "Cache سالم: ${cachedCandidates.size} · در حال غربال سریع"

        val unverifiedCandidates = withContext(Dispatchers.Default) {
            uniqueCandidates.filterNot { it.configLink in cachedLinks }
                .filter { XrayConfigBuilder.endpoint(it.configLink) != null }
        }
        Log.i(
            "VPN_DIAG",
            "Xray scan starting total=${uniqueCandidates.size} cached=${cachedCandidates.size} pending=${unverifiedCandidates.size} workers=${XrayDiagnostics.MAX_XRAY_WORKERS}"
        )
        val testCandidates = unverifiedCandidates.map { it to null }
        scanTotal = testCandidates.size
        scanCompleted = 0
        scanHealthy = cachedCandidates.size
        testProgress = "تا ${XrayDiagnostics.MAX_XRAY_WORKERS} تست Xray هم‌زمان"

        var completedTests = 0
        var passedTests = cachedCandidates.size
        val results = Channel<Pair<VpnServer, XrayDiagnostics.ConfigTestResult>>(
            capacity = Channel.UNLIMITED
        )
        val scanMemoryPressure = AtomicBoolean(false)
        supervisorScope {
            val candidates = Channel<Pair<VpnServer, Long?>>(Channel.UNLIMITED)
            testCandidates.forEach { candidates.send(it) }
            candidates.close()
            repeat(XrayDiagnostics.safeWorkerCount(testCandidates.size)) {
                launch {
                    for ((server, tcpPingMs) in candidates) {
                        val result = when {
                            scanMemoryPressure.get() -> XrayDiagnostics.ConfigTestResult(
                                -1L,
                                tcpPingMs ?: -1L,
                                "skipped_memory_pressure"
                            )
                            else -> XrayDiagnostics.testConfigSafely(
                                tcpPingMs,
                                onMemoryPressure = { scanMemoryPressure.set(true) }
                            ) {
                                withContext(XrayDiagnostics.scanDispatcher) {
                                    XrayDiagnostics.testConfig(
                                        context,
                                        server.configLink,
                                        "auto",
                                        tcpPingMs
                                    )
                                }
                            }
                        }
                        results.send(server to result)
                    }
                }
            }
            repeat(testCandidates.size) {
                val (candidate, result) = results.receive()
                completedTests++
                verifiedSoFar.removeAll { it.first.configLink == candidate.configLink }
                if (result.xrayDelayMs >= 0) {
                    passedTests++
                    scanHealthy = passedTests
                    val verifiedServer = candidate.copy(configPingMs = result.xrayDelayMs)
                    verifiedSoFar.add(verifiedServer to result)
                    if (
                        autoSelectEnabled &&
                        !manuallySelectedServer &&
                        serverMatchesCountry(verifiedServer, preferredCountry)
                    ) {
                        selectedServer = verifiedServer
                    }
                }
                serversList = verifiedSoFar
                    .sortedBy { it.second.xrayDelayMs }
                    .map { it.first }
                if (!manuallySelectedServer && !isConnected && !isConnecting) {
                    selectedServer = fastestServerInCountry(serversList, preferredCountry)
                }
                testProgress =
                    "$completedTests/${testCandidates.size} · سالم: $passedTests"
                scanCompleted = completedTests
            }
        }
        results.close()
        val workingCandidates = verifiedSoFar
            .sortedBy { it.second.xrayDelayMs }
            .map { it.first }
        serversList = workingCandidates
        withContext(Dispatchers.IO) {
            VerifiedServerStore.save(context, workingCandidates)
        }
        val best = fastestServerInCountry(workingCandidates, preferredCountry)
        if (!manuallySelectedServer) selectedServer = best
        isTesting = false
        testProgress = ""
        reportSyncMessage = when {
            !shareReports -> "گزارش‌جمعی غیرفعال است؛ نتیجه‌ها فقط روی این دستگاه می‌مانند."
            BuildConfig.VPN_REPORT_API_URL.isBlank() ->
                "گزارش‌ها روی دستگاه صف شده‌اند؛ API بک‌اند هنوز تنظیم نشده است."
            else -> {
                val uploaded = withContext(Dispatchers.IO) {
                    ProbeReportRepository.uploadPending(context, BuildConfig.VPN_REPORT_API_URL)
                }
                if (uploaded) "گزارش‌های ناشناس همگام شدند." else "گزارش‌ها برای تلاش بعدی نگه داشته شدند."
            }
        }

        val selectedProbe = verifiedSoFar
            .firstOrNull { it.first.configLink == selectedServer?.configLink }
            ?.second
        configTestResult = when {
            selectedProbe == null -> "آزمایش Xray انجام نشد · پینگ TCP ${formatPing(-1)}"
            selectedProbe.xrayDelayMs >= 0 ->
                "اتصال Xray برقرار است · ${selectedProbe.xrayDelayMs}ms · پینگ TCP ${formatPing(selectedProbe.tcpPingMs)}"
            else ->
                "تست واقعی ناموفق (${selectedProbe.error ?: "unknown"}) · پینگ TCP ${formatPing(selectedProbe.tcpPingMs)}"
        }
        if (scanMemoryPressure.get()) {
            configTestResult =
                "اسکن به‌دلیل کمبود حافظه متوقف شد؛ نتیجه‌های تکمیل‌شده ذخیره شدند. برنامه را ببندید و دوباره تلاش کنید."
        }

        if (best != null && autoSelectEnabled && !manuallySelectedServer) {
            selectedServer = best
        } else if (best == null && autoSelectEnabled) {
            Log.w(
                "VPN_DIAG",
                "Automatic connection skipped: ${testCandidates.size} unique configs tested, none passed the HTTPS-through-SOCKS probe"
            )
            Toast.makeText(
                context,
                "هیچ کانفیگی از تست واقعی عبور نکرد؛ سرور نامعتبر برای اتصال نمایش داده نمی‌شود.",
                Toast.LENGTH_LONG
            ).show()
        }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            TelemetryReportRepository.recordError(context, error)
            Log.e("VPN_DIAG", "Server scan failed safely", error)
            configTestResult = "اسکن سرورها ناموفق شد؛ برنامه همچنان قابل استفاده است."
            Toast.makeText(context, configTestResult, Toast.LENGTH_LONG).show()
        } finally {
            isLoading = false
            isTesting = false
            testProgress = ""
        }
    }

    /** Re-tests only the selected entry and updates its displayed result without auto-connecting. */
    fun testSelectedConfig() {
        val server = selectedServer ?: return
        if (isTestingSelectedConfig || testingServerId != null || isTesting || isLoading) return

        isTestingSelectedConfig = true
        configTestResult = "در حال آزمایش اتصال واقعی..."
        coroutineScope.launch {
            try {
                val delay = withContext(Dispatchers.IO) {
                    XrayDiagnostics.testConfig(context, server.configLink, "selected")
                }
                configTestResult = if (delay.xrayDelayMs >= 0) {
                    "اتصال Xray برقرار است · ${delay.xrayDelayMs}ms · پینگ TCP ${formatPing(delay.tcpPingMs)}"
                } else {
                    "تست واقعی ناموفق (${delay.error ?: "unknown"}) · پینگ TCP ${formatPing(delay.tcpPingMs)}"
                }
                if (delay.xrayDelayMs < 0) {
                    serversList = serversList.filterNot { it.configLink == server.configLink }
                    selectedServer = serversList.firstOrNull()
                } else {
                    val verifiedServer = server.copy(configPingMs = delay.xrayDelayMs)
                    serversList = serversList.map {
                        if (it.configLink == server.configLink) verifiedServer else it
                    }
                    selectedServer = verifiedServer
                }
                Toast.makeText(context, configTestResult, Toast.LENGTH_LONG).show()
                if (shareReports && BuildConfig.VPN_REPORT_API_URL.isNotBlank()) {
                    val uploaded = withContext(Dispatchers.IO) {
                        ProbeReportRepository.uploadPending(context, BuildConfig.VPN_REPORT_API_URL)
                    }
                    reportSyncMessage = if (uploaded) {
                        "گزارش‌های ناشناس همگام شدند."
                    } else {
                        "ارسال ناموفق بود؛ گزارش‌ها برای تلاش بعدی باقی ماندند."
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                TelemetryReportRepository.recordError(context, error)
                Log.e("VPN_DIAG", "Selected server test failed safely", error)
                configTestResult = "تست سرور ناموفق شد؛ برنامه همچنان قابل استفاده است."
            } finally {
                isTestingSelectedConfig = false
            }
        }
    }

    /** Measures the selected server's TCP reachability without changing the active connection. */
    fun testServerPing(server: VpnServer) {
        val serverId = ProbeReportRepository.serverId(server.configLink)
        if (
            testingServerId != null ||
            isTestingSelectedConfig ||
            isTesting ||
            isLoading
        ) return

        testingServerId = serverId
        serverPingResults = serverPingResults + (serverId to "در حال تست پینگ Xray…")
        coroutineScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    XrayDiagnostics.testConfig(context, server.configLink, "server_ping")
                }
                val message = if (result.xrayDelayMs >= 0L) {
                    "Xray متصل · ${result.xrayDelayMs}ms · TCP ${formatPing(result.tcpPingMs)}"
                } else {
                    "ناموفق (${result.error ?: "unknown"}) · TCP ${formatPing(result.tcpPingMs)}"
                }
                serverPingResults = serverPingResults + (serverId to message)
                if (result.xrayDelayMs >= 0L) {
                    val verifiedServer = server.copy(configPingMs = result.xrayDelayMs)
                    serversList = serversList.map {
                        if (it.configLink == server.configLink) verifiedServer else it
                    }
                    if (selectedServer?.configLink == server.configLink) {
                        selectedServer = verifiedServer
                    }
                    withContext(Dispatchers.IO) {
                        VerifiedServerStore.save(context, serversList)
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                TelemetryReportRepository.recordError(context, error)
                Log.e("VPN_DIAG", "Server ping test failed safely", error)
                serverPingResults = serverPingResults +
                    (serverId to "تست ناموفق شد؛ دوباره تلاش کنید.")
            } finally {
                testingServerId = null
            }
        }
    }

    fun openChannelMembershipCheck() {
        if (membershipChecking) return
        if (BuildConfig.VPN_REPORT_API_URL.isBlank()) {
            membershipMessage = "آدرس API بررسی عضویت تنظیم نشده است؛ سرورها تا زمان تنظیم API قفل می‌مانند."
            return
        }

        membershipChecking = true
        membershipMessage = "صفحهٔ ورود تلگرام را باز می‌کنیم…"
        coroutineScope.launch {
            try {
                val challenge = withContext(Dispatchers.IO) {
                    MembershipRepository.createChallenge(BuildConfig.VPN_REPORT_API_URL)
                }
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(challenge.loginUrl))
                )
                membershipMessage = "در مرورگر با تلگرام وارد شوید، سپس به برنامه برگردید."
                val status = withTimeoutOrNull(5 * 60 * 1000L) {
                    while (true) {
                        val state = withContext(Dispatchers.IO) {
                            MembershipRepository.checkChallenge(
                                BuildConfig.VPN_REPORT_API_URL,
                                challenge.id
                            )
                        }
                        if (state != MembershipStatus.PENDING) return@withTimeoutOrNull state
                        delay(2_000)
                    }
                    MembershipStatus.NOT_MEMBER
                }
                when (status) {
                    MembershipStatus.MEMBER -> {
                        MembershipRepository.markVerified(context)
                        membershipVerified = true
                        membershipMessage = "عضویت تأیید شد."
                    }
                    MembershipStatus.EXPIRED ->
                        membershipMessage = "درخواست بررسی منقضی شد؛ دوباره تلاش کنید."
                    MembershipStatus.NOT_MEMBER ->
                        membershipMessage = "عضویت در کانال تأیید نشد؛ ابتدا عضو شوید و دوباره بررسی کنید."
                    else ->
                        membershipMessage = "عضویت تأیید نشد یا زمان بررسی پایان یافت."
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                TelemetryReportRepository.recordError(context, error)
                Log.e("VPN_MEMBERSHIP", "Membership verification failed", error)
                membershipMessage = error.message ?: "بررسی عضویت ناموفق بود؛ دوباره تلاش کنید."
            } finally {
                membershipChecking = false
            }
        }
    }

    val availableCountries = serversList
        .map { ServerLocationFormatter.format(it.title).second }
        .distinct()
        .sorted()
    val visibleServers = serversList.filter { server ->
        serverMatchesCountry(server, preferredCountry) &&
            (serverSearchQuery.isBlank() ||
                server.title.contains(serverSearchQuery, ignoreCase = true) ||
                ServerLocationFormatter.format(server.title).second.contains(
                    serverSearchQuery,
                    ignoreCase = true
                ))
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
      Column(
        modifier = Modifier.fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.surface,
                        MaterialTheme.colorScheme.background
                    )
                )
            )
            .padding(
            start = 18.dp,
            end = 18.dp,
            top = 22.dp,
            bottom = 14.dp
        ),
        horizontalAlignment = Alignment.CenterHorizontally
      ) {
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(bottom = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (membershipVerified && currentPage == VpnPage.HOME) {
                    Image(
                        painter = painterResource(R.drawable.matin_launcher_art),
                        contentDescription = "لوگوی MATIN VPN",
                        modifier = Modifier.size(52.dp)
                    )
                } else {
                    Text(
                        text = if (!membershipVerified) {
                            "عضویت در کانال"
                        } else {
                            when (currentPage) {
                                VpnPage.HOME -> ""
                                VpnPage.SERVERS -> "سرورها و کشورها"
                                VpnPage.SETTINGS -> "تنظیمات"
                            }
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                }
                Text(
                    text = if (!membershipVerified) {
                        "اول اتصال موقت، سپس تأیید عضویت"
                    } else {
                        when (currentPage) {
                            VpnPage.HOME -> "اتصال امن و سریع"
                            VpnPage.SERVERS -> "انتخاب خودکار یا دستی"
                            VpnPage.SETTINGS -> "حریم خصوصی و گزارش‌ها"
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }

        if (!membershipVerified) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "برای بازشدن تلگرام، ابتدا اتصال موقت VPN برقرار کنید؛ سپس عضویت در کانال الزامی است.",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            membershipMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "شناسهٔ تلگرام فقط برای تأیید عضویت به API ارسال می‌شود؛ میزبان API ممکن است IP درخواست را ببیند.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(18.dp))
                        Button(
                            onClick = {
                                if (isConnected) {
                                    toggleVpn()
                                } else {
                                    bootstrapServer?.let {
                                        requestVpnConnection(it.configLink, bootstrap = true)
                                    }
                                }
                            },
                            enabled = if (isConnected) {
                                !isConnecting
                            } else {
                                bootstrapServer != null && !isConnecting && !isLoading
                            },
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            if (isLoading || isConnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(19.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(
                                when {
                                    isConnected -> "قطع اتصال موقت"
                                    isConnecting -> "در حال اتصال اولیه…"
                                    isLoading -> "در حال آماده‌سازی سرور…"
                                    bootstrapServer != null -> "اتصال موقت برای دسترسی به تلگرام"
                                    else -> "سرور اتصال اولیه پیدا نشد"
                                }
                            )
                        }
                        if (bootstrapServer == null && !isLoading) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { scanRequest++ },
                                modifier = Modifier.fillMaxWidth().height(46.dp)
                            ) {
                                Text("تلاش دوباره برای دریافت سرور")
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse("https://t.me/vpn_free_iranin")
                                        )
                                    )
                                }.onFailure { error ->
                                    Log.e("VPN_MEMBERSHIP", "Could not open Telegram channel", error)
                                    membershipMessage = "باز کردن لینک تلگرام ممکن نشد."
                                }
                            },
                            enabled = isConnected,
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            Text(if (isConnected) "عضویت در کانال تلگرام" else "پس از اتصال، عضویت در کانال")
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { openChannelMembershipCheck() },
                            enabled = !membershipChecking && isConnected,
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            if (membershipChecking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(19.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(
                                when {
                                    membershipChecking -> "در حال بررسی عضویت…"
                                    !isConnected -> "پس از اتصال، عضویت را بررسی کنید"
                                    else -> "بررسی عضویت با تلگرام"
                                }
                            )
                        }
                    }
                }
            }
        } else when (currentPage) {
            VpnPage.HOME -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (isConnected) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                modifier = Modifier.size(8.dp),
                                shape = RoundedCornerShape(50),
                                color = if (isConnected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            ) {}
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = when {
                                    isConnected -> "اتصال امن فعال"
                                    isConnecting -> "در حال اتصال"
                                    isTesting -> "در حال یافتن سرور"
                                    else -> "آمادهٔ اتصال"
                                },
                                color = if (isConnected) MaterialTheme.colorScheme.onSecondaryContainer
                                else MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CommunityShortcut(
                            modifier = Modifier.weight(1f),
                            label = "ادمین",
                            description = "ارتباط با ادمین MATIN VPN",
                            mark = CommunityMark.ADMIN,
                            tint = MaterialTheme.colorScheme.primary
                        ) {
                            openCommunityLink(context, "https://t.me/matin_poyani")
                        }
                        CommunityShortcut(
                            modifier = Modifier.weight(1f),
                            label = "تلگرام",
                            description = "بازکردن کانال تلگرام MATIN VPN",
                            mark = CommunityMark.TELEGRAM,
                            tint = Color(0xFF27A7E7)
                        ) {
                            openCommunityLink(context, "https://t.me/vpn_free_iranin")
                        }
                        CommunityShortcut(
                            modifier = Modifier.weight(1f),
                            label = "اینستاگرام",
                            description = "بازکردن صفحهٔ اینستاگرام MATIN VPN",
                            mark = CommunityMark.INSTAGRAM,
                            tint = Color(0xFFD62976)
                        ) {
                            openCommunityLink(context, "https://instagram.com/matinvpn_")
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(30.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(62.dp)
                                .background(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.13f),
                                    RoundedCornerShape(22.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "✦",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = when {
                                isConnected -> "شبکهٔ شما محافظت می‌شود"
                                isConnecting -> "در حال ساخت تونل امن"
                                else -> "یک اتصال امن، با یک لمس"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(6.dp))
                        val selected = selectedServer
                        val (flag, country) = selected?.let {
                            ServerLocationFormatter.format(it.title)
                        } ?: ("🌐" to "انتخاب خودکار سرور")
                        Text(
                            text = if (selected == null) country
                            else "$flag  $country · ${selected.configPingMs ?: "—"} ms",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(18.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Card(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.68f)
                                )
                            ) {
                                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                    Text(
                                        "سرورهای سالم",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        serversList.size.toString(),
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Card(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.68f)
                                )
                            ) {
                                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                    Text(
                                        "پینگ Xray",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        selected?.configPingMs?.let { "$it ms" } ?: "—",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        Button(
                            onClick = { if (!isConnecting) toggleVpn() },
                            enabled = isConnected ||
                                (!isServerTestInProgress && selectedServer != null),
                            modifier = Modifier.fillMaxWidth().height(58.dp),
                            shape = RoundedCornerShape(20.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isConnected) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary
                            )
                        ) {
                            if (isConnecting || (isServerTestInProgress && !isConnected)) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(
                                text = when {
                                    isServerTestInProgress && !isConnected -> "چند لحظه صبر کنید"
                                    isConnecting -> "در حال اتصال"
                                    isConnected -> "قطع اتصال"
                                    else -> "اتصال به VPN"
                                },
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.height(9.dp))
                        OutlinedButton(
                            onClick = { navigateTo(VpnPage.SERVERS) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Text("انتخاب سرور و کشور · ${serversList.size}")
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { testSelectedConfig() },
                            enabled = selectedServer != null &&
                                !isTestingSelectedConfig && testingServerId == null &&
                                !isTesting && !isLoading,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            if (isTestingSelectedConfig) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(19.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(
                                if (isTestingSelectedConfig) "در حال تست سرور…"
                                else if (isConnected) "تست سرور متصل"
                                else "تست سرور انتخاب‌شده",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Text(
                            text = if (isTesting) "آزمایش Xray · $testProgress"
                            else configTestResult.ifBlank { "سرورهای تأییدشده: ${serversList.size}" },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (isLoading || isTesting) {
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(
                                progress = {
                                    if (isTesting && scanTotal > 0) {
                                        (scanCompleted.toFloat() / scanTotal).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (isTesting) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "$scanCompleted از $scanTotal نامزد آزمایش شد · $scanHealthy سرور سالم",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "گزارش محلی: ${ProbeReportRepository.localHistoryCount(context)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                }
            }

            VpnPage.SERVERS -> {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "server-controls") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "مدیریت سرورها",
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "تا ۱۲۸ تست Xray هم‌زمان · همهٔ نامزدهای معتبر بررسی می‌شوند",
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { scanRequest++ },
                    enabled = !isTesting && !isTestingSelectedConfig && !isLoading,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    if (isTesting || isLoading) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (isTesting || isLoading) "در حال جستجو و تست سرورها…"
                        else "جستجوی سرورهای جدید"
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = serverSearchQuery,
                    onValueChange = { serverSearchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("جستجوی کشور یا سرور") },
                    leadingIcon = { Text("⌕", style = MaterialTheme.typography.titleLarge) },
                    shape = RoundedCornerShape(18.dp)
                )
                Spacer(Modifier.height(8.dp))
                Card(
                    modifier = Modifier.fillMaxWidth().clickable {
                        autoSelectEnabled = true
                        VpnUiPreferences.setAutoSelectEnabled(context, true)
                        manuallySelectedServer = false
                        fastestServerInCountry(serversList, preferredCountry)?.let { best ->
                            selectedServer = best
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (autoSelectEnabled) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = autoSelectEnabled,
                            onClick = {
                                autoSelectEnabled = true
                                VpnUiPreferences.setAutoSelectEnabled(context, true)
                                manuallySelectedServer = false
                                fastestServerInCountry(serversList, preferredCountry)?.let { best ->
                                    selectedServer = best
                                }
                            }
                        )
                        Column {
                            Text("خودکار · سریع‌ترین Xray", fontWeight = FontWeight.SemiBold)
                            Text(
                                "سریع‌ترین سرور را انتخاب می‌کند؛ اتصال فقط با دکمهٔ صفحهٔ اصلی انجام می‌شود.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clickable {
                        autoSelectEnabled = false
                        VpnUiPreferences.setAutoSelectEnabled(context, false)
                        manuallySelectedServer = false
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (!autoSelectEnabled) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = !autoSelectEnabled,
                            onClick = {
                                autoSelectEnabled = false
                                VpnUiPreferences.setAutoSelectEnabled(context, false)
                                manuallySelectedServer = false
                            }
                        )
                        Column {
                            Text("دستی · کشور و سرور دلخواه", fontWeight = FontWeight.SemiBold)
                            Text(
                                "کشور و سرور دلخواه را انتخاب کن؛ سپس خودت دکمهٔ اتصال را بزن.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("کشور:", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.width(10.dp))
                    Box {
                        OutlinedButton(onClick = { countryMenuExpanded = true }) {
                            Text(preferredCountry.ifBlank { "همه کشورها" })
                        }
                        DropdownMenu(
                            expanded = countryMenuExpanded,
                            onDismissRequest = { countryMenuExpanded = false }
                        ) {
                            (listOf("") + availableCountries).distinct().forEach { country ->
                                DropdownMenuItem(
                                    text = { Text(country.ifBlank { "همه کشورها" }) },
                                    onClick = {
                                        preferredCountry = country
                                        VpnUiPreferences.setPreferredCountry(context, country)
                                        manuallySelectedServer = false
                                        countryMenuExpanded = false
                                        val best = fastestServerInCountry(serversList, country)
                                        if (best != null) {
                                            selectedServer = best
                                        }
                                    }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    if (isTesting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "${visibleServers.size} سرور سالم · ${if (isTesting) "در حال بررسی $testProgress" else "مرتب‌شده بر اساس RTT Xray"}",
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                        }
                    }
                    if (visibleServers.isEmpty()) {
                        item(key = "empty-server-list") {
                            Text(
                                text = if (isTesting) "در حال آزمایش سرورهای این کشور…"
                                else "برای این کشور سرور سالمی در فهرست نیست.",
                                modifier = Modifier.fillMaxWidth().padding(20.dp),
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    items(
                        visibleServers,
                        key = { ProbeReportRepository.serverId(it.configLink) }
                    ) { server ->
                        val selected = server.configLink == selectedServer?.configLink
                        val ranking = communityRankings[
                            ProbeReportRepository.serverId(server.configLink)
                        ]
                        val (serverFlag, location) =
                            ServerLocationFormatter.format(server.title)
                        val channel = ServerLocationFormatter.channelName(server.title)
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable {
                                manuallySelectedServer = true
                                selectedServer = server
                                navigateBack()
                            },
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "$serverFlag  $location",
                                        fontWeight = if (selected) FontWeight.Bold
                                        else FontWeight.Medium
                                    )
                                    Text(
                                        buildString {
                                            if (channel != null) append("$channel · ")
                                            append("Xray ${server.configPingMs ?: "—"} ms")
                                            if (ranking != null) {
                                                append(" · جمعی ${ranking.successRate.toInt()}٪")
                                                append(" (${ranking.sampleCount})")
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    val pingResult = serverPingResults[
                                        ProbeReportRepository.serverId(server.configLink)
                                    ]
                                    if (pingResult != null) {
                                        Text(
                                            pingResult,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (pingResult.startsWith("Xray متصل")) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.error
                                            }
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = { testServerPing(server) },
                                    enabled = testingServerId == null &&
                                        !isTestingSelectedConfig && !isTesting && !isLoading
                                ) {
                                    if (
                                        testingServerId ==
                                        ProbeReportRepository.serverId(server.configLink)
                                    ) {
                                        CircularProgressIndicator(
                                            Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Text("تست پینگ")
                                    }
                                }
                                if (selected) {
                                    Text(
                                        "✓",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            VpnPage.SETTINGS -> {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                Text(
                    "حریم خصوصی و برنامه",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "تنظیمات گزارش‌گیری را هر زمان می‌توانید تغییر دهید.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://t.me/matin_poyani")
                                )
                            )
                        }.onFailure { error ->
                            Log.e("VPN_CONTACT", "Could not open Telegram contact", error)
                            Toast.makeText(context, "باز کردن لینک ارتباط با ما ممکن نشد.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                ) {
                    Text("ارتباط با ما در تلگرام · @matin_poyani")
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "اشتراک‌گذاری گزارش ناشناس",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                "شناسه هش‌شده سرور، نوع شبکه و نتیجه؛ بدون کانفیگ یا شناسه دستگاه. میزبان ممکن است IP درخواست را ببیند.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = shareReports,
                            onCheckedChange = {
                                shareReports = it
                                ProbeReportRepository.setSharingEnabled(context, it)
                                ProbeReportWorker.schedule(
                                    context,
                                    it && BuildConfig.VPN_REPORT_API_URL.isNotBlank()
                                )
                                reportSyncMessage = if (it) {
                                    "گزارش‌های جدید ذخیره و در صورت تنظیم API ارسال می‌شوند."
                                } else {
                                    "اشتراک‌گذاری خاموش شد و صف ارسال پاک شد."
                                }
                            }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "گزارش ناشناس نصب و خطا",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                if (BuildConfig.VPN_REPORT_API_URL.isBlank()) {
                                    "گزارش خودکارِ تعداد نصب‌ها و نوع خطا فعال است، اما API پیکربندی نشده؛ داده‌ها فقط روی گوشی می‌مانند. شناسهٔ گوشی، کانفیگ، متن خطا و stack trace ارسال نمی‌شود."
                                } else {
                                    "آمار تجمیعی نصب و نوع خطا در GitHub ثبت می‌شود؛ در مخزن عمومی این آمار عمومی است. شناسهٔ گوشی، کانفیگ، متن خطا و stack trace ارسال نمی‌شود. نصب مجدد ممکن است دوباره شمرده شود و سرور گزارش، IP اتصال را می‌بیند."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = anonymousTelemetryEnabled,
                            onCheckedChange = { enabled ->
                                anonymousTelemetryEnabled = enabled
                                TelemetryReportRepository.setEnabled(context, enabled)
                                if (enabled) {
                                    TelemetryReportRepository.recordInstallIfNeeded(context)
                                }
                                TelemetryReportWorker.schedule(context, enabled)
                            }
                        )
                    }
                }
                if (reportSyncMessage.isNotBlank()) {
                    Text(
                        reportSyncMessage,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "نتایج ذخیره‌شده روی این دستگاه: ${ProbeReportRepository.localHistoryCount(context)}",
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (!hasUsageAccess) {
                    TextButton(onClick = {
                        usageSettingsLauncher.launch(
                            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                        )
                    }) {
                        Text("دادن مجوز گزارش فعالیت تلگرام/اینستاگرام")
                    }
                }
                Text(
                    "اشتراک‌گذاری پیش‌فرض خاموش است. ارسال پس‌زمینه فقط با رضایت شما و پس از تنظیم API انجام می‌شود.",
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                }
            }
        }
        if (membershipVerified) {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                tonalElevation = 0.dp
            ) {
                listOf(
                    Triple(VpnPage.HOME, "خانه", "⌂"),
                    Triple(VpnPage.SERVERS, "سرورها", "◉"),
                    Triple(VpnPage.SETTINGS, "تنظیمات", "⚙")
                ).forEach { (page, label, icon) ->
                    NavigationBarItem(
                        selected = currentPage == page,
                        onClick = { navigateTo(page) },
                        icon = { Text(icon, style = MaterialTheme.typography.titleMedium) },
                        label = { Text(label) },
                        alwaysShowLabel = true
                    )
                }
            }
        }
    }
    }

    if (updateChecking || requiredUpdate != null) {
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false
            ),
            title = {
                Text(if (requiredUpdate == null) "بررسی بروزرسانی" else "بروزرسانی اجباری")
            },
            text = {
                Column {
                    if (requiredUpdate == null) {
                        Text("نسخهٔ جدید را از GitHub بررسی می‌کنیم؛ تا پایان بررسی اتصال فعال نمی‌شود.")
                    } else {
                        Text("برای ادامهٔ استفاده از VPN، نسخهٔ ${requiredUpdate!!.version} را نصب کنید.")
                        if (requiredUpdate!!.notes.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                requiredUpdate!!.notes,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    if (updateMessage.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            updateMessage,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                if (requiredUpdate == null) {
                    TextButton(onClick = {}, enabled = false) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("در حال بررسی…")
                    }
                } else {
                    Button(
                        onClick = { downloadAndInstallUpdate(requiredUpdate!!) },
                        enabled = !updateDownloading && !updateChecking
                    ) {
                        if (updateDownloading) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (updateDownloading) "در حال دریافت…" else "دانلود و نصب اجباری")
                    }
                }
            }
        )
    }

    if (showScanPrompt) {
        AlertDialog(
            onDismissRequest = { showScanPrompt = false },
            title = { Text("جستجوی سرورهای جدید؟") },
            text = {
                Text("می‌خواهید همین حالا فهرست را تازه‌سازی و سرورها را با Xray آزمایش کنم؟")
            },
            confirmButton = {
                TextButton(onClick = {
                    showScanPrompt = false
                    scanRequest++
                }) {
                    Text("بله، جستجو کن")
                }
            },
            dismissButton = {
                TextButton(onClick = { showScanPrompt = false }) {
                    Text("فعلاً نه")
                }
            }
        )
    }

    if (showCommunityPrompt) {
        AlertDialog(
            onDismissRequest = { showCommunityPrompt = false },
            title = { Text("ما را دنبال کنید") },
            text = {
                Text(
                    "برای دیدن تازه‌ترین خبرها، به کانال تلگرام و صفحهٔ اینستاگرام MATIN VPN سر بزنید."
                )
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        showCommunityPrompt = false
                        openCommunityLink(context, "https://t.me/vpn_free_iranin")
                    }) {
                        Text("کانال تلگرام")
                    }
                    TextButton(onClick = {
                        showCommunityPrompt = false
                        openCommunityLink(context, "https://instagram.com/matinvpn_")
                    }) {
                        Text("اینستاگرام")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showCommunityPrompt = false }) {
                    Text("بعداً")
                }
            }
        )
    }
}

private fun openCommunityLink(context: android.content.Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (error: Exception) {
        Log.e("VPN_MEMBERSHIP", "Could not open community link", error)
        Toast.makeText(context, "باز کردن لینک ممکن نشد.", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun CommunityShortcut(
    modifier: Modifier,
    label: String,
    description: String,
    mark: CommunityMark,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .clickable(onClick = onClick)
            .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .background(tint.copy(alpha = 0.13f), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            CommunityLogo(mark, tint)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun CommunityLogo(mark: CommunityMark, tint: Color) {
    val instagramBrush = Brush.linearGradient(
        listOf(
            Color(0xFFFEDA75),
            Color(0xFFFA7E1E),
            Color(0xFFD62976),
            Color(0xFF962FBF),
            Color(0xFF4F5BD5)
        )
    )
    val cutoutColor = MaterialTheme.colorScheme.surfaceContainerLow
    Canvas(Modifier.size(25.dp)) {
        val unit = size.width
        when (mark) {
            CommunityMark.ADMIN -> {
                drawCircle(
                    color = tint,
                    radius = unit * 0.15f,
                    center = Offset(unit * 0.5f, unit * 0.31f),
                    style = Stroke(width = unit * 0.085f)
                )
                drawArc(
                    color = tint,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(unit * 0.17f, unit * 0.43f),
                    size = Size(unit * 0.66f, unit * 0.48f),
                    style = Stroke(width = unit * 0.085f)
                )
            }
            CommunityMark.TELEGRAM -> {
                val plane = Path().apply {
                    moveTo(unit * 0.08f, unit * 0.45f)
                    lineTo(unit * 0.92f, unit * 0.12f)
                    lineTo(unit * 0.72f, unit * 0.9f)
                    lineTo(unit * 0.49f, unit * 0.62f)
                    lineTo(unit * 0.36f, unit * 0.75f)
                    lineTo(unit * 0.4f, unit * 0.55f)
                    close()
                }
                drawPath(plane, tint)
                drawLine(
                    color = cutoutColor,
                    start = Offset(unit * 0.4f, unit * 0.55f),
                    end = Offset(unit * 0.92f, unit * 0.12f),
                    strokeWidth = unit * 0.055f
                )
            }
            CommunityMark.INSTAGRAM -> {
                drawRoundRect(
                    brush = instagramBrush,
                    topLeft = Offset(unit * 0.1f, unit * 0.1f),
                    size = Size(unit * 0.8f, unit * 0.8f),
                    cornerRadius = CornerRadius(unit * 0.23f),
                    style = Stroke(width = unit * 0.085f)
                )
                drawCircle(
                    brush = instagramBrush,
                    radius = unit * 0.2f,
                    center = Offset(unit * 0.5f, unit * 0.5f),
                    style = Stroke(width = unit * 0.08f)
                )
                drawCircle(
                    color = Color(0xFFD62976),
                    radius = unit * 0.055f,
                    center = Offset(unit * 0.72f, unit * 0.29f)
                )
            }
        }
    }
}

private fun formatPing(pingMs: Long): String =
    if (pingMs >= 0) "${pingMs}ms" else "ناموفق"

private fun startVpnService(
    context: android.content.Context,
    configLink: String?,
    bootstrap: Boolean = false
) {
    val intent = Intent(context, MyVpnService::class.java).apply {
        putExtra("CONFIG_LINK", configLink)
        putExtra(MyVpnService.EXTRA_BOOTSTRAP, bootstrap)
    }
    context.startService(intent)
}

private fun stopVpnService(context: android.content.Context) {
    // ارسال اینتنت حاوی اکشن قطع اتصال به جای متوقف کردن مستقیم سرویس
    val intent = Intent(context, MyVpnService::class.java).apply {
        action = MyVpnService.ACTION_STOP_VPN
    }
    context.startService(intent)
    Log.d("MAIN_ACTIVITY", "درخواست قطع VPN به سرویس ارسال شد.")
}