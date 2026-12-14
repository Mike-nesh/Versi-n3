package com.thapp.gamebooster.ui.diagnostics

import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.NetworkBackendStatus
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import com.thapp.gamebooster.compat.report.CompatibilityReport
import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState

sealed interface DiagnosticsUiState : UiState {

    data object Loading : DiagnosticsUiState

    data class Success(
        val deviceProfile: DeviceProfile,
        val authorizationState: AuthorizationState,
        val oemCompatibility: OemCompatibility,
        val networkBackend: NetworkBackendStatus? = null,
        val report: CompatibilityReport? = null,
    ) : DiagnosticsUiState

    data class Error(
        val message: String,
    ) : DiagnosticsUiState
}

sealed interface DiagnosticsIntent : UiIntent {
    data object Load : DiagnosticsIntent
    data object Retry : DiagnosticsIntent
    data object Export : DiagnosticsIntent
}

sealed interface DiagnosticsEffect : UiEffect {
    data class ShowMessage(val message: String) : DiagnosticsEffect
}
