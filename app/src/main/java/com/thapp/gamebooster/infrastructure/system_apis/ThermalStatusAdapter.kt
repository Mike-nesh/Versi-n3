package com.thapp.gamebooster.infrastructure.system_apis

import android.content.Context
import android.os.Build
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

@Singleton
class ThermalStatusAdapter @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun current(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            context.getSystemService(PowerManager::class.java)?.currentThermalStatus
        }.getOrNull()
    }

    fun changes(): Flow<Int?> = callbackFlow {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val manager = context.getSystemService(PowerManager::class.java)
        if (manager == null) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            trySend(status)
        }
        val registered = runCatching {
            manager.addThermalStatusListener(context.mainExecutor, listener)
        }.isSuccess
        trySend(current())
        if (registered) {
            awaitClose {
                runCatching { manager.removeThermalStatusListener(listener) }
            }
        } else {
            close()
        }
    }.conflate()
}
