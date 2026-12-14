package com.thapp.gamebooster.ui.tools

import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.os.Process
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.compat.engine.CompatibilityEngine
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelOrchestrator
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelState
import com.thapp.gamebooster.monitor.overlay.OverlayService
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGold
import com.thapp.gamebooster.ui.theme.BoosterGreen
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ToolStatusBadge(
    @param:StringRes val labelRes: Int,
    val accent: Color,
    val arg1: Int? = null,
    val arg2: Int? = null,
)

data class ToolsUiState(
    val statuses: Map<ToolDestination, ToolStatusBadge> = emptyMap(),
) : UiState

sealed interface ToolsIntent : UiIntent {
    data object Refresh : ToolsIntent
}

sealed interface ToolsEffect : UiEffect

@HiltViewModel
class ToolsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val adbTunnel: AdbTunnelOrchestrator,
    private val compatibilityEngine: CompatibilityEngine,
    private val dispatcherProvider: DispatcherProvider,
) : MviViewModel<ToolsUiState, ToolsIntent, ToolsEffect>(ToolsUiState()) {

    private var adbReady: Boolean = false
    private var overlayRunning: Boolean = false
    private var grantedPermissions: Int = 0
    private var totalPermissions: Int = PERMISSION_TOTAL_COUNT
    private var supportedFeatures: Int? = null

    init {
        viewModelScope.launch {
            adbTunnel.state.collectLatest { state ->
                adbReady = state is AdbTunnelState.Ready || state is AdbTunnelState.VipGrace
                publishStatuses()
            }
        }
        viewModelScope.launch {
            OverlayService.status.collectLatest { status ->
                overlayRunning = status.running
                publishStatuses()
            }
        }
        refresh()
    }

    override fun onIntent(intent: ToolsIntent) {
        if (intent is ToolsIntent.Refresh) refresh()
    }

    private fun refresh() {
        viewModelScope.launch {
            val permissionsCount = withContext(dispatcherProvider.io) { countGrantedPermissions() }
            grantedPermissions = permissionsCount
            publishStatuses()
            val report = runCatching { withContext(
                dispatcherProvider.io
            ) { compatibilityEngine.evaluateCompatibility() } }
                .getOrNull()
            supportedFeatures = report?.supportedFeatureCount
            publishStatuses()
        }
    }

    private fun publishStatuses() {
        val catalogCount = OperationId.entries.count { it != OperationId.GLOBAL_RESTORE }
        val statuses = buildMap {
            put(
                ToolDestination.ADB,
                ToolStatusBadge(
                    labelRes = if (adbReady) R.string.tool_status_adb_ready else R.string.tool_status_adb_idle,
                    accent = if (adbReady) BoosterGreen else BoosterCyan,
                ),
            )
            put(
                ToolDestination.MONITORING,
                ToolStatusBadge(
                    labelRes = if (overlayRunning) {
                        R.string.tool_status_overlay_on
                    } else {
                        R.string.tool_status_overlay_off
                    },
                    accent = if (overlayRunning) BoosterGreen else BoosterAmber,
                ),
            )
            put(
                ToolDestination.CATALOG,
                ToolStatusBadge(
                    labelRes = R.string.tool_status_catalog_count,
                    accent = BoosterGold,
                    arg1 = catalogCount,
                ),
            )
            put(
                ToolDestination.DIAGNOSTICS,
                ToolStatusBadge(
                    labelRes = if (supportedFeatures != null) {
                        R.string.tool_status_system_ready
                    } else {
                        R.string.home_step_pending
                    },
                    accent = if (supportedFeatures != null) BoosterBlue else BoosterAmber,
                ),
            )
            put(
                ToolDestination.PERMISSIONS,
                ToolStatusBadge(
                    labelRes = R.string.tool_status_permissions_count,
                    accent = if (grantedPermissions == totalPermissions) BoosterGreen else BoosterAmber,
                    arg1 = grantedPermissions,
                    arg2 = totalPermissions,
                ),
            )
        }
        setState { copy(statuses = statuses) }
    }

    private fun countGrantedPermissions(): Int {
        var granted = 0
        if (Settings.canDrawOverlays(context)) granted++
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val usageMode = appOps?.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName,
        )
        if (usageMode == AppOpsManager.MODE_ALLOWED) granted++
        if (runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(false)) {
            granted++
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm?.isNotificationPolicyAccessGranted == true) granted++
        return granted
    }

    private companion object {
        const val PERMISSION_TOTAL_COUNT = 4
    }
}
