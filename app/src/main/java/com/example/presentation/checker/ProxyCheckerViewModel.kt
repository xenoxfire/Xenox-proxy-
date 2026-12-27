package com.example.presentation.checker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.vpn.TunnelStateHolder
import com.example.domain.model.ProxyCheckReport
import com.example.domain.model.ProxyErrorKind
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyTestResult
import com.example.domain.repository.LogRepository
import com.example.domain.repository.ProxyProfileRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.usecase.FetchQuotaUsageUseCase
import com.example.domain.usecase.TestProxyConnectionUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ProxyCheckerUiState(
    val profiles: List<ProxyProfile> = emptyList(),
    val selectedProfileId: Long? = null,
    val reports: Map<Long, ProxyCheckReport> = emptyMap(),
    val checkingIds: Set<Long> = emptySet(),
    val refreshingQuotaIds: Set<Long> = emptySet(),
    val isCheckingAll: Boolean = false,
    val message: String? = null
)

@HiltViewModel
class ProxyCheckerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileRepository: ProxyProfileRepository,
    private val settingsRepository: SettingsRepository,
    private val logRepository: LogRepository,
    private val tunnelStateHolder: TunnelStateHolder,
    private val testProxyUseCase: TestProxyConnectionUseCase,
    private val fetchQuotaUseCase: FetchQuotaUsageUseCase
) : ViewModel() {

    private val reports = MutableStateFlow<Map<Long, ProxyCheckReport>>(emptyMap())
    private val checkingIds = MutableStateFlow<Set<Long>>(emptySet())
    private val refreshingQuotaIds = MutableStateFlow<Set<Long>>(emptySet())
    private val isCheckingAll = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<ProxyCheckerUiState> = combine(
        combine(
            profileRepository.observeProfiles(),
            settingsRepository.settingsFlow,
            reports
        ) { profiles, settings, reportMap -> Triple(profiles, settings, reportMap) },
        combine(
            checkingIds,
            refreshingQuotaIds,
            isCheckingAll,
            message
        ) { activeChecks, refreshing, checkingAll, msg ->
            Quadruple(activeChecks, refreshing, checkingAll, msg)
        }
    ) { (profiles, settings, reportMap), (activeChecks, refreshing, checkingAll, msg) ->
        ProxyCheckerUiState(
            profiles = profiles,
            selectedProfileId = settings.selectedProfileId ?: profiles.firstOrNull()?.id,
            reports = reportMap,
            checkingIds = activeChecks,
            refreshingQuotaIds = refreshing,
            isCheckingAll = checkingAll,
            message = msg
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ProxyCheckerUiState()
    )

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    fun refreshSelected() {
        val state = uiState.value
        val target = state.profiles.firstOrNull { it.id == state.selectedProfileId }
            ?: state.profiles.firstOrNull()
        if (target == null) {
            message.value = "No profiles to check"
            return
        }
        checkSingleProfile(target)
    }

    fun checkSingleProfile(profile: ProxyProfile) {
        if (profile.id in checkingIds.value) return
        viewModelScope.launch {
            checkingIds.update { it + profile.id }
            try {
                val report = executeCheck(profile)
                reports.update { it + (profile.id to report) }
                if (profile.id == uiState.value.selectedProfileId && report.testResult is ProxyTestResult.Success) {
                    tunnelStateHolder.update {
                        it.copy(
                            lastPublicIp = report.testResult.publicIp,
                            lastCountry = report.testResult.country.ifBlank { it.lastCountry },
                            lastLatencyMs = report.testResult.latencyMs,
                            lastCheckAtMillis = report.checkedAtMillis
                        )
                    }
                }
            } finally {
                checkingIds.update { it - profile.id }
            }
        }
    }

    fun checkAllProfiles() {
        val list = uiState.value.profiles
        if (list.isEmpty() || isCheckingAll.value) return
        viewModelScope.launch {
            isCheckingAll.value = true
            checkingIds.update { it + list.map { p -> p.id } }
            try {
                val results = coroutineScope {
                    list.map { profile ->
                        async { executeCheck(profile) }
                    }.awaitAll()
                }
                reports.update { current ->
                    val map = current.toMutableMap()
                    results.forEach { map[it.profileId] = it }
                    map
                }
                val working = results.count { it.testResult is ProxyTestResult.Success }
                logRepository.info("Checker", "Checked ${results.size} profiles: $working working.")
            } finally {
                checkingIds.update { it - list.map { p -> p.id }.toSet() }
                isCheckingAll.value = false
            }
        }
    }

    fun updateManualQuotaMb(profile: ProxyProfile, quotaMb: Long) {
        viewModelScope.launch {
            profileRepository.updateManualQuotaMb(profile.id, quotaMb)
            val updated = profileRepository.getProfileById(profile.id) ?: return@launch
            val quota = fetchQuotaUseCase.localQuota(updated)
            reports.update { current ->
                val prev = current[profile.id]
                if (prev != null) current + (profile.id to prev.copy(quota = quota)) else current
            }
            message.value = "Quota updated to ${quotaMb} MB"
        }
    }

    fun resetUsedBytes(profile: ProxyProfile) {
        viewModelScope.launch {
            profileRepository.resetUsedBytes(profile.id)
            val updated = profileRepository.getProfileById(profile.id) ?: return@launch
            val quota = fetchQuotaUseCase.localQuota(updated)
            reports.update { current ->
                val prev = current[profile.id]
                if (prev != null) current + (profile.id to prev.copy(quota = quota)) else current
            }
            logRepository.info("Checker", "Reset app data counter for '${profile.name}'.")
            message.value = "Data counter reset"
        }
    }

    fun refreshQuotaOnly(profile: ProxyProfile) {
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
                    logRepository.info("Checker", "Refreshed quota for '${profile.name}' (${profile.providerName}).")
                    message.value = "Quota updated"
                } else if (quota.apiError != null) {
                    val raw = quota.rawApiReply?.let { " | raw reply: $it" }.orEmpty()
                    logRepository.warn("Checker", "${profile.name}: ${quota.apiError}$raw")
                    message.value = quota.apiError
                } else if (profile.manualQuotaMb > 0L) {
                    message.value = "Showing manual quota counter"
                } else {
                    message.value = "No quota API configured for '${profile.name}'"
                }
                reports.update { current ->
                    val prev = current[profile.id]
                    if (prev != null) current + (profile.id to prev.copy(quota = quota)) else current
                }
            } finally {
                refreshingQuotaIds.update { it - profile.id }
            }
        }
    }

    fun clearMessage() {
        message.value = null
    }

    private suspend fun executeCheck(profile: ProxyProfile): ProxyCheckReport = coroutineScope {
        if (profile.password.isNotEmpty()) logRepository.registerSecret(profile.password)
        if (profile.usageApiKey.isNotEmpty()) logRepository.registerSecret(profile.usageApiKey)
        fetchQuotaUseCase.parseCustomHeaders(profile.usageCustomHeaders).forEach { (_, v) ->
            if (v.length >= 4) logRepository.registerSecret(v)
        }

        val testDeferred = async {
            if (!hasInternetConnection()) {
                ProxyTestResult.Failure(
                    reason = ProxyErrorKind.NO_INTERNET.label,
                    kind = ProxyErrorKind.NO_INTERNET,
                    rawServerReply = "Device has no active internet connection."
                )
            } else {
                testProxyUseCase.test(profile, timeoutMs = 10_000, fetchGeoInfo = true)
            }
        }
        val quotaDeferred = async { fetchQuotaUseCase.fetch(profile) }
        val rawTestRes = testDeferred.await()
        val quotaRes = quotaDeferred.await()

        if (quotaRes.sourceIsApi) {
            profileRepository.updateQuotaSnapshot(
                id = profile.id,
                totalBytes = quotaRes.totalBytes,
                usedBytesApi = quotaRes.usedBytes,
                remainingBytes = quotaRes.remainingBytes,
                expiry = quotaRes.expiry,
                checkedAt = System.currentTimeMillis()
            )
        } else if (quotaRes.apiError != null) {
            val raw = quotaRes.rawApiReply?.let { " | raw reply: $it" }.orEmpty()
            logRepository.warn("Checker", "${profile.name} quota API: ${quotaRes.apiError}$raw")
        }

        // Disambiguate auth failure against the fetched quota without duplicate API calls
        val testRes = when (rawTestRes) {
            is ProxyTestResult.Failure -> {
                val isAuth = rawTestRes.kind == ProxyErrorKind.AUTH_OR_NO_DATA ||
                    rawTestRes.kind == ProxyErrorKind.AUTH_FAILED
                if (isAuth) {
                    val remaining = quotaRes.remainingBytes
                    val resolvedKind = when {
                        !quotaRes.sourceIsApi || remaining == null -> ProxyErrorKind.AUTH_OR_NO_DATA
                        remaining <= 0L -> ProxyErrorKind.NO_DATA
                        else -> ProxyErrorKind.AUTH_FAILED
                    }
                    rawTestRes.copy(
                        reason = resolvedKind.messageFor(profile.protocol),
                        kind = resolvedKind
                    )
                } else {
                    rawTestRes.copy(reason = rawTestRes.kind.messageFor(profile.protocol))
                }
            }
            is ProxyTestResult.Success -> rawTestRes.copy(
                remainingBytes = quotaRes.remainingBytes,
                quotaSourceIsApi = quotaRes.sourceIsApi
            )
        }

        when (testRes) {
            is ProxyTestResult.Success -> {
                val loc = listOf(testRes.city, testRes.country).filter { it.isNotBlank() }.joinToString(", ")
                val locPart = if (loc.isNotBlank()) " • $loc" else ""
                val ipPart = if (testRes.publicIp.isNotBlank()) " • ${testRes.publicIp}" else ""
                logRepository.info("Checker", "${profile.name}: Proxy is working (${testRes.latencyMs} ms$ipPart$locPart)")
            }
            is ProxyTestResult.Failure -> {
                val rawPart = if (testRes.rawServerReply.isNotBlank()) " | raw reply: ${testRes.rawServerReply}" else ""
                logRepository.error("Checker", "${profile.name}: ${testRes.reason}$rawPart")
            }
        }
        quotaRes.usagePercent?.let { pct ->
            if (pct >= 95f) {
                logRepository.warn("Checker", "${profile.name}: Critical data usage (${pct.toInt()}%)")
            } else if (pct >= 80f) {
                logRepository.warn("Checker", "${profile.name}: Data usage warning (${pct.toInt()}%)")
            }
        }

        ProxyCheckReport(
            profileId = profile.id,
            profileName = profile.name,
            protocol = profile.protocol,
            endpointLabel = profile.endpointLabel,
            checkedAtMillis = System.currentTimeMillis(),
            testResult = testRes,
            quota = quotaRes
        )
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
}
