package com.thapp.gamebooster.privileged.security

import android.content.Context
import com.thapp.gamebooster.privileged.R
import com.thapp.gamebooster.privileged.command.CommandValidator
import com.thapp.gamebooster.privileged.command.SystemCommand
import javax.inject.Inject
import javax.inject.Singleton

enum class GameIntegrityVerdict {
    SAFE,
    BLOCKED,
    UNKNOWN,
}

data class GameIntegrityDecision(
    val verdict: GameIntegrityVerdict,
    @androidx.annotation.StringRes val reasonId: Int,
    val argument: String? = null,
    val blockedCommandId: String?,
) {
    fun reason(context: Context): String = if (argument == null) context.getString(reasonId) else context.getString(reasonId, argument)
}

@Singleton
class GameIntegrityGuard @Inject constructor() {

    private val forbiddenPaths = listOf(
        "/data/app/",
        "/data/app-private/",
        "/sdcard/Android/data/",
        "/storage/emulated/0/Android/data/",
        "/storage/emulated/0/Android/obb/",
        "/data/media/0/Android/data/",
        "/data/media/0/Android/obb/",
        "base.apk",
        "split_config.",
    )

    private val forbiddenOperations = listOf(
        "pm patch",
        "pm install",
        "adb install",
        "inject",
        "ptrace",
        "gdb",
        "frida",
        "xposed",
        "substrate",
        "magisk --clone",
        "setenforce 0",
    )

    fun evaluateCommandIntegrity(command: String): GameIntegrityDecision {
        val normalized = command.lowercase().trim().replace(Regex("\\s+"), " ")

        if (normalized.isBlank()) {
            return GameIntegrityDecision(
                verdict = GameIntegrityVerdict.UNKNOWN,
                reasonId = R.string.integrity_0,
                blockedCommandId = null,
            )
        }

        forbiddenPaths.firstOrNull { path -> normalized.contains(path.lowercase()) }?.let { matched ->
            return GameIntegrityDecision(
                verdict = GameIntegrityVerdict.BLOCKED,
                reasonId = R.string.integrity_1,
                argument = matched,
                blockedCommandId = normalized.take(64),
            )
        }

        forbiddenOperations.firstOrNull { op -> normalized.contains(op) }?.let { matched ->
            return GameIntegrityDecision(
                verdict = GameIntegrityVerdict.BLOCKED,
                reasonId = R.string.integrity_2,
                argument = matched,
                blockedCommandId = normalized.take(64),
            )
        }

        return GameIntegrityDecision(
            verdict = GameIntegrityVerdict.SAFE,
            reasonId = R.string.integrity_3,
            blockedCommandId = null,
        )
    }

    fun evaluateTargeting(command: SystemCommand, ownPackage: String): GameIntegrityDecision? {
        val target = command.targetPackage ?: return null
        if (CommandValidator.validatePackageNotOwn(target, ownPackage)) return null
        return evaluatePackageTargeting(target, ownPackage)
            .takeIf { it.verdict == GameIntegrityVerdict.BLOCKED }
    }

    fun evaluatePackageTargeting(
        targetPackage: String,
        ownPackage: String,
    ): GameIntegrityDecision {
        if (targetPackage.isBlank()) {
            return GameIntegrityDecision(
                verdict = GameIntegrityVerdict.UNKNOWN,
                reasonId = R.string.integrity_4,
                blockedCommandId = null,
            )
        }
        if (targetPackage == ownPackage) {
            return GameIntegrityDecision(
                verdict = GameIntegrityVerdict.BLOCKED,
                reasonId = R.string.integrity_5,
                blockedCommandId = targetPackage,
            )
        }
        return GameIntegrityDecision(
            verdict = GameIntegrityVerdict.SAFE,
            reasonId = R.string.integrity_6,
            blockedCommandId = null,
        )
    }
}
