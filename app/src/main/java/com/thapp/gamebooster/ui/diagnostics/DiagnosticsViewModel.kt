package com.thapp.gamebooster.ui.diagnostics

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.compat.engine.CompatibilityEngine
import com.thapp.gamebooster.compat.engine.CompatibilityInvalidations
import com.thapp.gamebooster.compat.report.CompatibilityReportExporter
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.mvi.MviViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val compatibilityEngine: CompatibilityEngine,
    private val reportExporter: CompatibilityReportExporter,
    private val dispatcherProvider: DispatcherProvider,
    private val invalidations: CompatibilityInvalidations,
) : MviViewModel<DiagnosticsUiState, DiagnosticsIntent, DiagnosticsEffect>(
    initialState = DiagnosticsUiState.Loading,
) {
    private var loadJob: Job? = null

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    suspend fun observeChanges() {
        try {
            invalidations.events().drop(1).debounce(DEBOUNCE_MILLIS).collect { load(forceRefresh = true) }
        } finally {
            loadJob?.cancel()
        }
    }

    init {
        onIntent(DiagnosticsIntent.Load)
    }

    override fun onIntent(intent: DiagnosticsIntent) {
        when (intent) {
            DiagnosticsIntent.Load -> load(forceRefresh = false)
            DiagnosticsIntent.Retry -> load(forceRefresh = true)
            DiagnosticsIntent.Export -> exportCurrentReport()
        }
    }

    private fun exportCurrentReport() {
        val report = (currentState as? DiagnosticsUiState.Success)?.report ?: return
        if (!reportExporter.shareReport(context, report)) {
            emitEffect(DiagnosticsEffect.ShowMessage(context.getString(R.string.diagnostic_share_failed)))
        }
    }

    private fun load(forceRefresh: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (currentState !is DiagnosticsUiState.Success) {
                setState { DiagnosticsUiState.Loading }
            }
            try {
                val report = withContext(dispatcherProvider.io) {
                    compatibilityEngine.evaluateCompatibility(forceRefresh)
                }
                setState {
                    DiagnosticsUiState.Success(
                        deviceProfile = report.deviceProfile,
                        authorizationState = report.authorizationState,
                        oemCompatibility = report.oemCompatibility,
                        networkBackend = report.networkBackend,
                        report = report,
                    )
                }
            } catch (cancellationException: CancellationException) {
                throw cancellationException
            } catch (throwable: Throwable) {
                setState {
                    DiagnosticsUiState.Error(
                        message = throwable.message
                            ?: context.getString(R.string.profiles_message_could_not_collect_device_diagnostics_14),
                    )
                }
            }
        }
    }

    private companion object {
        const val DEBOUNCE_MILLIS = 500L
    }
}
