package com.thapp.gamebooster.ui.permissions

import com.thapp.gamebooster.engines.dnd.hasNotificationPolicyAccess
import com.thapp.gamebooster.session.detection.hasUsageAccess
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.privileged.AuthorizationManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PermissionsUiState(
    val items: List<PermissionUiModel> = emptyList(),
    val authMode: AuthorizationMode = AuthorizationMode.NORMAL,
    val rootAvailable: Boolean = false,
    val adbAvailable: Boolean = false,
) : com.thapp.gamebooster.core.mvi.UiState

sealed interface PermissionsIntent : com.thapp.gamebooster.core.mvi.UiIntent {
    data object Refresh : PermissionsIntent
    data class OpenSystemSettings(val permissionId: PermissionId) : PermissionsIntent
}

sealed interface PermissionsEffect : com.thapp.gamebooster.core.mvi.UiEffect {
    data class LaunchSystemSettings(val permissionId: PermissionId) : PermissionsEffect
}

@HiltViewModel
class PermissionsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatcherProvider: DispatcherProvider,
    private val authorization: AuthorizationManager,
) : MviViewModel<PermissionsUiState, PermissionsIntent, PermissionsEffect>(
    initialState = PermissionsUiState(),
) {

    init {
        onIntent(PermissionsIntent.Refresh)
        viewModelScope.launch {
            authorization.state.collect { auth ->
                setState {
                    copy(
                        authMode = auth.mode,
                        rootAvailable = auth.isRootAvailable,
                        adbAvailable = auth.isShellLegacyAvailable || auth.isShellTlsAvailable,
                    )
                }
            }
        }
    }

    override fun onIntent(intent: PermissionsIntent) {
        when (intent) {
            PermissionsIntent.Refresh -> refresh()
            is PermissionsIntent.OpenSystemSettings -> {
                emitEffect(PermissionsEffect.LaunchSystemSettings(intent.permissionId))
            }
        }
    }

    private fun refresh() {
        viewModelScope.launch {
            val items = withContext(dispatcherProvider.io) {
                buildPermissionItems()
            }
            setState { copy(items = items) }
        }
    }

    private fun buildPermissionItems(): List<PermissionUiModel> = listOf(
        item(
            PermissionId.OVERLAY,
            R.string.permission_overlay_title,
            R.string.permission_overlay_description,
            Settings.canDrawOverlays(context),
        ),
        item(
            PermissionId.USAGE_ACCESS,
            R.string.permission_usage_access_title,
            R.string.permission_usage_access_description,
            context.hasUsageAccess(),
        ),
        item(
            PermissionId.NOTIFICATIONS,
            R.string.settings_perm_notifications_title,
            R.string.settings_perm_notifications_description,
            runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(false),
        ),
        item(
            PermissionId.DO_NOT_DISTURB,
            R.string.permission_dnd_title,
            R.string.permission_dnd_description,
            context.hasNotificationPolicyAccess(),
        ),
        item(
            PermissionId.BATTERY_OPTIMIZATION,
            R.string.permission_battery_opt_title,
            R.string.permission_battery_opt_description,
            hasBatteryOptimizationExemption(),
        ),
    )

    private fun item(id: PermissionId, title: Int, description: Int, granted: Boolean) = PermissionUiModel(
        id = id,
        titleRes = title,
        descriptionRes = description,
        status = if (granted) PermissionStatus.GRANTED else PermissionStatus.NOT_GRANTED,
        canOpenSystemSettings = true,
    )

    private fun hasBatteryOptimizationExemption(): Boolean {
        val powerManager = context.getSystemService(PowerManager::class.java) ?: return false
        return runCatching { powerManager.isIgnoringBatteryOptimizations(context.packageName) }
            .getOrDefault(false)
    }
}
