package com.example.presentation.navigation

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.presentation.checker.ProxyCheckerScreen
import com.example.presentation.checker.ProxyCheckerViewModel
import com.example.presentation.logs.LogsScreen
import com.example.presentation.logs.LogsViewModel
import com.example.presentation.proxies.ProxiesScreen
import com.example.presentation.proxies.ProxiesViewModel
import com.example.presentation.settings.AppPickerScreen
import com.example.presentation.settings.SettingsScreen
import com.example.presentation.settings.SettingsViewModel
import kotlinx.serialization.Serializable

@Serializable
data object ProxiesRoute

@Serializable
data object LogsRoute

@Serializable
data object SettingsRoute

@Serializable
data object AppPickerRoute

@Serializable
data object ProxyCheckerRoute

private data class NavTab(
    val route: Any,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val mainTabs = listOf(
    NavTab(ProxiesRoute, R.string.nav_proxies, Icons.Rounded.Shield, Icons.Outlined.Shield, "nav_proxies"),
    NavTab(LogsRoute, R.string.nav_logs, Icons.Rounded.Terminal, Icons.Outlined.Terminal, "nav_logs"),
    NavTab(SettingsRoute, R.string.nav_settings, Icons.Rounded.Tune, Icons.Outlined.Tune, "nav_settings")
)

@Composable
fun XenoxNavHost(
    proxiesViewModel: ProxiesViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    logsViewModel: LogsViewModel = hiltViewModel(),
    checkerViewModel: ProxyCheckerViewModel = hiltViewModel(),
    onRequestConnect: () -> Unit,
    onRequestDisconnect: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestVpnPermission: () -> Unit
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination
    val showTopLevelNav = currentDest == null || mainTabs.any { currentDest.hasRoute(it.route::class) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        val navigateTab: (Any) -> Unit = { route ->
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        if (useRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (showTopLevelNav) {
                    NavigationRail(
                        modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                    ) {
                        mainTabs.forEach { tab ->
                            val selected = currentDest?.hasRoute(tab.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
                NavHost(
                    navController = navController,
                    startDestination = ProxiesRoute,
                    modifier = Modifier.weight(1f),
                    enterTransition = { fadeIn(tween(110, easing = FastOutSlowInEasing)) },
                    exitTransition = { fadeOut(tween(80, easing = FastOutSlowInEasing)) },
                    popEnterTransition = { fadeIn(tween(110, easing = FastOutSlowInEasing)) },
                    popExitTransition = { fadeOut(tween(80, easing = FastOutSlowInEasing)) }
                ) {
                    composable<ProxiesRoute> {
                        ProxiesScreen(
                            viewModel = proxiesViewModel,
                            onRequestConnect = onRequestConnect,
                            onRequestDisconnect = onRequestDisconnect,
                            onOpenPerAppSettings = { navigateTab(SettingsRoute) }
                        )
                    }
                    composable<LogsRoute> {
                        LogsScreen(viewModel = logsViewModel)
                    }
                    composable<SettingsRoute> {
                        SettingsScreen(
                            viewModel = settingsViewModel,
                            onOpenAppPicker = { navController.navigate(AppPickerRoute) },
                            onOpenProxyChecker = { navController.navigate(ProxyCheckerRoute) },
                            onRequestOverlayPermission = onRequestOverlayPermission,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onRequestVpnPermission = onRequestVpnPermission
                        )
                    }
                    composable<AppPickerRoute>(
                        enterTransition = { slideInHorizontally(tween(180, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(140)) },
                        exitTransition = { fadeOut(tween(100)) },
                        popEnterTransition = { fadeIn(tween(120)) },
                        popExitTransition = { slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(120)) }
                    ) {
                        AppPickerScreen(
                            viewModel = settingsViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable<ProxyCheckerRoute>(
                        enterTransition = { slideInHorizontally(tween(180, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(140)) },
                        exitTransition = { fadeOut(tween(100)) },
                        popEnterTransition = { fadeIn(tween(120)) },
                        popExitTransition = { slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(120)) }
                    ) {
                        ProxyCheckerScreen(
                            viewModel = checkerViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        } else {
            Scaffold(
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (showTopLevelNav) {
                        NavigationBar(
                            modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                        ) {
                            mainTabs.forEach { tab ->
                                val selected = currentDest?.hasRoute(tab.route::class) == true
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTab(tab.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = stringResource(tab.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(tab.labelRes)) },
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                NavHost(
                    navController = navController,
                    startDestination = ProxiesRoute,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    enterTransition = { fadeIn(tween(110, easing = FastOutSlowInEasing)) },
                    exitTransition = { fadeOut(tween(80, easing = FastOutSlowInEasing)) },
                    popEnterTransition = { fadeIn(tween(110, easing = FastOutSlowInEasing)) },
                    popExitTransition = { fadeOut(tween(80, easing = FastOutSlowInEasing)) }
                ) {
                    composable<ProxiesRoute> {
                        ProxiesScreen(
                            viewModel = proxiesViewModel,
                            onRequestConnect = onRequestConnect,
                            onRequestDisconnect = onRequestDisconnect,
                            onOpenPerAppSettings = { navigateTab(SettingsRoute) }
                        )
                    }
                    composable<LogsRoute> {
                        LogsScreen(viewModel = logsViewModel)
                    }
                    composable<SettingsRoute> {
                        SettingsScreen(
                            viewModel = settingsViewModel,
                            onOpenAppPicker = { navController.navigate(AppPickerRoute) },
                            onOpenProxyChecker = { navController.navigate(ProxyCheckerRoute) },
                            onRequestOverlayPermission = onRequestOverlayPermission,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onRequestVpnPermission = onRequestVpnPermission
                        )
                    }
                    composable<AppPickerRoute>(
                        enterTransition = { slideInHorizontally(tween(180, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(140)) },
                        exitTransition = { fadeOut(tween(100)) },
                        popEnterTransition = { fadeIn(tween(120)) },
                        popExitTransition = { slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(120)) }
                    ) {
                        AppPickerScreen(
                            viewModel = settingsViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable<ProxyCheckerRoute>(
                        enterTransition = { slideInHorizontally(tween(180, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(140)) },
                        exitTransition = { fadeOut(tween(100)) },
                        popEnterTransition = { fadeIn(tween(120)) },
                        popExitTransition = { slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(120)) }
                    ) {
                        ProxyCheckerScreen(
                            viewModel = checkerViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
