package com.example.domain.repository

import com.example.domain.model.AppSettings
import com.example.domain.model.InstalledAppInfo
import com.example.domain.model.LogEntry
import com.example.domain.model.LogLevel
import com.example.domain.model.PerAppMode
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface ProxyProfileRepository {
    fun observeProfiles(): Flow<List<ProxyProfile>>
    suspend fun getAllProfiles(): List<ProxyProfile>
    suspend fun getProfileById(id: Long): ProxyProfile?
    suspend fun upsertProfile(profile: ProxyProfile): Long
    suspend fun duplicateProfile(id: Long): Long?
    suspend fun addUsedBytes(id: Long, deltaBytes: Long)
    suspend fun resetUsedBytes(id: Long)
    suspend fun updateManualQuotaMb(id: Long, quotaMb: Long)
    suspend fun updateQuotaSnapshot(
        id: Long,
        totalBytes: Long?,
        usedBytesApi: Long?,
        remainingBytes: Long?,
        expiry: String?,
        checkedAt: Long
    )
    suspend fun deleteProfile(id: Long)
    suspend fun replaceAllProfiles(profiles: List<ProxyProfile>)
}

interface SettingsRepository {
    val settingsFlow: Flow<AppSettings>
    suspend fun getSettings(): AppSettings
    suspend fun setSelectedProfileId(id: Long?)
    suspend fun setPerAppConfig(mode: PerAppMode, packages: Set<String>)
    suspend fun setFloatingBubbleEnabled(enabled: Boolean)
    suspend fun setBubblePosition(x: Int, y: Int)
    suspend fun setStartOnBoot(enabled: Boolean)
    suspend fun setAutoReconnect(enabled: Boolean)
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setGlobalCustomDns(dns: String)
    suspend fun setShowSystemApps(show: Boolean)
}

interface LogRepository {
    val logs: StateFlow<List<LogEntry>>
    fun log(level: LogLevel, source: String, message: String)
    fun info(source: String, message: String) = log(LogLevel.INFO, source, message)
    fun warn(source: String, message: String) = log(LogLevel.WARN, source, message)
    fun error(source: String, message: String) = log(LogLevel.ERROR, source, message)
    fun debug(source: String, message: String) = log(LogLevel.DEBUG, source, message)
    fun clear()
    fun registerSecret(secret: String)
    fun unregisterSecrets()
    fun exportAsText(): String
}

interface InstalledAppsRepository {
    suspend fun getInstalledApps(includeSystemApps: Boolean): List<InstalledAppInfo>
}
