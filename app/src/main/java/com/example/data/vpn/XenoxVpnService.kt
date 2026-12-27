package com.example.data.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.domain.model.AppSettings
import com.example.domain.model.DnsMode
import com.example.domain.model.PerAppMode
import com.example.domain.model.ProxyErrorKind
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyTestResult
import com.example.domain.model.TunnelStatus
import com.example.domain.repository.LogRepository
import com.example.domain.repository.ProxyProfileRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.usecase.FetchQuotaUsageUseCase
import com.example.domain.usecase.TestProxyConnectionUseCase
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

@AndroidEntryPoint
class XenoxVpnService : VpnService() {

    @Inject lateinit var profileRepository: ProxyProfileRepository
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var logRepository: LogRepository
    @Inject lateinit var tunnelStateHolder: TunnelStateHolder
    @Inject lateinit var hevEngine: HevTunnelEngine
    @Inject lateinit var dialer: TestProxyConnectionUseCase
    @Inject lateinit var fetchQuotaUseCase: FetchQuotaUsageUseCase

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var tunInterface: ParcelFileDescriptor? = null
    private var localBridge: LocalSocks5Bridge? = null
    private var dnsResolver: ProxyDnsResolver? = null
    private var connectJob: Job? = null
    private var backgroundInfoJob: Job? = null
    private var statsJob: Job? = null
    private var healthCheckJob: Job? = null
    private var reconnectJob: Job? = null
    private val tunnelMutex = Mutex()

    private val isRunning = AtomicBoolean(false)
    private val isInKillSwitch = AtomicBoolean(false)
    private val userRequestedStop = AtomicBoolean(false)
    private val immediateCheckInFlight = AtomicBoolean(false)

    private var activeProfileId: Long? = null
    private var activeProfile: ProxyProfile? = null
    private var lastAccountedTotalBytes: Long = 0L
    private var warned80 = false
    private var warned95 = false

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        tunnelStateHolder.update {
            it.copy(
                nativeEngineAvailable = hevEngine.isAvailable(),
                nativeEngineNote = if (hevEngine.isAvailable()) null else hevEngine.unavailableReason
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                userRequestedStop.set(true)
                connectJob?.cancel()
                connectJob = null
                stopTunnel(error = null, kind = null, stopServiceAfter = true)
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                val requestedId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L).takeIf { it > 0L }
                userRequestedStop.set(false)
                // Always enter foreground immediately to prevent ForegroundServiceDidNotStartInTimeException
                startAsForeground(buildNotification(TunnelStatus.CONNECTING, "Restarting proxy…"))
                cancelErrorNotification()
                launchConnect(requestedId, restartFirst = true)
                return START_STICKY
            }
            ACTION_TOGGLE -> {
                val status = tunnelStateHolder.state.value.status
                if (isRunning.get() || isInKillSwitch.get() || status == TunnelStatus.CONNECTING || status == TunnelStatus.ERROR) {
                    // Tapping while ON, connecting, or red ERROR turns proxy fully OFF
                    userRequestedStop.set(true)
                    connectJob?.cancel()
                    connectJob = null
                    stopTunnel(error = null, kind = null, stopServiceAfter = true)
                } else {
                    userRequestedStop.set(false)
                    startAsForeground(buildNotification(TunnelStatus.CONNECTING, "Starting proxy…"))
                    cancelErrorNotification()
                    launchConnect(null, restartFirst = false)
                }
                return START_STICKY
            }
            ACTION_START, null -> {
                val requestedId = intent?.getLongExtra(EXTRA_PROFILE_ID, -1L)?.takeIf { it > 0L }
                userRequestedStop.set(false)
                startAsForeground(buildNotification(TunnelStatus.CONNECTING, "Testing proxy connection…"))
                cancelErrorNotification()
                launchConnect(requestedId, restartFirst = true)
                return START_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    private fun launchConnect(requestedId: Long?, restartFirst: Boolean) {
        val previous = connectJob
        connectJob = serviceScope.launch {
            previous?.cancel()
            tunnelMutex.withLock {
                if (!coroutineContext.isActive || userRequestedStop.get()) return@withLock
                if (restartFirst) {
                    stopTunnelInternal(error = null, kind = null)
                    delay(150L)
                }
                if (!coroutineContext.isActive || userRequestedStop.get()) return@withLock
                startTunnel(requestedId)
            }
        }
    }

    override fun onRevoke() {
        val msg = ProxyErrorKind.VPN_DENIED.label
        logRepository.warn(TAG, msg)
        showToast(msg)
        userRequestedStop.set(true)
        connectJob?.cancel()
        connectJob = null
        postErrorNotification(msg)
        stopTunnel(error = msg, kind = ProxyErrorKind.VPN_DENIED, stopServiceAfter = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        connectJob?.cancel()
        connectJob = null
        stopTunnelInternal(error = null, kind = null)
        unregisterNetworkCallback()
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun startTunnel(requestedProfileId: Long?) {
        // Verify VPN consent before attempting to establish TUN (important for boot/bubble starts)
        if (VpnService.prepare(this) != null) {
            reportFatalErrorAndStop(ProxyErrorKind.VPN_DENIED, ProxyErrorKind.VPN_DENIED.label)
            return
        }

        val settings = settingsRepository.getSettings()
        if (!coroutineContext.isActive || userRequestedStop.get()) return

        val profileId = requestedProfileId ?: settings.selectedProfileId
        val profile = if (profileId != null) {
            profileRepository.getProfileById(profileId)
        } else {
            profileRepository.getAllProfiles().firstOrNull()
        }

        if (profile == null) {
            val msg = ProxyErrorKind.NO_PROFILE.label
            reportFatalErrorAndStop(ProxyErrorKind.NO_PROFILE, msg)
            return
        }

        if (settings.perAppMode == PerAppMode.ONLY_SELECTED &&
            settings.selectedPackages.none { it != packageName }
        ) {
            reportFatalErrorAndStop(
                ProxyErrorKind.TUNNEL_CRASH,
                "Select at least one app in Per-App Proxy settings before starting."
            )
            return
        }

        activeProfileId = profile.id
        activeProfile = profile
        warned80 = false
        warned95 = false
        lastAccountedTotalBytes = 0L

        if (profile.password.isNotEmpty()) logRepository.registerSecret(profile.password)
        if (profile.usageApiKey.isNotEmpty()) logRepository.registerSecret(profile.usageApiKey)
        fetchQuotaUseCase.parseCustomHeaders(profile.usageCustomHeaders).forEach { (_, v) ->
            if (v.length >= 4) logRepository.registerSecret(v)
        }

        // Check device internet connectivity before attempting connection
        if (!hasInternetConnection()) {
            reportFatalErrorAndStop(ProxyErrorKind.NO_INTERNET, ProxyErrorKind.NO_INTERNET.label)
            return
        }

        tunnelStateHolder.update {
            it.copy(
                status = TunnelStatus.CONNECTING,
                activeProfileId = profile.id,
                activeProfileName = profile.name,
                errorKind = null,
                errorMessage = null,
                killSwitchActive = false,
                nativeEngineAvailable = hevEngine.isAvailable(),
                nativeEngineNote = if (hevEngine.isAvailable()) null else hevEngine.unavailableReason
            )
        }
        updateNotification(TunnelStatus.CONNECTING, "Verifying ${profile.name} (${profile.endpointLabel})…")
        logRepository.info(TAG, "Connecting to ${profile.safeLogLabel()}…")

        if (!hevEngine.isAvailable()) {
            reportFatalErrorAndStop(ProxyErrorKind.TUNNEL_CRASH, hevEngine.unavailableReason)
            return
        }

        try {
            val connectStartNanos = System.nanoTime()

            val effectiveDns = when (profile.dnsMode) {
                DnsMode.PROXY -> HevTunnelEngine.MAPDNS_IPV4
                DnsMode.CUSTOM -> profile.customDns.ifBlank { settings.globalCustomDns }.ifBlank { "1.1.1.1" }
                DnsMode.SYSTEM -> settings.globalCustomDns.ifBlank { "1.1.1.1" }
            }
            val resolver = ProxyDnsResolver(
                profile = profile,
                dnsServerIp = if (profile.dnsMode == DnsMode.PROXY) "1.1.1.1" else effectiveDns,
                dialer = dialer,
                protectSocket = { socket -> this.protect(socket) }
            )
            dnsResolver = resolver

            // 1. Start local SOCKS5 bridge (native mapdns handles DNS in PROXY mode;
            // DNS-over-TCP relay handles DNS in CUSTOM/SYSTEM modes)
            val bridge = LocalSocks5Bridge(
                profile = profile,
                dialer = dialer,
                logs = logRepository,
                protectSocket = { socket -> this.protect(socket) },
                failureThreshold = 5,
                onConsecutiveFailures = { count ->
                    logRepository.warn(TAG, "Detected $count consecutive proxy failures — running immediate health check.")
                    triggerImmediateHealthCheck()
                },
                dnsResolver = if (profile.dnsMode == DnsMode.PROXY) null else resolver
            )
            // Start initially blocked until real connection test passes
            bridge.setBlocked(true)
            val bridgePort = bridge.start()
            localBridge = bridge

            // 2. Establish Android VpnService TUN interface (shows system VPN key icon!)
            val pfd = try {
                establishTun(profile, settings, effectiveDns)
            } catch (e: SecurityException) {
                reportFatalErrorAndStop(ProxyErrorKind.VPN_DENIED, ProxyErrorKind.VPN_DENIED.label)
                return
            } ?: throw IllegalStateException("Failed to establish VPN interface.")
            tunInterface = pfd
            val tunFd = pfd.fd

            if (!coroutineContext.isActive || userRequestedStop.get()) {
                stopTunnelInternal(error = null, kind = null)
                return
            }

            // 3. Write hev-socks5-tunnel YAML config
            val configFile = hevEngine.writeConfig(
                profile = profile,
                bridgePort = bridgePort,
                effectiveDnsIp = effectiveDns,
                allowUdp = profile.allowUdpRelay
            )

            // 4. Start native hev-socks5-tunnel engine
            if (!hevEngine.start(configFile, tunFd)) {
                throw IllegalStateException("hev-socks5-tunnel failed to start.")
            }

            // 5. Fast single-probe verification (5 s timeout) before showing green ON.
            // Quota, geo/IP, and DNS resolution verification run immediately afterwards in background.
            val outcome = dialer.verifyProfile(
                profile = profile,
                hasInternet = hasInternetConnection(),
                timeoutMs = QUICK_CHECK_TIMEOUT_MS,
                protectSocket = { socket -> this.protect(socket) },
                fetchGeoInfo = false,
                fetchQuotaUseCase = null,
                alwaysFetchQuota = false
            )
            if (!coroutineContext.isActive || userRequestedStop.get()) {
                stopTunnelInternal(error = null, kind = null)
                return
            }

            when (val testResult = outcome.result) {
                is ProxyTestResult.Failure -> {
                    val (resolvedFailure, quota) = if (
                        testResult.kind == ProxyErrorKind.AUTH_OR_NO_DATA && profile.hasUsageApi
                    ) {
                        dialer.resolveFailureWithQuota(profile, testResult, fetchQuotaUseCase)
                    } else {
                        testResult to null
                    }
                    if (quota != null && quota.sourceIsApi) {
                        profileRepository.updateQuotaSnapshot(
                            id = profile.id,
                            totalBytes = quota.totalBytes,
                            usedBytesApi = quota.usedBytes,
                            remainingBytes = quota.remainingBytes,
                            expiry = quota.expiry,
                            checkedAt = System.currentTimeMillis()
                        )
                    }
                    if (!coroutineContext.isActive || userRequestedStop.get()) return
                    // Enter ERROR kill-switch: keep TUN active & bridge blocked so selected apps NEVER leak real IP!
                    enterErrorKillSwitch(resolvedFailure.kind, resolvedFailure.reason, resolvedFailure.rawServerReply)
                    return
                }
                is ProxyTestResult.Success -> {
                    if (!coroutineContext.isActive || userRequestedStop.get()) return
                    // Verification succeeded — lift block and turn GREEN ON immediately!
                    bridge.setBlocked(false)
                    isInKillSwitch.set(false)
                    isRunning.set(true)
                    val totalConnectMs = ((System.nanoTime() - connectStartNanos) / 1_000_000L).coerceAtLeast(1L)
                    val now = System.currentTimeMillis()
                    tunnelStateHolder.update {
                        it.copy(
                            status = TunnelStatus.CONNECTED,
                            activeProfileId = profile.id,
                            activeProfileName = profile.name,
                            connectedAtMillis = now,
                            errorKind = null,
                            errorMessage = null,
                            killSwitchActive = false,
                            lastPublicIp = null,
                            lastCountry = null,
                            lastLatencyMs = testResult.latencyMs,
                            lastCheckAtMillis = now,
                            txBytes = 0L,
                            rxBytes = 0L
                        )
                    }
                    updateNotification(
                        TunnelStatus.CONNECTED,
                        "${profile.name} • ${testResult.latencyMs} ms"
                    )
                    logRepository.info(
                        TAG,
                        "Xenox Proxy is ON in ${totalConnectMs} ms (connect=${testResult.connectMs} ms, firstResponse=${testResult.firstResponseMs} ms, probe=${testResult.latencyMs} ms) — ${testResult.probeUrl}, MTU=${HevTunnelEngine.TUN_MTU}, DNS=${profile.dnsMode.name}."
                    )
                    registerNetworkCallback()
                    startStatsLoop(profile.id)
                    startPeriodicHealthCheck(profile)
                    launchBackgroundInfoChecks(profile, resolver, effectiveDns)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (userRequestedStop.get()) return
            val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            reportFatalErrorAndStop(ProxyErrorKind.TUNNEL_CRASH, "Tunnel error: $msg")
        }
    }

    private fun enterErrorKillSwitch(
        kind: ProxyErrorKind,
        exactMessage: String = kind.label,
        rawServerReply: String = ""
    ) {
        isRunning.set(false)
        isInKillSwitch.set(true)
        statsJob?.cancel()
        healthCheckJob?.cancel()

        // Block all traffic in bridge while keeping TUN established so selected apps never use real IP
        localBridge?.setBlocked(true)
        tunnelStateHolder.setErrorKillSwitch(kind, exactMessage)
        if (rawServerReply.isNotBlank()) {
            logRepository.error(TAG, "$exactMessage | raw reply: $rawServerReply")
        } else {
            logRepository.error(TAG, exactMessage)
        }
        updateNotification(TunnelStatus.ERROR, exactMessage)
        showToast(exactMessage)
    }

    private fun reportFatalErrorAndStop(kind: ProxyErrorKind, message: String) {
        logRepository.error(TAG, message)
        showToast(message)
        // Post on dedicated non-ongoing notification ID so stopForeground() doesn't erase it
        postErrorNotification(message)
        stopTunnel(error = message, kind = kind, stopServiceAfter = true)
    }

    private fun triggerImmediateHealthCheck() {
        val profile = activeProfile ?: return
        if (!isRunning.get() || userRequestedStop.get()) return
        if (!immediateCheckInFlight.compareAndSet(false, true)) return
        serviceScope.launch {
            try {
                runHealthCheckOnce(profile)
            } finally {
                immediateCheckInFlight.set(false)
            }
        }
    }

    private fun launchBackgroundInfoChecks(
        profile: ProxyProfile,
        resolver: ProxyDnsResolver,
        effectiveDns: String
    ) {
        backgroundInfoJob?.cancel()
        backgroundInfoJob = serviceScope.launch {
            if (!isActive || !isRunning.get() || userRequestedStop.get()) return@launch
            // 1. Verify real DNS-over-TCP resolution through the proxy and log exact timing
            val (dnsOk, dnsMs) = resolver.verifyDomainResolution("www.gstatic.com")
            if (isActive && isRunning.get()) {
                val modeLabel = if (profile.dnsMode == DnsMode.PROXY) {
                    "mapdns + DNS-over-TCP"
                } else {
                    "DNS-over-TCP ($effectiveDns)"
                }
                if (dnsOk) {
                    logRepository.info(TAG, "DNS check OK (${dnsMs} ms) via $modeLabel.")
                } else {
                    logRepository.warn(TAG, "DNS check failed (${dnsMs} ms) via $modeLabel.")
                }
            }
            if (!isActive || !isRunning.get() || userRequestedStop.get()) return@launch

            // 2. Fetch public IP, country, and provider quota in the background without interrupting the tunnel
            val infoOutcome = dialer.verifyProfile(
                profile = profile,
                hasInternet = hasInternetConnection(),
                timeoutMs = QUICK_CHECK_TIMEOUT_MS,
                protectSocket = { socket -> this@XenoxVpnService.protect(socket) },
                fetchGeoInfo = true,
                fetchQuotaUseCase = fetchQuotaUseCase,
                alwaysFetchQuota = profile.hasUsageApi
            )
            if (infoOutcome.quota != null && infoOutcome.quota.sourceIsApi) {
                profileRepository.updateQuotaSnapshot(
                    id = profile.id,
                    totalBytes = infoOutcome.quota.totalBytes,
                    usedBytesApi = infoOutcome.quota.usedBytes,
                    remainingBytes = infoOutcome.quota.remainingBytes,
                    expiry = infoOutcome.quota.expiry,
                    checkedAt = System.currentTimeMillis()
                )
            }
            if (!isActive || !isRunning.get() || userRequestedStop.get()) return@launch
            val info = infoOutcome.result as? ProxyTestResult.Success ?: return@launch
            tunnelStateHolder.update {
                it.copy(
                    lastPublicIp = info.publicIp.ifBlank { it.lastPublicIp },
                    lastCountry = info.country.ifBlank { it.lastCountry },
                    lastLatencyMs = info.latencyMs
                )
            }
            val countryTag = if (info.country.isNotBlank()) " • ${info.country}" else ""
            val ipTag = if (info.publicIp.isNotBlank()) " • ${info.publicIp}" else ""
            if (ipTag.isNotEmpty() || countryTag.isNotEmpty()) {
                updateNotification(
                    TunnelStatus.CONNECTED,
                    "${profile.name} • ${info.latencyMs} ms$ipTag$countryTag"
                )
                logRepository.info(TAG, "Exit info updated:$ipTag$countryTag (firstResponse=${info.firstResponseMs} ms).")
            }
        }
    }

    private suspend fun runHealthCheckOnce(profile: ProxyProfile): Boolean {
        if (!isRunning.get() || userRequestedStop.get()) return false
        if (!hevEngine.isRunning()) {
            enterErrorKillSwitch(
                ProxyErrorKind.TUNNEL_CRASH,
                ProxyErrorKind.TUNNEL_CRASH.label,
                "hev-socks5-tunnel reported not running"
            )
            return false
        }

        // Fast non-interrupting probe on a separate protected socket (never restarts the tunnel)
        val outcome = dialer.verifyProfile(
            profile = profile,
            hasInternet = hasInternetConnection(),
            timeoutMs = QUICK_CHECK_TIMEOUT_MS,
            protectSocket = { socket -> this@XenoxVpnService.protect(socket) },
            fetchGeoInfo = false,
            fetchQuotaUseCase = null,
            alwaysFetchQuota = false
        )

        val now = System.currentTimeMillis()
        return when (val result = outcome.result) {
            is ProxyTestResult.Success -> {
                tunnelStateHolder.update {
                    it.copy(
                        lastLatencyMs = result.latencyMs,
                        lastCheckAtMillis = now
                    )
                }
                true
            }
            is ProxyTestResult.Failure -> {
                val (resolvedFailure, quota) = if (
                    result.kind == ProxyErrorKind.AUTH_OR_NO_DATA && profile.hasUsageApi
                ) {
                    dialer.resolveFailureWithQuota(profile, result, fetchQuotaUseCase)
                } else {
                    result to null
                }
                if (quota != null && quota.sourceIsApi) {
                    profileRepository.updateQuotaSnapshot(
                        id = profile.id,
                        totalBytes = quota.totalBytes,
                        usedBytesApi = quota.usedBytes,
                        remainingBytes = quota.remainingBytes,
                        expiry = quota.expiry,
                        checkedAt = System.currentTimeMillis()
                    )
                }
                enterErrorKillSwitch(resolvedFailure.kind, resolvedFailure.reason, resolvedFailure.rawServerReply)
                false
            }
        }
    }

    private fun startPeriodicHealthCheck(profile: ProxyProfile) {
        healthCheckJob?.cancel()
        healthCheckJob = serviceScope.launch {
            while (isActive && isRunning.get()) {
                delay(HEALTH_CHECK_INTERVAL_MS)
                if (!runHealthCheckOnce(profile)) break
            }
        }
    }

    private fun establishTun(
        profile: ProxyProfile,
        settings: AppSettings,
        effectiveDns: String
    ): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("Xenox Proxy - ${profile.name}")
            .setMtu(HevTunnelEngine.TUN_MTU)
            .addAddress(HevTunnelEngine.TUN_IPV4, 30)
            .addRoute("0.0.0.0", 0)
            .addAddress(HevTunnelEngine.TUN_IPV6, 126)
            .addRoute("::", 0)
            .setBlocking(false)

        if (effectiveDns.isNotBlank()) {
            try {
                builder.addDnsServer(effectiveDns)
            } catch (e: Exception) {
                logRepository.warn(TAG, "Invalid DNS address '$effectiveDns': ${e.message}")
            }
        }

        val selfPkg = packageName
        when (settings.perAppMode) {
            PerAppMode.ALL -> {
                try {
                    builder.addDisallowedApplication(selfPkg)
                } catch (_: Exception) {
                }
            }
            PerAppMode.ONLY_SELECTED -> {
                val targets = settings.selectedPackages.filter { it != selfPkg }
                if (targets.isEmpty()) {
                    throw IllegalStateException("Select at least one app in Per-App Proxy settings before starting.")
                } else {
                    var added = 0
                    for (pkg in targets) {
                        try {
                            builder.addAllowedApplication(pkg)
                            added++
                        } catch (_: Exception) {
                            logRepository.debug(TAG, "Skipped missing package in allow list: $pkg")
                        }
                    }
                    if (added == 0) {
                        throw IllegalStateException("None of the selected apps are currently installed.")
                    }
                    logRepository.info(TAG, "Per-app allow-list applied to $added app(s).")
                }
            }
            PerAppMode.ALL_EXCEPT_SELECTED -> {
                try {
                    builder.addDisallowedApplication(selfPkg)
                } catch (_: Exception) {
                }
                var excluded = 0
                for (pkg in settings.selectedPackages) {
                    if (pkg == selfPkg) continue
                    try {
                        builder.addDisallowedApplication(pkg)
                        excluded++
                    } catch (_: Exception) {
                    }
                }
                logRepository.info(TAG, "Per-app exclude-list bypassing $excluded app(s).")
            }
        }

        val launchIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        builder.setConfigureIntent(pi)

        return builder.establish()
    }

    private fun startStatsLoop(profileId: Long) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            var tick = 0
            while (isActive && isRunning.get()) {
                val nativeStats = hevEngine.getStats()
                val bridgeTx = localBridge?.txBytes?.get() ?: 0L
                val bridgeRx = localBridge?.rxBytes?.get() ?: 0L
                val tx = nativeStats?.first?.takeIf { it > 0L } ?: bridgeTx
                val rx = nativeStats?.second?.takeIf { it > 0L } ?: bridgeRx
                val totalNow = tx + rx

                tunnelStateHolder.update {
                    it.copy(txBytes = tx, rxBytes = rx)
                }

                // Persist used bytes every 5 seconds and check 80% / 95% manual quota thresholds
                tick++
                if (tick % 5 == 0 && totalNow > lastAccountedTotalBytes) {
                    val delta = totalNow - lastAccountedTotalBytes
                    lastAccountedTotalBytes = totalNow
                    profileRepository.addUsedBytes(profileId, delta)
                    checkQuotaThreshold(profileId)
                }
                delay(1000L)
            }
        }
    }

    private suspend fun checkQuotaThreshold(profileId: Long) {
        val profile = profileRepository.getProfileById(profileId) ?: return
        if (profile.manualQuotaMb <= 0L) return
        val totalBytes = profile.manualQuotaMb * 1024L * 1024L
        val pct = (profile.usedBytes.toDouble() / totalBytes.toDouble() * 100.0)
        if (pct >= 95.0 && !warned95) {
            warned95 = true
            val msg = "Data quota critical: ${String.format(java.util.Locale.US, "%.0f", pct)}% used on ${profile.name}"
            logRepository.warn(TAG, msg)
            showToast(msg)
            postQuotaWarningNotification(msg)
        } else if (pct >= 80.0 && !warned80) {
            warned80 = true
            val msg = "Data quota warning: ${String.format(java.util.Locale.US, "%.0f", pct)}% used on ${profile.name}"
            logRepository.warn(TAG, msg)
            showToast(msg)
            postQuotaWarningNotification(msg)
        }
    }

    private fun flushFinalUsedBytes() {
        val id = activeProfileId ?: return
        val tx = localBridge?.txBytes?.get() ?: 0L
        val rx = localBridge?.rxBytes?.get() ?: 0L
        val nativeStats = hevEngine.getStats()
        val totalNow = maxOf(tx + rx, (nativeStats?.first ?: 0L) + (nativeStats?.second ?: 0L))
        val delta = totalNow - lastAccountedTotalBytes
        if (delta > 0L) {
            lastAccountedTotalBytes = totalNow
            serviceScope.launch {
                profileRepository.addUsedBytes(id, delta)
            }
        }
    }

    private fun stopTunnel(error: String?, kind: ProxyErrorKind?, stopServiceAfter: Boolean) {
        flushFinalUsedBytes()
        stopTunnelInternal(error, kind)
        if (stopServiceAfter) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            stopSelf()
        }
    }

    private fun stopTunnelInternal(error: String?, kind: ProxyErrorKind?) {
        val wasActive = isRunning.getAndSet(false) || isInKillSwitch.getAndSet(false)
        backgroundInfoJob?.cancel()
        backgroundInfoJob = null
        statsJob?.cancel()
        statsJob = null
        healthCheckJob?.cancel()
        healthCheckJob = null
        reconnectJob?.cancel()
        reconnectJob = null

        try {
            hevEngine.stop()
        } catch (_: Exception) {
        }
        try {
            localBridge?.stop()
        } catch (_: Exception) {
        }
        localBridge = null
        try {
            dnsResolver?.close()
        } catch (_: Exception) {
        }
        dnsResolver = null

        try {
            tunInterface?.close()
        } catch (_: Exception) {
        }
        tunInterface = null

        if (wasActive) {
            logRepository.info(TAG, "Tunnel stopped.")
        }
        tunnelStateHolder.setDisconnected(error, kind)
    }

    @Suppress("DEPRECATION")
    private fun hasInternetConnection(): Boolean {
        return try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return false
            val active = cm.activeNetwork
            val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            ) {
                return true
            }
            if (cm.allNetworks.any { net ->
                    val caps = cm.getNetworkCapabilities(net)
                    caps != null &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                }
            ) {
                return true
            }
            activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (isRunning.get() && !userRequestedStop.get()) {
                    logRepository.warn(TAG, "Network lost.")
                    enterErrorKillSwitch(
                        ProxyErrorKind.NO_INTERNET,
                        ProxyErrorKind.NO_INTERNET.label,
                        "NetworkCallback onLost"
                    )
                    scheduleAutoReconnect()
                }
            }

            override fun onAvailable(network: Network) {
                if (isInKillSwitch.get() && !userRequestedStop.get() && activeProfileId != null) {
                    scheduleAutoReconnect()
                }
            }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun scheduleAutoReconnect() {
        reconnectJob?.cancel()
        reconnectJob = serviceScope.launch {
            val settings = settingsRepository.getSettings()
            if (!settings.autoReconnect || userRequestedStop.get()) return@launch
            delay(3000L)
            if (!isRunning.get() && !userRequestedStop.get() && hasInternetConnection()) {
                logRepository.info(TAG, "Auto-reconnecting proxy tunnel…")
                launchConnect(activeProfileId, restartFirst = true)
            }
        }
    }

    private fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun postQuotaWarningNotification(message: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val openApp = PendingIntent.getActivity(
                this, 30,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_xenox)
                .setContentTitle("Xenox Proxy Data Quota Alert")
                .setContentText(message)
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            nm.notify(QUOTA_NOTIFICATION_ID, notif)
        } catch (_: Exception) {
        }
    }

    private fun postErrorNotification(message: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val openApp = PendingIntent.getActivity(
                this, 31,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_xenox)
                .setContentTitle(getString(R.string.vpn_notification_title_error))
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            nm.notify(ERROR_NOTIFICATION_ID, notif)
        } catch (_: Exception) {
        }
    }

    private fun cancelErrorNotification() {
        try {
            getSystemService(NotificationManager::class.java)?.cancel(ERROR_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(status: TunnelStatus, text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIFICATION_ID, buildNotification(status, text))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(status: TunnelStatus, contentText: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPending = PendingIntent.getService(
            this, 11,
            Intent(this, XenoxVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val startPending = PendingIntent.getService(
            this, 12,
            Intent(this, XenoxVpnService::class.java).apply { action = ACTION_START },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = when (status) {
            TunnelStatus.CONNECTED -> getString(R.string.vpn_notification_title_connected)
            TunnelStatus.CONNECTING -> getString(R.string.vpn_notification_title_connecting)
            TunnelStatus.ERROR -> getString(R.string.vpn_notification_title_error)
            TunnelStatus.DISCONNECTED -> getString(R.string.vpn_notification_title_disconnected)
        }
        val showStop = status == TunnelStatus.CONNECTED || status == TunnelStatus.CONNECTING || status == TunnelStatus.ERROR

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_xenox)
            .setContentTitle(title)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setOngoing(showStop)
            .setOnlyAlertOnce(status != TunnelStatus.ERROR)
            .setContentIntent(openApp)
            .addAction(
                0,
                getString(if (showStop) R.string.vpn_notification_action_stop else R.string.vpn_notification_action_start),
                if (showStop) stopPending else startPending
            )
            .setPriority(if (status == TunnelStatus.ERROR) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.vpn_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.vpn_notification_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "xenox_vpn_channel"
        const val NOTIFICATION_ID = 4101
        const val QUOTA_NOTIFICATION_ID = 4103
        const val ERROR_NOTIFICATION_ID = 4104
        const val ACTION_START = "com.example.action.START_VPN"
        const val ACTION_STOP = "com.example.action.STOP_VPN"
        const val ACTION_RESTART = "com.example.action.RESTART_VPN"
        const val ACTION_TOGGLE = "com.example.action.TOGGLE_VPN"
        const val EXTRA_PROFILE_ID = "extra_profile_id"
        private const val QUICK_CHECK_TIMEOUT_MS = 5_000
        private const val HEALTH_CHECK_INTERVAL_MS = 30_000L
        private const val TAG = "VpnService"

        fun start(context: Context, profileId: Long? = null) {
            val intent = Intent(context, XenoxVpnService::class.java).apply {
                action = ACTION_START
                if (profileId != null) putExtra(EXTRA_PROFILE_ID, profileId)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        context.applicationContext,
                        "Could not start proxy service: ${e.javaClass.simpleName}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, XenoxVpnService::class.java).apply { action = ACTION_STOP }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                try {
                    context.stopService(Intent(context, XenoxVpnService::class.java))
                } catch (_: Exception) {
                }
            }
        }

        fun restart(context: Context, profileId: Long? = null) {
            val intent = Intent(context, XenoxVpnService::class.java).apply {
                action = ACTION_RESTART
                if (profileId != null) putExtra(EXTRA_PROFILE_ID, profileId)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        context.applicationContext,
                        "Could not restart proxy service: ${e.javaClass.simpleName}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        fun toggle(context: Context) {
            val intent = Intent(context, XenoxVpnService::class.java).apply { action = ACTION_TOGGLE }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        context.applicationContext,
                        "Could not toggle proxy service: ${e.javaClass.simpleName}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}
