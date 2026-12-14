package com.thapp.gamebooster.engines.vpn.dns

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.thapp.gamebooster.core.net.DnsDomainRules
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dnsPolicyStore by preferencesDataStore(
    name = "gamebooster_dns_privacy_v1",
)

@Singleton
class DnsPrivacyPolicyRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val enabled = booleanPreferencesKey("dns_sinkhole_enabled")
    private val domains = stringSetPreferencesKey("dns_suffixes_v1")

    val policies: Flow<DnsDomainRules> = context.dnsPolicyStore.data.map { values ->
        DnsDomainRules(
            enabled = values[enabled] ?: false,
            blockedDomains = values[domains] ?: emptySet(),
        )
    }

    suspend fun readDnsDomainRules(): DnsDomainRules = policies.first()

    suspend fun replace(enabledByUser: Boolean, suffixes: Set<String>) {
        val verified = DnsDomainRules(
            enabled = enabledByUser,
            blockedDomains = suffixes,
        )
        context.dnsPolicyStore.edit { data ->
            data[enabled] = verified.active
            data[domains] = verified.blocked
        }
    }
}
