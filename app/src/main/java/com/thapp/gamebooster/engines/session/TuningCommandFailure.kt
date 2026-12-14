package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.R

import com.thapp.gamebooster.privileged.command.CommandResult

class TuningCommandFailure(val denied: Boolean, message: String) : IllegalStateException(message) {
    companion object {
        fun check(context: android.content.Context, result: CommandResult, operation: String) {
            if (result.isSuccess) return
            val diagnostic = listOfNotNull(result.stderr, result.stdout, result.failureReason).joinToString(" ")
            val denied = Regex("SecurityException|permission deni(?:ed|al)|not allowed|requires .*permission",
                RegexOption.IGNORE_CASE)
                .containsMatchIn(diagnostic)
            throw TuningCommandFailure(denied, context.getString(R.string.remaining_message_1_s_2_s_57,
                operation, result.shortSummary(context)) +
                if (denied) context.getString(R.string
                    .remaining_message_android_denied_permission_to_the_selected_channel_the_a_58) else "")
        }
    }
}
