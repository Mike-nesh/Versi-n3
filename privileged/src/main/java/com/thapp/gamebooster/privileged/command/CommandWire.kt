package com.thapp.gamebooster.privileged.command

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

object CommandWire {

    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean,
    )

    fun encode(command: SystemCommand): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeInt(WIRE_VERSION)
            val parts = when (command) {
                SystemCommand.HardwareInventory -> listOf("inspection", "hardware")
                SystemCommand.RootVersion -> listOf("inspection", "root_version")
                is SystemCommand.InspectCapability -> listOf("capability", command.query.name)
                is SystemCommand.ReadValue -> listOf("read", command.key.raw)
                is SystemCommand.ApplyValue -> listOf("apply", command.value.key.raw, command.value.raw)
                is SystemCommand.RestoreValue -> listOf("restore", command.value.key.raw, command.value.raw)
                is SystemCommand.StartNativeDaemon ->
                    listOf("native_daemon", command.abi, command.clientUid.toString())
                is SystemCommand.ReadNode -> listOf("node", command.path.value)
                is SystemCommand.ListNodes -> listOf("list", command.directory.name)
                is SystemCommand.NetpolicyRestrict -> listOf("netpolicy", command.uid.toString(), command.restrict.toString())
                is SystemCommand.AppOpControl -> listOf("appop", command.kind.name, command.pkg.value)
                is SystemCommand.WifiControl -> listOf("wifictl", command.action.name)
                is SystemCommand.MaintenanceAction -> listOf("maint", command.kind.name, command.pkg?.value.orEmpty())
                is SystemCommand.ProcessAffinity -> listOf("affinity", command.pid.toString(), command.startTick, command.maskHex.orEmpty())
                is SystemCommand.ProcessPriority -> listOf("priority", command.pid.toString(), command.startTick, command.nice?.toString().orEmpty())
                else -> listOf("query", when (command) {
                    is SystemCommand.SurfaceLatency -> "dumpsys SurfaceFlinger --latency '${command.layer}'"
                    else -> CommandArguments.of(command).joinToString(" ")
                })
            }
            out.writeInt(parts.size)
            parts.forEach(out::writeUTF)
        }
    }.toByteArray()

    fun decode(bytes: ByteArray): SystemCommand {
        require(bytes.size in 1..8192)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt().also { require(it in MIN_WIRE_VERSION..WIRE_VERSION) }
            val size = input.readInt().also { require(it in 2..4) }
            val p = List(size) { input.readUTF() }
            require(input.available() == 0)
            when (p[0]) {
                "inspection" -> { require(size == 2); when (p[1]) {
                    "hardware" -> SystemCommand.HardwareInventory
                    "root_version" -> SystemCommand.RootVersion
                    else -> error("Unknown inspection")
                } }
                "capability" -> { require(size == 2); SystemCommand.InspectCapability(CapabilityQuery.valueOf(p[1])) }
                "read" -> { require(size == 2); SystemCommand.ReadValue(SettingKey.of(p[1])) }
                "apply", "restore" -> {
                    require(size == 3)
                    val value = SettingValue.of(SettingKey.of(p[1]), p[2])
                    if (p[0] == "apply") SystemCommand.ApplyValue(value) else SystemCommand.RestoreValue(value)
                }
                "node" -> { require(size == 2); SystemCommand.ReadNode(NodePath.of(p[1])) }
                "list" -> { require(size == 2); SystemCommand.ListNodes(SystemCommand.Directory.valueOf(p[1])) }
                "native_daemon" -> {
                    require(version >= NATIVE_DAEMON_WIRE_VERSION && size == 3)
                    SystemCommand.StartNativeDaemon(p[1], p[2].toInt())
                }
                "netpolicy" -> {
                    require(size == 3 && p[2] in setOf("true", "false"))
                    SystemCommand.NetpolicyRestrict(p[1].toInt(), p[2].toBoolean())
                }
                "appop" -> {
                    require(size == 3)
                    SystemCommand.AppOpControl(SystemCommand.AppOpControl.Kind.valueOf(p[1]), PackageName.of(p[2]))
                }
                "wifictl" -> {
                    require(size == 2)
                    SystemCommand.WifiControl(SystemCommand.WifiControl.Action.valueOf(p[1]))
                }
                "maint" -> {
                    require(size == 3)
                    SystemCommand.MaintenanceAction(
                        SystemCommand.MaintenanceAction.Kind.valueOf(p[1]),
                        p[2].takeIf { it.isNotEmpty() }?.let(PackageName::of),
                    )
                }
                "affinity" -> {
                    require(size == 4)
                    SystemCommand.ProcessAffinity(p[1].toInt(), p[2], p[3].takeIf { it.isNotEmpty() })
                }
                "priority" -> {
                    require(size == 4)
                    SystemCommand.ProcessPriority(p[1].toInt(), p[2], p[3].takeIf { it.isNotEmpty() }?.toInt())
                }
                "query" -> { require(size == 2); requireNotNull(CommandParser.parse(p[1])).also { require(!it.isMutation) } }
                else -> error("Unknown command kind")
            }
        }
    }

    fun encodeResult(result: Result): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeInt(RESULT_VERSION)
            out.writeInt(result.exitCode)
            out.writeBoolean(result.timedOut)
            writeField(out, result.stdout)
            writeField(out, result.stderr)
        }
    }.toByteArray()

    fun decodeResult(bytes: ByteArray): Result {
        require(bytes.size in 1..MAX_RESULT_BYTES)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == RESULT_VERSION)
            val exitCode = input.readInt()
            val timedOut = input.readBoolean()
            val stdout = readField(input)
            val stderr = readField(input)
            require(input.available() == 0)
            Result(exitCode, stdout, stderr, timedOut)
        }
    }

    private fun writeField(out: DataOutputStream, value: String) {
        val encoded = value.toByteArray(Charsets.UTF_8)
        require(encoded.size <= MAX_RESULT_FIELD_BYTES)
        out.writeInt(encoded.size)
        out.write(encoded)
    }

    private fun readField(input: DataInputStream): String {
        val length = input.readInt()
        require(length in 0..MAX_RESULT_FIELD_BYTES && length <= input.available())
        val encoded = ByteArray(length)
        input.readFully(encoded)
        return String(encoded, Charsets.UTF_8)
    }

    private const val MIN_WIRE_VERSION = 1
    private const val WIRE_VERSION = 2
    private const val NATIVE_DAEMON_WIRE_VERSION = 2
    private const val RESULT_VERSION = 1
    private const val MAX_RESULT_FIELD_BYTES = 262_144
    private const val MAX_RESULT_BYTES = 786_432
}
