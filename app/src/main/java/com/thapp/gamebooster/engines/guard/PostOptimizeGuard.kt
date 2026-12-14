package com.thapp.gamebooster.engines.guard

import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.presentation.AppStrings
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface PostOptimizeGuardState {
    data object Idle : PostOptimizeGuardState
    data class Active(
        val actionId: String,
        val actionLabel: String,
        val startedAtMillis: Long,
        val deadlineMillis: Long,
        val ticketId: String = actionId,
    ) : PostOptimizeGuardState {
        fun remainingMillis(nowMillis: Long): Long = (deadlineMillis - nowMillis).coerceAtLeast(0L)
    }

    data class RollbackExecuted(
        val actionId: String,
        val reason: String,
        val executedAtMillis: Long,
    ) : PostOptimizeGuardState

    data class Confirmed(val actionId: String, val confirmedAtMillis: Long) : PostOptimizeGuardState
}

@Singleton
@Suppress("TooGenericExceptionCaught")
class PostOptimizeGuard @Inject constructor(
    private val strings: AppStrings,
    private val guardTimer: PostOptimizeGuardTimer,
    dispatcherProvider: DispatcherProvider,
) {
    private data class Pending(
        val active: PostOptimizeGuardState.Active,
        val rollback: suspend () -> String,
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcherProvider.default)
    private val registry = PendingRollbackRegistry<Pending>(strings)
    private val stateLock = Any()
    private val mutableState = MutableStateFlow<PostOptimizeGuardState>(PostOptimizeGuardState.Idle)
    val state: StateFlow<PostOptimizeGuardState> = mutableState.asStateFlow()
    private val mutablePending = MutableStateFlow<List<PostOptimizeGuardState.Active>>(emptyList())
    val pendingGuards: StateFlow<List<PostOptimizeGuardState.Active>> = mutablePending.asStateFlow()

    fun begin(
        actionId: String,
        actionLabel: String,
        onRollback: suspend () -> String,
        windowMillis: Long = DEFAULT_WINDOW_MILLIS,
    ) {
        require(actionId.isNotBlank())
        require(windowMillis in 1L..MAX_WINDOW_MILLIS)
        val now = System.currentTimeMillis()
        val ticket = UUID.randomUUID().toString()
        val active = PostOptimizeGuardState.Active(actionId, actionLabel, now, now + windowMillis, ticket)
        synchronized(stateLock) {
            registry.register(ticket, Pending(active, onRollback))
            publish(active)
            guardTimer.scheduleRollback(ticket, windowMillis) { expire(ticket) }
        }
    }

    private fun expire(ticketId: String) {
        val entry = synchronized(stateLock) {
            val claimed = registry.take(ticketId) ?: return
            publish(null)
            claimed
        }
        scope.launch {
            val result = try {
                strings.get(
                    R.string.policy_message_recovery_callback_completed_verify_the_setting_1_s_17,
                    entry.rollback(),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                strings.get(
                    R.string.policy_message_recovery_callback_failed_1_s_manual_review_required_18,
                    exception.message ?: exception.javaClass.simpleName,
                )
            }
            synchronized(stateLock) {
                publish(
                    PostOptimizeGuardState.RollbackExecuted(
                        entry.active.actionId,
                        result,
                        System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    fun confirmPostOptimizeGuard() {
        val ticket = (mutableState.value as? PostOptimizeGuardState.Active)?.ticketId ?: return
        confirmPostOptimizeGuard(ticket)
    }

    fun confirmPostOptimizeGuard(ticketId: String): Boolean = synchronized(stateLock) {
        val entry = registry.take(ticketId) ?: return@synchronized false
        guardTimer.confirmGuardTicket(ticketId)
        publish(PostOptimizeGuardState.Confirmed(entry.active.actionId, System.currentTimeMillis()))
        true
    }

    fun revertNow(): Boolean {
        val ticket = (mutableState.value as? PostOptimizeGuardState.Active)?.ticketId ?: return false
        return revertNow(ticket)
    }

    fun revertNow(ticketId: String): Boolean {
        if (!synchronized(stateLock) { registry.contains(ticketId) }) return false
        guardTimer.cancelGuardTicket(ticketId)
        expire(ticketId)
        return true
    }

    fun cancelPostOptimizeGuard() = synchronized(stateLock) { publish(null) }
    fun reset() = cancelPostOptimizeGuard()

    private fun publish(event: PostOptimizeGuardState?) {
        val active = registry.readPendingRollbackEntries().values.map { it.active }.sortedBy { it.deadlineMillis }
        mutablePending.value = active
        mutableState.value = active.firstOrNull() ?: event ?: PostOptimizeGuardState.Idle
    }

    companion object {
        const val DEFAULT_WINDOW_MILLIS = 5 * 60 * 1000L
        const val MAX_WINDOW_MILLIS = 24 * 60 * 60 * 1000L
    }
}
