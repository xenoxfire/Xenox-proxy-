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
    private var connectJob: Job? = null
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
            // 1. Start local SOCKS5 bridge
            val bridge = LocalSocks5Bridge(
                profile = profile,
                dialer = dialer,
                logs = logRepository,
                protectSocket = { socket -> this.protect(socket) },
                failureThreshold = 3,
                onConsecutiveFailures = { count ->
                    logRepository.warn(TAG, "Detected $count consecutive proxy failures — running immediate health check.")
                    triggerImmediateHealthCheck()
                }
            )
            // Start initially blocked until real connection test passes!
            bridge.setBlocked(true)
            val bridgePort = bridge.start()
            localBridge = bridge

            // 2. Establish Android VpnService TUN interface (shows system VPN key icon!)
            val effectiveDns = when (profile.dnsMode) {
                DnsMode.PROXY -> "198.18.0.2"
                DnsMode.CUSTOM -> profile.customDns.ifBlank { settings.globalCustomDns }
                DnsMode.SYSTEM -> ""
            }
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
                effectiveDnsIp = effectiveDns.ifBlank { "system" },
                allowUdp = profile.allowUdpRelay
            )

            // 4. Start native hev-socks5-tunnel engine
            if (!hevEngine.start(configFile, tunFd)) {
                throw IllegalStateException("hev-socks5-tunnel failed to start.")
            }

            // 5. MANDATORY REAL CONNECTION TEST through the proxy before showing green ON!
            val outcome = dialer.verifyProfile(
                profile = profile,
                hasInternet = hasInternetConnection(),
                timeoutMs = 10_000,
                protectSocket = { socket -> this.protect(socket) },
                fetchGeoInfo = true,
                fetchQuotaUseCase = fetchQuotaUseCase,
                alwaysFetchQuota = false
            )
            if (!coroutineContext.isActive || userRequestedStop.get()) {
                stopTunnelInternal(error = null, kind = null)
                return
            }
            if (outcome.quota != null && outcome.quota.sourceIsApi) {
                profileRepository.updateQuotaSnapshot(
                    id = profile.id,
                    totalBytes = outcome.quota.totalBytes,
                    usedBytesApi = outcome.quota.usedBytes,
                    remainingBytes = outcome.quota.remainingBytes,
                    expiry = outcome.quota.expiry,
                    checkedAt = System.currentTimeMillis()
                )
            }

            when (val testResult = outcome.result) {
                is ProxyTestResult.Failure -> {
                    if (!coroutineContext.isActive || userRequestedStop.get()) return
                    // Enter ERROR kill-switch: keep TUN active & bridge blocked so selected apps NEVER leak real IP!
                    enterErrorKillSwitch(testResult.kind, testResult.reason, testResult.rawServerReply)
                    return
                }
                is ProxyTestResult.Success -> {
                    if (!coroutineContext.isActive || userRequestedStop.get()) return
                    // Verification succeeded — lift block and turn GREEN ON!
                    bridge.setBlocked(false)
                    isInKillSwitch.set(false)
                    isRunning.set(true)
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
                            lastPublicIp = testResult.publicIp.ifBlank { null },
                            lastCountry = testResult.country.ifBlank { null },
                            lastLatencyMs = testResult.latencyMs,
                            lastCheckAtMillis = now,
                            txBytes = 0L,
                            rxBytes = 0L
                        )
                    }
                    val countryTag = if (testResult.country.isNotBlank()) " • ${testResult.country}" else ""
                    val ipTag = if (testResult.publicIp.isNotBlank()) " • ${testResult.publicIp}" else ""
                    updateNotification(
                        TunnelStatus.CONNECTED,
                        "${profile.name} • ${testResult.latencyMs} ms$ipTag$countryTag"
                    )
                    logRepository.info(
                        TAG,
                        "Xenox Proxy is ON — verified ${testResult.probeUrl}$ipTag$countryTag (${testResult.latencyMs} ms), mode=${settings.perAppMode.name}, DNS=${profile.dnsMode.name}."
                    )
                    registerNetworkCallback()
                    startStatsLoop(profile.id)
                    startPeriodicHealthCheck(profile)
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

        val outcome = dialer.verifyProfile(
            profile = profile,
            hasInternet = hasInternetConnection(),
            timeoutMs = 10_000,
            protectSocket = { socket -> this@XenoxVpnService.protect(socket) },
            fetchGeoInfo = true,
            fetchQuotaUseCase = fetchQuotaUseCase,
            alwaysFetchQuota = false
        )
        if (outcome.quota != null && outcome.quota.sourceIsApi) {
            profileRepository.updateQuotaSnapshot(
                id = profile.id,
                totalBytes = outcome.quota.totalBytes,
                usedBytesApi = outcome.quota.usedBytes,
                remainingBytes = outcome.quota.remainingBytes,
                expiry = outcome.quota.expiry,
                checkedAt = System.currentTimeMillis()
            )
        }

        val now = System.currentTimeMillis()
        return when (val result = outcome.result) {
            is ProxyTestResult.Success -> {
                tunnelStateHolder.update {
                    it.copy(
                        lastLatencyMs = result.latencyMs,
                        lastPublicIp = result.publicIp.ifBlank { it.lastPublicIp },
                        lastCountry = result.country.ifBlank { it.lastCountry },
                        lastCheckAtMillis = now
                    )
                }
                val countryTag = if (result.country.isNotBlank()) " • ${result.country}" else ""
                val ipTag = if (result.publicIp.isNotBlank()) " • ${result.publicIp}" else ""
                updateNotification(
                    TunnelStatus.CONNECTED,
                    "${profile.name} • ${result.latencyMs} ms$ipTag$countryTag"
                )
                logRepository.debug(TAG, "Health check OK (${result.latencyMs} ms • ${result.probeUrl} • ${result.publicIp})")
                true
            }
            is ProxyTestResult.Failure -> {
                enterErrorKillSwitch(result.kind, result.reason, result.rawServerReply)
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
            .setMtu(8500)
            .addAddress("198.18.0.1", 30)
            .addRoute("0.0.0.0", 0)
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
