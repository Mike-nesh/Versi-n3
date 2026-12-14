package com.thapp.gamebooster.engines.guard

import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.presentation.AppStrings
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Singleton
class PostOptimizeGuardTimer @Inject constructor(
    private val strings: AppStrings,
    dispatcherProvider: DispatcherProvider,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcherProvider.default)
    private val lock = Any()
    private val jobs = linkedMapOf<String, Job>()

    fun scheduleRollback(ticketId: String, timeoutMillis: Long, onElapsed: () -> Unit) {
        require(ticketId.isNotBlank())
        require(timeoutMillis > 0L)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(timeoutMillis)
            val claimed = synchronized(lock) { jobs.remove(ticketId) != null }
            if (claimed) onElapsed()
        }
        synchronized(lock) {
            check(ticketId !in jobs) { strings.get(R.string.lowlevel_message_a_pending_timer_cannot_be_replaced_29) }
            jobs[ticketId] = job
        }
        job.start()
    }

    fun confirmGuardTicket(ticketId: String): Boolean = cancelGuardTicket(ticketId)

    fun cancelGuardTicket(ticketId: String): Boolean {
        val job = synchronized(lock) { jobs.remove(ticketId) } ?: return false
        job.cancel()
        return true
    }
}
