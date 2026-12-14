package com.thapp.gamebooster.ui.settings

import com.thapp.gamebooster.ui.navigation.Destination
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.monitor.overlay.OverlayPermissionHelper
import com.thapp.gamebooster.ui.permissions.PermissionId
import com.thapp.gamebooster.ui.permissions.PermissionsIntent
import com.thapp.gamebooster.ui.permissions.PermissionsViewModel

@Composable
@Suppress("FunctionNaming")
fun SettingsRoute(
    onNavigate: (Destination) -> Unit,
    twoPane: Boolean,
    onOpenSystemSettings: (PermissionId) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
    permissionsViewModel: PermissionsViewModel = hiltViewModel(),
) {
    val onOpenAdbWireless: () -> Unit = { onNavigate(Destination.ADB) }
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val permissions by permissionsViewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, viewModel, permissionsViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onIntent(SettingsIntent.Refresh)
                permissionsViewModel.onIntent(PermissionsIntent.Refresh)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(viewModel) {
        viewModel.uiEffect.collect { effect ->
            when (effect) {
                SettingsEffect.OpenOverlayPermission -> OverlayPermissionHelper.openPermissionSettings(context)
                SettingsEffect.OpenNotificationSettings -> {
                    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    } else {
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                    }
                    runCatching { context.startActivity(intent) }
                        .onFailure { viewModel.onIntent(SettingsIntent.Refresh) }
                }
            }
        }
    }

    val actions = remember(viewModel, onOpenAdbWireless, onOpenSystemSettings) {
        SettingsActions(viewModel::onIntent, onOpenAdbWireless, onOpenSystemSettings)
    }
    SettingsScreen(state, permissions.items, twoPane, actions)
}
