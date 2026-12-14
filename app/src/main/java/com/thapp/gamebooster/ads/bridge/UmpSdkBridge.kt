package com.thapp.gamebooster.ads.bridge

import android.app.Activity
import android.content.Context
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.thapp.gamebooster.ads.PrivacyConsentStatus
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal object UmpConsentPolicy {
    fun resolveConsentStatus(rawStatus: Int, canRequestAds: Boolean): PrivacyConsentStatus = when {
        !canRequestAds -> PrivacyConsentStatus.UNKNOWN
        rawStatus == ConsentInformation.ConsentStatus.NOT_REQUIRED -> PrivacyConsentStatus.NOT_REQUIRED
        rawStatus == ConsentInformation.ConsentStatus.OBTAINED -> PrivacyConsentStatus.OBTAINED
        else -> PrivacyConsentStatus.UNKNOWN
    }
}

@Singleton
class UmpSdkBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatcherProvider: DispatcherProvider,
) {
    val isUmpSdkAvailable: Boolean get() = GmsAvailability.isAvailable(context)
    @Volatile private var currentConsent: ConsentInformation? = null
    val canRequestAds: Boolean
        get() = runCatching { currentConsent?.canRequestAds() == true }.getOrDefault(false)

    suspend fun requestAndShowConsentForm(
        activity: Activity?,
        fallbackStatus: PrivacyConsentStatus,
    ): PrivacyConsentStatus {
        if (fallbackStatus == PrivacyConsentStatus.DECLINED) return PrivacyConsentStatus.DECLINED
        if (!isUmpSdkAvailable) return PrivacyConsentStatus.UNKNOWN
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return PrivacyConsentStatus.UNKNOWN
        }
        return withContext(dispatcherProvider.main) {
            suspendCancellableCoroutine { continuation ->
                val completed = AtomicBoolean(false)
                fun resumeSafely(status: PrivacyConsentStatus) {
                    if (completed.compareAndSet(false, true) && continuation.isActive) {
                        continuation.resume(status)
                    }
                }
                runCatching {
                    val information = UserMessagingPlatform.getConsentInformation(activity)
                    currentConsent = information
                    information.requestConsentInfoUpdate(
                        activity,
                        ConsentRequestParameters.Builder().build(),
                        {
                            if (continuation.isActive && !activity.isFinishing && !activity.isDestroyed) {
                                runCatching {
                                    UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                                        resumeSafely(evaluate(information))
                                    }
                                }.onFailure { resumeSafely(evaluate(information)) }
                            } else {
                                resumeSafely(PrivacyConsentStatus.UNKNOWN)
                            }
                        },
                        { resumeSafely(evaluate(information)) },
                    )
                }.onFailure { resumeSafely(PrivacyConsentStatus.UNKNOWN) }
            }
        }
    }

    private fun canUseActivity(activity: Activity?): Boolean =
        isUmpSdkAvailable && activity != null && !activity.isFinishing && !activity.isDestroyed

    suspend fun showPrivacyOptions(activity: Activity?): PrivacyConsentStatus {
        if (!canUseActivity(activity)) return PrivacyConsentStatus.UNKNOWN
        val hostActivity = activity ?: return PrivacyConsentStatus.UNKNOWN
        requestAndShowConsentForm(hostActivity, PrivacyConsentStatus.UNKNOWN)
        val info = currentConsent ?: return PrivacyConsentStatus.UNKNOWN
        if (info.privacyOptionsRequirementStatus != ConsentInformation.PrivacyOptionsRequirementStatus
            .REQUIRED) return evaluate(info)
        return withContext(dispatcherProvider.main) {
            suspendCancellableCoroutine { continuation ->
                val completed = AtomicBoolean(false)
                fun finish(status: PrivacyConsentStatus) {
                    if (completed.compareAndSet(false, true) && continuation.isActive) continuation.resume(status)
                }
                runCatching {
                    UserMessagingPlatform.showPrivacyOptionsForm(hostActivity) { finish(evaluate(info)) }
                }.onFailure { finish(PrivacyConsentStatus.UNKNOWN) }
            }
        }
    }

    private fun evaluate(information: ConsentInformation): PrivacyConsentStatus = runCatching {
        UmpConsentPolicy.resolveConsentStatus(information.consentStatus, information.canRequestAds())
    }.getOrDefault(PrivacyConsentStatus.UNKNOWN)
}
