package com.thapp.gamebooster.engines.session
import com.thapp.gamebooster.R

import com.thapp.gamebooster.core.command.TuningSpec
import kotlin.math.abs

internal suspend fun SessionTuningEngine.refreshRate(hz: Float): TuningOutcome {
    if (supportedRates().none { abs(it - hz) < 0.5f }) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_the_display_does_not_advertise_1_s_hz_63, (hz).toString()), unsupported = true)
    }
    val outcome = transaction.applyTuningChanges(
        listOf("peak_refresh_rate" to "$hz", "min_refresh_rate" to "$hz"), boot()
    )
    if (outcome.verified) {
        display.requestRefreshRate(hz)
        preferDisplayMode(hz)
    }
    return outcome.copy(detail = context.getString(R.string
        .session_message_1_s_requested_refresh_rate_2_s_hz_android_may_reduce_it_64, outcome.detail, (hz).toString()))
}

internal suspend fun SessionTuningEngine.applyGameMode(pkg: String, mode: Int): TuningOutcome {
    val result = command("cmd game list-modes $pkg", false)
    val available = TuningSpec.availableGameModes(result.stdout)
    if (!result.isSuccess) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_android_did_not_allow_querying_the_game_modes_66))
    }
    if (available.isNotEmpty() && mode !in available) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_this_game_does_not_advertise_the_requested_mode_1_s_in_67, (mode).toString()),
            unsupported = true)
    }
    return transaction.applyTuningChanges(listOf("game:$pkg" to "$mode"), boot())
}

internal suspend fun SessionTuningEngine.intervention(
    pkg: String,
    scale: String?,
    fps: Int?,
    desiredMode: Int? = null,
    clearFps: Boolean = false,
): TuningOutcome {
    if (fps != null && (fps !in setOf(30, 40, 45, 60, 90, 120) || supportedRates().none { it + 0.5f >= fps })) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_the_requested_fps_limit_is_not_supported_by_this_profil_68), unsupported = true)
    }
    val configKey = "overlay:$pkg"
    val prior = transport.read(configKey) ?: return TuningOutcome(false, false, context.getString(R.string
        .session_message_could_not_read_the_game_overlay_configuration_for_the_g_69))
    val targetMode = desiredMode ?: profiles.getProfile(pkg)?.gameMode?.systemValue ?: 2
    val merged = TuningSpec.mergeOverlay(prior, targetMode, scale, fps, clearFps)

    val listModes = command("cmd game list-modes $pkg", false)
    val availableModes = TuningSpec.availableGameModes(listModes.stdout)
    val currentModeReadable = transport.read("game:$pkg") != null

    val changes = if (currentModeReadable && targetMode in availableModes) {
        listOf(configKey to merged, "game:$pkg" to "$targetMode")
    } else {
        listOf(configKey to merged)
    }

    val outcome = transaction.applyTuningChanges(changes, boot())
    if (!outcome.verified) return outcome
    val effective = command("cmd game list-configs $pkg", false)
    return outcome.copy(
        detail = context.getString(R.string
            .session_message_configuration_saved_and_verified_the_effective_interven_72) +
                if (effective.isSuccess) context.getString(R.string.session_message_system_response_1_s_73,
                    effective.stdout.take(400)) else context.getString(R.string
                    .session_message_the_system_applied_the_overlay_74),
    )
}

internal suspend fun SessionTuningEngine.applyDns(hostname: String): TuningOutcome {
    return transaction.applyTuningChanges(
        listOf("private_dns_mode" to "hostname", "private_dns_specifier" to hostname),
        boot(),
    )
}
