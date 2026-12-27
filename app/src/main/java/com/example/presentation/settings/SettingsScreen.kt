package com.example.presentation.settings

import android.Manifest
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.PerAppMode
import com.example.domain.model.ThemeMode
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusConnecting
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onOpenAppPicker: () -> Unit,
    onOpenProxyChecker: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestVpnPermission: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showDnsDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var pendingBackupPassphrase by remember { mutableStateOf<String?>(null) }
    var restoreRawJson by remember { mutableStateOf<String?>(null) }
    var restoreIsEncrypted by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    fun checkNotifGranted(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else true

    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var vpnGranted by remember { mutableStateOf(VpnService.prepare(context) == null) }
    var notifGranted by remember { mutableStateOf(checkNotifGranted()) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted = Settings.canDrawOverlays(context)
                vpnGranted = VpnService.prepare(context) == null
                notifGranted = checkNotifGranted()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backupCreateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val jsonText = viewModel.buildBackupJson(pendingBackupPassphrase)
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(jsonText.toByteArray(Charsets.UTF_8))
                    }
                    snackbarHostState.showSnackbar("Backup saved")
                } catch (e: Exception) {
                    snackbarHostState.showSnackbar("Backup failed: ${e.message}")
                } finally {
                    pendingBackupPassphrase = null
                }
            }
        }
    }

    val backupOpenLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.readText()
                    .orEmpty()
                if (text.isNotBlank()) {
                    val encrypted = try {
                        Json.parseToJsonElement(text).jsonObject["encrypted"]?.jsonPrimitive?.booleanOrNull == true
                    } catch (_: Exception) {
                        false
                    }
                    restoreRawJson = text
                    restoreIsEncrypted = encrypted
                }
            } catch (e: Exception) {
                scope.launch { snackbarHostState.showSnackbar("Could not read file: ${e.message}") }
            }
        }
    }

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
                title = { Text("Settings", style = MaterialTheme.typography.titleLarge) }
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
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 0. Proxy Checker Section
                item {
                    SectionCard(title = "PROXY CHECKER", icon = Icons.Rounded.Security) {
                        Surface(
                            onClick = onOpenProxyChecker,
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("open_proxy_checker_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Open Proxy Checker",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = "Check latency, exit IP, country & data quota for all ${uiState.profileCount} profile(s)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                            }
                        }
                    }
                }

                // 1. Per-App Proxy Section
                item {
                    SectionCard(title = "PER-APP PROXY", icon = Icons.Rounded.Apps) {
                        Text(
                            text = "Choose which apps route through the proxy. Changing this restarts the active tunnel automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PerAppMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = uiState.settings.perAppMode == mode,
                                    onClick = { viewModel.setPerAppMode(mode) },
                                    label = { Text(mode.displayName) },
                                    modifier = Modifier.testTag("per_app_mode_${mode.name.lowercase()}")
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = uiState.settings.perAppMode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (uiState.settings.perAppMode != PerAppMode.ALL) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Surface(
                                onClick = onOpenAppPicker,
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("open_app_picker_button")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Select apps",
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = "${uiState.settings.selectedPackages.size} app(s) selected",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                                }
                            }
                        }
                    }
                }

                // 2. Floating Button Section
                item {
                    SectionCard(title = "FLOATING BUTTON", icon = Icons.Rounded.BubbleChart) {
                        SettingsSwitchRow(
                            title = "Show floating bubble",
                            subtitle = "Tap to toggle proxy • Long-press to hide • Drag anywhere",
                            checked = uiState.settings.floatingBubbleEnabled && overlayGranted,
                            onCheckedChange = { enable ->
                                if (enable && !overlayGranted) {
                                    onRequestOverlayPermission()
                                } else {
                                    viewModel.setFloatingBubbleEnabled(enable)
                                }
                            },
                            testTag = "floating_bubble_switch"
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Grey = OFF • Yellow = Connecting • Green (ON) = Working • Red (ERROR) = Blocked",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = viewModel::resetBubblePosition) {
                                Text("Reset position")
                            }
                        }
                    }
                }

                // 3. Automation & Resilience
                item {
                    SectionCard(title = "AUTOMATION", icon = Icons.Rounded.AutoMode) {
                        SettingsSwitchRow(
                            title = "Start on boot",
                            subtitle = "Reconnect your last profile automatically after reboot",
                            checked = uiState.settings.startOnBoot,
                            onCheckedChange = viewModel::setStartOnBoot,
                            testTag = "start_on_boot_switch"
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                        SettingsSwitchRow(
                            title = "Auto reconnect",
                            subtitle = "Recover tunnel automatically when network changes",
                            checked = uiState.settings.autoReconnect,
                            onCheckedChange = viewModel::setAutoReconnect,
                            testTag = "auto_reconnect_switch"
                        )
                    }
                }

                // 4. Appearance & DNS
                item {
                    SectionCard(title = "APPEARANCE & DNS", icon = Icons.Rounded.DarkMode) {
                        Text(
                            text = "Theme mode",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = uiState.settings.themeMode == mode,
                                    onClick = { viewModel.setThemeMode(mode) },
                                    label = { Text(mode.displayName) },
                                    modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                                )
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(vertical = 10.dp)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showDnsDialog = true }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Rounded.Dns, null, tint = MaterialTheme.colorScheme.primary)
                                Column {
                                    Text("Default custom DNS", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = uiState.settings.globalCustomDns,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                        }
                    }
                }

                // 5. Backup & Restore
                item {
                    SectionCard(title = "PROFILE BACKUP & RESTORE", icon = Icons.Rounded.Backup) {
                        Text(
                            text = "Export ${uiState.profileCount} profile(s) to JSON. Optionally protect passwords with a passphrase (AES-256-GCM).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { showBackupDialog = true },
                                enabled = uiState.profileCount > 0,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("backup_profiles_button")
                            ) {
                                Icon(Icons.Rounded.Backup, null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Backup")
                            }
                            OutlinedButton(
                                onClick = {
                                    backupOpenLauncher.launch(arrayOf("application/json", "text/*"))
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("restore_profiles_button")
                            ) {
                                Icon(Icons.Rounded.Restore, null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Restore")
                            }
                        }
                    }
                }

                // 6. Permissions Status
                item {
                    SectionCard(title = "PERMISSIONS", icon = Icons.Rounded.Security) {
                        PermissionStatusRow(
                            title = "VPN Tunnel",
                            granted = vpnGranted,
                            icon = Icons.Rounded.PowerSettingsNew,
                            onRequest = onRequestVpnPermission
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(vertical = 6.dp)
                        )
                        PermissionStatusRow(
                            title = "Display over other apps (Overlay)",
                            granted = overlayGranted,
                            icon = Icons.Rounded.BubbleChart,
                            onRequest = onRequestOverlayPermission
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(vertical = 6.dp)
                        )
                        PermissionStatusRow(
                            title = "Notifications",
                            granted = notifGranted,
                            icon = Icons.Rounded.Notifications,
                            onRequest = onRequestNotificationPermission
                        )
                    }
                }
            }
        }
    }

    if (showDnsDialog) {
        var dnsInput by remember { mutableStateOf(uiState.settings.globalCustomDns) }
        AlertDialog(
            onDismissRequest = { showDnsDialog = false },
            title = { Text("Default custom DNS") },
            text = {
                OutlinedTextField(
                    value = dnsInput,
                    onValueChange = { dnsInput = it },
                    label = { Text("DNS IP address") },
                    placeholder = { Text("1.1.1.1 or 8.8.8.8") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.setGlobalCustomDns(dnsInput)
                    showDnsDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showDnsDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showBackupDialog) {
        var encryptPasswords by remember { mutableStateOf(true) }
        var passphrase by remember { mutableStateOf("") }
        var showPass by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showBackupDialog = false },
            title = { Text("Backup Profiles") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { encryptPasswords = !encryptPasswords }
                    ) {
                        Checkbox(checked = encryptPasswords, onCheckedChange = { encryptPasswords = it })
                        Text(
                            text = "Encrypt backup & include passwords",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    if (encryptPasswords) {
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text("Backup passphrase") },
                            singleLine = true,
                            visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPass = !showPass }) {
                                    Icon(
                                        if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        null
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text(
                            text = "Passwords will be omitted from the exported JSON for safety.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingBackupPassphrase = if (encryptPasswords) passphrase else null
                        showBackupDialog = false
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                        backupCreateLauncher.launch("xenox_profiles_$stamp.json")
                    },
                    enabled = !encryptPasswords || passphrase.length >= 4
                ) { Text("Export JSON") }
            },
            dismissButton = {
                TextButton(onClick = { showBackupDialog = false }) { Text("Cancel") }
            }
        )
    }

    restoreRawJson?.let { raw ->
        var passphrase by remember { mutableStateOf("") }
        var replaceAll by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { restoreRawJson = null },
            title = { Text("Restore Profiles") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (restoreIsEncrypted) {
                        Text(
                            text = "This backup is encrypted. Enter its passphrase to decrypt profiles.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text("Passphrase") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { replaceAll = !replaceAll }
                    ) {
                        Checkbox(checked = replaceAll, onCheckedChange = { replaceAll = it })
                        Text(
                            text = "Replace existing profiles",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.restoreFromBackupJson(
                            rawJson = raw,
                            passphrase = if (restoreIsEncrypted) passphrase else null,
                            replaceExisting = replaceAll
                        )
                        restoreRawJson = null
                    },
                    enabled = !restoreIsEncrypted || passphrase.isNotEmpty()
                ) { Text("Restore") }
            },
            dismissButton = {
                TextButton(onClick = { restoreRawJson = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun PermissionStatusRow(
    title: String,
    granted: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onRequest: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = if (granted) StatusConnected else StatusConnecting,
                modifier = Modifier.size(20.dp)
            )
            Column {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = if (granted) "Granted" else "Not granted",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (granted) StatusConnected else StatusConnecting
                )
            }
        }
        if (!granted) {
            TextButton(onClick = onRequest) {
                Text("Grant")
            }
        }
    }
}
