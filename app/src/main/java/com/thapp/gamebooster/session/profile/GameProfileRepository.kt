package com.thapp.gamebooster.session.profile

import com.thapp.gamebooster.R

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

@Singleton
class GameProfileRepository internal constructor(private val store: GameProfileStore, private val text: (
    Int) -> String) {
    @Inject constructor(@ApplicationContext context: Context) :
        this(GameProfileStore(File(context.filesDir, "game_profiles.v1")), context::getString)

    val defaultProfileName: String get() = text(R.string.profile_default_name)

    private var loadFailure: String? = null
    private var snapshot = try {
        store.load()
    } catch (error: Exception) {
        loadFailure = text(R.string.profiles_message_could_not_read_the_profiles_the_original_data_was_prese_0)
        GameProfileStore.Snapshot(emptyMap(), null)
    }
    private val mutableProfiles = MutableStateFlow(snapshot.profiles)
    val profiles: Flow<List<GameProfile>> = mutableProfiles.map { map ->
        map.values.sortedBy { it.displayName.lowercase() }
    }

    @Synchronized fun getProfile(packageName: String): GameProfile? = snapshot.profiles[packageName]
    @Synchronized fun allProfiles(): List<GameProfile> = snapshot.profiles.values.toList()
    @Synchronized fun selectedProfile(): GameProfile? = snapshot.profiles[snapshot.selectedPackage]
    @Synchronized fun storageError(): String? = loadFailure

    @Synchronized fun getOrCreateProfile(packageName: String, displayName: String): GameProfile {
        snapshot.profiles[packageName]?.let { return it }
        val created = ProfileDefaults.createDefaultProfile(packageName, displayName)
        val result = saveProfile(created)
        check(result is ProfileSaveResult.Saved) {
            when (result) {
                is ProfileSaveResult.Invalid -> result.reason
                is ProfileSaveResult.Failed -> result.reason
                else -> text(R.string.profiles_message_could_not_save_the_profile_1)
            }
        }
        return created
    }

    @Synchronized fun saveProfile(profile: GameProfile): ProfileSaveResult {
        loadFailure?.let { return ProfileSaveResult.Failed(it) }
        if (!Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(profile.packageName)) {
            return ProfileSaveResult.Invalid(text(R.string.profiles_message_the_package_name_is_invalid_2))
        }
        if (profile.displayName.isBlank()) return ProfileSaveResult.Invalid(text(R.string
            .profiles_message_the_display_name_cannot_be_empty_3))
        if (!ProfileDefaults.isValidTargetFps(profile.targetFps)) {
            return ProfileSaveResult.Invalid(text(R.string
                .profiles_message_choose_a_target_fps_between_30_and_240_or_leave_it_unse_4))
        }
        if (profile.preferredRefreshRateHz?.let { !it.isFinite() || it !in 30f..360f } == true) {
            return ProfileSaveResult.Invalid(text(R.string.profiles_message_invalid_display_refresh_rate_5))
        }
        val next = GameProfileStore.Snapshot(snapshot.profiles + (profile.packageName to profile), profile.packageName)
        return try {
            store.save(next)
            snapshot = next
            mutableProfiles.value = next.profiles
            ProfileSaveResult.Saved(profile)
        } catch (error: Exception) {
            ProfileSaveResult.Failed(text(R.string
                .profiles_message_could_not_save_the_profile_the_previous_version_was_pre_6))
        }
    }

    @Synchronized fun removeProfile(packageName: String): Boolean {
        if (loadFailure != null || packageName !in snapshot.profiles) return false
        val next = GameProfileStore.Snapshot(snapshot.profiles - packageName,
            snapshot.selectedPackage.takeUnless { it == packageName })
        return try {
            store.save(next)
            snapshot = next
            mutableProfiles.value = next.profiles
            true
        } catch (error: Exception) { false }
    }

    @Synchronized fun recoverDamagedStore(): String {
        check(loadFailure != null) { text(R.string.profiles_message_the_profile_store_does_not_need_recovery_7) }
        val backup = store.backupAndReset { text(R.string.validation_profile_backup_missing) }
        snapshot = GameProfileStore.Snapshot(emptyMap(), null)
        loadFailure = null
        mutableProfiles.value = emptyMap()
        return backup.name
    }

    sealed interface ProfileSaveResult {
        data object NotInitialized : ProfileSaveResult
        data class Saved(val profile: GameProfile) : ProfileSaveResult
        data class Invalid(val reason: String) : ProfileSaveResult
        data class Failed(val reason: String) : ProfileSaveResult
    }
}
