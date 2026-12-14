package com.thapp.gamebooster.ui.profiles

import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState
import com.thapp.gamebooster.session.profile.GameProfile
import com.thapp.gamebooster.session.profile.GameProfileRepository
import com.thapp.gamebooster.session.profile.ProfileDefaults
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

const val DEFAULT_PROFILE_PACKAGE_NAME = "com.thapp.gamebooster.default"

fun createDefaultGameProfile(
    packageName: String = DEFAULT_PROFILE_PACKAGE_NAME,
    displayName: String = "",
): GameProfile = ProfileDefaults.createDefaultProfile(packageName, displayName)

object ActiveProfileBus {
    private var repository: GameProfileRepository? = null

    @Synchronized
    fun bindProfileRepository(store: GameProfileRepository) {
        repository = store
        val loaded = store.allProfiles().associateBy { it.packageName }
        mutableSavedMap.value = loaded
        mutableSelected.value = store.selectedProfile() ?: createDefaultGameProfile(displayName = store
            .defaultProfileName)
    }

    private val mutableSelected = MutableStateFlow(createDefaultGameProfile())
    val selectedProfile: StateFlow<GameProfile> = mutableSelected.asStateFlow()

    private val mutableSavedMap = MutableStateFlow<Map<String, GameProfile>>(
        mapOf(DEFAULT_PROFILE_PACKAGE_NAME to mutableSelected.value),
    )
    val savedProfiles: StateFlow<Map<String, GameProfile>> = mutableSavedMap.asStateFlow()

    @Synchronized
    fun updateSelected(profile: GameProfile) {
        mutableSelected.value = profile
        mutableSavedMap.value = mutableSavedMap.value.toMutableMap().apply {
            put(profile.packageName, profile)
        }
    }

    @Synchronized
    fun selectPackage(packageName: String, displayName: String): GameProfileRepository.ProfileSaveResult {
        val store = repository ?: return GameProfileRepository.ProfileSaveResult.NotInitialized
        val profile = try {
            store.getOrCreateProfile(packageName, displayName)
        } catch (error: IllegalStateException) {
            return GameProfileRepository.ProfileSaveResult.Failed(error.message.orEmpty())
        }
        return saveAndSelect(profile)
    }

    @Synchronized
    fun removeProfile(packageName: String): Boolean {
        val store = repository ?: return false
        if (!store.removeProfile(packageName)) return false
        mutableSavedMap.value = mutableSavedMap.value - packageName
        if (mutableSelected.value.packageName == packageName) {
            mutableSelected.value = store.selectedProfile()
                ?: createDefaultGameProfile(displayName = store.defaultProfileName)
        }
        return true
    }

    @Synchronized
    fun saveAndSelect(profile: GameProfile): GameProfileRepository.ProfileSaveResult {
        val result = repository?.saveProfile(profile)
            ?: GameProfileRepository.ProfileSaveResult.NotInitialized
        if (result is GameProfileRepository.ProfileSaveResult.Saved) {
            updateSelected(result.profile)
        }
        return result
    }
}

data class OptionSupport(val support: FeatureSupport, val reason: String) {
    val allowsSelection: Boolean
        get() = support != FeatureSupport.NOT_SUPPORTED && support != FeatureSupport.OEM_ONLY
}

data class ProfileCapabilities(
    val gameMode: OptionSupport,
    val refresh: OptionSupport,
    val resolution: OptionSupport,
    val dns: OptionSupport,
    val dnd: OptionSupport,
    val refreshRatesHz: List<Float>?,
)

object ProfilesContract {

    data class State(
        val selectedProfile: GameProfile = createDefaultGameProfile(),
        val savedProfiles: List<GameProfile> = emptyList(),
        val capabilities: ProfileCapabilities? = null,
        val statusMessage: String? = null,
        val storageError: String? = null,
        val showRecoveryConfirmation: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class ApplyCompetitivePreset(val maxHz: Float) : Intent
        data object ApplyBatterySaverPreset : Intent
        data class SetTargetFps(val fps: Int?) : Intent
        data class SetPreferredRefreshRate(val hz: Float?) : Intent
        data class SetGameMode(val mode: GameProfile.GameMode) : Intent
        data class SetResolutionScale(val scalePercent: Int?) : Intent
        data class ToggleDnd(val enabled: Boolean) : Intent
        data class SetPreferredDns(val dns: String?) : Intent
        data class SelectSavedProfile(val profile: GameProfile) : Intent
        data object ResetToDefault : Intent
        data object RequestStorageRecovery : Intent
        data object CancelStorageRecovery : Intent
        data object ConfirmStorageRecovery : Intent
    }

    sealed interface Effect : UiEffect
}
