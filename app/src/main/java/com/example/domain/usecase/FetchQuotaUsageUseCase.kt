package com.example.domain.usecase

import com.example.domain.model.ProxyProfile
import com.example.domain.model.QuotaUsageInfo
import com.example.domain.repository.LogRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Fetches quota data from a user-configured provider API without assuming any fixed
 * endpoint or response schema. Supports:
 * - Configurable URL (http/https)
 * - Keystore-encrypted API key + configurable header name
 * - Keystore-encrypted custom headers (multi-line `Header-Name: Value`)
 * - Configurable JSON dot-path mapping for total, used, remaining, and expiry
 * - Falls back cleanly to app-counted data vs manual quota MB
 */
class FetchQuotaUsageUseCase @Inject constructor(
    private val logs: LogRepository
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun fetch(profile: ProxyProfile): QuotaUsageInfo = withContext(Dispatchers.IO) {
        if (!profile.hasUsageApi) {
            return@withContext localQuota(profile)
        }

        // Register secrets so nothing sensitive can ever leak to logs
        if (profile.usageApiKey.isNotEmpty()) logs.registerSecret(profile.usageApiKey)
        val parsedHeaders = parseCustomHeaders(profile.usageCustomHeaders)
        parsedHeaders.forEach { (_, v) ->
            if (v.length >= 4) logs.registerSecret(v)
        }

        val url = profile.usageApiUrl.trim()
        val parsedUri = try {
            URI(url)
        } catch (_: Exception) {
            return@withContext localQuota(profile, apiError = "Invalid quota API URL.")
        }
        val scheme = parsedUri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            return@withContext localQuota(profile, apiError = "Quota API URL must use http:// or https://.")
        }

        val reqBuilder = Request.Builder().url(url).get()
            .header("Accept", "application/json")
            .header("User-Agent", "XenoxProxy/1.0")

        if (profile.usageApiKey.isNotEmpty()) {
            val headerName = profile.usageApiKeyHeader.trim().ifBlank { "Authorization" }
            val headerValue = if (headerName.equals("Authorization", ignoreCase = true) &&
                !profile.usageApiKey.startsWith("Bearer ", ignoreCase = true) &&
                !profile.usageApiKey.startsWith("Basic ", ignoreCase = true)
            ) {
                "Bearer ${profile.usageApiKey}"
            } else {
                profile.usageApiKey
            }
            reqBuilder.header(headerName, headerValue)
        }

        for ((hName, hValue) in parsedHeaders) {
            reqBuilder.header(hName, hValue)
        }

        try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val rawPreview = "HTTP ${resp.code}: ${body.take(240).replace('\n', ' ')}"
                if (!resp.isSuccessful) {
                    logs.warn("QuotaAPI", "${profile.providerName} (${profile.name}) -> $rawPreview")
                    return@withContext localQuota(
                        profile,
                        apiError = "Quota API returned HTTP ${resp.code}.",
                        rawApiReply = rawPreview
                    )
                }
                val root = json.parseToJsonElement(body)
                val multiplier = profile.usageUnit.multiplierToBytes

                val totalNum = profile.usageTotalField.takeIf { it.isNotBlank() }
                    ?.let { resolveDotPath(root, it)?.asDouble() }
                val usedNum = profile.usageUsedField.takeIf { it.isNotBlank() }
                    ?.let { resolveDotPath(root, it)?.asDouble() }
                val remainingNum = profile.usageRemainingField.takeIf { it.isNotBlank() }
                    ?.let { resolveDotPath(root, it)?.asDouble() }
                val expiryStr = profile.usageExpiryField.takeIf { it.isNotBlank() }
                    ?.let { resolveDotPath(root, it)?.asDisplayString() }

                if (totalNum == null && usedNum == null && remainingNum == null) {
                    logs.warn("QuotaAPI", "Mapped fields missing for '${profile.name}'. Reply: $rawPreview")
                    return@withContext localQuota(
                        profile,
                        apiError = "Mapped JSON fields not found. Check your provider's API docs.",
                        rawApiReply = rawPreview
                    )
                }

                val totalBytes = totalNum?.let { (it * multiplier).toLong().coerceAtLeast(0L) }
                val usedBytes = usedNum?.let { (it * multiplier).toLong().coerceAtLeast(0L) } ?: profile.usedBytes
                val remainingBytes = when {
                    remainingNum != null -> (remainingNum * multiplier).toLong().coerceAtLeast(0L)
                    totalBytes != null -> (totalBytes - usedBytes).coerceAtLeast(0L)
                    else -> null
                }

                QuotaUsageInfo(
                    sourceIsApi = true,
                    totalBytes = totalBytes,
                    usedBytes = usedBytes,
                    remainingBytes = remainingBytes,
                    expiry = expiryStr,
                    apiError = null,
                    rawApiReply = rawPreview
                )
            }
        } catch (e: Exception) {
            val safe = (e.message ?: e.javaClass.simpleName).let { raw ->
                var out = raw
                if (profile.usageApiKey.isNotEmpty()) out = out.replace(profile.usageApiKey, "••••••")
                out
            }
            logs.warn("QuotaAPI", "Failed quota API for '${profile.name}': $safe")
            localQuota(profile, apiError = safe)
        }
    }

    fun localQuota(
        profile: ProxyProfile,
        apiError: String? = null,
        rawApiReply: String? = null
    ): QuotaUsageInfo {
        val totalBytes = if (profile.manualQuotaMb > 0L) profile.manualQuotaMb * 1024L * 1024L else null
        val used = profile.usedBytes.coerceAtLeast(0L)
        val remaining = totalBytes?.let { (it - used).coerceAtLeast(0L) }
        return QuotaUsageInfo(
            sourceIsApi = false,
            totalBytes = totalBytes,
            usedBytes = used,
            remainingBytes = remaining,
            expiry = null,
            apiError = apiError,
            rawApiReply = rawApiReply
        )
    }

    internal fun parseCustomHeaders(raw: String): List<Pair<String, String>> {
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains(":") }
            .mapNotNull { line ->
                val idx = line.indexOf(':')
                val name = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) name to value else null
            }
            .toList()
    }

    internal fun resolveDotPath(root: JsonElement, dotPath: String): JsonElement? {
        val clean = dotPath.trim()
        if (clean.isEmpty()) return null
        var current: JsonElement = root
        for (segment in clean.split('.')) {
            if (current is JsonObject) {
                current = current[segment] ?: return null
            } else {
                return null
            }
        }
        return current
    }

    private fun JsonElement.asDouble(): Double? = when (this) {
        is JsonPrimitive -> this.doubleOrNull ?: this.content.replace(",", "").toDoubleOrNull()
        else -> null
    }

    private fun JsonElement.asDisplayString(): String? = when (this) {
        is JsonPrimitive -> this.content.takeIf { it.isNotBlank() && it != "null" }
        else -> null
    }
}
