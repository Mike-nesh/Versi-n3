package com.thapp.gamebooster.ads.backend

import com.thapp.gamebooster.R

import android.content.Context
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@android.annotation.SuppressLint("UseKtx")
class RewardCredentials @Inject constructor(@ApplicationContext private val context: Context) {
    private val preferences by lazy {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "gb_reward_identity_v1", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    @Synchronized
    fun bearer(): String {
        preferences.getString("bearer", null)?.let { return it }
        val value = nonce()
        check(preferences.edit().putString("bearer", value).commit()) { context.getString(R.string
            .storage_message_could_not_save_the_reward_identity_18) }
        return value
    }

    @Synchronized
    fun readPendingIntentId(): String? = preferences.getString("pending", null)

    @Synchronized
    fun savePending(id: String?) {
        val edit = preferences.edit()
        if (id == null) edit.remove("pending") else edit.putString("pending", id)
        check(edit.commit()) { context.getString(R.string.storage_message_could_not_save_the_pending_state_22) }
    }

    companion object {
        fun nonce(): String = Base64.encodeToString(
            ByteArray(32).also { SecureRandom().nextBytes(it) },
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
    }
}
