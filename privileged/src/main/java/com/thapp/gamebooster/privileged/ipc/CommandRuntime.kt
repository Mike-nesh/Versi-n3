package com.thapp.gamebooster.privileged.ipc

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.command.*
import com.thapp.gamebooster.privileged.root.BoundedProcess
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object CommandRuntime {
    suspend fun execute(
        command: SystemCommand,
        timeout: Long,
        context: Context? = null,
    ): BoundedProcess.Result? {
        require(timeout in 1..30_000)
        if (command is SystemCommand.StartNativeDaemon) {
            return startNativeDaemon(
                requireNotNull(context) { "Privileged application context is required." },
                command,
            )
        }
        when (command) {
            is SystemCommand.ProcessAffinity -> return CommandProcessControl.handleAffinity(command, timeout)
            is SystemCommand.ProcessPriority -> return CommandProcessControl.handlePriority(command, timeout)
            is SystemCommand.WifiControl -> return CommandProcessControl.handleWifiControl(command, timeout)
            is SystemCommand.MaintenanceAction -> return CommandProcessControl.handleMaintenance(command, timeout)
            else -> Unit
        }
        if (command == SystemCommand.HardwareInventory) return BoundedProcess.Result(0, HardwareInventoryReader.capture(), "")
        if (command == SystemCommand.RootVersion) {
            val path = com.thapp.gamebooster.privileged.root.RootIdentity.findSu() ?: "su"
            return BoundedProcess.runBoundedProcess(listOf(path, "-v"), timeout, 4096)
        }
        val value = when (command) {
            is SystemCommand.ApplyValue -> command.value
            is SystemCommand.RestoreValue -> command.value
            else -> null
        }
        val node = when (command) {
            is SystemCommand.ReadNode -> command.path
            is SystemCommand.ReadValue -> (command.key as? SettingKey.Node)?.path
            else -> (value?.key as? SettingKey.Node)?.path
        }
        if (node != null) {
            val process = com.thapp.gamebooster.core.command.TuningSpec.processScoreKey.matchEntire(node.value)
            if (process != null) {
                val (pid, startTick) = process.destructured
                return withContext(Dispatchers.IO) {
                    val dir = File("/proc/$pid")
                    val ended = BoundedProcess.Result(0, com.thapp.gamebooster.core.command.TuningSpec.PROCESS_ENDED, "")

                    if (value == null && android.os.Process.myUid() == 0) {
                        try {
                            Os.stat(dir.path)
                        } catch (error: android.system.ErrnoException) {
                            if (error.errno == OsConstants.ENOENT) return@withContext ended
                            throw error
                        }
                    }

                    java.io.RandomAccessFile(File(dir, "oom_score_adj"), if (value == null) "r" else "rw").use { score ->
                        val stat = File(dir, "stat").readText()
                        val observed = stat.substringAfterLast(") ", "").split(' ').getOrNull(19)
                        check(observed?.toULongOrNull() != null) { "Unreadable process identity" }
                        if (value == null && observed != startTick) return@withContext ended
                        check(observed == startTick) { "Process identity changed" }
                        if (value == null) BoundedProcess.Result(0, score.readLine().orEmpty(), "")
                        else {
                            score.writeBytes(value.raw)
                            BoundedProcess.Result(0, value.raw, "")
                        }
                    }
                }
            }
            val file = File(node.value)
            if (!file.exists()) throw CommandDiagnostic(R.string.ipc_diagnostic_0, node.value)
            val real = file.canonicalPath
            if (
                !CanonicalNodePolicy.acceptsResolvedNodePath(node, real)
            ) throw CommandDiagnostic(R.string.ipc_diagnostic_1)
            if (!File(real).canRead()) throw CommandDiagnostic(R.string.ipc_diagnostic_2)
            if (value == null) return BoundedProcess.runBoundedProcess(listOf("/system/bin/cat", real), timeout)
            if (!File(real).canWrite()) throw CommandDiagnostic(R.string.ipc_diagnostic_3)
            if (command is SystemCommand.ApplyValue) NodeMutationValidator.validate(value, timeout)
            return BoundedProcess.collectProcessOutput(timeout, inputBytes = value.raw.toByteArray(Charsets.UTF_8)) {
                ProcessBuilder("/system/bin/tee", real).start()
            }
        }
        if (command is SystemCommand.ListNodes) {
            val dir = command.directory
            val file = File(dir.path)
            if (!file.isDirectory) throw CommandDiagnostic(R.string.ipc_diagnostic_4)
            val real = file.canonicalPath
            if (real != dir.path && !real.startsWith("/sys/devices/")) throw CommandDiagnostic(R.string.ipc_diagnostic_5)
            val names = requireNotNull(file.list()).filter { Regex(dir.pattern).matches(it) }.sorted()
            if (names.size > 512) throw CommandDiagnostic(R.string.ipc_diagnostic_6)
            val output = names.joinToString("\n") { if (dir.absolute) "${dir.path}/$it" else it }
            check(output.length <= 65_536)
            return BoundedProcess.Result(0, output, "")
        }
        val args = CommandArguments.of(command).toMutableList()
        args[0] = "/system/bin/${args[0]}"
        if (command is SystemCommand.ReadValue && command.key.raw == "radio:bluetooth") {
            return BoundedProcess.collectProcessOutput(
                timeout, stdoutLinePattern = Regex("(?i)^[ \\t]*state:[ \\t]*(ON|OFF)[ \\t]*$")
            ) {
                ProcessBuilder(args).start()
            }
        }
        return BoundedProcess.runBoundedProcess(args, timeout)
    }

    private suspend fun startNativeDaemon(
        context: Context,
        command: SystemCommand.StartNativeDaemon,
    ): BoundedProcess.Result = withContext(Dispatchers.IO) {
        val coroutineContext = currentCoroutineContext()
        require(android.os.Process.myUid() == 0) { "Root UID is required." }

        val manifest = Properties().apply {
            context.assets.open("$DAEMON_BUNDLE_ROOT/manifest.properties").use { load(it) }
        }
        require(manifest.getProperty("format") == "GBD1" &&
            manifest.getProperty("minSdk") == "24") {
            "The packaged daemon manifest is not recognized."
        }
        val expectedHash = manifest.getProperty("sha256.${command.abi}")
            ?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            ?: error("The packaged daemon digest is invalid.")
        val expectedSize = manifest.getProperty("size.${command.abi}")
            ?.toLongOrNull()?.takeIf { it in 1..MAX_DAEMON_BYTES }
            ?: error("The packaged daemon size is invalid.")

        val nativeBinary = context.applicationInfo.nativeLibraryDir
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it, "libgb_masterd.so") }
        val executable = if (nativeBinary != null &&
            nativeBinary.isFile &&
            isRegularFileWithoutSymlink(nativeBinary) &&
            nativeBinary.length() == expectedSize &&
            DaemonFileChecks.sha256(nativeBinary) == expectedHash &&
            DaemonFileChecks.validElf(nativeBinary, command.abi)
        ) {
            nativeBinary
        } else {
            val rootDirectory = File(ROOT_DAEMON_DIRECTORY)
            if (!rootDirectory.isDirectory && !rootDirectory.mkdirs()) {
                error("The root daemon directory could not be created.")
            }
            require(rootDirectory.canonicalPath == ROOT_DAEMON_DIRECTORY) {
                "The root daemon directory resolves outside its fixed location."
            }
            Os.chown(rootDirectory.path, 0, 0)
            Os.chmod(rootDirectory.path, ROOT_DIRECTORY_MODE)

            val staged = File(
                rootDirectory,
                "gb_masterd_${command.abi}",
            )
            if (!isExpectedBinary(staged, expectedHash, expectedSize)) {
                val pending = File.createTempFile(".gb-masterd-", ".pending", rootDirectory)
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    var copied = 0L
                    context.assets.open("$DAEMON_BUNDLE_ROOT/${command.abi}/gb_masterd").use { input ->
                        FileOutputStream(pending).use { output ->
                            val buffer = ByteArray(COPY_BUFFER_SIZE)
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                copied += count
                                require(copied <= expectedSize) {
                                    "The verified daemon source exceeds its declared size."
                                }
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                            output.fd.sync()
                        }
                    }
                    val copiedHash = digest.digest().toHex()
                    require(copied == expectedSize && copiedHash == expectedHash &&
                        DaemonFileChecks.validElf(pending, command.abi)) {
                        "The daemon copy does not match the APK manifest."
                    }
                    Os.chown(pending.path, 0, 0)
                    Os.chmod(pending.path, ROOT_EXECUTABLE_MODE)
                    coroutineContext.ensureActive()
                    Os.rename(pending.path, staged.path)
                } finally {
                    pending.delete()
                }
            }
            require(isExpectedBinary(staged, expectedHash, expectedSize) &&
                staged.canonicalPath == File(ROOT_DAEMON_DIRECTORY, staged.name).canonicalPath) {
                "The installed daemon failed its integrity check."
            }
            staged
        }

        coroutineContext.ensureActive()
        ProcessBuilder(executable.path, "--client-uid", command.clientUid.toString())
            .redirectErrorStream(true)
            .start()
        BoundedProcess.Result(0, "started", "")
    }

    private fun isExpectedBinary(file: File, expectedHash: String, expectedSize: Long): Boolean =
        file.isFile && isRegularFileWithoutSymlink(file) &&
            file.length() == expectedSize && DaemonFileChecks.sha256(file) == expectedHash &&
            file.canonicalPath == File(ROOT_DAEMON_DIRECTORY, file.name).canonicalPath

    private fun isRegularFileWithoutSymlink(file: File): Boolean =
        (Os.lstat(file.path).st_mode and OsConstants.S_IFMT) == OsConstants.S_IFREG

    private fun ByteArray.toHex(): String = joinToString("") {
        "%02x".format(it.toInt() and 0xff)
    }

    private const val DAEMON_BUNDLE_ROOT = "gamebooster-daemon-v2"
    private const val ROOT_DAEMON_DIRECTORY = "/data/adb/gamebooster"
    private const val MAX_DAEMON_BYTES = 32L * 1024L * 1024L
    private const val COPY_BUFFER_SIZE = 8_192
    private const val ROOT_DIRECTORY_MODE = 0x1c0
    private const val ROOT_EXECUTABLE_MODE = 0x1c0
}
