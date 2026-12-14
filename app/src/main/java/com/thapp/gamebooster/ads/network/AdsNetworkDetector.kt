package com.thapp.gamebooster.ads.network

import com.thapp.gamebooster.R

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class AdsNetworkReport(
    val hasInternetConnection: Boolean,
    val currentPrivateDnsSpecifier: String?,
    val summary: String,
)

@Singleton
class AdsNetworkDetector @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun inspectAdsNetwork(): AdsNetworkReport {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network = connectivity?.activeNetwork
        val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
        val validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val properties = network?.let { connectivity.getLinkProperties(it) }
        val privateDns = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) properties?.privateDnsServerName else null
        val summary = if (!validated) {
            context.getString(R.string.device_message_the_connection_is_unvalidated_check_wi_fi_mobile_data_o_80)
        } else {
            context.getString(R.string.device_message_ads_could_not_load_possible_causes_include_ad_availabil_81) +
                context.getString(R.string.device_message_an_ad_blocker_is_unconfirmed_free_mode_and_previously_c_82)
        }
        return AdsNetworkReport(validated, privateDns, summary)
    }
}
