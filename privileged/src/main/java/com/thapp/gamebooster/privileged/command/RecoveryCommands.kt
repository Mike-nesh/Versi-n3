package com.thapp.gamebooster.privileged.command

import com.thapp.gamebooster.engines.session.TuningEntry

object RecoveryCommands {
    fun entry(entry: TuningEntry): SystemCommand {
        require(!CommandValidator.rejectInjection(entry.key) && !CommandValidator.rejectInjection(entry.before))
        return SystemCommand.RestoreValue(SettingValue.of(SettingKey.of(entry.key), entry.before))
    }
}
