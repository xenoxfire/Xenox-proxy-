package com.example.presentation.proxies

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.AuthMethod
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyTestResult
import com.example.domain.model.TunnelSnapshot
import com.example.domain.model.TunnelStatus
import com.example.presentation.components.EmptyStateCard
import com.example.presentation.components.ProtocolBadge
import com.example.presentation.components.StatusPill
import com.example.presentation.components.formatBytes
import com.example.presentation.components.formatDuration
import com.example.presentation.components.statusColor
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusConnecting
import com.example.ui.theme.StatusError
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProxiesScreen(
    viewModel: ProxiesViewModel,
    onRequestConnect: () -> Unit,
    onRequestDisconnect: () -> Unit,
    onOpenPerAppSettings: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var editingProfile by remember { mutableStateOf<ProxyProfile?>(null) }
    var showEditorDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var profileToDelete by remember { mutableStateOf<ProxyProfile?>(null) }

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
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_xenox_logo),
                            contentDescription = "Xenox Proxy logo",
                            modifier = Modifier.size(34.dp)
                        )
                        Column {
                            Text(
                                text = "Xenox Proxy",
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = uiState.settings.perAppMode.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showImportDialog = true },
                        modifier = Modifier.testTag("import_proxy_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = stringResource(R.string.cd_import_proxy)
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingProfile = null
                    viewModel.clearDraftVerify()
                    showEditorDialog = true
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("add_profile_fab")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.cd_add_profile)
                )
            }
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
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "hero_control") {
                    HeroTunnelCard(
                        tunnel = uiState.tunnel,
                        selectedProfile = uiState.selectedProfile,
                        perAppSummary = when {
                            uiState.settings.selectedPackages.isEmpty() -> uiState.settings.perAppMode.displayName
                            else -> "${uiState.settings.perAppMode.displayName} (${uiState.settings.selectedPackages.size})"
                        },
                        testState = uiState.testState,
                        onToggleConnect = {
                            if (uiState.tunnel.status == TunnelStatus.CONNECTED ||
                                uiState.tunnel.status == TunnelStatus.CONNECTING ||
                                uiState.tunnel.killSwitchActive
                            ) {
                                onRequestDisconnect()
                            } else {
                                onRequestConnect()
                            }
                        },
                        onTestSelected = {
                            uiState.selectedProfile?.let { viewModel.testProfile(it) }
                        },
                        onOpenPerApp = onOpenPerAppSettings
                    )
                }

                if (!uiState.tunnel.nativeEngineAvailable) {
                    item(key = "native_banner") {
                        NativeEngineBanner(note = uiState.tunnel.nativeEngineNote)
                    }
                }

                if (uiState.tunnel.errorMessage != null) {
                    item(key = "error_banner") {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.errorContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = uiState.tunnel.errorMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }

                item(key = "profiles_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, start = 2.dp, end = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "PROFILES (${uiState.profiles.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = { showImportDialog = true },
                            modifier = Modifier.testTag("import_inline_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import")
                        }
                    }
                }

                if (uiState.profiles.isEmpty()) {
                    item(key = "empty_profiles") {
                        EmptyStateCard(
                            icon = Icons.Rounded.Shield,
                            title = "No proxy profiles yet",
                            subtitle = "Add a SOCKS5, SOCKS4, HTTP, or HTTPS proxy server or import from host:port:user:pass.",
                            action = {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(
                                        onClick = {
                                            editingProfile = null
                                            viewModel.clearDraftVerify()
                                            showEditorDialog = true
                                        },
                                        modifier = Modifier.testTag("empty_add_button")
                                    ) {
                                        Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Add Profile")
                                    }
                                    OutlinedButton(onClick = { showImportDialog = true }) {
                                        Text("Import")
                                    }
                                }
                            }
                        )
                    }
                } else {
                    items(
                        items = uiState.profiles,
                        key = { it.id },
                        contentType = { "profile_card" }
                    ) { profile ->
                        ProxyProfileCard(
                            profile = profile,
                            isSelected = profile.id == uiState.selectedProfileId,
                            isActiveTunnel = uiState.tunnel.status == TunnelStatus.CONNECTED &&
                                uiState.tunnel.activeProfileId == profile.id,
                            testState = uiState.testState,
                            isRefreshingQuota = profile.id in uiState.refreshingQuotaIds,
                            onSelect = { viewModel.selectProfile(profile.id) },
                            onTest = { viewModel.testProfile(profile) },
                            onRefreshQuota = { viewModel.refreshQuota(profile) },
                            onEdit = {
                                editingProfile = profile
                                viewModel.clearDraftVerify()
                                showEditorDialog = true
                            },
                            onDuplicate = { viewModel.duplicateProfile(profile.id) },
                            onDelete = { profileToDelete = profile }
                        )
                    }
                }
            }
        }
    }

    if (showEditorDialog) {
        ProfileEditorDialog(
            initialProfile = editingProfile,
            defaultCustomDns = uiState.settings.globalCustomDns,
            verifyState = uiState.draftVerifyState,
            onVerify = viewModel::verifyDraftProfile,
            onClearVerify = viewModel::clearDraftVerify,
            onSave = { profile ->
                viewModel.saveProfile(profile)
                viewModel.clearDraftVerify()
                showEditorDialog = false
            },
            onDismiss = {
                viewModel.clearDraftVerify()
                showEditorDialog = false
            }
        )
    }

    if (showImportDialog) {
        ImportProxyDialog(
            parseProxy = viewModel::parseProxyString,
            onImport = { profile ->
                viewModel.importProfile(profile)
                showImportDialog = false
            },
            onDismiss = { showImportDialog = false }
        )
    }

    profileToDelete?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { profileToDelete = null },
            title = { Text("Delete profile?") },
            text = { Text("Remove '${target.name}' (${target.endpointLabel}) from Xenox Proxy?") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteProfile(target.id)
                        profileToDelete = null
                    },
                    modifier = Modifier.testTag("confirm_delete_profile_button")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { profileToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun HeroTunnelCard(
    tunnel: TunnelSnapshot,
    selectedProfile: ProxyProfile?,
    perAppSummary: String,
    testState: TestUiState,
    onToggleConnect: () -> Unit,
    onTestSelected: () -> Unit,
    onOpenPerApp: () -> Unit
) {
    val accent by animateColorAsState(
        targetValue = statusColor(tunnel.status),
        animationSpec = spring(),
        label = "status_accent"
    )

    val isConnecting = tunnel.status == TunnelStatus.CONNECTING

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, accent.copy(alpha = if (tunnel.status == TunnelStatus.CONNECTED) 0.5f else 0.2f)),
        tonalElevation = 2.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            accent.copy(alpha = if (tunnel.status == TunnelStatus.CONNECTED) 0.16f else 0.08f),
                            Color.Transparent
                        ),
                        radius = 580f
                    )
                )
                .padding(horizontal = 20.dp, vertical = 22.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(status = tunnel.status)
                    Surface(
                        onClick = onOpenPerApp,
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = perAppSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Big Start/Stop circular shield button
                Box(contentAlignment = Alignment.Center) {
                    if (isConnecting) {
                        ConnectingPulseRing(accent = accent)
                    } else {
                        Surface(
                            modifier = Modifier.size(138.dp),
                            shape = CircleShape,
                            color = accent.copy(alpha = 0.12f)
                        ) {}
                    }
                    Surface(
                        onClick = onToggleConnect,
                        modifier = Modifier
                            .size(112.dp)
                            .testTag("main_power_button"),
                        shape = CircleShape,
                        color = accent,
                        shadowElevation = 6.dp
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = stringResource(R.string.cd_toggle_proxy),
                                tint = Color.White,
                                modifier = Modifier.size(38.dp)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = when {
                                    tunnel.status == TunnelStatus.CONNECTED -> "ON • STOP"
                                    tunnel.status == TunnelStatus.CONNECTING -> "CANCEL"
                                    tunnel.killSwitchActive -> "ERROR • OFF"
                                    else -> "START"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = selectedProfile?.name ?: "Select a proxy profile",
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = selectedProfile?.let { "${it.protocol.displayName} • ${it.endpointLabel}" }
                        ?: "Tap + to add or import a proxy",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(18.dp))

                // Compact live metrics strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    UptimeMetricChip(
                        isConnected = tunnel.status == TunnelStatus.CONNECTED,
                        connectedAtMillis = tunnel.connectedAtMillis,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "TX / RX",
                        value = "${formatBytes(tunnel.txBytes)} / ${formatBytes(tunnel.rxBytes)}",
                        modifier = Modifier.weight(1.4f)
                    )
                    MetricChip(
                        label = "LATENCY",
                        value = tunnel.lastLatencyMs?.let { "$it ms" } ?: "—",
                        modifier = Modifier.weight(0.95f)
                    )
                }

                if (selectedProfile != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    val testingThis = testState is TestUiState.Testing && testState.profileId == selectedProfile.id
                    FilledTonalButton(
                        onClick = onTestSelected,
                        enabled = !testingThis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("test_selected_proxy_button")
                    ) {
                        if (testingThis) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Testing latency & exit IP…")
                        } else {
                            Icon(Icons.Rounded.NetworkCheck, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            val ipLabel = tunnel.lastPublicIp?.takeIf { it.isNotBlank() }?.let { ip ->
                                val c = tunnel.lastCountry?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                                "Test Again • $ip$c"
                            } ?: "Test Connection & Public IP"
                            Text(text = ipLabel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectingPulseRing(accent: Color) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(850, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )
    Surface(
        modifier = Modifier
            .size(138.dp)
            .scale(pulseScale),
        shape = CircleShape,
        color = accent.copy(alpha = 0.16f)
    ) {}
}

@Composable
private fun UptimeMetricChip(
    isConnected: Boolean,
    connectedAtMillis: Long?,
    modifier: Modifier = Modifier
) {
    var nowMillis by remember(connectedAtMillis) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isConnected, connectedAtMillis) {
        while (isConnected && connectedAtMillis != null) {
            nowMillis = System.currentTimeMillis()
            delay(1000L)
        }
    }
    MetricChip(
        label = "UPTIME",
        value = connectedAtMillis?.let { formatDuration(nowMillis - it) } ?: "00:00",
        modifier = modifier
    )
}

@Composable
private fun MetricChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun NativeEngineBanner(note: String?) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = StatusConnecting.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, StatusConnecting.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = StatusConnecting,
                modifier = Modifier.size(20.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Native tun2socks library required",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = note ?: "Build with .github/workflows/build-apk.yml to bundle libhev-socks5-tunnel.so.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ProxyProfileCard(
    profile: ProxyProfile,
    isSelected: Boolean,
    isActiveTunnel: Boolean,
    testState: TestUiState,
    isRefreshingQuota: Boolean,
    onSelect: () -> Unit,
    onTest: () -> Unit,
    onRefreshQuota: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val borderColor = when {
        isActiveTunnel -> StatusConnected.copy(alpha = 0.65f)
        isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    val isTesting = testState is TestUiState.Testing && testState.profileId == profile.id
    val lastTest = (testState as? TestUiState.Done)?.takeIf { it.profileId == profile.id }?.result

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onSelect)
            .testTag("profile_card_${profile.id}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (isSelected || isActiveTunnel) 1.5.dp else 1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = when {
                        isActiveTunnel -> StatusConnected
                        isSelected -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.outline
                    },
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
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
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = profile.endpointLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (profile.authMethod == AuthMethod.USER_PASS) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "Authenticated",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Text(
                            text = "DNS: ${profile.dnsMode.displayName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                IconButton(
                    onClick = onTest,
                    enabled = !isTesting,
                    modifier = Modifier.testTag("test_profile_${profile.id}")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = stringResource(R.string.cd_test_proxy),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.testTag("menu_profile_${profile.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Profile actions"
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Edit") },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                            onClick = { menuExpanded = false; onEdit() }
                        )
                        DropdownMenuItem(
                            text = { Text("Duplicate") },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                            onClick = { menuExpanded = false; onDuplicate() }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error)
                            },
                            onClick = { menuExpanded = false; onDelete() }
                        )
                    }
                }
            }

            // Data remaining & Refresh strip
            val remainingBytes = profile.effectiveRemainingBytes
            val totalForRatio = when {
                profile.lastTotalBytes != null && profile.hasUsageApi -> profile.lastTotalBytes
                profile.manualQuotaMb > 0L -> profile.manualQuotaMb * 1024L * 1024L
                else -> null
            }
            val quotaTint = when {
                remainingBytes == 0L -> StatusError
                totalForRatio != null && totalForRatio > 0L && remainingBytes != null -> {
                    val usedPct = (totalForRatio - remainingBytes).toFloat() / totalForRatio.toFloat() * 100f
                    when {
                        usedPct >= 95f -> StatusError
                        usedPct >= 80f -> StatusConnecting
                        else -> StatusConnected
                    }
                }
                remainingBytes != null -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DataUsage,
                        contentDescription = null,
                        tint = quotaTint,
                        modifier = Modifier.size(15.dp)
                    )
                    val quotaText = when {
                        remainingBytes != null && remainingBytes <= 0L ->
                            "No data left"
                        remainingBytes != null ->
                            "${formatBytes(remainingBytes)} remaining"
                        profile.hasUsageApi ->
                            "${profile.providerName} • Tap refresh"
                        else ->
                            "Quota not set"
                    }
                    Text(
                        text = quotaText,
                        style = MaterialTheme.typography.labelSmall,
                        color = quotaTint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onRefreshQuota,
                    enabled = !isRefreshingQuota,
                    modifier = Modifier.testTag("refresh_quota_${profile.id}")
                ) {
                    if (isRefreshingQuota) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh remaining data",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (lastTest != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = when (lastTest) {
                        is ProxyTestResult.Success -> StatusConnected.copy(alpha = 0.12f)
                        is ProxyTestResult.Failure -> StatusError.copy(alpha = 0.12f)
                    },
                    modifier = Modifier.padding(end = 8.dp)
                ) {
                    Text(
                        text = when (lastTest) {
                            is ProxyTestResult.Success -> {
                                val ipPart = if (lastTest.publicIp.isNotBlank()) "  •  IP ${lastTest.publicIp}" else ""
                                "✓ Proxy is working • ${lastTest.latencyMs} ms$ipPart"
                            }
                            is ProxyTestResult.Failure -> "✕ ${lastTest.reason}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when (lastTest) {
                            is ProxyTestResult.Success -> StatusConnected
                            is ProxyTestResult.Failure -> StatusError
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}
