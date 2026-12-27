package com.example.presentation.proxies

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.vpn.HevTunnelEngine
import com.example.data.vpn.TunnelStateHolder
import com.example.data.vpn.XenoxVpnService
import com.example.domain.model.AppSettings
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.ProxyTestResult
import com.example.domain.model.TunnelSnapshot
import com.example.domain.model.TunnelStatus
import com.example.domain.repository.LogRepository
import com.example.domain.repository.ProxyProfileRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.usecase.FetchQuotaUsageUseCase
import com.example.domain.usecase.ParseProxyImportUseCase
import com.example.domain.usecase.TestProxyConnectionUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface TestUiState {
    data object Idle : TestUiState
    data class Testing(val profileId: Long) : TestUiState
    data class Done(val profileId: Long, val result: ProxyTestResult) : TestUiState
}

sealed interface DraftVerifyState {
    data object Idle : DraftVerifyState
    data object Verifying : DraftVerifyState
    data class Done(val result: ProxyTestResult) : DraftVerifyState
}

data class ProxiesUiState(
    val profiles: List<ProxyProfile> = emptyList(),
    val selectedProfileId: Long? = null,
    val settings: AppSettings = AppSettings(),
    val tunnel: TunnelSnapshot = TunnelSnapshot(),
    val testState: TestUiState = TestUiState.Idle,
    val draftVerifyState: DraftVerifyState = DraftVerifyState.Idle,
    val refreshingQuotaIds: Set<Long> = emptySet(),
    val message: String? = null
) {
    val selectedProfile: ProxyProfile?
        get() = profiles.firstOrNull { it.id == selectedProfileId } ?: profiles.firstOrNull()
}

@HiltViewModel
class ProxiesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileRepository: ProxyProfileRepository,
    private val settingsRepository: SettingsRepository,
    private val logRepository: LogRepository,
    private val tunnelStateHolder: TunnelStateHolder,
    private val hevEngine: HevTunnelEngine,
    private val parseImport: ParseProxyImportUseCase,
    private val testProxyUseCase: TestProxyConnectionUseCase,
    private val fetchQuotaUseCase: FetchQuotaUsageUseCase
) : ViewModel() {

    private val testState = MutableStateFlow<TestUiState>(TestUiState.Idle)
    private val draftVerifyState = MutableStateFlow<DraftVerifyState>(DraftVerifyState.Idle)
    private val refreshingQuotaIds = MutableStateFlow<Set<Long>>(emptySet())
    private val message = MutableStateFlow<String?>(null)

    init {
        tunnelStateHolder.update {
            it.copy(
                nativeEngineAvailable = hevEngine.isAvailable(),
                nativeEngineNote = if (hevEngine.isAvailable()) null else hevEngine.unavailableReason
            )
        }
    }

    val uiState: StateFlow<ProxiesUiState> = combine(
        combine(
            profileRepository.observeProfiles(),
            settingsRepository.settingsFlow,
            tunnelStateHolder.state
        ) { profiles, settings, tunnel -> Triple(profiles, settings, tunnel) },
        combine(testState, draftVerifyState, refreshingQuotaIds, message) { test, draft, refreshing, msg ->
            Quad(test, draft, refreshing, msg)
        }
    ) { (profiles, settings, tunnel), (test, draft, refreshing, msg) ->
        ProxiesUiState(
            profiles = profiles,
            selectedProfileId = settings.selectedProfileId ?: profiles.firstOrNull()?.id,
            settings = settings,
            tunnel = tunnel,
            testState = test,
            draftVerifyState = draft,
            refreshingQuotaIds = refreshing,
            message = msg
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ProxiesUiState()
    )

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    fun selectProfile(id: Long) {
        viewModelScope.launch {
            settingsRepository.setSelectedProfileId(id)
            val tunnel = tunnelStateHolder.state.value
            if (tunnel.status == TunnelStatus.CONNECTED && tunnel.activeProfileId != id) {
                logRepository.info("Profiles", "Switching active tunnel to profile #$id.")
                XenoxVpnService.restart(context, id)
            }
        }
    }

    fun saveProfile(profile: ProxyProfile) {
        viewModelScope.launch {
            val savedId = profileRepository.upsertProfile(profile)
            if (profile.password.isNotEmpty()) {
                logRepository.registerSecret(profile.password)
            }
            if (profile.usageApiKey.isNotEmpty()) {
                logRepository.registerSecret(profile.usageApiKey)
            }
            fetchQuotaUseCase.parseCustomHeaders(profile.usageCustomHeaders).forEach { (_, v) ->
                if (v.length >= 4) logRepository.registerSecret(v)
            }
            val isNewSelection = settingsRepository.getSettings().selectedProfileId == null
            if (isNewSelection || profile.id == 0L) {
                settingsRepository.setSelectedProfileId(savedId)
            }
            logRepository.info(
                "Profiles",
                "${if (profile.id == 0L) "Added" else "Updated"} profile '${profile.name}' (${profile.safeLogLabel()})."
            )
            // Restart automatically if editing the currently active profile
            val tunnel = tunnelStateHolder.state.value
            if (tunnel.status == TunnelStatus.CONNECTED && tunnel.activeProfileId == savedId) {
                XenoxVpnService.restart(context, savedId)
            }
            message.value = if (profile.id == 0L) "Profile added" else "Profile saved"
        }
    }

    fun duplicateProfile(id: Long) {
        viewModelScope.launch {
            val copyId = profileRepository.duplicateProfile(id)
            if (copyId != null) {
                logRepository.info("Profiles", "Duplicated profile #$id -> #$copyId.")
                message.value = "Profile duplicated"
            }
        }
    }

    fun deleteProfile(id: Long) {
        viewModelScope.launch {
            val tunnel = tunnelStateHolder.state.value
            if (tunnel.status == TunnelStatus.CONNECTED && tunnel.activeProfileId == id) {
                XenoxVpnService.stop(context)
            }
            profileRepository.deleteProfile(id)
            val remaining = profileRepository.getAllProfiles()
            if (settingsRepository.getSettings().selectedProfileId == id) {
                settingsRepository.setSelectedProfileId(remaining.firstOrNull()?.id)
            }
            logRepository.info("Profiles", "Deleted profile #$id.")
            message.value = "Profile deleted"
        }
    }

    fun parseProxyString(raw: String, defaultProtocol: ProxyProtocol): Result<ProxyProfile> =
        parseImport.parse(raw, defaultProtocol)

    fun importProfile(profile: ProxyProfile) {
        saveProfile(profile)
    }

    fun clearDraftVerify() {
        draftVerifyState.value = DraftVerifyState.Idle
    }

    fun verifyDraftProfile(draft: ProxyProfile) {
        if (draftVerifyState.value is DraftVerifyState.Verifying) return
        viewModelScope.launch {
            registerProfileSecrets(draft)
            draftVerifyState.value = DraftVerifyState.Verifying
            logRepository.info("Verify", "Verifying '${draft.name}' (${draft.safeLogLabel()}) without starting VPN…")
            val outcome = testProxyUseCase.verifyProfile(
                profile = draft,
                hasInternet = hasInternetConnection(),
                timeoutMs = 10_000,
                fetchGeoInfo = true,
                fetchQuotaUseCase = fetchQuotaUseCase,
                alwaysFetchQuota = true
            )
            if (draft.id > 0L && outcome.quota != null && outcome.quota.sourceIsApi) {
                profileRepository.updateQuotaSnapshot(
                    id = draft.id,
                    totalBytes = outcome.quota.totalBytes,
                    usedBytesApi = outcome.quota.usedBytes,
                    remainingBytes = outcome.quota.remainingBytes,
                    expiry = outcome.quota.expiry,
                    checkedAt = System.currentTimeMillis()
                )
            }
            when (val res = outcome.result) {
                is ProxyTestResult.Success -> {
                    val loc = listOf(res.city, res.country).filter { it.isNotBlank() }.joinToString(", ")
                    val locPart = if (loc.isNotBlank()) " • $loc" else ""
                    val ipPart = if (res.publicIp.isNotBlank()) " • ${res.publicIp}" else ""
                    logRepository.info("Verify", "Proxy is working: ${res.latencyMs} ms$ipPart$locPart (${res.probeUrl})")
                }
                is ProxyTestResult.Failure -> {
                    val rawPart = if (res.rawServerReply.isNotBlank()) " | raw reply: ${res.rawServerReply}" else ""
                    logRepository.error("Verify", "${res.reason}$rawPart")
                }
            }
            draftVerifyState.value = DraftVerifyState.Done(outcome.result)
        }
    }

    fun testProfile(profile: ProxyProfile) {
        viewModelScope.launch {
            registerProfileSecrets(profile)
            testState.value = TestUiState.Testing(profile.id)
            logRepository.info("Test", "Testing ${profile.name} (${profile.safeLogLabel()})…")
            val outcome = testProxyUseCase.verifyProfile(
                profile = profile,
                hasInternet = hasInternetConnection(),
                timeoutMs = 10_000,
                fetchGeoInfo = true,
                fetchQuotaUseCase = fetchQuotaUseCase,
                alwaysFetchQuota = true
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
            testState.value = TestUiState.Done(profile.id, outcome.result)
            when (val result = outcome.result) {
                is ProxyTestResult.Success -> {
                    val countryPart = if (result.country.isNotBlank()) " • ${result.country}" else ""
                    val ipPart = if (result.publicIp.isNotBlank()) " • Public IP ${result.publicIp}" else ""
                    logRepository.info("Test", "OK: ${result.latencyMs} ms$ipPart$countryPart (${result.probeUrl})")
                    tunnelStateHolder.update {
                        it.copy(
                            lastLatencyMs = result.latencyMs,
                            lastPublicIp = result.publicIp.ifBlank { it.lastPublicIp },
                            lastCountry = result.country.ifBlank { it.lastCountry }
                        )
                    }
                }
                is ProxyTestResult.Failure -> {
                    val rawPart = if (result.rawServerReply.isNotBlank()) " | raw reply: ${result.rawServerReply}" else ""
                    logRepository.error("Test", "${result.reason}$rawPart")
                    message.value = result.reason
                }
            }
        }
    }

    private fun registerProfileSecrets(profile: ProxyProfile) {
        if (profile.password.isNotEmpty()) logRepository.registerSecret(profile.password)
        if (profile.usageApiKey.isNotEmpty()) logRepository.registerSecret(profile.usageApiKey)
        fetchQuotaUseCase.parseCustomHeaders(profile.usageCustomHeaders).forEach { (_, v) ->
            if (v.length >= 4) logRepository.registerSecret(v)
        }
    }

    private fun hasInternetConnection(): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    fun refreshQuota(profile: ProxyProfile) {
        if (profile.id in refreshingQuotaIds.value) return
        viewModelScope.launch {
            if (profile.usageApiKey.isNotEmpty()) logRepository.registerSecret(profile.usageApiKey)
            fetchQuotaUseCase.parseCustomHeaders(profile.usageCustomHeaders).forEach { (_, v) ->
                if (v.length >= 4) logRepository.registerSecret(v)
            }
            refreshingQuotaIds.update { it + profile.id }
            try {
                val quota = fetchQuotaUseCase.fetch(profile)
                if (quota.sourceIsApi) {
                    profileRepository.updateQuotaSnapshot(
                        id = profile.id,
                        totalBytes = quota.totalBytes,
                        usedBytesApi = quota.usedBytes,
                        remainingBytes = quota.remainingBytes,
                        expiry = quota.expiry,
                        checkedAt = System.currentTimeMillis()
                    )
                    logRepository.info("QuotaAPI", "Refreshed quota for '${profile.name}' (${profile.providerName}).")
                    message.value = "Quota updated"
                } else if (quota.apiError != null) {
                    val raw = quota.rawApiReply?.let { " | raw reply: $it" }.orEmpty()
                    logRepository.warn("QuotaAPI", "${profile.name}: ${quota.apiError}$raw")
                    message.value = quota.apiError
                } else if (profile.manualQuotaMb > 0L) {
                    message.value = "Showing manual quota counter"
                } else {
                    message.value = "No quota API configured for '${profile.name}'"
                }
            } finally {
                refreshingQuotaIds.update { it - profile.id }
            }
        }
    }

    fun startVpnIfPrepared() {
        val profile = uiState.value.selectedProfile
        if (profile == null) {
            message.value = "Add a proxy profile first"
            return
        }
        if (VpnService.prepare(context) == null) {
            XenoxVpnService.start(context, profile.id)
        } else {
            message.value = "VPN permission is required"
        }
    }

    fun stopVpn() {
        XenoxVpnService.stop(context)
    }

    fun clearMessage() {
        message.value = null
    }
}
