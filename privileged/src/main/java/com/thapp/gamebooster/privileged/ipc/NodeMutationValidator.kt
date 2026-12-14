package com.thapp.gamebooster.privileged.ipc

import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.command.*

internal object NodeMutationValidator {
    suspend fun validate(value: SettingValue, timeout: Long) {
        val path = value.key.raw
        val leaf = path.substringAfterLast('/')
        if (leaf == "power_policy") {
            val raw = read(path, timeout).replace("[", "").replace("]", "")
            if (value.raw !in raw.split(Regex("\\s+"))) throw CommandDiagnostic(R.string.ipc_diagnostic_7)
            return
        }
        val choicesLeaf = when (leaf) {
            "scaling_governor" -> "scaling_available_governors"
            "governor" -> "available_governors"
            "scaling_min_freq", "scaling_max_freq" -> "scaling_available_frequencies"
            "min_freq", "max_freq" -> "available_frequencies"
            else -> return
        }
        val choices = read(path.substringBeforeLast('/') + "/" + choicesLeaf, timeout)
        if (value.raw !in choices.split(Regex("\\s+"))) throw CommandDiagnostic(R.string.ipc_diagnostic_7)
        val otherLeaf = when (leaf) {
            "scaling_min_freq" -> "scaling_max_freq"
            "scaling_max_freq" -> "scaling_min_freq"
            "min_freq" -> "max_freq"
            "max_freq" -> "min_freq"
            else -> return
        }
        val other = read(path.substringBeforeLast('/') + "/" + otherLeaf, timeout).toLong()
        val requested = value.raw.toLong()
        val crossed = if (leaf.endsWith("min_freq")) requested > other else requested < other
        if (crossed) throw CommandDiagnostic(R.string.ipc_diagnostic_8)
    }
    private suspend fun read(path: String, timeout: Long): String {
        val result = CommandRuntime.execute(SystemCommand.ReadNode(NodePath.of(path)), timeout)
        if (result == null || result.exitCode != 0) throw CommandDiagnostic(R.string.ipc_diagnostic_9)
        return result.stdout.trim()
    }
}
