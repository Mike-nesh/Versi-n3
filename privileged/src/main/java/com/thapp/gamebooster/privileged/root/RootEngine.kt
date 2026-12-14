package com.thapp.gamebooster.privileged.root

import android.content.Context
import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.command.CommandResult
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.thapp.gamebooster.infrastructure.root.RootCatalogWhitelist
import com.thapp.gamebooster.privileged.ipc.PrivilegedServiceClient
import com.thapp.gamebooster.privileged.security.GameIntegrityGuard
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class RootEngineCapability {
    UID_0_VERIFIED,
    LIBSU_SHELL,
    ROOT_SERVICE_BINDER,
    SELINUX_INSPECTION,
}

data class RootEngineState(
    val status: RootVerificationStatus,
    val uid: Int? = null,
    val implementation: RootImplementation = RootImplementation.UNKNOWN,
    val versionEvidence: String? = null,
    val selinuxMode: String? = null,
    val capabilities: Set<RootEngineCapability> = emptySet(),
    val message: String = "",
)

@Singleton
class RootEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val validator: RootValidator,
    private val client: PrivilegedServiceClient,
    private val shell: RootLibsuShell,
    private val integrityGuard: GameIntegrityGuard,
) {
    private val operationMutex = Mutex()
    private val mutableState = MutableStateFlow(
        RootEngineState(
            status = RootVerificationStatus.DISCONNECTED,
            message = context.getString(R.string.root_engine_not_requested),
        ),
    )
    val state: StateFlow<RootEngineState> = mutableState.asStateFlow()

    suspend fun probe(forceRefresh: Boolean = false): RootProbeResult =
        operationMutex.withLock { probeLocked(forceRefresh) }

    suspend fun verifyAuthorization(): RootProbeResult = probe(forceRefresh = true)

    fun cachedVerifiedAuthorization(): RootProbeResult? =
        validator.cachedVerifiedAuthorization()

    suspend fun isAvailable(forceRefresh: Boolean = false): Boolean =
        probe(forceRefresh).available

    suspend fun execute(command: SystemCommand, timeoutMillis: Long): CommandResult =
        operationMutex.withLock {
            if (timeoutMillis !in 1..30_000) {
                return@withLock rejected(command, context.getString(R.string.root_engine_invalid_timeout))
            }
            integrityGuard.evaluateTargeting(command, context.packageName)?.let {
                return@withLock rejected(command, it.reason(context))
            }
            val allowed = if (command.isMutation) {
                RootCatalogWhitelist.canMutate(command)
            } else {
                RootCatalogWhitelist.canRead(command)
            }
            if (!allowed) {
                return@withLock rejected(command, context.getString(R.string.root_engine_operation_not_allowed))
            }

            val authorization = probeLocked(forceRefresh = false)
            if (!authorization.available || authorization.uid != 0) {
                return@withLock rejected(command, authorization.reason)
            }

            val usesLibsu = shell.supports(command)
            val result = if (usesLibsu) {
                shell.execute(command, timeoutMillis)
            } else {
                client.execute(command, rootChannel = true, timeout = timeoutMillis)
            }
            if (result.failureReason != null && (!usesLibsu || command == SystemCommand.Identity)) {
                validator.invalidate()
                mutableState.value = mutableState.value.copy(
                    status = RootVerificationStatus.ERROR,
                    uid = null,
                    implementation = RootImplementation.UNKNOWN,
                    versionEvidence = null,
                    selinuxMode = null,
                    message = result.failureReason,
                    capabilities = emptySet(),
                )
            }
            result
        }

    suspend fun releaseSession() = operationMutex.withLock {
        try {
            withContext(NonCancellable) {
                var releaseFailure: Exception? = null
                var releaseCancellation: CancellationException? = null
                try {
                    client.disconnect()
                } catch (cancelled: CancellationException) {
                    releaseCancellation = cancelled
                } catch (error: Exception) {
                    releaseFailure = error
                }
                try {
                    shell.release()
                } catch (cancelled: CancellationException) {
                    val priorCancellation = releaseCancellation
                    if (priorCancellation == null) releaseCancellation = cancelled
                    else priorCancellation.addSuppressed(cancelled)
                } catch (error: Exception) {
                    val priorFailure = releaseFailure
                    if (priorFailure == null) releaseFailure = error
                    else priorFailure.addSuppressed(error)
                }
                releaseCancellation?.let { cancelled ->
                    releaseFailure?.let { cancelled.addSuppressed(it) }
                    throw cancelled
                }
                releaseFailure?.let { throw it }
            }
            mutableState.value = RootEngineState(
                status = RootVerificationStatus.DISCONNECTED,
                message = context.getString(R.string.root_engine_released),
            )
        } catch (cancelled: CancellationException) {
            mutableState.value = RootEngineState(
                status = RootVerificationStatus.ERROR,
                message = context.getString(R.string.root_engine_release_cancelled),
            )
            throw cancelled
        } catch (error: Exception) {
            mutableState.value = RootEngineState(
                status = RootVerificationStatus.ERROR,
                message = context.getString(R.string.root_engine_release_failed),
            )
            throw error
        } finally {
            withContext(NonCancellable) { validator.invalidate() }
        }
    }

    private suspend fun probeLocked(forceRefresh: Boolean): RootProbeResult {
        mutableState.value = mutableState.value.copy(
            status = RootVerificationStatus.CONNECTING,
            message = context.getString(R.string.root_engine_verifying),
        )
        val result = try {
            validator.probe(forceRefresh)
        } catch (cancelled: CancellationException) {
            mutableState.value = RootEngineState(
                status = RootVerificationStatus.ERROR,
                message = context.getString(R.string.root_engine_verification_cancelled),
            )
            throw cancelled
        } catch (_: Exception) {
            RootProbeResult(
                available = false,
                uid = null,
                suBinaryPath = null,
                reason = context.getString(R.string.root_engine_verification_failed),
                status = RootVerificationStatus.ERROR,
            )
        }
        mutableState.value = stateFrom(result)
        return result
    }

    private fun stateFrom(result: RootProbeResult): RootEngineState {
        val capabilities = buildSet {
            if (result.uid == 0) {
                add(RootEngineCapability.UID_0_VERIFIED)
                add(RootEngineCapability.LIBSU_SHELL)
            }
            if (result.rootServiceAvailable) add(RootEngineCapability.ROOT_SERVICE_BINDER)
            if (result.selinuxMode != null) add(RootEngineCapability.SELINUX_INSPECTION)
        }
        return RootEngineState(
            status = result.status,
            uid = result.uid,
            implementation = result.implementation,
            versionEvidence = result.versionEvidence,
            selinuxMode = result.selinuxMode,
            capabilities = capabilities,
            message = result.reason,
        )
    }

    private fun rejected(command: SystemCommand, reason: String) = CommandResult(
        command, command.description, -1, "", reason, false, 0L,
        ExecutionChannel.NONE, reason,
    )
}
