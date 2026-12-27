package com.example.presentation.settings

import android.content.Context
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.overlay.FloatingBubbleService
import com.example.data.security.BackupPassphraseCipher
import com.example.data.vpn.TunnelStateHolder
import com.example.data.vpn.XenoxVpnService
import com.example.domain.model.AppSettings
import com.example.domain.model.BackupPayload
import com.example.domain.model.BackupProfileDto
import com.example.domain.model.InstalledAppInfo
import com.example.domain.model.PerAppMode
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ThemeMode
import com.example.domain.model.TunnelStatus
import com.example.domain.repository.InstalledAppsRepository
import com.example.domain.repository.LogRepository
import com.example.domain.repository.ProxyProfileRepository
import com.example.domain.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val loadingApps: Boolean = false,
    val profileCount: Int = 0,
    val message: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val profileRepository: ProxyProfileRepository,
    private val installedAppsRepository: InstalledAppsRepository,
    private val logRepository: LogRepository,
    private val tunnelStateHolder: TunnelStateHolder
) : ViewModel() {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    private val installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val loadingApps = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settingsFlow,
        profileRepository.observeProfiles(),
        installedApps,
        loadingApps,
        message
    ) { settings, profiles, apps, isLoading, msg ->
        SettingsUiState(
            settings = settings,
            installedApps = apps,
            loadingApps = isLoading,
            profileCount = profiles.size,
            message = msg
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SettingsUiState()
    )

    fun setPerAppMode(mode: PerAppMode) {
        viewModelScope.launch {
            val current = settingsRepository.getSettings()
            if (current.perAppMode == mode) return@launch
            settingsRepository.setPerAppConfig(mode, current.selectedPackages)
            logRepository.info("PerApp", "Mode changed to ${mode.displayName}.")
            restartTunnelIfRunning("Per-app routing mode changed")
        }
    }

    private var lastLoadedIncludeSystem: Boolean? = null

    fun loadInstalledApps(includeSystemApps: Boolean, forceRefresh: Boolean = false) {
        if (!forceRefresh && lastLoadedIncludeSystem == includeSystemApps && installedApps.value.isNotEmpty()) {
            return
        }
        viewModelScope.launch {
            loadingApps.value = true
            installedApps.value = installedAppsRepository.getInstalledApps(includeSystemApps)
            lastLoadedIncludeSystem = includeSystemApps
            loadingApps.value = false
        }
    }

    fun setShowSystemApps(show: Boolean) {
        viewModelScope.launch {
            settingsRepository.setShowSystemApps(show)
            loadInstalledApps(show, forceRefresh = true)
        }
    }

    fun saveSelectedPackages(packages: Set<String>) {
        viewModelScope.launch {
            val current = settingsRepository.getSettings()
            settingsRepository.setPerAppConfig(current.perAppMode, packages)
            logRepository.info("PerApp", "Updated selected app list (${packages.size} app(s)).")
            restartTunnelIfRunning("App selection changed")
            message.value = "Updated per-app routing (${packages.size} apps)"
        }
    }

    fun setFloatingBubbleEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled && !Settings.canDrawOverlays(context)) {
                message.value = "Grant Display over other apps permission first"
                return@launch
            }
            settingsRepository.setFloatingBubbleEnabled(enabled)
            if (enabled) {
                FloatingBubbleService.show(context)
                message.value = "Floating bubble enabled"
            } else {
                FloatingBubbleService.hide(context)
                message.value = "Floating bubble hidden"
            }
        }
    }

    fun resetBubblePosition() {
        viewModelScope.launch {
            settingsRepository.setBubblePosition(-1, -1)
            val current = settingsRepository.getSettings()
            if (current.floatingBubbleEnabled && Settings.canDrawOverlays(context)) {
                FloatingBubbleService.hide(context)
                FloatingBubbleService.show(context)
            }
            message.value = "Floating bubble position reset"
        }
    }

    fun setStartOnBoot(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setStartOnBoot(enabled)
            logRepository.info("Settings", "Start on boot set to $enabled.")
        }
    }

    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAutoReconnect(enabled)
            logRepository.info("Settings", "Auto reconnect set to $enabled.")
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settingsRepository.setThemeMode(mode)
        }
    }

    fun setGlobalCustomDns(dns: String) {
        viewModelScope.launch {
            settingsRepository.setGlobalCustomDns(dns)
            message.value = "Default custom DNS updated"
        }
    }

    suspend fun buildBackupJson(includePasswordsWithPassphrase: String?): String =
        withContext(Dispatchers.IO) {
            val profiles = profileRepository.getAllProfiles()
            val includeSecrets = !includePasswordsWithPassphrase.isNullOrEmpty()
            val dtos = profiles.map { p ->
                BackupProfileDto(
                    name = p.name,
                    protocol = p.protocol,
                    host = p.host,
                    port = p.port,
                    authMethod = p.authMethod,
                    username = p.username,
                    password = if (includeSecrets) p.password else "",
                    dnsMode = p.dnsMode,
                    customDns = p.customDns,
                    allowUdpRelay = p.allowUdpRelay,
                    providerName = p.providerName,
                    usageApiUrl = p.usageApiUrl,
                    usageApiKey = if (includeSecrets) p.usageApiKey else "",
                    usageApiKeyHeader = p.usageApiKeyHeader,
                    usageCustomHeaders = if (includeSecrets) p.usageCustomHeaders else "",
                    usageTotalField = p.usageTotalField,
                    usageUsedField = p.usageUsedField,
                    usageRemainingField = p.usageRemainingField,
                    usageExpiryField = p.usageExpiryField,
                    usageUnit = p.usageUnit,
                    manualQuotaMb = p.manualQuotaMb,
                    usedBytes = p.usedBytes
                )
            }
            if (includeSecrets) {
                val rawList = json.encodeToString(dtos)
                val (salt, cipher) = BackupPassphraseCipher.encrypt(rawList, includePasswordsWithPassphrase!!)
                json.encodeToString(
                    BackupPayload(
                        exportedAtMillis = System.currentTimeMillis(),
                        encrypted = true,
                        saltBase64 = salt,
                        ciphertextBase64 = cipher,
                        profiles = emptyList()
                    )
                )
            } else {
                json.encodeToString(
                    BackupPayload(
                        exportedAtMillis = System.currentTimeMillis(),
                        encrypted = false,
                        profiles = dtos
                    )
                )
            }
        }

    fun restoreFromBackupJson(rawJson: String, passphrase: String?, replaceExisting: Boolean) {
        viewModelScope.launch {
            try {
                val payload = json.decodeFromString<BackupPayload>(rawJson)
                val dtos: List<BackupProfileDto> = if (payload.encrypted) {
                    if (passphrase.isNullOrEmpty()) {
                        message.value = "This backup is encrypted. Enter the backup passphrase."
                        return@launch
                    }
                    val salt = payload.saltBase64 ?: error("Missing salt in encrypted backup.")
                    val ct = payload.ciphertextBase64 ?: error("Missing ciphertext in encrypted backup.")
                    val decrypted = BackupPassphraseCipher.decrypt(salt, ct, passphrase)
                    json.decodeFromString(decrypted)
                } else {
                    payload.profiles
                }

                val restored = dtos.map { dto ->
                    ProxyProfile(
                        name = dto.name,
                        protocol = dto.protocol,
                        host = dto.host,
                        port = dto.port,
                        authMethod = dto.authMethod,
                        username = dto.username,
                        password = dto.password,
                        dnsMode = dto.dnsMode,
                        customDns = dto.customDns,
                        allowUdpRelay = dto.allowUdpRelay,
                        providerName = dto.providerName,
                        usageApiUrl = dto.usageApiUrl,
                        usageApiKey = dto.usageApiKey,
                        usageApiKeyHeader = dto.usageApiKeyHeader,
                        usageCustomHeaders = dto.usageCustomHeaders,
                        usageTotalField = dto.usageTotalField,
                        usageUsedField = dto.usageUsedField,
                        usageRemainingField = dto.usageRemainingField,
                        usageExpiryField = dto.usageExpiryField,
                        usageUnit = dto.usageUnit,
                        manualQuotaMb = dto.manualQuotaMb,
                        usedBytes = dto.usedBytes
                    )
                }

                if (replaceExisting) {
                    profileRepository.replaceAllProfiles(restored)
                } else {
                    restored.forEach { profileRepository.upsertProfile(it) }
                }
                val firstId = profileRepository.getAllProfiles().firstOrNull()?.id
                if (firstId != null) {
                    settingsRepository.setSelectedProfileId(firstId)
                }
                logRepository.info("Backup", "Restored ${restored.size} profile(s).")
                message.value = "Restored ${restored.size} profiles"
            } catch (e: Exception) {
                logRepository.error("Backup", "Restore failed: ${e.message}")
                message.value = "Restore failed: ${e.message ?: "invalid backup"}"
            }
        }
    }

    fun clearMessage() {
        message.value = null
    }

    private fun restartTunnelIfRunning(reason: String) {
        val status = tunnelStateHolder.state.value.status
        if (status == TunnelStatus.CONNECTED || status == TunnelStatus.CONNECTING) {
            logRepository.info("PerApp", "Restarting tunnel automatically: $reason.")
            XenoxVpnService.restart(context)
        }
    }
}
