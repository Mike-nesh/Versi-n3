package com.thapp.gamebooster.ui.settings

import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbKeyboard
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbTextField
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.theme.TextSecondary

@Composable
@Suppress("FunctionNaming")
fun BreakReminderSettingsCard(
    intervalInput: String, configuredMinutes: Int, notificationsEnabled: Boolean, saving: Boolean,
    deliveryStatus: String, validInput: Boolean, onInputChange: (String) -> Unit, onApply: () -> Unit,
    onDisable: () -> Unit, onOpenNotifications: () -> Unit,
) {
    GbPanel {
        Text(stringResource(R.string.ui_take_break), style = MaterialTheme.typography.titleLarge)
        Text(if (configuredMinutes in 1..240) androidx.compose.ui.res.pluralStringResource(R.plurals
            .ui_reminder_interval, configuredMinutes, configuredMinutes) else stringResource(R.string
            .ui_reminders_off), color = TextSecondary)
        GbTextField(
            value = intervalInput,
            onValueChange = onInputChange,
            label = stringResource(R.string.ui_break_minutes),
            supportingText = stringResource(R.string.ui_break_range),
            keyboard = GbKeyboard.Number,
            enabled = !saving,
            isError = !validInput,
        )
        GbButton(if (saving) stringResource(R.string.ui_saving_reminder) else stringResource(R.string
            .ui_save_reminder), onApply, enabled = !saving && validInput)
        GbButton(stringResource(R.string.ui_action_disable_reminder_37280d), onDisable, enabled = !saving,
            kind = GbButtonKind.Secondary)
        Text(deliveryStatus, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        if (!notificationsEnabled) GbNotice(stringResource(R.string
            .ui_action_enable_notifications_to_receive_reminders_57badf))
        Text(stringResource(R.string.ui_break_policy), style = MaterialTheme.typography.bodySmall, color =
            TextSecondary)
        GbButton(stringResource(R.string.ui_action_notification_settings_2d1eda), onOpenNotifications,
            enabled = !saving, kind = GbButtonKind.Secondary)
    }
}
