package com.thapp.gamebooster.ads.storage

import com.thapp.gamebooster.R

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.thapp.gamebooster.ads.PrivacyConsentStatus
import com.thapp.gamebooster.infrastructure.persistence.PreferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

private val Context.consentDataStore: DataStore<Preferences> by preferencesDataStore(name =
    PreferencesDataStore.UMP_PRIVACY_CONSENT)

@Singleton
class ConsentStorage @Inject constructor(@ApplicationContext private val context: Context) {
    private val legacyPrefs by lazy { context.getSharedPreferences("gb_privacy_consent", Context.MODE_PRIVATE) }
    fun isExplicitlyRevoked(): Boolean = legacyPrefs.getBoolean("explicit_opt_out_v2", false)
    fun markExplicitlyRevoked() { check(legacyPrefs.edit().putBoolean("explicit_opt_out_v2", true).commit()) {
        context.getString(R.string.storage_message_could_not_save_the_revocation_4) } }
    fun clearExplicitRevocation() { check(legacyPrefs.edit().remove("explicit_opt_out_v2").putString(
        "consent_status", PrivacyConsentStatus.UNKNOWN.name).commit()) { context.getString(R.string
        .storage_message_could_not_save_the_preference_7) } }
    private val key = stringPreferencesKey("consent_status")

    suspend fun readStatus(): PrivacyConsentStatus {
        if (isExplicitlyRevoked()) return PrivacyConsentStatus.DECLINED

        if (legacyPrefs.getString("consent_status", null) == PrivacyConsentStatus.DECLINED
            .name) return PrivacyConsentStatus.DECLINED
        val stored = context.consentDataStore.data.first()[key] ?: legacyPrefs.getString("consent_status", null)
        return PrivacyConsentStatus.entries.firstOrNull { it.name == stored } ?: PrivacyConsentStatus.UNKNOWN
    }

    suspend fun writeStatus(status: PrivacyConsentStatus) {

        if (status == PrivacyConsentStatus.DECLINED) {
            check(legacyPrefs.edit().putString("consent_status", status.name).commit()) { context.getString(R
                .string.storage_message_could_not_save_the_local_revocation_12) }
        }
        context.consentDataStore.edit { it[key] = status.name }
        check(legacyPrefs.edit().putString("consent_status", status.name).commit()) { context.getString(R.string
            .storage_message_could_not_save_the_local_preference_14) }
    }
}
