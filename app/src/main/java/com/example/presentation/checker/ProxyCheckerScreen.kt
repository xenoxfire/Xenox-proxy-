package com.example.presentation.checker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.ProxyCheckReport
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyTestResult
import com.example.domain.model.QuotaUsageInfo
import com.example.presentation.components.EmptyStateCard
import com.example.presentation.components.ProtocolBadge
import com.example.presentation.components.formatBytes
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusConnecting
import com.example.ui.theme.StatusError
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProxyCheckerScreen(
    viewModel: ProxyCheckerViewModel,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var editingQuotaProfile by remember { mutableStateOf<ProxyProfile?>(null) }

    LaunchedEffect(uiState.message) {
        uiState.message?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("checker_back")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Column {
                        Text(text = "Proxy Checker", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "Latency • Public IP • Country • Data Quota",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "actions_bar") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = viewModel::refreshSelected,
                            enabled = uiState.profiles.isNotEmpty() && !uiState.isCheckingAll,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("checker_refresh_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Refresh Active")
                        }
                        FilledTonalButton(
                            onClick = viewModel::checkAllProfiles,
                            enabled = uiState.profiles.isNotEmpty() && !uiState.isCheckingAll,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("checker_check_all_button")
                        ) {
                            if (uiState.isCheckingAll) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Rounded.Speed, null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Check All")
                        }
                    }
                }

                if (uiState.profiles.isEmpty()) {
                    item {
                        EmptyStateCard(
                            icon = Icons.Rounded.Public,
                            title = "No profiles to check",
                            subtitle = "Add a proxy profile first, then return here to test latency, exit IP, country, and data quota."
                        )
                    }
                } else {
                    items(
                        items = uiState.profiles,
                        key = { it.id },
                        contentType = { "checker_card" }
                    ) { profile ->
                        CheckerProfileCard(
                            profile = profile,
                            isSelected = profile.id == uiState.selectedProfileId,
                            isChecking = profile.id in uiState.checkingIds,
                            isRefreshingQuota = profile.id in uiState.refreshingQuotaIds,
                            report = uiState.reports[profile.id],
                            onCheck = { viewModel.checkSingleProfile(profile) },
                            onRefreshQuota = { viewModel.refreshQuotaOnly(profile) },
                            onEditQuota = { editingQuotaProfile = profile },
                            onResetUsage = { viewModel.resetUsedBytes(profile) }
                        )
                    }
                }
            }
        }
    }

    editingQuotaProfile?.let { target ->
        var input by remember(target.id) {
            mutableStateOf(if (target.manualQuotaMb > 0L) target.manualQuotaMb.toString() else "")
        }
        AlertDialog(
            onDismissRequest = { editingQuotaProfile = null },
            title = { Text("Manual Data Quota") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Set total data allowance (MB) for '${target.name}'. Xenox Proxy counts data used through the tunnel and warns at 80% and 95%.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = input,
                        onValueChange = { if (it.all(Char::isDigit)) input = it },
                        label = { Text("Total quota (MB)") },
                        placeholder = { Text("e.g. 5120 for 5 GB") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val mb = input.toLongOrNull() ?: 0L
                    viewModel.updateManualQuotaMb(target, mb)
                    editingQuotaProfile = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingQuotaProfile = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun CheckerProfileCard(
    profile: ProxyProfile,
    isSelected: Boolean,
    isChecking: Boolean,
    isRefreshingQuota: Boolean,
    report: ProxyCheckReport?,
    onCheck: () -> Unit,
    onRefreshQuota: () -> Unit,
    onEditQuota: () -> Unit,
    onResetUsage: () -> Unit
) {
    val result = report?.testResult
    val quota: QuotaUsageInfo = report?.quota ?: if (profile.hasUsageApi && profile.lastQuotaCheckedAtMillis > 0L) {
        QuotaUsageInfo(
            sourceIsApi = true,
            totalBytes = profile.lastTotalBytes,
            usedBytes = profile.lastUsedBytesApi ?: profile.usedBytes,
            remainingBytes = profile.lastRemainingBytes,
            expiry = profile.lastExpiry
        )
    } else {
        QuotaUsageInfo(
            sourceIsApi = false,
            totalBytes = if (profile.manualQuotaMb > 0L) profile.manualQuotaMb * 1024L * 1024L else null,
            usedBytes = profile.usedBytes,
            remainingBytes = if (profile.manualQuotaMb > 0L) {
                (profile.manualQuotaMb * 1024L * 1024L - profile.usedBytes).coerceAtLeast(0L)
            } else null
        )
    }

    val borderColor = when {
        result is ProxyTestResult.Failure -> StatusError.copy(alpha = 0.55f)
        result is ProxyTestResult.Success -> StatusConnected.copy(alpha = 0.55f)
        isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (result != null || isSelected) 1.5.dp else 1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        ProtocolBadge(profile.protocol)
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = buildString {
                            append(profile.endpointLabel)
                            if (profile.providerName.isNotBlank() && (profile.hasUsageApi || profile.providerName != "Custom API")) {
                                append("  •  ")
                                append(profile.providerName)
                            }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = onCheck,
                    enabled = !isChecking,
                    modifier = Modifier.height(48.dp)
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Check")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Connectivity result strip
            when (result) {
                is ProxyTestResult.Success -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = StatusConnected.copy(alpha = 0.12f)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.CheckCircle, null, tint = StatusConnected, modifier = Modifier.size(18.dp))
                                Text(
                                    text = "Proxy is working • ${result.latencyMs} ms",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = StatusConnected
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("PUBLIC IP", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(result.publicIp.ifBlank { "Unknown" }, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("COUNTRY", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(result.country.ifBlank { "Unknown" }, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            if (result.city.isNotBlank() || result.isp.isNotBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("CITY", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(result.city.ifBlank { "Unknown" }, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("ISP", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            result.isp.ifBlank { "Unknown" },
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                is ProxyTestResult.Failure -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = StatusError.copy(alpha = 0.12f)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.ErrorOutline, null, tint = StatusError, modifier = Modifier.size(18.dp))
                            Column {
                                Text(
                                    text = result.reason,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = StatusError
                                )
                                Text(
                                    text = "Check Logging for raw server reply.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                null -> {
                    Text(
                        text = if (isChecking) "Testing connection & fetching IP/country…" else "Not checked yet. Tap Check to test latency, IP, and country.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(vertical = 12.dp)
            )

            // Data Usage & Quota section
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.DataUsage, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Text(
                        text = if (quota.sourceIsApi) {
                            "DATA (${profile.providerName.uppercase(Locale.US)})"
                        } else {
                            "DATA (APP COUNTER)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRefreshQuota,
                        enabled = !isRefreshingQuota,
                        modifier = Modifier.testTag("checker_refresh_quota_${profile.id}")
                    ) {
                        if (isRefreshingQuota) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, "Refresh quota", modifier = Modifier.size(18.dp))
                        }
                    }
                    if (!profile.hasUsageApi) {
                        IconButton(onClick = onEditQuota) {
                            Icon(Icons.Rounded.Edit, "Edit manual quota", modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onResetUsage) {
                            Icon(Icons.Rounded.RestartAlt, "Reset data counter", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            if (!profile.hasUsageApi && profile.manualQuotaMb <= 0L) {
                Text(
                    text = "Configure your provider's quota API in Edit Profile (or share the API docs so exact fields can be mapped).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }

            quota.apiError?.let { err ->
                Text(
                    text = "Quota API: $err",
                    style = MaterialTheme.typography.bodySmall,
                    color = StatusConnecting,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuotaStatBox(
                    label = "USED",
                    value = formatBytes(quota.usedBytes),
                    modifier = Modifier.weight(1f)
                )
                QuotaStatBox(
                    label = "TOTAL",
                    value = quota.totalBytes?.let { formatBytes(it) } ?: "Not set",
                    modifier = Modifier.weight(1f)
                )
                QuotaStatBox(
                    label = "REMAINING",
                    value = quota.remainingBytes?.let { formatBytes(it) } ?: "—",
                    modifier = Modifier.weight(1f)
                )
            }

            quota.usagePercent?.let { pct ->
                Spacer(modifier = Modifier.height(10.dp))
                val barColor = when {
                    quota.isCritical95 -> StatusError
                    quota.isWarning80 -> StatusConnecting
                    else -> StatusConnected
                }
                LinearProgressIndicator(
                    progress = { (pct / 100f).coerceIn(0f, 1f) },
                    color = barColor,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(50))
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${String.format(Locale.US, "%.1f", pct)}% used",
                        style = MaterialTheme.typography.labelSmall,
                        color = barColor,
                        fontWeight = FontWeight.SemiBold
                    )
                    quota.expiry?.let { exp ->
                        Text(
                            text = "Expires: $exp",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (quota.isCritical95 || quota.isWarning80) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = barColor.copy(alpha = 0.14f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.WarningAmber, null, tint = barColor, modifier = Modifier.size(16.dp))
                            Text(
                                text = if (quota.isCritical95) {
                                    "Critical: Over 95% of your data quota used!"
                                } else {
                                    "Warning: Over 80% of your data quota used."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = barColor,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            } ?: run {
                quota.expiry?.let { exp ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Expires: $exp",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun QuotaStatBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
