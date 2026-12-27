package com.example.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ProxyProtocol(val displayName: String, val defaultPort: Int, val scheme: String, val supportsUdpNatively: Boolean) {
    SOCKS5("SOCKS5", 1080, "socks5", true),
    SOCKS4("SOCKS4", 1080, "socks4", false),
    HTTP("HTTP", 8080, "http", false),
    HTTPS("HTTPS", 443, "https", false)
}

@Serializable
enum class AuthMethod(val displayName: String) {
    NONE("None"),
    USER_PASS("Username & Password")
}

@Serializable
enum class DnsMode(val displayName: String, val description: String) {
    PROXY("Through Proxy", "Routes DNS queries through the proxy to prevent DNS leaks"),
    SYSTEM("System DNS", "Uses device default DNS resolver"),
    CUSTOM("Custom DNS", "Uses a custom DNS server address")
}

@Serializable
enum class PerAppMode(val displayName: String, val description: String) {
    ALL("All apps", "Route every installed app through the proxy"),
    ONLY_SELECTED("Only selected apps", "Only checked apps use the proxy; others connect directly"),
    ALL_EXCEPT_SELECTED("All except selected", "Checked apps bypass the proxy and connect directly")
}

@Serializable
enum class ThemeMode(val displayName: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

@Serializable
enum class UsageUnit(val displayName: String, val multiplierToBytes: Double) {
    BYTES("Bytes", 1.0),
    KB("KB", 1024.0),
    MB("MB", 1024.0 * 1024.0),
    GB("GB", 1024.0 * 1024.0 * 1024.0)
}

enum class LogLevel(val tag: String) {
    INFO("INFO"),
    WARN("WARN"),
    ERROR("ERROR"),
    DEBUG("DEBUG")
}

enum class TunnelStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting…"),
    CONNECTED("ON"),
    ERROR("ERROR")
}

enum class ProxyErrorKind(val label: String) {
    NO_DATA("No internet package available"),
    AUTH_FAILED("Invalid username or password"),
    AUTH_OR_NO_DATA("Authentication failed: wrong username/password, or your data is finished"),
    UNREACHABLE("Server or port not reachable"),
    TIMEOUT("Connection timed out"),
    NO_INTERNET("No internet connection"),
    NOT_RESPONDING("Proxy not responding"),
    VPN_DENIED("VPN permission denied"),
    NO_PROFILE("No proxy profile selected"),
    TUNNEL_CRASH("Proxy not responding"),
    UNKNOWN("Proxy not responding");

    fun messageFor(protocol: ProxyProtocol): String {
        if (this == AUTH_OR_NO_DATA) {
            val protoName = when (protocol) {
                ProxyProtocol.HTTP, ProxyProtocol.HTTPS -> "HTTP"
                ProxyProtocol.SOCKS4 -> "SOCKS4"
                ProxyProtocol.SOCKS5 -> "SOCKS5"
            }
            return "$protoName authentication failed: wrong username/password, or your data is finished"
        }
        return label
    }
}

val KnownProxyProviders = listOf(
    "Custom API",
    "Webshare",
    "IPRoyal",
    "Bright Data",
    "Oxylabs",
    "Smartproxy / Decodo",
    "SOAX",
    "Other"
)

data class ProxyProfile(
    val id: Long = 0L,
    val name: String,
    val protocol: ProxyProtocol,
    val host: String,
    val port: Int,
    val authMethod: AuthMethod = AuthMethod.NONE,
    val username: String = "",
    val password: String = "",
    val dnsMode: DnsMode = DnsMode.PROXY,
    val customDns: String = "1.1.1.1",
    val allowUdpRelay: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    // Configurable Provider Quota API & Data Tracking (no hardcoded endpoints or formats)
    val providerName: String = "Custom API",
    val usageApiUrl: String = "",
    val usageApiKey: String = "",
    val usageApiKeyHeader: String = "Authorization",
    val usageCustomHeaders: String = "",
    val usageTotalField: String = "",
    val usageUsedField: String = "",
    val usageRemainingField: String = "",
    val usageExpiryField: String = "",
    val usageUnit: UsageUnit = UsageUnit.MB,
    val manualQuotaMb: Long = 0L,
    val usedBytes: Long = 0L,
    // Cached last quota API snapshot
    val lastTotalBytes: Long? = null,
    val lastUsedBytesApi: Long? = null,
    val lastRemainingBytes: Long? = null,
    val lastExpiry: String? = null,
    val lastQuotaCheckedAtMillis: Long = 0L
) {
    val endpointLabel: String get() = "$host:$port"
    val hasUsageApi: Boolean get() = usageApiUrl.isNotBlank()

    /** Best-known remaining bytes (from last API snapshot or manual quota minus app-counted bytes). */
    val effectiveRemainingBytes: Long?
        get() = when {
            lastRemainingBytes != null && hasUsageApi -> lastRemainingBytes
            manualQuotaMb > 0L -> (manualQuotaMb * 1024L * 1024L - usedBytes).coerceAtLeast(0L)
            else -> null
        }

    /** Redacted label safe for logging — never includes password or API key. */
    fun safeLogLabel(): String {
        val authPart = if (authMethod == AuthMethod.USER_PASS && username.isNotBlank()) "$username@***" else "no-auth"
        return "${protocol.name} $host:$port ($authPart, DNS=${dnsMode.name})"
    }
}

data class AppSettings(
    val selectedProfileId: Long? = null,
    val perAppMode: PerAppMode = PerAppMode.ALL,
    val selectedPackages: Set<String> = emptySet(),
    val floatingBubbleEnabled: Boolean = false,
    val bubbleX: Int = -1,
    val bubbleY: Int = -1,
    val startOnBoot: Boolean = false,
    val autoReconnect: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val globalCustomDns: String = "1.1.1.1",
    val showSystemApps: Boolean = false
)

data class LogEntry(
    val id: Long,
    val timestampMillis: Long,
    val level: LogLevel,
    val source: String,
    val message: String
)

data class TunnelSnapshot(
    val status: TunnelStatus = TunnelStatus.DISCONNECTED,
    val activeProfileId: Long? = null,
    val activeProfileName: String? = null,
    val connectedAtMillis: Long? = null,
    val txBytes: Long = 0L,
    val rxBytes: Long = 0L,
    val errorKind: ProxyErrorKind? = null,
    val errorMessage: String? = null,
    val killSwitchActive: Boolean = false,
    val nativeEngineAvailable: Boolean = true,
    val nativeEngineNote: String? = null,
    val lastPublicIp: String? = null,
    val lastCountry: String? = null,
    val lastLatencyMs: Long? = null,
    val lastCheckAtMillis: Long? = null
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean
)

sealed interface ProxyTestResult {
    data class Success(
        val latencyMs: Long,
        val publicIp: String,
        val country: String = "",
        val city: String = "",
        val isp: String = "",
        val probeUrl: String = "",
        val remainingBytes: Long? = null,
        val quotaSourceIsApi: Boolean = false,
        val connectMs: Long = 0L,
        val firstResponseMs: Long = 0L
    ) : ProxyTestResult

    data class Failure(
        val reason: String,
        val kind: ProxyErrorKind = ProxyErrorKind.UNKNOWN,
        val rawServerReply: String = ""
    ) : ProxyTestResult
}

data class QuotaUsageInfo(
    val sourceIsApi: Boolean,
    val totalBytes: Long?,
    val usedBytes: Long,
    val remainingBytes: Long?,
    val expiry: String? = null,
    val apiError: String? = null,
    val rawApiReply: String? = null
) {
    val usagePercent: Float?
        get() = if (totalBytes != null && totalBytes > 0L) {
            (usedBytes.toDouble() / totalBytes.toDouble() * 100.0).toFloat().coerceAtLeast(0f)
        } else if (totalBytes != null && totalBytes == 0L && remainingBytes == 0L) {
            100f
        } else null

    val isWarning80: Boolean get() = (usagePercent ?: 0f) >= 80f && (usagePercent ?: 0f) < 95f
    val isCritical95: Boolean get() = (usagePercent ?: 0f) >= 95f
}

data class ProxyCheckReport(
    val profileId: Long,
    val profileName: String,
    val protocol: ProxyProtocol,
    val endpointLabel: String,
    val checkedAtMillis: Long,
    val testResult: ProxyTestResult,
    val quota: QuotaUsageInfo? = null
)

@Serializable
data class BackupProfileDto(
    val name: String,
    val protocol: ProxyProtocol,
    val host: String,
    val port: Int,
    val authMethod: AuthMethod,
    val username: String,
    val password: String = "",
    val dnsMode: DnsMode,
    val customDns: String = "1.1.1.1",
    val allowUdpRelay: Boolean = false,
    val providerName: String = "Custom API",
    val usageApiUrl: String = "",
    val usageApiKey: String = "",
    val usageApiKeyHeader: String = "Authorization",
    val usageCustomHeaders: String = "",
    val usageTotalField: String = "",
    val usageUsedField: String = "",
    val usageRemainingField: String = "",
    val usageExpiryField: String = "",
    val usageUnit: UsageUnit = UsageUnit.MB,
    val manualQuotaMb: Long = 0L,
    val usedBytes: Long = 0L
)

@Serializable
data class BackupPayload(
    val version: Int = 3,
    val exportedAtMillis: Long,
    val encrypted: Boolean = false,
    val saltBase64: String? = null,
    val ciphertextBase64: String? = null,
    val profiles: List<BackupProfileDto> = emptyList()
)
