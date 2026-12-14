package com.thapp.gamebooster.engines.dnd

import com.thapp.gamebooster.R

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

enum class DndMode(val interruptionFilter: Int) {
    PRIORITY_ONLY(NotificationManager.INTERRUPTION_FILTER_PRIORITY),
    ALARMS_ONLY(NotificationManager.INTERRUPTION_FILTER_ALARMS),
    TOTAL_SILENCE(NotificationManager.INTERRUPTION_FILTER_NONE),
}

data class DndState(
    val hasPolicyAccess: Boolean,
    val interruptionFilter: Int,
    val label: String,
) {
    val isKnown: Boolean
        get() = interruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN

    val isDndActive: Boolean
        get() = interruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
                interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS ||
                interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE
}

sealed interface DndResult {
    data class Applied(val previousFilter: Int, val currentFilter: Int) : DndResult
    data class AlreadyActive(val filter: Int) : DndResult
    data class Restored(val currentFilter: Int) : DndResult
    data object PolicyAccessMissing : DndResult
    data class VerificationFailed(val requestedFilter: Int, val observedFilter: Int) : DndResult
    data class Failed(val reason: String) : DndResult
}

fun buildPolicyAccessIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

@Singleton
class DndEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val notificationManager: NotificationManager?
        get() = context.getSystemService(NotificationManager::class.java)

    fun hasPolicyAccess(): Boolean = context.hasNotificationPolicyAccess()

    fun readState(): DndState {
        val manager = notificationManager
        val filter = manager?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        return DndState(
            hasPolicyAccess = manager?.isNotificationPolicyAccessGranted == true,
            interruptionFilter = filter,
            label = describeFilter(filter),
        )
    }

    suspend fun enable(mode: DndMode): DndResult {
        val manager = notificationManager ?: return DndResult.Failed(context.getString(R.string
            .legacy_message_notificationmanager_is_unavailable_16))
        if (!manager.isNotificationPolicyAccessGranted) return DndResult.PolicyAccessMissing

        val previous = manager.currentInterruptionFilter
        if (previous == mode.interruptionFilter) return DndResult.AlreadyActive(previous)
        if (previous == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
            return DndResult.Failed(context.getString(R.string
                .legacy_message_the_previous_do_not_disturb_state_is_unknown_restoratio_17))
        }

        return changeFilter(manager, mode.interruptionFilter) { observed ->
            DndResult.Applied(previousFilter = previous, currentFilter = observed)
        }
    }

    suspend fun enableIfUnchanged(
        mode: DndMode,
        expectedPrevious: Int,
    ): DndResult {
        val manager = notificationManager
            ?: return DndResult.Failed("NotificationManager unavailable")
        if (!manager.isNotificationPolicyAccessGranted)
            return DndResult.PolicyAccessMissing
        if (expectedPrevious == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
            return DndResult.Failed("Previous DND state is unknown")
        val observed = manager.currentInterruptionFilter
        if (observed != expectedPrevious)
            return DndResult.Failed("DND changed after the recorded snapshot")
        if (observed == mode.interruptionFilter)
            return DndResult.AlreadyActive(observed)
        return changeFilter(manager, mode.interruptionFilter) { applied ->
            DndResult.Applied(expectedPrevious, applied)
        }
    }

    suspend fun restore(previousFilter: Int): DndResult {
        val manager = notificationManager ?: return DndResult.Failed(context.getString(R.string
            .legacy_message_notificationmanager_is_unavailable_18))
        if (!manager.isNotificationPolicyAccessGranted) return DndResult.PolicyAccessMissing
        if (previousFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
            return DndResult.Failed(context.getString(R.string
                .legacy_message_the_previous_state_is_unknown_no_change_was_applied_19))
        }
        if (manager.currentInterruptionFilter == previousFilter) {
            return DndResult.Restored(previousFilter)
        }
        return changeFilter(manager, previousFilter) { observed -> DndResult.Restored(observed) }
    }

    private suspend fun changeFilter(
        manager: NotificationManager,
        requestedFilter: Int,
        onVerified: (Int) -> DndResult,
    ): DndResult {
        try {
            manager.setInterruptionFilter(requestedFilter)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (securityException: SecurityException) {
            return DndResult.PolicyAccessMissing
        } catch (throwable: Throwable) {
            return DndResult.Failed(throwable.message ?: context.getString(R.string
                .legacy_message_could_not_change_the_interruption_filter_20))
        }

        var observed = manager.currentInterruptionFilter
        var attempts = 0
        while (observed != requestedFilter && attempts < VERIFY_MAX_ATTEMPTS) {
            delay(VERIFY_DELAY_MILLIS)
            observed = manager.currentInterruptionFilter
            attempts++
        }
        return if (observed == requestedFilter) {
            onVerified(observed)
        } else {
            DndResult.VerificationFailed(requestedFilter = requestedFilter, observedFilter = observed)
        }
    }

    fun describeFilter(filter: Int): String {
        return when (filter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> context.getString(R.string
                .legacy_message_all_notifications_allowed_21)
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> context.getString(R.string
                .legacy_message_priority_only_22)
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> context.getString(R.string.legacy_message_alarms_only_23)
            NotificationManager.INTERRUPTION_FILTER_NONE -> context.getString(R.string.legacy_message_total_silence_24)
            else -> context.getString(R.string.legacy_message_unknown_25)
        }
    }

    private companion object {
        const val VERIFY_MAX_ATTEMPTS = 10
        const val VERIFY_DELAY_MILLIS = 50L
    }
}

internal fun Context.hasNotificationPolicyAccess(): Boolean =
    getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
