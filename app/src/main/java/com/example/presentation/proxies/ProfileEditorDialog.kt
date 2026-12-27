package com.example.presentation.proxies

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.domain.model.AuthMethod
import com.example.domain.model.DnsMode
import com.example.domain.model.KnownProxyProviders
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.ProxyTestResult
import com.example.domain.model.UsageUnit
import com.example.presentation.components.formatBytes
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusError

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileEditorDialog(
    initialProfile: ProxyProfile?,
    defaultCustomDns: String,
    verifyState: DraftVerifyState,
    onVerify: (ProxyProfile) -> Unit,
    onClearVerify: () -> Unit,
    onSave: (ProxyProfile) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initialProfile?.name.orEmpty()) }
    var protocol by remember { mutableStateOf(initialProfile?.protocol ?: ProxyProtocol.SOCKS5) }
    var host by remember { mutableStateOf(initialProfile?.host.orEmpty()) }
    var portText by remember { mutableStateOf(initialProfile?.port?.toString() ?: protocol.defaultPort.toString()) }
    var authMethod by remember { mutableStateOf(initialProfile?.authMethod ?: AuthMethod.NONE) }
    var username by remember { mutableStateOf(initialProfile?.username.orEmpty()) }
    var password by remember { mutableStateOf(initialProfile?.password.orEmpty()) }
    var showPassword by remember { mutableStateOf(false) }
    var dnsMode by remember { mutableStateOf(initialProfile?.dnsMode ?: DnsMode.PROXY) }
    var customDns by remember { mutableStateOf(initialProfile?.customDns ?: defaultCustomDns) }
    var allowUdp by remember { mutableStateOf(initialProfile?.allowUdpRelay ?: false) }

    // Provider Usage API & Data Quota (no invented endpoints or field defaults)
    var showQuotaSection by remember {
        mutableStateOf(
            initialProfile?.usageApiUrl?.isNotBlank() == true || (initialProfile?.manualQuotaMb ?: 0L) > 0L
        )
    }
    var providerName by remember { mutableStateOf(initialProfile?.providerName?.ifBlank { "Custom API" } ?: "Custom API") }
    var usageApiUrl by remember { mutableStateOf(initialProfile?.usageApiUrl.orEmpty()) }
    var usageApiKey by remember { mutableStateOf(initialProfile?.usageApiKey.orEmpty()) }
    var showApiKey by remember { mutableStateOf(false) }
    var usageApiKeyHeader by remember { mutableStateOf(initialProfile?.usageApiKeyHeader?.ifBlank { "Authorization" } ?: "Authorization") }
    var usageCustomHeaders by remember { mutableStateOf(initialProfile?.usageCustomHeaders.orEmpty()) }
    var showCustomHeaders by remember { mutableStateOf(false) }
    var usageTotalField by remember { mutableStateOf(initialProfile?.usageTotalField.orEmpty()) }
    var usageUsedField by remember { mutableStateOf(initialProfile?.usageUsedField.orEmpty()) }
    var usageRemainingField by remember { mutableStateOf(initialProfile?.usageRemainingField.orEmpty()) }
    var usageExpiryField by remember { mutableStateOf(initialProfile?.usageExpiryField.orEmpty()) }
    var usageUnit by remember { mutableStateOf(initialProfile?.usageUnit ?: UsageUnit.MB) }
    var manualQuotaMbText by remember {
        mutableStateOf(if ((initialProfile?.manualQuotaMb ?: 0L) > 0L) initialProfile!!.manualQuotaMb.toString() else "")
    }

    var validationError by remember { mutableStateOf<String?>(null) }

    fun markFieldChanged() {
        validationError = null
        if (verifyState !is DraftVerifyState.Idle) {
            onClearVerify()
        }
    }

    fun buildValidatedProfile(): ProxyProfile? {
        val rawHost = host.trim()
        val cleanHost = if (rawHost.startsWith("[") && rawHost.endsWith("]") && rawHost.length > 2) {
            rawHost.substring(1, rawHost.length - 1)
        } else {
            rawHost
        }
        val port = portText.toIntOrNull()
        val userBytesLen = username.trim().toByteArray(Charsets.UTF_8).size
        val passBytesLen = password.toByteArray(Charsets.UTF_8).size
        return when {
            cleanHost.isEmpty() || cleanHost.contains(" ") -> {
                validationError = "Enter a valid server hostname or IP."
                null
            }
            port == null || port !in 1..65535 -> {
                validationError = "Port must be between 1 and 65535."
                null
            }
            authMethod == AuthMethod.USER_PASS && username.isBlank() -> {
                validationError = "Enter a username or select None for authentication."
                null
            }
            protocol == ProxyProtocol.SOCKS5 && authMethod == AuthMethod.USER_PASS &&
                (userBytesLen > 255 || passBytesLen > 255) -> {
                validationError = "SOCKS5 username and password must each be 255 bytes or fewer."
                null
            }
            usageApiUrl.isNotBlank() &&
                !usageApiUrl.trim().startsWith("https://", true) &&
                !usageApiUrl.trim().startsWith("http://", true) -> {
                validationError = "Usage API URL must start with https:// or http://."
                null
            }
            else -> {
                val finalName = name.trim().ifBlank { "${protocol.displayName} $cleanHost:$port" }
                ProxyProfile(
                    id = initialProfile?.id ?: 0L,
                    name = finalName,
                    protocol = protocol,
                    host = cleanHost,
                    port = port,
                    authMethod = authMethod,
                    username = if (authMethod == AuthMethod.USER_PASS) username.trim() else "",
                    password = if (authMethod == AuthMethod.USER_PASS) password else "",
                    dnsMode = dnsMode,
                    customDns = customDns.trim().ifBlank { "1.1.1.1" },
                    allowUdpRelay = allowUdp && protocol.supportsUdpNatively,
                    createdAt = initialProfile?.createdAt ?: System.currentTimeMillis(),
                    providerName = providerName.trim().ifBlank { "Custom API" },
                    usageApiUrl = usageApiUrl.trim(),
                    usageApiKey = usageApiKey,
                    usageApiKeyHeader = usageApiKeyHeader.trim().ifBlank { "Authorization" },
                    usageCustomHeaders = usageCustomHeaders.trim(),
                    usageTotalField = usageTotalField.trim(),
                    usageUsedField = usageUsedField.trim(),
                    usageRemainingField = usageRemainingField.trim(),
                    usageExpiryField = usageExpiryField.trim(),
                    usageUnit = usageUnit,
                    manualQuotaMb = manualQuotaMbText.toLongOrNull() ?: 0L,
                    usedBytes = initialProfile?.usedBytes ?: 0L,
                    lastTotalBytes = initialProfile?.lastTotalBytes,
                    lastUsedBytesApi = initialProfile?.lastUsedBytesApi,
                    lastRemainingBytes = initialProfile?.lastRemainingBytes,
                    lastExpiry = initialProfile?.lastExpiry,
                    lastQuotaCheckedAtMillis = initialProfile?.lastQuotaCheckedAtMillis ?: 0L
                )
            }
        }
    }

    val isVerifying = verifyState is DraftVerifyState.Verifying

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 520.dp)
                .heightIn(max = 760.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (initialProfile == null) "Add Proxy Profile" else "Edit Profile",
                        style = MaterialTheme.typography.headlineSmall
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_profile_dialog")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close"
                        )
                    }
                }

                // Scrollable form body
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; markFieldChanged() },
                        label = { Text("Profile name") },
                        placeholder = { Text("e.g. EU Fast SOCKS5") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("profile_name_input")
                    )

                    Text(
                        text = "Protocol",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ProxyProtocol.entries.forEach { option ->
                            FilterChip(
                                selected = protocol == option,
                                onClick = {
                                    val oldDefault = protocol.defaultPort.toString()
                                    protocol = option
                                    if (portText.isBlank() || portText == oldDefault) {
                                        portText = option.defaultPort.toString()
                                    }
                                    if (!option.supportsUdpNatively) allowUdp = false
                                    markFieldChanged()
                                },
                                label = { Text(option.displayName) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = host,
                            onValueChange = { host = it; markFieldChanged() },
                            label = { Text("Server host / IP") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1.8f)
                                .testTag("profile_host_input")
                        )
                        OutlinedTextField(
                            value = portText,
                            onValueChange = {
                                if (it.all { ch -> ch.isDigit() } && it.length <= 5) {
                                    portText = it
                                    markFieldChanged()
                                }
                            },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("profile_port_input")
                        )
                    }

                    Text(
                        text = "Authentication",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AuthMethod.entries.forEach { method ->
                            FilterChip(
                                selected = authMethod == method,
                                onClick = {
                                    authMethod = method
                                    markFieldChanged()
                                },
                                label = { Text(if (method == AuthMethod.NONE) "None" else "User / Pass") }
                            )
                        }
                    }

                    AnimatedVisibility(visible = authMethod == AuthMethod.USER_PASS) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it; markFieldChanged() },
                                label = { Text("Username") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_username_input")
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it; markFieldChanged() },
                                label = { Text("Password (Keystore encrypted)") },
                                singleLine = true,
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(
                                        onClick = { showPassword = !showPassword },
                                        modifier = Modifier.testTag("toggle_password_visibility")
                                    ) {
                                        Icon(
                                            imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = stringResource(R.string.cd_toggle_password)
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_password_input")
                            )
                        }
                    }

                    Text(
                        text = "DNS Resolution",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        DnsMode.entries.forEach { mode ->
                            FilterChip(
                                selected = dnsMode == mode,
                                onClick = {
                                    dnsMode = mode
                                    markFieldChanged()
                                },
                                label = { Text(mode.displayName) }
                            )
                        }
                    }
                    Text(
                        text = dnsMode.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    AnimatedVisibility(visible = dnsMode == DnsMode.CUSTOM) {
                        OutlinedTextField(
                            value = customDns,
                            onValueChange = { customDns = it; markFieldChanged() },
                            label = { Text("Custom DNS server IP") },
                            placeholder = { Text("1.1.1.1") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_dns_input")
                        )
                    }

                    if (protocol.supportsUdpNatively) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "Allow UDP relay", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Off blocks non-DNS UDP so apps fall back to TCP",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = allowUdp,
                                onCheckedChange = { allowUdp = it; markFieldChanged() }
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showQuotaSection = !showQuotaSection }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Data Quota & Usage API (Optional)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Icon(
                            imageVector = if (showQuotaSection) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    AnimatedVisibility(visible = showQuotaSection) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "No provider endpoint is assumed. Enter your provider's documented URL, headers, and JSON field paths (or share the API docs so exact fields can be mapped).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Proxy Provider",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                KnownProxyProviders.forEach { preset ->
                                    FilterChip(
                                        selected = providerName == preset,
                                        onClick = { providerName = preset; markFieldChanged() },
                                        label = { Text(preset) }
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = providerName,
                                onValueChange = { providerName = it; markFieldChanged() },
                                label = { Text("Provider name") },
                                placeholder = { Text("Custom or provider name") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_provider_name_input")
                            )
                            OutlinedTextField(
                                value = manualQuotaMbText,
                                onValueChange = {
                                    if (it.all(Char::isDigit)) {
                                        manualQuotaMbText = it
                                        markFieldChanged()
                                    }
                                },
                                label = { Text("Manual total quota (MB)") },
                                placeholder = { Text("e.g. 5120 (used when no API)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = usageApiUrl,
                                onValueChange = { usageApiUrl = it; markFieldChanged() },
                                label = { Text("Quota API URL") },
                                placeholder = { Text("Paste provider quota endpoint URL") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_quota_url_input")
                            )
                            OutlinedTextField(
                                value = usageApiKey,
                                onValueChange = { usageApiKey = it; markFieldChanged() },
                                label = { Text("API Key (Keystore encrypted)") },
                                singleLine = true,
                                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showApiKey = !showApiKey }) {
                                        Icon(
                                            imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = "Toggle API key visibility"
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_quota_key_input")
                            )
                            OutlinedTextField(
                                value = usageApiKeyHeader,
                                onValueChange = { usageApiKeyHeader = it; markFieldChanged() },
                                label = { Text("API Key header name") },
                                placeholder = { Text("e.g. Authorization or X-API-Key") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = usageCustomHeaders,
                                onValueChange = { usageCustomHeaders = it; markFieldChanged() },
                                label = { Text("Extra headers (encrypted, one per line)") },
                                placeholder = { Text("Header-Name: value") },
                                minLines = 2,
                                maxLines = 4,
                                visualTransformation = if (showCustomHeaders) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showCustomHeaders = !showCustomHeaders }) {
                                        Icon(
                                            imageVector = if (showCustomHeaders) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = "Toggle custom headers visibility"
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_custom_headers_input")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = usageTotalField,
                                    onValueChange = { usageTotalField = it; markFieldChanged() },
                                    label = { Text("Total JSON field") },
                                    placeholder = { Text("e.g. data.total") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = usageUsedField,
                                    onValueChange = { usageUsedField = it; markFieldChanged() },
                                    label = { Text("Used JSON field") },
                                    placeholder = { Text("e.g. data.used") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = usageRemainingField,
                                    onValueChange = { usageRemainingField = it; markFieldChanged() },
                                    label = { Text("Remaining JSON field") },
                                    placeholder = { Text("e.g. data.left") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = usageExpiryField,
                                    onValueChange = { usageExpiryField = it; markFieldChanged() },
                                    label = { Text("Expiry JSON field") },
                                    placeholder = { Text("e.g. expires_at") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Text(
                                text = "API Data Unit",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                UsageUnit.entries.forEach { unit ->
                                    FilterChip(
                                        selected = usageUnit == unit,
                                        onClick = { usageUnit = unit; markFieldChanged() },
                                        label = { Text(unit.displayName) }
                                    )
                                }
                            }
                        }
                    }

                    if (validationError != null) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = validationError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                // Verification result card (pinned directly above action buttons so it's always visible)
                AnimatedVisibility(visible = verifyState is DraftVerifyState.Done) {
                    val result = (verifyState as? DraftVerifyState.Done)?.result
                    if (result != null) {
                        VerificationResultCard(
                            result = result,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Pinned bottom actions: Verify Proxy next to Save Profile
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            val draft = buildValidatedProfile()
                            if (draft != null) onVerify(draft)
                        },
                        enabled = !isVerifying,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("verify_proxy_button")
                    ) {
                        if (isVerifying) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Verifying…", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.NetworkCheck,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Verify Proxy", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    Button(
                        onClick = {
                            val draft = buildValidatedProfile()
                            if (draft != null) onSave(draft)
                        },
                        enabled = !isVerifying,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("save_profile_button")
                    ) {
                        Text("Save Profile", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun VerificationResultCard(
    result: ProxyTestResult,
    modifier: Modifier = Modifier
) {
    when (result) {
        is ProxyTestResult.Success -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("verify_result_success"),
                shape = RoundedCornerShape(14.dp),
                color = StatusConnected.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, StatusConnected.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = StatusConnected,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Proxy is working",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = StatusConnected
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        VerifyMetaCell(
                            label = "PUBLIC IP",
                            value = result.publicIp.ifBlank { "Unknown" },
                            modifier = Modifier.weight(1.2f)
                        )
                        VerifyMetaCell(
                            label = "LATENCY",
                            value = "${result.latencyMs} ms",
                            modifier = Modifier.weight(0.8f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        VerifyMetaCell(
                            label = "COUNTRY",
                            value = result.country.ifBlank { "Unknown" },
                            modifier = Modifier.weight(1f)
                        )
                        VerifyMetaCell(
                            label = "CITY",
                            value = result.city.ifBlank { "Unknown" },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        VerifyMetaCell(
                            label = "ISP",
                            value = result.isp.ifBlank { "Unknown" },
                            modifier = Modifier.weight(1.2f)
                        )
                        if (result.remainingBytes != null) {
                            VerifyMetaCell(
                                label = "REMAINING DATA",
                                value = formatBytes(result.remainingBytes),
                                modifier = Modifier.weight(0.8f)
                            )
                        }
                    }
                }
            }
        }
        is ProxyTestResult.Failure -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("verify_result_failure"),
                shape = RoundedCornerShape(14.dp),
                color = StatusError.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, StatusError.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = StatusError,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = result.reason,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = StatusError
                    )
                }
            }
        }
    }
}

@Composable
private fun VerifyMetaCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
