package com.thapp.gamebooster.privileged.ipc

import android.content.Context
import com.thapp.gamebooster.privileged.R
import android.os.Binder
import com.thapp.gamebooster.privileged.command.CommandWire
import kotlinx.coroutines.runBlocking

internal open class CommandServiceBinder(private val context: Context) : ICommandService.Stub() {
    private val ownerUid = context.applicationInfo.uid

    @Synchronized override fun execute(command: ByteArray, timeoutMillis: Long): Array<String> {
        check(Binder.getCallingUid() == ownerUid) { context.getString(R.string.ipc_unauthorized) }
        return try {
            check(android.os.Process.myUid() == 0) { context.getString(R.string.ipc_root_required) }
            val decoded = CommandWire.decode(command)
            check(!decoded.requiresRoot || android.os.Process.myUid() == 0) { context.getString(R.string.ipc_root_required) }
            require(timeoutMillis in 1..30_000)
            val result = runBlocking { kotlinx.coroutines.withTimeoutOrNull(timeoutMillis) {
                CommandRuntime.execute(decoded, timeoutMillis, context)
            } }
            if (result == null) arrayOf("-1", "", context.getString(R.string.ipc_timeout), "true")
            else arrayOf(result.exitCode.toString(), result.stdout, result.stderr, "false")
        } catch (error: CommandDiagnostic) {
            arrayOf("-1", "", context.getString(error.resourceId, *error.arguments), "false")
        } catch (error: Exception) {
            arrayOf("-1", "", error.message.orEmpty().take(1024), "false")
        }
    }
    override fun destroy() {
        check(Binder.getCallingUid() in setOf(ownerUid, 0))
        kotlin.system.exitProcess(0)
    }
}

internal class CommandDiagnostic(val resourceId: Int, vararg val arguments: Any?) : IllegalStateException()
