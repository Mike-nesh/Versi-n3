package com.thapp.gamebooster.core.net

import java.util.concurrent.atomic.AtomicReference

class OneShotScopeLease<T : Any> {
    private val prepared = AtomicReference<T?>(null)

    fun publishLeaseScope(scope: T) {
        prepared.set(scope)
    }

    fun consume(scope: T): Boolean = prepared.compareAndSet(scope, null)

    fun revokeScopeLease() {
        prepared.set(null)
    }
}
