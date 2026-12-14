package com.thapp.gamebooster.ads.bridge

internal class SdkInitializationQueue {
    private val lock = Any()
    private var ready = false
    private var starting = false
    private val waiters = mutableListOf<(Boolean) -> Unit>()

    fun join(onComplete: (Boolean) -> Unit): Boolean {
        synchronized(lock) {
            if (!ready) {
                waiters += onComplete
                if (starting) return false
                starting = true
                return true
            }
        }
        onComplete(true)
        return false
    }

    fun completeSdkInitialization(success: Boolean) {
        val callbacks = synchronized(lock) {
            ready = success
            starting = false
            waiters.toList().also { waiters.clear() }
        }
        callbacks.forEach { callback -> runCatching { callback(success) } }
    }
}
