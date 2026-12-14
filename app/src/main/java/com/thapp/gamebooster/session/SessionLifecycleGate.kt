package com.thapp.gamebooster.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SessionLifecycleGate {
    private val mutex = Mutex()
    private val mutableGeneration = MutableStateFlow(0L)
    val generation = mutableGeneration.asStateFlow()

    suspend fun <T> begin(block: suspend (Long) -> T): T = mutex.withLock {
        val next = mutableGeneration.value + 1
        mutableGeneration.value = next
        block(next)
    }

    suspend fun ifCurrent(expected: Long?, block: suspend () -> Unit): Boolean = mutex.withLock {
        if (expected != null && generation.value != expected) return@withLock false
        block()
        true
    }

    suspend fun finishIfCurrent(
        expected: Long?,
        onlyIfIdle: Boolean,
        isIdle: () -> Boolean,
        invalidateMeasurements: () -> Unit,
        block: suspend () -> Unit,
    ): Boolean = mutex.withLock {
        if (expected != null && generation.value != expected) return@withLock false
        if (onlyIfIdle && !isIdle()) return@withLock false
        invalidateMeasurements()
        block()
        true
    }

}
