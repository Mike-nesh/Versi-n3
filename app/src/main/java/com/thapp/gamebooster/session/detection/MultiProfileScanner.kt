package com.thapp.gamebooster.session.detection

import com.thapp.gamebooster.R

import android.content.Context
import android.os.Process
import android.os.UserHandle
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class MultiProfileScanner @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun currentScope(): ProfileScanResult {
        val userHandle = Process.myUserHandle()
        val userId = userIdOf(userHandle)

        return ProfileScanResult(
            profiles = listOf(
                ProfileScope(
                    userId = userId,
                    label = context.getString(R.string.detection_message_current_profile_14),
                    isCurrentProfile = true,
                ),
            ),
            limitation = context.getString(R.string
                .detection_message_only_the_current_profile_is_accessible_work_profiles_du_15),
        )
    }

    private fun userIdOf(userHandle: UserHandle): Int {
        return runCatching {
            userHandle.hashCode()
        }.getOrDefault(0)
    }

    data class ProfileScanResult(
        val profiles: List<ProfileScope>,
        val limitation: String,
    )

    data class ProfileScope(
        val userId: Int,
        val label: String,
        val isCurrentProfile: Boolean,
    )
}
