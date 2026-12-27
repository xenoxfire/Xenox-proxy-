package com.example.data.repository

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.example.data.local.datastore.SettingsDataStore
import com.example.data.local.db.ProxyProfileDao
import com.example.data.local.db.ProxyProfileEntity
import com.example.data.security.CredentialCipher
import com.example.domain.model.AppSettings
import com.example.domain.model.AuthMethod
import com.example.domain.model.DnsMode
import com.example.domain.model.InstalledAppInfo
import com.example.domain.model.LogEntry
import com.example.domain.model.LogLevel
import com.example.domain.model.PerAppMode
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.ThemeMode
import com.example.domain.model.UsageUnit
import com.example.domain.repository.InstalledAppsRepository
import com.example.domain.repository.LogRepository
import com.example.domain.repository.ProxyProfileRepository
import com.example.domain.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProxyProfileRepositoryImpl @Inject constructor(
    private val dao: ProxyProfileDao,
    private val cipher: CredentialCipher
) : ProxyProfileRepository {

    override fun observeProfiles(): Flow<List<ProxyProfile>> =
        dao.observeAll().map { entities -> entities.map { it.toDomain() } }

    override suspend fun getAllProfiles(): List<ProxyProfile> = withContext(Dispatchers.IO) {
        dao.getAll().map { it.toDomain() }
    }

    override suspend fun getProfileById(id: Long): ProxyProfile? = withContext(Dispatchers.IO) {
        dao.getById(id)?.toDomain()
    }

    override suspend fun upsertProfile(profile: ProxyProfile): Long = withContext(Dispatchers.IO) {
        dao.upsert(profile.toEntity())
    }

    override suspend fun duplicateProfile(id: Long): Long? = withContext(Dispatchers.IO) {
        val original = dao.getById(id) ?: return@withContext null
        val copy = original.copy(
            id = 0L,
            name = "${original.name} (Copy)",
            usedBytes = 0L,
            createdAt = System.currentTimeMillis()
        )
        dao.upsert(copy)
    }

    override suspend fun addUsedBytes(id: Long, deltaBytes: Long) = withContext(Dispatchers.IO) {
        if (deltaBytes > 0L) {
            dao.addUsedBytes(id, deltaBytes)
        }
    }

    override suspend fun resetUsedBytes(id: Long) = withContext(Dispatchers.IO) {
        dao.resetUsedBytes(id)
    }

    override suspend fun updateManualQuotaMb(id: Long, quotaMb: Long) = withContext(Dispatchers.IO) {
        dao.updateManualQuotaMb(id, quotaMb.coerceAtLeast(0L))
    }

    override suspend fun updateQuotaSnapshot(
        id: Long,
        totalBytes: Long?,
        usedBytesApi: Long?,
        remainingBytes: Long?,
        expiry: String?,
        checkedAt: Long
    ) = withContext(Dispatchers.IO) {
        dao.updateQuotaSnapshot(id, totalBytes, usedBytesApi, remainingBytes, expiry, checkedAt)
    }

    override suspend fun deleteProfile(id: Long) = withContext(Dispatchers.IO) {
        dao.deleteById(id)
    }

    override suspend fun replaceAllProfiles(profiles: List<ProxyProfile>) = withContext(Dispatchers.IO) {
        dao.replaceAll(profiles.mapIndexed { idx, p ->
            p.copy(id = 0L, createdAt = System.currentTimeMillis() + idx).toEntity()
        })
    }

    private fun ProxyProfileEntity.toDomain(): ProxyProfile = ProxyProfile(
        id = id,
        name = name,
        protocol = ProxyProtocol.entries.firstOrNull { it.name == protocol } ?: ProxyProtocol.SOCKS5,
        host = host,
        port = port,
        authMethod = AuthMethod.entries.firstOrNull { it.name == authMethod } ?: AuthMethod.NONE,
        username = username,
        password = if (encryptedPassword.isNotEmpty()) cipher.decrypt(encryptedPassword) else "",
        dnsMode = DnsMode.entries.firstOrNull { it.name == dnsMode } ?: DnsMode.PROXY,
        customDns = customDns.ifBlank { "1.1.1.1" },
        allowUdpRelay = allowUdpRelay,
        createdAt = createdAt,
        providerName = providerName.ifBlank { "Custom API" },
        usageApiUrl = usageApiUrl,
        usageApiKey = if (encryptedUsageApiKey.isNotEmpty()) cipher.decrypt(encryptedUsageApiKey) else "",
        usageApiKeyHeader = usageApiKeyHeader.ifBlank { "Authorization" },
        usageCustomHeaders = if (encryptedUsageCustomHeaders.isNotEmpty()) cipher.decrypt(encryptedUsageCustomHeaders) else "",
        usageTotalField = usageTotalField,
        usageUsedField = usageUsedField,
        usageRemainingField = usageRemainingField,
        usageExpiryField = usageExpiryField,
        usageUnit = UsageUnit.entries.firstOrNull { it.name == usageUnit } ?: UsageUnit.MB,
        manualQuotaMb = manualQuotaMb,
        usedBytes = usedBytes,
        lastTotalBytes = lastTotalBytes,
        lastUsedBytesApi = lastUsedBytesApi,
        lastRemainingBytes = lastRemainingBytes,
        lastExpiry = lastExpiry,
        lastQuotaCheckedAtMillis = lastQuotaCheckedAtMillis
    )

    private fun ProxyProfile.toEntity(): ProxyProfileEntity = ProxyProfileEntity(
        id = id,
        name = name.trim(),
        protocol = protocol.name,
        host = host.trim(),
        port = port,
        authMethod = authMethod.name,
        username = username.trim(),
        encryptedPassword = if (authMethod == AuthMethod.USER_PASS && password.isNotEmpty()) {
            cipher.encrypt(password)
        } else {
            ""
        },
        dnsMode = dnsMode.name,
        customDns = customDns.trim().ifBlank { "1.1.1.1" },
        allowUdpRelay = allowUdpRelay,
        createdAt = if (createdAt > 0L) createdAt else System.currentTimeMillis(),
        providerName = providerName.trim().ifBlank { "Custom API" },
        usageApiUrl = usageApiUrl.trim(),
        encryptedUsageApiKey = if (usageApiKey.isNotEmpty()) cipher.encrypt(usageApiKey) else "",
        usageApiKeyHeader = usageApiKeyHeader.trim().ifBlank { "Authorization" },
        encryptedUsageCustomHeaders = if (usageCustomHeaders.isNotEmpty()) cipher.encrypt(usageCustomHeaders) else "",
        usageTotalField = usageTotalField.trim(),
        usageUsedField = usageUsedField.trim(),
        usageRemainingField = usageRemainingField.trim(),
        usageExpiryField = usageExpiryField.trim(),
        usageUnit = usageUnit.name,
        manualQuotaMb = manualQuotaMb.coerceAtLeast(0L),
        usedBytes = usedBytes.coerceAtLeast(0L),
        lastTotalBytes = lastTotalBytes,
        lastUsedBytesApi = lastUsedBytesApi,
        lastRemainingBytes = lastRemainingBytes,
        lastExpiry = lastExpiry,
        lastQuotaCheckedAtMillis = lastQuotaCheckedAtMillis
    )
}

@Singleton
class SettingsRepositoryImpl @Inject constructor(
    private val dataStore: SettingsDataStore
) : SettingsRepository {
    override val settingsFlow: Flow<AppSettings> = dataStore.settingsFlow
    override suspend fun getSettings(): AppSettings = dataStore.getSettings()
    override suspend fun setSelectedProfileId(id: Long?) = dataStore.setSelectedProfileId(id)
    override suspend fun setPerAppConfig(mode: PerAppMode, packages: Set<String>) = dataStore.setPerAppConfig(mode, packages)
    override suspend fun setFloatingBubbleEnabled(enabled: Boolean) = dataStore.setFloatingBubbleEnabled(enabled)
    override suspend fun setBubblePosition(x: Int, y: Int) = dataStore.setBubblePosition(x, y)
    override suspend fun setStartOnBoot(enabled: Boolean) = dataStore.setStartOnBoot(enabled)
    override suspend fun setAutoReconnect(enabled: Boolean) = dataStore.setAutoReconnect(enabled)
    override suspend fun setThemeMode(mode: ThemeMode) = dataStore.setThemeMode(mode)
    override suspend fun setGlobalCustomDns(dns: String) = dataStore.setGlobalCustomDns(dns)
    override suspend fun setShowSystemApps(show: Boolean) = dataStore.setShowSystemApps(show)
}

@Singleton
class LogRepositoryImpl @Inject constructor() : LogRepository {
    private val maxEntries = 1500
    private val nextId = AtomicLong(1L)
    private val registeredSecrets = CopyOnWriteArraySet<String>()
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    override val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    override fun registerSecret(secret: String) {
        if (secret.length >= 2) {
            registeredSecrets.add(secret)
        }
    }

    override fun unregisterSecrets() {
        registeredSecrets.clear()
    }

    override fun log(level: LogLevel, source: String, message: String) {
        val sanitized = sanitize(message)
        val entry = LogEntry(
            id = nextId.getAndIncrement(),
            timestampMillis = System.currentTimeMillis(),
            level = level,
            source = source,
            message = sanitized
        )
        _logs.update { current ->
            if (current.size >= maxEntries) {
                current.drop(current.size - maxEntries + 1) + entry
            } else {
                current + entry
            }
        }
    }

    override fun clear() {
        _logs.value = emptyList()
    }

    override fun exportAsText(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return _logs.value.joinToString(separator = "\n") { entry ->
            "${fmt.format(Date(entry.timestampMillis))} [${entry.level.tag}] [${entry.source}] ${entry.message}"
        }
    }

    private fun sanitize(input: String): String {
        var out = input
        for (secret in registeredSecrets) {
            if (secret.isNotEmpty() && out.contains(secret)) {
                out = out.replace(secret, "••••••")
            }
        }
        out = URL_CRED_REGEX.replace(out) { m -> "${m.groupValues[1]}${m.groupValues[2]}:••••••@" }
        out = KV_PASS_REGEX.replace(out) { m -> "${m.groupValues[1]}=••••••" }
        out = BEARER_REGEX.replace(out) { "Bearer ••••••" }
        return out
    }

    private companion object {
        val URL_CRED_REGEX = Regex("(https?|socks[45]h?)://([^:/@\\s]+):([^@\\s]+)@", RegexOption.IGNORE_CASE)
        val KV_PASS_REGEX = Regex("(password|passwd|pass|api_?key|token|secret)\\s*[=:]\\s*[^\\s,;'\"]+", RegexOption.IGNORE_CASE)
        val BEARER_REGEX = Regex("Bearer\\s+[A-Za-z0-9._\\-]+", RegexOption.IGNORE_CASE)
    }
}

@Singleton
class InstalledAppsRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context
) : InstalledAppsRepository {

    override suspend fun getInstalledApps(includeSystemApps: Boolean): List<InstalledAppInfo> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val selfPackage = context.packageName
            val apps = try {
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
            } catch (_: Exception) {
                emptyList()
            }
            apps.asSequence()
                .filter { it.packageName != selfPackage }
                .filter { app ->
                    val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    if (includeSystemApps) {
                        true
                    } else {
                        !isSystem || pm.getLaunchIntentForPackage(app.packageName) != null
                    }
                }
                .map { app ->
                    val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    val label = try {
                        pm.getApplicationLabel(app).toString().ifBlank { app.packageName }
                    } catch (_: Exception) {
                        app.packageName
                    }
                    InstalledAppInfo(
                        packageName = app.packageName,
                        label = label,
                        isSystemApp = isSystem
                    )
                }
                .sortedWith(compareBy<InstalledAppInfo> { it.label.lowercase() }.thenBy { it.packageName })
                .toList()
        }
}
