package com.thapp.gamebooster.ui.profiles

import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.compat.engine.CompatibilityEngine
import com.thapp.gamebooster.domain.models.compat.FeatureId
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.compat.report.CompatibilityReport
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.session.profile.GameProfile
import com.thapp.gamebooster.session.profile.GameProfileRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@HiltViewModel
class ProfilesViewModel @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext internal val context: android.content.Context,
    internal val profileRepository: GameProfileRepository,
    private val compatibilityEngine: CompatibilityEngine,
) : MviViewModel<ProfilesContract.State, ProfilesContract.Intent, ProfilesContract.Effect>(
    initialState = ProfilesContract.State(
        selectedProfile = ActiveProfileBus.selectedProfile.value,
    ),
) {

    internal val edits = Channel<ProfilesContract.Intent>(Channel.UNLIMITED)

    init {
        setState { copy(storageError = profileRepository.storageError()) }
        viewModelScope.launch(Dispatchers.IO) {
            for (intent in edits) handleIntent(intent)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val report = runCatching { compatibilityEngine.evaluateCompatibility() }.getOrNull()
            setState { copy(capabilities = report?.toCapabilities()) }
        }
        viewModelScope.launch {
            ActiveProfileBus.selectedProfile.collectLatest { profile -> setState { copy(selectedProfile = profile) } }
        }
        viewModelScope.launch {
            profileRepository.profiles.collectLatest { profiles ->
                setState {
                    copy(savedProfiles = profiles)
                }
            }
        }
    }

    override fun onIntent(intent: ProfilesContract.Intent) {
        edits.trySend(intent)
    }

    private fun CompatibilityReport.toCapabilities(): ProfileCapabilities {
        fun option(id: FeatureId): OptionSupport = oemCompatibility.supportedFeatures[id]
            ?.let { OptionSupport(it.support, it.reason) }
            ?: OptionSupport(FeatureSupport.NOT_SUPPORTED, "")
        return ProfileCapabilities(
            gameMode = option(FeatureId.GAME_MODE_OTHER_APP),
            refresh = option(FeatureId.DISPLAY_REFRESH_PREFERENCE),
            resolution = option(FeatureId.GAME_MODE_OTHER_APP),
            dns = option(FeatureId.PRIVATE_DNS_CONTROL),
            dnd = option(FeatureId.DO_NOT_DISTURB),
            refreshRatesHz = displayCapabilities.supportedRatesHz.takeIf {
                displayCapabilities.readable && it.isNotEmpty()
            },
        )
    }

    internal fun updateSelected(reducer: GameProfile.() -> GameProfile) {
        val next = currentState.selectedProfile.reducer()
        if (!persistProfile(next)) return
        setState { copy(selectedProfile = next) }
    }

    internal fun persistProfile(profile: GameProfile): Boolean {
        return when (val result = ActiveProfileBus.saveAndSelect(profile)) {
            GameProfileRepository.ProfileSaveResult.NotInitialized -> {
                setState { copy(statusMessage = context.getString(com.thapp.gamebooster.R.string.profiles_not_ready)) }
                false
            }
            is GameProfileRepository.ProfileSaveResult.Saved -> true
            is GameProfileRepository.ProfileSaveResult.Invalid -> {
                setState { copy(statusMessage = result.reason) }
                false
            }
            is GameProfileRepository.ProfileSaveResult.Failed -> {
                setState { copy(statusMessage = result.reason) }
                false
            }
        }
    }
}
