package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import android.widget.Toast
import com.example.data.overlay.FloatingBubbleService
import com.example.data.vpn.TunnelStateHolder
import com.example.data.vpn.XenoxVpnService
import com.example.domain.model.ProxyErrorKind
import com.example.domain.model.ThemeMode
import com.example.domain.repository.LogRepository
import com.example.domain.repository.ProxyProfileRepository
import com.example.domain.repository.SettingsRepository
import com.example.presentation.components.PermissionExplanationDialog
import com.example.presentation.navigation.XenoxNavHost
import com.example.ui.theme.XenoxTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var profileRepository: ProxyProfileRepository
    @Inject lateinit var logRepository: LogRepository
    @Inject lateinit var tunnelStateHolder: TunnelStateHolder

    private var pendingConnectAfterVpn by mutableStateOf(false)
    private var showVpnExplanation by mutableStateOf(false)
    private var showOverlayExplanation by mutableStateOf(false)
    private var showNotificationExplanation by mutableStateOf(false)
    private var askedNotificationOnLaunch = false

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            logRepository.info("Permissions", "VPN permission granted.")
            if (pendingConnectAfterVpn) {
                pendingConnectAfterVpn = false
                startSelectedProxy()
            }
        } else {
            pendingConnectAfterVpn = false
            logRepository.warn("Permissions", "VPN permission denied by user.")
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            logRepository.info("Permissions", "Overlay permission granted.")
            lifecycleScope.launch {
                settingsRepository.setFloatingBubbleEnabled(true)
                FloatingBubbleService.show(this@MainActivity)
            }
        } else {
            logRepository.warn("Permissions", "Overlay permission denied.")
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        logRepository.info("Permissions", "Notification permission ${if (granted) "granted" else "denied"}.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (intent?.getBooleanExtra(EXTRA_REQUEST_VPN_AND_CONNECT, false) == true) {
            requestConnectWithPermissionCheck()
        }

        // Restore floating bubble on launch if enabled and permitted
        lifecycleScope.launch {
            val settings = settingsRepository.getSettings()
            if (settings.floatingBubbleEnabled && Settings.canDrawOverlays(this@MainActivity)) {
                FloatingBubbleService.show(this@MainActivity)
            }
        }

        setContent {
            val settings by settingsRepository.settingsFlow.collectAsStateWithLifecycle(
                initialValue = com.example.domain.model.AppSettings(themeMode = ThemeMode.DARK)
            )

            // Ask for notification permission once on Android 13+ with explanation
            LaunchedEffect(Unit) {
                if (!askedNotificationOnLaunch && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        askedNotificationOnLaunch = true
                        showNotificationExplanation = true
                    }
                }
            }

            XenoxTheme(themeMode = settings.themeMode) {
                XenoxNavHost(
                    onRequestConnect = { requestConnectWithPermissionCheck() },
                    onRequestDisconnect = { XenoxVpnService.stop(this@MainActivity) },
                    onRequestOverlayPermission = { requestOverlayWithExplanation() },
                    onRequestNotificationPermission = { requestNotificationWithExplanation() },
                    onRequestVpnPermission = {
                        pendingConnectAfterVpn = false
                        val prep = VpnService.prepare(this@MainActivity)
                        if (prep != null) showVpnExplanation = true
                    }
                )

                if (showVpnExplanation) {
                    PermissionExplanationDialog(
                        icon = Icons.Rounded.Shield,
                        title = "Enable VPN Tunnel",
                        explanation = "Xenox Proxy uses Android's built-in VpnService to route your selected apps' traffic securely through your configured proxy server without root. No traffic leaves your device except to your chosen proxy.",
                        confirmLabel = "Allow VPN",
                        onConfirm = {
                            showVpnExplanation = false
                            val prep = VpnService.prepare(this@MainActivity)
                            if (prep != null) {
                                try {
                                    vpnPermissionLauncher.launch(prep)
                                } catch (e: Exception) {
                                    pendingConnectAfterVpn = false
                                    val msg = ProxyErrorKind.VPN_DENIED.label
                                    logRepository.error("Permissions", "$msg (${e.javaClass.simpleName})")
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                }
                            } else if (pendingConnectAfterVpn) {
                                pendingConnectAfterVpn = false
                                startSelectedProxy()
                            }
                        },
                        onDismiss = {
                            showVpnExplanation = false
                            pendingConnectAfterVpn = false
                        }
                    )
                }

                if (showOverlayExplanation) {
                    PermissionExplanationDialog(
                        icon = Icons.Rounded.BubbleChart,
                        title = "Allow Floating Button",
                        explanation = "Display over other apps lets Xenox Proxy show a small draggable shield bubble so you can toggle your proxy ON or OFF from any app. Long-press the bubble anytime to hide it.",
                        confirmLabel = "Open Settings",
                        onConfirm = {
                            showOverlayExplanation = false
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                            try {
                                overlayPermissionLauncher.launch(intent)
                            } catch (e: Exception) {
                                logRepository.warn("Permissions", "Overlay settings unavailable: ${e.javaClass.simpleName}")
                                Toast.makeText(this@MainActivity, "Overlay settings not available on this device.", Toast.LENGTH_LONG).show()
                            }
                        },
                        onDismiss = { showOverlayExplanation = false }
                    )
                }

                if (showNotificationExplanation) {
                    PermissionExplanationDialog(
                        icon = Icons.Rounded.Notifications,
                        title = "Allow Tunnel Notifications",
                        explanation = "Notifications keep the proxy service alive in the background and give you instant Start and Stop controls from your shade.",
                        confirmLabel = "Continue",
                        onConfirm = {
                            showNotificationExplanation = false
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onDismiss = { showNotificationExplanation = false }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_REQUEST_VPN_AND_CONNECT, false)) {
            requestConnectWithPermissionCheck()
        }
    }

    private fun requestConnectWithPermissionCheck() {
        val prep = VpnService.prepare(this)
        if (prep != null) {
            pendingConnectAfterVpn = true
            showVpnExplanation = true
        } else {
            startSelectedProxy()
        }
    }

    private fun requestOverlayWithExplanation() {
        if (Settings.canDrawOverlays(this)) {
            lifecycleScope.launch {
                settingsRepository.setFloatingBubbleEnabled(true)
                FloatingBubbleService.show(this@MainActivity)
            }
        } else {
            showOverlayExplanation = true
        }
    }

    private fun requestNotificationWithExplanation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) showNotificationExplanation = true
        }
    }

    private fun startSelectedProxy() {
        lifecycleScope.launch {
            val settings = settingsRepository.getSettings()
            val targetId = settings.selectedProfileId ?: profileRepository.getAllProfiles().firstOrNull()?.id
            if (targetId == null) {
                val msg = ProxyErrorKind.NO_PROFILE.label
                logRepository.warn("MainActivity", msg)
                tunnelStateHolder.setDisconnected(msg, ProxyErrorKind.NO_PROFILE)
                Toast.makeText(this@MainActivity, "Add a proxy profile first", Toast.LENGTH_LONG).show()
                return@launch
            }
            XenoxVpnService.start(this@MainActivity, targetId)
        }
    }

    companion object {
        const val EXTRA_REQUEST_VPN_AND_CONNECT = "extra_request_vpn_and_connect"
    }
}
