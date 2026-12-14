@file:Suppress("TooGenericExceptionCaught")

package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.operation.CatalogExecutionPolicy
import com.thapp.gamebooster.core.operation.OperationDescriptor
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.operation.OperationRegistry
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbPairingState
import com.thapp.gamebooster.presentation.catalog.catalogText
import com.thapp.gamebooster.privileged.command.SystemCommand
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private data class ExtendedPrecheckArgs(
    val number: Int,
    val pkg: String,
    val value: String?,
    val manualConfirmed: Boolean,
)

private val EXTENDED_SHELL_TIMEOUT = 30.seconds

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ExtendedSessionEntryPoint {
    fun extendedCoordinator(): ExtendedSessionCoordinator
    fun extendedShellOps(): ExtendedShellOps
}

internal fun SessionTuningEngine.extendedEntryPoint(): ExtendedSessionEntryPoint? = runCatching {
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        ExtendedSessionEntryPoint::class.java,
    )
}.getOrNull()

internal fun SessionTuningEngine.hasExtendedPendingRecovery(): Boolean =
    extendedEntryPoint()?.extendedCoordinator()?.hasPendingRecovery() == true

internal suspend fun SessionTuningEngine.restoreExtendedRecovery(): Boolean {
    val coordinator = extendedEntryPoint()?.extendedCoordinator() ?: return true
    return coordinator.restoreAll(nonRootRecoveryMode())
}

@android.annotation.SuppressLint("UseKtx")
internal suspend fun SessionTuningEngine.executeExtendedShell(
    number: Int,
    pkg: String,
    value: String? = null,
    manualConfirmed: Boolean = false,
): OperationReport = withContext(Dispatchers.IO + NonCancellable) {
    val operation = requireNotNull(OperationId.fromLegacyNumber(number))
    val descriptor = OperationRegistry.get(operation)
    val title = context.catalogText(descriptor.advertisedTitle)
    invalidateMeasurements()
    withTimeoutOrNull(EXTENDED_SHELL_TIMEOUT) {
        mutex.withLock {
            runCatching {
                val args = ExtendedPrecheckArgs(number, pkg, value, manualConfirmed)
                val blocked = checkExtendedPreconditions(args, descriptor, title)
                if (blocked != null) {
                    blocked.also(::publishOperationReport)
                } else {
                    persistExtendedChannelState(pkg)
                    val previousActionNumber = store.activeActionNumber
                    store.activeActionNumber = number
                    val report = try {
                        epCoordinator().withActionNumber(number) {
                            dispatchExtendedOperation(operation, pkg, value, title)
                        }
                    } finally {
                        store.activeActionNumber = previousActionNumber
                    }
                    report.also(::publishOperationReport)
                }
            }.getOrElse { error ->
                OperationReport.notExecuted(
                    title,
                    "ExtendedShell",
                    error.message ?: context.getString(R.string.session_message_the_setting_was_not_completed_23),
                    verificationStatus = VerificationStatus.FAILED,
                ).also(::publishOperationReport)
            }
        }
    } ?: OperationReport.notExecuted(
        title,
        "ExtendedShell",
        context.getString(R.string.session_message_application_timed_out_check_pending_recovery_before_try_25),
        verificationStatus = VerificationStatus.FAILED,
    )
}

private fun SessionTuningEngine.epCoordinator(): ExtendedSessionCoordinator =
    requireNotNull(extendedEntryPoint()).extendedCoordinator()

private suspend fun SessionTuningEngine.checkExtendedPreconditions(
    args: ExtendedPrecheckArgs,
    descriptor: OperationDescriptor,
    title: String,
): OperationReport? {
    val denied = compatibility.deny(args.number, args.pkg, args.value, selectedMode)
    val manualBlocked = CatalogExecutionPolicy.requiresManualConfirmation(descriptor) && !args.manualConfirmed
    val vipBlocked = descriptor.requiresVip && !vip.isVipEffectiveAfterRestore()
    channel = selectedMode
    val channelReady = isExtendedChannelReady()
    return when {
        denied != null -> denied
        manualBlocked -> OperationReport.notExecuted(
            title,
            "Manual Confirmation",
            context.getString(R.string.session_message_confirm_the_manual_setting_warning_1),
            verificationStatus = VerificationStatus.NOT_VERIFIED,
        )
        vipBlocked -> OperationReport.notExecuted(
            title,
            context.getString(R.string.session_message_vip_validation_7),
            context.getString(R.string.session_message_active_vip_is_required_to_apply_privileged_settings_8),
            verificationStatus = VerificationStatus.REQUIRES_VIP,
        )
        !channelReady -> OperationReport.notExecuted(
            title,
            "Privileged Channel",
            context.getString(R.string.session_message_select_or_authorize_shell_or_root_normal_mode_9),
            verificationStatus = VerificationStatus.REQUIRES_SHELL,
        )
        else -> null
    }
}

internal suspend fun SessionTuningEngine.isExtendedChannelReady(): Boolean = when (channel) {
    AuthorizationMode.ROOT_DIRECT -> root.isAvailable()
    AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS ->
        adbPairing.pairingState.value is AdbPairingState.Connected && adbTunnel.isTunnelTransportOperational()
    else -> false
}

@android.annotation.SuppressLint("UseKtx")
private fun SessionTuningEngine.persistExtendedChannelState(pkg: String) {
    val persistedPkg = if (pkg == SessionTuningEngine.DEFAULT_PACKAGE && sessionPackage() != null) {
        sessionPackage().orEmpty()
    } else {
        pkg
    }
    prefs.edit().putString("package", persistedPkg).putString("channel", channel.name).apply()
}

private suspend fun SessionTuningEngine.dispatchExtendedOperation(
    operation: OperationId,
    pkg: String,
    value: String?,
    title: String,
): OperationReport {
    val ep = extendedEntryPoint()
        ?: return OperationReport.notExecuted(
            title,
            "ExtendedShell",
            context.getString(R.string.phase6_reason_node_incompatible),
            verificationStatus = VerificationStatus.NOT_SUPPORTED,
        )
    return ep.extendedShellOps().executeExtendedShellAction(
        op = operation,
        pkg = pkg,
        value = value,
        mode = channel,
        runner = { cmd: SystemCommand, m: AuthorizationMode -> ep.extendedCoordinator().runCommand(cmd, m) },
        tx = { changes -> transaction.applyTuningChanges(changes, boot()) },
    ) ?: OperationReport.notExecuted(
        title,
        "ExtendedShell",
        context.getString(R.string.phase6_reason_node_incompatible),
        verificationStatus = VerificationStatus.NOT_SUPPORTED,
    )
}
