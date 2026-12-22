package com.example

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.core.TunnelPhase
import com.example.ui.MainViewModel
import com.example.ui.screens.DnsLabScreen
import com.example.ui.screens.ProfilesScreen
import com.example.ui.screens.ResolversScreen
import com.example.ui.screens.TelemetryScreen
import com.example.ui.screens.TunnelScreen
import com.example.ui.theme.VictorSalakiTheme

private enum class VictorRoute(
    val route: String,
    val labelRes: Int,
    val iconSelected: ImageVector,
    val iconUnselected: ImageVector,
) {
    TUNNEL("tunnel", R.string.nav_tunnel, Icons.Rounded.Shield, Icons.Outlined.Shield),
    PROFILES("profiles", R.string.nav_profiles, Icons.Rounded.Tune, Icons.Outlined.Tune),
    RESOLVERS("resolvers", R.string.nav_resolvers, Icons.Rounded.Dns, Icons.Outlined.Dns),
    LAB("lab", R.string.nav_lab, Icons.Rounded.Science, Icons.Outlined.Science),
    TELEMETRY("telemetry", R.string.nav_telemetry, Icons.Rounded.Assessment, Icons.Outlined.Assessment),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VictorSalakiTheme {
                VictorSalakiRoot()
            }
        }
    }
}

@Composable
private fun VictorSalakiRoot(
    vm: MainViewModel = viewModel(),
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: VictorRoute.TUNNEL.route

    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val activeProfile by vm.activeProfile.collectAsStateWithLifecycle()
    val telemetryMap by vm.telemetryMap.collectAsStateWithLifecycle()
    val phase by vm.phase.collectAsStateWithLifecycle()
    val statusDetail by vm.statusDetail.collectAsStateWithLifecycle()
    val lastErrorCode by vm.lastErrorCode.collectAsStateWithLifecycle()
    val lastErrorMessage by vm.lastErrorMessage.collectAsStateWithLifecycle()
    val networkSummary by vm.networkSummary.collectAsStateWithLifecycle()
    val uptimeSeconds by vm.uptimeSeconds.collectAsStateWithLifecycle()
    val nativeStatus by vm.nativeStatus.collectAsStateWithLifecycle()
    val logs by vm.logs.collectAsStateWithLifecycle()
    val compatibilityChecks by vm.compatibilityChecks.collectAsStateWithLifecycle()
    val testingResolverIds by vm.testingResolverIds.collectAsStateWithLifecycle()
    val isProbing by vm.isProbingCompatibility.collectAsStateWithLifecycle()
    val dnsLabState by vm.dnsLabState.collectAsStateWithLifecycle()
    val snackbarMessage by vm.snackbarMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.consumeSnackbar()
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            vm.startVpnService()
        } else {
            vm.notifyVpnPermissionDenied()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { /* Notification is optional for VPN operation; proceed regardless. */ }

    fun requestVpnToggle() {
        if (phase == TunnelPhase.CONNECTED || phase.isTransitioning) {
            vm.stopVpnService()
            return
        }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            vm.startVpnService()
        }
    }

    fun navigateTo(route: String) {
        if (currentRoute == route) return
        navController.navigate(route) {
            popUpTo(VictorRoute.TUNNEL.route) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        VictorRoute.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.iconSelected else dest.iconUnselected,
                                        contentDescription = stringResource(dest.labelRes),
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes), maxLines = 1) },
                                modifier = Modifier.testTag("nav_${dest.route}"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        VictorRoute.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.iconSelected else dest.iconUnselected,
                                        contentDescription = stringResource(dest.labelRes),
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes), maxLines = 1) },
                                modifier = Modifier.testTag("rail_${dest.route}"),
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = VictorRoute.TUNNEL.route,
                    ) {
                        composable(VictorRoute.TUNNEL.route) {
                            TunnelScreen(
                                profiles = profiles,
                                activeProfile = activeProfile,
                                telemetry = telemetryMap[activeProfile.id],
                                phase = phase,
                                statusDetail = statusDetail,
                                lastErrorCode = lastErrorCode,
                                lastErrorMessage = lastErrorMessage,
                                networkSummary = networkSummary,
                                uptimeSeconds = uptimeSeconds,
                                nativeStatus = nativeStatus,
                                onToggleConnect = ::requestVpnToggle,
                                onSelectProfile = vm::selectProfile,
                                onOpenProfiles = { navigateTo(VictorRoute.PROFILES.route) },
                                onOpenResolvers = { navigateTo(VictorRoute.RESOLVERS.route) },
                                onProbeSocks = vm::probeLocalSocksCompatibility,
                            )
                        }
                        composable(VictorRoute.PROFILES.route) {
                            ProfilesScreen(
                                profiles = profiles,
                                activeProfile = activeProfile,
                                onSelectProfile = vm::selectProfile,
                                onUpdateProfile = vm::updateProfile,
                                onSaveConfig = vm::saveIndependentTomlConfig,
                                onResetProfile = vm::resetProfile,
                            )
                        }
                        composable(VictorRoute.RESOLVERS.route) {
                            ResolversScreen(
                                activeProfile = activeProfile,
                                testingIds = testingResolverIds,
                                onUpdateProfile = vm::updateProfile,
                                onAddResolver = { ip, port, label -> vm.addResolver(activeProfile, ip, port, label) },
                                onRemoveResolver = { id -> vm.removeResolver(activeProfile, id) },
                                onToggleResolver = { id -> vm.toggleResolverEnabled(activeProfile, id) },
                                onTestAll = { vm.testAllResolvers(activeProfile) },
                            )
                        }
                        composable(VictorRoute.LAB.route) {
                            DnsLabScreen(
                                tunnelDomain = activeProfile.tunnelDomain,
                                labState = dnsLabState,
                                onPayloadChange = vm::updateDnsLabInput,
                                onModeChange = vm::updateDnsLabMode,
                                onRecordTypeChange = vm::updateDnsLabRecordType,
                            )
                        }
                        composable(VictorRoute.TELEMETRY.route) {
                            TelemetryScreen(
                                activeProfile = activeProfile,
                                telemetry = telemetryMap[activeProfile.id],
                                uptimeSeconds = uptimeSeconds,
                                compatibilityChecks = compatibilityChecks,
                                logs = logs,
                                isProbing = isProbing,
                                onProbeSocks = vm::probeLocalSocksCompatibility,
                                onClearLogs = vm::clearLogs,
                                onBuildReport = vm::buildRedactedDiagnosticReport,
                            )
                        }
                    }
                }
            }
        }
    }
}
