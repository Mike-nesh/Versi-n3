package com.thapp.gamebooster.engines.dnd

import android.content.Context
import com.thapp.gamebooster.R

enum class DndGamingProfile(
    val targetMode: DndMode,
    @androidx.annotation.StringRes val titleRes: Int,
    @androidx.annotation.StringRes val subtitleRes: Int,
) {
    COMPETITIVE_PRIORITY(
        targetMode = DndMode.PRIORITY_ONLY,
        titleRes = R.string.models_message_competitive_focus_29,
        subtitleRes = R.string.models_message_silence_pop_up_notifications_while_allowing_priority_co_30,
    ),
    ALARMS_ONLY_FOCUS(
        targetMode = DndMode.ALARMS_ONLY,
        titleRes = R.string.models_message_alarms_only_31,
        subtitleRes = R.string.models_message_silence_calls_and_chats_while_allowing_system_alarms_32,
    ),
    STREAMER_TOTAL_SILENCE(
        targetMode = DndMode.TOTAL_SILENCE,
        titleRes = R.string.models_message_streamer_mode_33,
        subtitleRes = R.string.models_message_silence_notifications_to_keep_private_banners_off_the_s_34,
    ),
}

data class DndStatusSummary(
    val isPermissionGranted: Boolean,
    val isProtectionActive: Boolean,
    val currentFilterLabel: String,
    val userHint: String,
)

fun DndState.toStatusSummary(context: Context): DndStatusSummary {
    val hint = when {
        !hasPolicyAccess ->
            context.getString(R.string.models_message_grant_do_not_disturb_access_on_the_permissions_screen_35)
        isDndActive ->
            context.getString(R.string.models_message_interruption_protection_active_1_s_36, label)
        else ->
            context.getString(R.string.models_message_notifications_are_currently_allowed_1_s_37, label)
    }

    return DndStatusSummary(
        isPermissionGranted = hasPolicyAccess,
        isProtectionActive = isDndActive,
        currentFilterLabel = label,
        userHint = hint,
    )
}
