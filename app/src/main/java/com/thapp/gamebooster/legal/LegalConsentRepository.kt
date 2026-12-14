package com.thapp.gamebooster.legal

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.thapp.gamebooster.BuildConfig
import com.thapp.gamebooster.core.legal.AppVersionStamp
import com.thapp.gamebooster.core.legal.LegalAcceptanceRecord
import com.thapp.gamebooster.core.legal.LegalPolicyEvaluator
import com.thapp.gamebooster.core.legal.LegalPolicyState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists user acceptance of GameBooster's Privacy Policy and Terms of Service,
 * bound to [BuildConfig.VERSION_CODE] and [BuildConfig.VERSION_NAME].
 */
@Singleton
class LegalConsentRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val currentVersion = AppVersionStamp(
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE.toLong(),
    )

    private val mutableState = MutableStateFlow(loadEvaluatedState())
    val state: StateFlow<LegalPolicyState> = mutableState.asStateFlow()

    fun acceptCurrentVersion(): LegalPolicyState {
        val now = System.currentTimeMillis()
        val record = LegalAcceptanceRecord(
            versionCode = currentVersion.versionCode,
            versionName = currentVersion.versionName,
            acceptedAtMillis = now,
        )
        prefs.edit(commit = true) {
            putLong(KEY_VERSION_CODE, record.versionCode)
            putString(KEY_VERSION_NAME, record.versionName)
            putLong(KEY_ACCEPTED_AT, record.acceptedAtMillis)
        }
        val updated = LegalPolicyEvaluator.evaluate(currentVersion, record)
        mutableState.value = updated
        return updated
    }

    fun refresh(): LegalPolicyState {
        val evaluated = loadEvaluatedState()
        mutableState.value = evaluated
        return evaluated
    }

    private fun loadEvaluatedState(): LegalPolicyState {
        val code = prefs.getLong(KEY_VERSION_CODE, -1L)
        val name = prefs.getString(KEY_VERSION_NAME, null)
        val timestamp = prefs.getLong(KEY_ACCEPTED_AT, 0L)
        val record = if (code > 0L && !name.isNullOrBlank()) {
            LegalAcceptanceRecord(
                versionCode = code,
                versionName = name,
                acceptedAtMillis = timestamp,
            )
        } else {
            null
        }
        return LegalPolicyEvaluator.evaluate(currentVersion, record)
    }

    private companion object {
        const val PREFS_NAME = "gb_legal_terms_v1"
        const val KEY_VERSION_CODE = "accepted_version_code"
        const val KEY_VERSION_NAME = "accepted_version_name"
        const val KEY_ACCEPTED_AT = "accepted_at_millis"
    }
}
