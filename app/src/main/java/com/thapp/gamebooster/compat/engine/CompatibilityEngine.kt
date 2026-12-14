package com.thapp.gamebooster.compat.engine

import com.thapp.gamebooster.R

import com.thapp.gamebooster.infrastructure.compat.detector.DeviceProfileCollector
import com.thapp.gamebooster.infrastructure.compat.detector.DisplayCapabilityDetector
import com.thapp.gamebooster.infrastructure.compat.detector.KernelLockDetector
import com.thapp.gamebooster.infrastructure.compat.detector.KernelNodeDetector
import com.thapp.gamebooster.compat.oem.OemAdapterFactory
import com.thapp.gamebooster.compat.report.CompatibilityReport
import com.thapp.gamebooster.compat.model.AuthorizationStatusReader
import android.content.Context
import android.os.SystemClock
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
@Suppress("LongParameterList")
class CompatibilityEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val deviceProfileCollector: DeviceProfileCollector,
    private val authorizationStateProvider: AuthorizationStatusReader,
    private val oemAdapterFactory: OemAdapterFactory,
    private val displayCapabilityDetector: DisplayCapabilityDetector,
    private val kernelNodeDetector: KernelNodeDetector,
    private val kernelLockDetector: KernelLockDetector,
    private val privilegedExecutor: com.thapp.gamebooster.privileged.PrivilegedExecutor,
    private val featureMatrix: FeatureMatrix,
    private val networkBackendProbe: com.thapp.gamebooster.infrastructure.compat.detector.NetworkBackendProbe,
    private val platformDetector: com.thapp.gamebooster.infrastructure.compat.detector.PlatformCapabilityDetector,
) {
    private val evaluateMutex = Mutex()
    @Volatile private var cachedReport: CompatibilityReport? = null
    @Volatile private var cachedAtElapsedMs: Long = 0L
    @Volatile private var cachedAuthMode: AuthorizationMode? = null

    suspend fun evaluateCompatibility(forceRefresh: Boolean = false): CompatibilityReport {
        val now = SystemClock.elapsedRealtime()
        val currentMode = authorizationStateProvider.currentState().mode
        if (!forceRefresh) {
            val cached = cachedReport
            if (cached != null &&
                cachedAuthMode == currentMode &&
                now - cachedAtElapsedMs in 0L until CACHE_TTL_MS
            ) {
                return cached
            }
        }
        return evaluateMutex.withLock {
            val recheckNow = SystemClock.elapsedRealtime()
            val recheckMode = authorizationStateProvider.currentState().mode
            if (!forceRefresh) {
                val cached = cachedReport
                if (cached != null &&
                    cachedAuthMode == recheckMode &&
                    recheckNow - cachedAtElapsedMs in 0L until CACHE_TTL_MS
                ) {
                    return@withLock cached
                }
            }
            evaluateFresh().also { report ->
                cachedReport = report
                cachedAuthMode = report.authorizationState.mode
                cachedAtElapsedMs = SystemClock.elapsedRealtime()
            }
        }
    }

    private suspend fun evaluateFresh(): CompatibilityReport {
        val localProfile = deviceProfileCollector.collect()
        val authorizationState = authorizationStateProvider.refresh()
        val inspection = platformDetector.detect(authorizationState)
        val profile = localProfile.copy(
            hardwareTopology = inspection.topology ?: localProfile.hardwareTopology,
            platformCapabilities = inspection.capabilities,
            hardwareChannel = if (inspection.topology != null) authorizationState.mode
            else com.thapp.gamebooster.domain.models.compat.AuthorizationMode.NORMAL,
        )
        val adapter = oemAdapterFactory.create(profile)
        val rawOemCompatibility = adapter.evaluate(profile, authorizationState)

        val displayCapabilities = displayCapabilityDetector.detect()
        val kernelNodes = kernelNodeDetector.detect()
        val kernelLocks = kernelLockDetector.detectWithShell(privilegedExecutor.takeIf {
            authorizationState.mode != AuthorizationMode.NORMAL &&
                authorizationState.mode != AuthorizationMode.UNAVAILABLE
        })

        val refinedFeatures = featureMatrix.buildMatrix(
            baseFeatures = rawOemCompatibility.supportedFeatures,
            authorizationState = authorizationState,
            displayCapabilities = displayCapabilities,
            kernelNodes = kernelNodes,
            kernelLocks = kernelLocks,
        )

        val enrichedNotes = buildList {
            addAll(rawOemCompatibility.notes)
            add(
                context.getString(R.string.diagnostics_message_display_1_s_2_s_hz_46, displayCapabilities
                    .currentResolution, (displayCapabilities.currentRefreshRateHz).toString()) +
                        context.getString(R.string.diagnostics_message_max_1_s_hz_47, (displayCapabilities
                            .maxRefreshRateHz).toString()),
            )
            if (displayCapabilities.hasActiveRefreshLock) {
                add(context.getString(R.string.diagnostics_message_refresh_rate_lock_detected_1_s_48,
                    displayCapabilities.lockSummary))
            }
            add(kernelLocks.summary)
        }

        val finalOemCompatibility = rawOemCompatibility.copy(
            supportedFeatures = refinePlatformFeatures(context, refinedFeatures, inspection.capabilities),
            notes = enrichedNotes,
        )

        return CompatibilityReport(
            generatedAtMillis = System.currentTimeMillis(),
            deviceProfile = profile,
            authorizationState = authorizationState,
            oemCompatibility = finalOemCompatibility,
            displayCapabilities = displayCapabilities,
            kernelNodesStatus = kernelNodes,
            kernelLockStatus = kernelLocks,
            networkBackend = networkBackendProbe.detect(authorizationState),
        )
    }

    private companion object {
        const val CACHE_TTL_MS = 30_000L
    }
}
