package com.thapp.gamebooster.infrastructure.compat.detector

import com.thapp.gamebooster.R

import com.thapp.gamebooster.core.shell.LocalProcessReader
import com.thapp.gamebooster.core.shell.ShellRunner
import java.io.File
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KernelLockDetector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val localProcessReader: LocalProcessReader,
) {

    fun detectLocal(): KernelLockStatus {
        val selinux = readSelinuxLocal()
        val cpuScalingGov = File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_governor")
        val zramDisksize = File("/sys/block/zram0/disksize")

        val cpuLocked = !try { cpuScalingGov.canWrite() } catch (_: Exception) { false }
        val zramRestricted = !try { zramDisksize.canWrite() } catch (_: Exception) { false }

        return KernelLockStatus(
            selinuxMode = selinux,
            cpuFreqLockedByOem = null,
            zramWriteRestricted = null,
            summary = context.getString(R.string
                .remaining_message_selinux_1_s_app_uid_write_access_cpu_2_s_zram_3_s_34, selinux.name,
                (!cpuLocked).toString(), (!zramRestricted).toString()) +
                context.getString(R.string
                    .remaining_message_oem_restrictions_and_root_permissions_are_checked_per_o_35),
        )
    }

    suspend fun detectWithShell(runner: ShellRunner?): KernelLockStatus {
        if (runner == null) return detectLocal()

        val output = runner.run("getenforce", 3000L)
        val local = detectLocal()
        return local.copy(
            selinuxMode = if (output.isSuccess) parseSelinux(output.stdout) else local.selinuxMode,
            summary = context.getString(R.string.remaining_message_selinux_1_s_37, if (output
                .isSuccess) parseSelinux(output.stdout).name else local.selinuxMode.name) +
                context.getString(R.string
                    .remaining_message_privileged_write_permissions_are_unverified_the_local_p_38),
        )
    }

    private fun readSelinuxLocal(): SelinuxMode {
        val output = localProcessReader.executeLocalCommand(com.thapp.gamebooster.core.shell.LocalQuery.Selinux,
            timeoutMillis = 500L)
        if (!output.isSuccess) return SelinuxMode.UNKNOWN
        return parseSelinux(output.stdout.lineSequence().firstOrNull().orEmpty())
    }

    private fun parseSelinux(raw: String): SelinuxMode {
        return when (raw.trim().lowercase()) {
            "enforcing" -> SelinuxMode.ENFORCING
            "permissive" -> SelinuxMode.PERMISSIVE
            "disabled" -> SelinuxMode.DISABLED
            else -> SelinuxMode.UNKNOWN
        }
    }
}
