package com.thapp.gamebooster.ads.bridge

import com.thapp.gamebooster.R

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityException
import com.google.android.play.core.integrity.StandardIntegrityManager
import com.google.android.play.core.integrity.model.StandardIntegrityErrorCode
import com.thapp.gamebooster.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

@Singleton
class PlayIntegritySdkBridge @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager by lazy { IntegrityManagerFactory.createStandard(context) }
    private val mutex = Mutex()
    private var provider: StandardIntegrityManager.StandardIntegrityTokenProvider? = null
    val isSdkAvailable: Boolean get() = GmsAvailability.isAvailable(context)

    suspend fun requestToken(requestHash: String): String = withTimeout(30_000L) {
        if (!isSdkAvailable) {
            error(context.getString(R.string.remaining_message_play_integrity_did_not_respond_66))
        }
        mutex.withLock {
            val number = BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER.toLongOrNull()
                ?: error(context.getString(R.string.remaining_message_the_play_integrity_project_number_is_missing_65))
            check(number > 0L)
            suspend fun prepare(): StandardIntegrityManager.StandardIntegrityTokenProvider = manager
                .prepareIntegrityToken(
                StandardIntegrityManager.PrepareIntegrityTokenRequest.builder().setCloudProjectNumber(number).build(),
            ).awaitValue()
            val request = StandardIntegrityManager.StandardIntegrityTokenRequest.builder().setRequestHash(
                requestHash).build()
            try {
                (provider ?: prepare().also { provider = it }).request(request).awaitValue().token()
            } catch (error: StandardIntegrityException) {
                if (error.errorCode != StandardIntegrityErrorCode.INTEGRITY_TOKEN_PROVIDER_INVALID) throw error
                provider = null
                prepare().also { provider = it }.request(request).awaitValue().token()
            }
        }
    }

    private suspend fun <T> Task<T>.awaitValue(): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener(Executor { it.run() }) { task ->
            if (continuation.isActive) {
                if (task.isSuccessful) continuation.resume(task.result)
                else continuation.resumeWithException(task.exception ?: IllegalStateException(context.getString(
                    R.string.remaining_message_play_integrity_did_not_respond_66)))
            }
        }
    }
}
