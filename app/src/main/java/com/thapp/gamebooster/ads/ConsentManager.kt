package com.thapp.gamebooster.ads

import android.app.Activity
import com.thapp.gamebooster.ads.bridge.UmpSdkBridge
import com.thapp.gamebooster.ads.storage.ConsentStorage
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class PrivacyConsentStatus { UNKNOWN, OBTAINED, NOT_REQUIRED, DECLINED }

@Singleton
class ConsentManager @Inject constructor(
    private val consentStorage: ConsentStorage,
    private val umpSdkBridge: UmpSdkBridge,
    private val dispatcherProvider: DispatcherProvider,
) {

    private val formMutex = Mutex()
    private val storageMutex = Mutex()
    private val stateLock = Any()
    private var epoch = 0L
    @Volatile private var revoked = false
    private val mutableConsent = MutableStateFlow(PrivacyConsentStatus.UNKNOWN)
    val consentStatus: StateFlow<PrivacyConsentStatus> = mutableConsent.asStateFlow()
    val isUmpSdkAvailable: Boolean get() = umpSdkBridge.isUmpSdkAvailable
    val canRequestAds: Boolean get() = !revoked && !consentStorage.isExplicitlyRevoked() &&
        mutableConsent.value in setOf(PrivacyConsentStatus.OBTAINED, PrivacyConsentStatus.NOT_REQUIRED) &&
        umpSdkBridge.canRequestAds

    suspend fun grantConsent() {
        val ticket = synchronized(stateLock) {
            revoked = true
            mutableConsent.value = PrivacyConsentStatus.UNKNOWN
            ++epoch
        }
        withContext(dispatcherProvider.io + NonCancellable) {
            storageMutex.withLock {
                if (!isCurrent(ticket)) return@withLock
                consentStorage.writeStatus(PrivacyConsentStatus.UNKNOWN)
                consentStorage.clearExplicitRevocation()
                synchronized(stateLock) {
                    if (epoch == ticket) {
                        revoked = false
                        mutableConsent.value = PrivacyConsentStatus.UNKNOWN
                    }
                }
            }
        }
    }

    suspend fun revokeConsent() {
        val ticket = synchronized(stateLock) {

            revoked = true
            mutableConsent.value = PrivacyConsentStatus.DECLINED
            ++epoch
        }
        withContext(dispatcherProvider.io + NonCancellable) {
            storageMutex.withLock {
                if (!isCurrent(ticket)) return@withLock
                consentStorage.markExplicitlyRevoked()
                consentStorage.writeStatus(PrivacyConsentStatus.DECLINED)
            }
        }
    }

    suspend fun requestAndShowConsentIfRequired(activity: Activity?): PrivacyConsentStatus = formMutex.withLock {
        val ticket = synchronized(stateLock) { epoch }
        val stored = withContext(dispatcherProvider.io) { consentStorage.readStatus() }
        val blocked = synchronized(stateLock) {
            if (epoch != ticket) true
            else if (revoked || stored == PrivacyConsentStatus.DECLINED || consentStorage.isExplicitlyRevoked()) {
                mutableConsent.value = PrivacyConsentStatus.DECLINED
                true
            } else false
        }
        if (blocked) return@withLock mutableConsent.value
        val resolved = umpSdkBridge.requestAndShowConsentForm(activity, mutableConsent.value)
        persist(resolved, ticket)
        mutableConsent.value
    }

    suspend fun showPrivacyOptions(activity: Activity?) = formMutex.withLock {
        val ticket = synchronized(stateLock) { epoch }
        persist(PrivacyConsentStatus.UNKNOWN, ticket)
        val resolved = umpSdkBridge.showPrivacyOptions(activity)
        persist(resolved, ticket)
    }

    private fun isCurrent(ticket: Long): Boolean = synchronized(stateLock) { epoch == ticket }

    private suspend fun persist(status: PrivacyConsentStatus, ticket: Long) {
        withContext(dispatcherProvider.io) {
            storageMutex.withLock {
                val allowed = synchronized(stateLock) {
                    if (epoch != ticket || (revoked && status != PrivacyConsentStatus.DECLINED)) false
                    else {
                        mutableConsent.value = if (status == PrivacyConsentStatus
                            .DECLINED) status else PrivacyConsentStatus.UNKNOWN
                        true
                    }
                }
                if (!allowed) return@withLock
                consentStorage.writeStatus(status)
                synchronized(stateLock) {
                    if (epoch == ticket && (!revoked || status == PrivacyConsentStatus.DECLINED)) {
                        mutableConsent.value = status
                    }
                }
            }
        }
    }
}
