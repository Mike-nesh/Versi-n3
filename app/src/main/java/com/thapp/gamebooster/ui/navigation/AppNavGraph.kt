package com.thapp.gamebooster.ui.navigation

import com.thapp.gamebooster.engines.dnd.buildPolicyAccessIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.thapp.gamebooster.ui.adb.AdbWirelessRoute
import com.thapp.gamebooster.ui.boost.BoostRoute
import com.thapp.gamebooster.ui.boost.BoostNavigation
import com.thapp.gamebooster.ui.boost.BoostViewModel
import com.thapp.gamebooster.ui.diagnostics.DiagnosticsRoute
import com.thapp.gamebooster.ui.games.GamesRoute
import com.thapp.gamebooster.ui.games.GamesViewModel
import com.thapp.gamebooster.ui.tools.ToolsRoute
import com.thapp.gamebooster.ui.permissions.PermissionId
import com.thapp.gamebooster.ui.permissions.PermissionsRoute
import com.thapp.gamebooster.ui.settings.SettingsRoute
import com.thapp.gamebooster.ui.theme.Motion
import com.thapp.gamebooster.ui.vip.VipRoute
import com.thapp.gamebooster.ui.vpn.VpnRoute
import androidx.core.net.toUri

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun AppNavGraph(
    navController: NavHostController,
    twoPane: Boolean,
    reduceMotion: Boolean,
    onNavigate: (Destination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val twoPaneState = rememberUpdatedState(twoPane)

    val workspace: BoostViewModel = hiltViewModel()
    val activity = checkNotNull(LocalActivity.current) as ComponentActivity
    val boostNavigation = remember(onNavigate) {
        BoostNavigation(
            onOpenGames = { onNavigate(Destination.GAMES) },
            onOpenVpn = { onNavigate(Destination.NETWORK) },
            onOpenProfiles = { onNavigate(Destination.GAMES) },
            onOpenPermissions = { onNavigate(Destination.PERMISSIONS) },
            onOpenVip = { onNavigate(Destination.REWARDS) },
            onOpenDiagnostics = { onNavigate(Destination.DIAGNOSTICS) },
            onOpenSettings = { onNavigate(Destination.SETTINGS) },
            onOpenAdbWireless = { onNavigate(Destination.ADB) },
            onOpenMonitoring = { onNavigate(Destination.MONITORING) },
        )
    }

    NavHost(
        navController = navController,
        startDestination = Destination.HOME.route,
        modifier = modifier,
        enterTransition = { if (reduceMotion) EnterTransition.None else fadeIn(Motion.standard()) },
        exitTransition = { if (reduceMotion) ExitTransition.None else fadeOut(Motion.standard()) },
        popEnterTransition = { if (reduceMotion) EnterTransition.None else fadeIn(Motion.standard()) },
        popExitTransition = { if (reduceMotion) ExitTransition.None else fadeOut(Motion.standard()) },
    ) {
        listOf(Destination.HOME.route, Destination.MONITORING.route, Destination.CATALOG.route).forEach { destination ->
            composable(destination) {
                BoostRoute(
                    navigation = boostNavigation,
                    monitoring = destination == Destination.MONITORING.route,
                    openCatalogByDefault = destination == Destination.CATALOG.route,
                    viewModel = workspace,
                    gamesViewModel = if (destination == Destination.MONITORING.route) {
                        null
                    } else {
                        hiltViewModel<GamesViewModel>(activity)
                    },
                )
            }
        }

        composable(Destination.TOOLS.route) {
            ToolsRoute(twoPane = twoPaneState.value, onNavigate = onNavigate)
        }

        composable(Destination.NETWORK.route) {
            VpnRoute(
                onNavigate = onNavigate,
            )
        }

        composable(Destination.ADB.route) {
            AdbWirelessRoute(
                onOpenSystemSettings = { permissionId ->
                    openSystemSettings(context, permissionId)
                },
            )
        }

        composable(Destination.REWARDS.route) {
            VipRoute()
        }

        composable(Destination.SETTINGS.route) {
            SettingsRoute(
                onNavigate = onNavigate,
                twoPane = twoPaneState.value,
                onOpenSystemSettings = { permissionId -> openSystemSettings(context, permissionId) },
            )
        }

        composable(Destination.GAMES.route) {
            GamesRoute(
                onNavigate = onNavigate,
                twoPane = twoPaneState.value,
            )
        }

        composable(Destination.PERMISSIONS.route) {
            PermissionsRoute(
                onNavigate = onNavigate,
                onOpenSystemSettings = { permissionId ->
                    openSystemSettings(context, permissionId)
                },
            )
        }

        composable(Destination.DIAGNOSTICS.route) {
            DiagnosticsRoute(
                onNavigate = onNavigate,
            )
        }
    }
}

private fun openSystemSettings(context: Context, permissionId: PermissionId) {
    if (permissionId == PermissionId.BATTERY_OPTIMIZATION) {
        com.thapp.gamebooster.ui.permissions.OemBackgroundGuide.openBatteryOptimizationExemption(context)
        return
    }
    val intent = when (permissionId) {
        PermissionId.OVERLAY ->
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
        PermissionId.USAGE_ACCESS ->
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        PermissionId.DO_NOT_DISTURB ->
            buildPolicyAccessIntent()
        PermissionId.NOTIFICATIONS ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            }
        PermissionId.BATTERY_OPTIMIZATION,
        PermissionId.ACCESSIBILITY ->
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    if (runCatching { context.startActivity(intent) }.isSuccess) return

    val fallback = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(fallback) }
}
