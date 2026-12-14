package com.thapp.gamebooster.ads.bridge

import android.content.Context
import com.google.android.gms.ads.MobileAds
import com.thapp.gamebooster.BuildConfig
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AdMobSdkBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    dispatcherProvider: DispatcherProvider,
) {
    val defaultAdUnitId: String = BuildConfig.ADMOB_REWARDED_AD_UNIT_ID
    val isSdkAvailable: Boolean get() = GmsAvailability.isAvailable(context)
    val isConfigured: Boolean get() = isAllowedAdUnit(defaultAdUnitId)
    private val initialization = SdkInitializationQueue()
    private val callbackScope = CoroutineScope(SupervisorJob() + dispatcherProvider.main)

    fun isAllowedAdUnit(adUnitId: String): Boolean =
        adUnitId.matches(Regex("ca-app-pub-[0-9]{16}/[0-9]{10}")) &&
            adUnitId == defaultAdUnitId &&
            !adUnitId.startsWith("ca-app-pub-3940256099942544/")

    fun initializeSdk(onComplete: (Boolean) -> Unit) {
        if (!isSdkAvailable || !isConfigured) {
            onComplete(false)
            return
        }
        if (initialization.join(onComplete)) {
            runCatching { MobileAds.initialize(context) {
                callbackScope.launch { initialization.completeSdkInitialization(true) }
            } }
                .onFailure { initialization.completeSdkInitialization(false) }
        }
    }
}
