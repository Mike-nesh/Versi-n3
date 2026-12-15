package com.thapp.gamebooster.ui.adb

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.ipc.LocalSocketClientAdapter
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class DaemonToolsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val socket: LocalSocketClientAdapter,
) : ViewModel() {
    private val mutableResults = MutableStateFlow<Map<String, String>>(emptyMap())
    val results = mutableResults.asStateFlow()
    private val mutableBusy = MutableStateFlow<String?>(null)
    val busy = mutableBusy.asStateFlow()

    internal fun send(tool: DaemonTool, values: Map<String, String>) {
        if (mutableBusy.value != null) return
        val payload = buildPayload(tool, values)
        if (payload == null) {
            publish(tool.id, context.getString(R.string.daemon_tools_invalid))
            return
        }
        viewModelScope.launch {
            mutableBusy.value = tool.id
            try {
                publish(tool.id, describe(tool, payload))
            } finally {
                mutableBusy.value = null
            }
        }
    }

    private suspend fun describe(tool: DaemonTool, payload: String): String = try {
        val reply = socket.sendCommand(tool.subsystemId, tool.opcode, payload)
        when {
            !reply.successful -> context.getString(R.string.daemon_tools_rejected, reply.statusText)
            reply.body.isBlank() -> context.getString(R.string.common_done)
            else -> reply.body
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: IOException) {
        context.getString(R.string.daemon_tools_error, error.javaClass.simpleName)
    } catch (error: IllegalStateException) {
        context.getString(R.string.daemon_tools_error, error.javaClass.simpleName)
    } catch (error: SecurityException) {
        context.getString(R.string.daemon_tools_error, error.javaClass.simpleName)
    } catch (error: IllegalArgumentException) {
        context.getString(R.string.daemon_tools_error, error.javaClass.simpleName)
    }

    private fun publish(id: String, text: String) {
        mutableResults.value = mutableResults.value + (id to text)
    }

    private fun buildPayload(tool: DaemonTool, values: Map<String, String>): String? {
        val entered = tool.fields.mapNotNull { field ->
            values[field.key]?.trim()?.takeIf { it.isNotEmpty() }?.let { field.key to it }
        }
        val pairs = tool.fixed + entered
        val clean = pairs.none { (_, value) -> value.any { it == ';' || it == '=' || it.code < SPACE } }
        val payload = pairs.joinToString(";") { (key, value) -> "$key=$value" }
        val fits = payload.toByteArray(Charsets.UTF_8).size <= NativeIpcBridge.MAX_CONTROL_PAYLOAD_BYTES
        return payload.takeIf { pairs.isNotEmpty() && clean && fits }
    }

    private companion object {
        const val SPACE = 0x20
    }
}
