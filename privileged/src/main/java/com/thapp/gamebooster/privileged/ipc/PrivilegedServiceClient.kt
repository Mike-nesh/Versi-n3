package com.thapp.gamebooster.privileged.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.command.CommandResult
import com.thapp.gamebooster.privileged.command.CommandWire
import com.thapp.gamebooster.privileged.command.ExecutionChannel
import com.thapp.gamebooster.privileged.command.SystemCommand
import com.topjohnwu.superuser.ipc.RootService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
class PrivilegedServiceClient @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val root = RootConnection()
    private val operationMutex = Mutex()

    suspend fun execute(
        command: SystemCommand,
        rootChannel: Boolean,
        timeout: Long,
    ): CommandResult = operationMutex.withLock {
        require(timeout in 1..30_000)
        val started = SystemClock.elapsedRealtime()
        if (!rootChannel) {
            val reason = "Legacy Binder client is unavailable. Use verified ADB Shell."
            return@withLock CommandResult(
                command, command.description, -1, "", reason, false,
                SystemClock.elapsedRealtime() - started,
                ExecutionChannel.NONE, reason,
            )
        }
        return try {
            val service = root.connectRootService()
            val result = withContext(Dispatchers.IO) {
                service.execute(CommandWire.encode(command), timeout)
            }
            require(result.size == 4) { "Incomplete Binder response" }
            CommandResult(
                command, command.description, result[0].toInt(),
                result[1], result[2], result[3].toBoolean(),
                SystemClock.elapsedRealtime() - started,
                ExecutionChannel.ROOT, null,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            CommandResult(
                command, command.description, -1, "",
                error.message.orEmpty(), false,
                SystemClock.elapsedRealtime() - started,
                ExecutionChannel.ROOT,
                error.message ?: context.getString(R.string.ipc_failed),
            )
        }
    }

    suspend fun disconnect() = operationMutex.withLock {
        root.disconnect()
    }

    private inner class RootConnection {
        private val mutex = Mutex()
        @Volatile
        private var service: ICommandService? = null
        @Volatile
        private var connection: ServiceConnection? = null

        suspend fun connectRootService(): ICommandService = mutex.withLock {
            service?.takeIf { it.asBinder().pingBinder() }?.let {
                return@withLock it
            }
            val ready = CompletableDeferred<ICommandService>()
            val next = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (connection === this) {
                        ready.complete(ICommandService.Stub.asInterface(binder))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    if (connection === this) service = null
                }

                override fun onNullBinding(name: ComponentName) {
                    if (connection === this) {
                        ready.completeExceptionally(
                            IllegalStateException(context.getString(R.string.ipc_null_binding)))
                    }
                }

                override fun onBindingDied(name: ComponentName) {
                    if (connection === this) {
                        service = null
                        ready.completeExceptionally(
                            IllegalStateException(context.getString(R.string.ipc_service_died)))
                    }
                }
            }
            try {
                withContext(Dispatchers.Main) {
                    connection?.let { RootService.unbind(it) }
                    connection = next
                    RootService.bind(Intent(context, TypedRootService::class.java), next)
                }
                val bound = withTimeoutOrNull(5000L) { ready.await() }
                    ?: throw IllegalStateException(context.getString(R.string.ipc_failed))
                service = bound
                bound
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable + Dispatchers.Main) {
                    runCatching { RootService.unbind(next) }
                    connection = null
                }
                throw cancelled
            } catch (error: Exception) {
                withContext(NonCancellable + Dispatchers.Main) {
                    runCatching { RootService.unbind(next) }
                    connection = null
                }
                throw error
            }
        }

        suspend fun disconnect() = mutex.withLock {
            val current = connection
            service = null
            connection = null
            if (current != null) {
                withContext(NonCancellable + Dispatchers.Main) {
                    RootService.unbind(current)
                }
            }
        }
    }
}
