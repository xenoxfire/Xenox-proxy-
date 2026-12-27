package com.example.data.local.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "proxy_profiles")
data class ProxyProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val protocol: String,
    val host: String,
    val port: Int,
    val authMethod: String,
    val username: String,
    val encryptedPassword: String,
    val dnsMode: String,
    val customDns: String,
    val allowUdpRelay: Boolean,
    val createdAt: Long,
    val usageApiUrl: String = "",
    val encryptedUsageApiKey: String = "",
    val usageApiKeyHeader: String = "Authorization",
    val usageTotalField: String = "",
    val usageUsedField: String = "",
    val usageExpiryField: String = "",
    val usageUnit: String = "MB",
    val manualQuotaMb: Long = 0L,
    val usedBytes: Long = 0L,
    // v3 columns
    val providerName: String = "Custom API",
    val encryptedUsageCustomHeaders: String = "",
    val usageRemainingField: String = "",
    val lastTotalBytes: Long? = null,
    val lastUsedBytesApi: Long? = null,
    val lastRemainingBytes: Long? = null,
    val lastExpiry: String? = null,
    val lastQuotaCheckedAtMillis: Long = 0L
)
