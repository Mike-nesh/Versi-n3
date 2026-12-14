package com.thapp.gamebooster.ui.profiles
import com.thapp.gamebooster.R

import com.thapp.gamebooster.session.profile.GameProfile

internal fun ProfilesViewModel.handleIntent(intent: ProfilesContract.Intent) {
    when (intent) {
        ProfilesContract.Intent.RequestStorageRecovery -> setState { copy(showRecoveryConfirmation = true) }
        ProfilesContract.Intent.CancelStorageRecovery -> setState { copy(showRecoveryConfirmation = false) }
        ProfilesContract.Intent.ConfirmStorageRecovery -> {
            try {
                val backup = profileRepository.recoverDamagedStore()
                ActiveProfileBus.bindProfileRepository(profileRepository)
                setState {
                    copy(
                        storageError = null,
                        showRecoveryConfirmation = false,
                        statusMessage = context.getString(R.string
                            .library_message_profiles_reset_recovery_copy_retained_1_s_14, backup),
                    )
                }
            } catch (error: Exception) {
                setState {
                    copy(
                        showRecoveryConfirmation = false,
                        statusMessage = error.message ?: context.getString(R.string
                            .library_message_could_not_recover_the_file_15),
                    )
                }
            }
        }
        is ProfilesContract.Intent.ApplyCompetitivePreset -> {
            val current = currentState.selectedProfile
            val preset = GameProfile(
                packageName = current.packageName,
                displayName = current.displayName,
                targetFps = 120,
                preferredRefreshRateHz = intent.maxHz,
                preferredResolution = "85%",
                thermalMode = GameProfile.ThermalMode.SYSTEM_DEFAULT,
                preferredDns = "one.one.one.one",
                doNotDisturbEnabled = true,
                gameMode = GameProfile.GameMode.PERFORMANCE,
            )
            if (!persistProfile(preset)) return
            setState {
                copy(
                    selectedProfile = preset,
                    statusMessage = context.getString(R.string
                        .library_message_competitive_preferences_saved_system_settings_will_be_a_17, preset
                        .displayName),
                )
            }
        }
        ProfilesContract.Intent.ApplyBatterySaverPreset -> {
            val current = currentState.selectedProfile
            val preset = GameProfile(
                packageName = current.packageName,
                displayName = current.displayName,
                targetFps = 60,
                preferredRefreshRateHz = 60f,
                preferredResolution = "75%",
                thermalMode = GameProfile.ThermalMode.SYSTEM_DEFAULT,
                preferredDns = null,
                doNotDisturbEnabled = false,
                gameMode = GameProfile.GameMode.BATTERY,
            )
            if (!persistProfile(preset)) return
            setState {
                copy(
                    selectedProfile = preset,
                    statusMessage = context.getString(R.string
                        .library_message_battery_saving_preferences_saved_system_settings_will_b_19, preset
                        .displayName),
                )
            }
        }
        is ProfilesContract.Intent.SetGameMode -> {
            updateSelected { copy(gameMode = intent.mode) }
        }
        is ProfilesContract.Intent.SetTargetFps -> {
            updateSelected { copy(targetFps = intent.fps) }
        }
        is ProfilesContract.Intent.SetPreferredRefreshRate -> {
            updateSelected { copy(preferredRefreshRateHz = intent.hz) }
        }
        is ProfilesContract.Intent.SetResolutionScale -> {
            val label = intent.scalePercent?.let { "$it%" }
            updateSelected { copy(preferredResolution = label) }
        }
        is ProfilesContract.Intent.ToggleDnd -> {
            updateSelected { copy(doNotDisturbEnabled = intent.enabled) }
        }
        is ProfilesContract.Intent.SetPreferredDns -> {
            updateSelected { copy(preferredDns = intent.dns) }
        }
        is ProfilesContract.Intent.SelectSavedProfile -> {
            if (!persistProfile(intent.profile)) return
            setState {
                copy(
                    selectedProfile = intent.profile,
                    statusMessage = context.getString(R.string.library_message_profile_1_s_selected_22, intent
                        .profile.displayName),
                )
            }
        }
        ProfilesContract.Intent.ResetToDefault -> {
            val current = currentState.selectedProfile
            val def = createDefaultGameProfile(packageName = current.packageName, displayName = current.displayName)
            if (!persistProfile(def)) return
            setState {
                copy(
                    selectedProfile = def,
                    statusMessage = context.getString(R.string.library_message_profile_reset_to_default_values_23),
                )
            }
        }
    }
}
