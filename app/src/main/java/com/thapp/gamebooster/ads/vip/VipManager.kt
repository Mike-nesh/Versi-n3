package com.thapp.gamebooster.ads.vip

import com.thapp.gamebooster.R

import android.os.SystemClock
import com.thapp.gamebooster.core.time.ElapsedRealtimeAnchor
import com.thapp.gamebooster.core.time.TrustedClock
import com.thapp.gamebooster.ads.backend.RewardBackend
import com.thapp.gamebooster.ads.backend.RewardSnapshot
import com.thapp.gamebooster.ads.backend.RewardTicket
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.session.GameSessionGate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class VipManager @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext internal val context: android.content.Context,
    internal val backend: RewardBackend,
    internal val vipPolicy: VipPolicy,
    internal val gameSessionManager: GameSessionGate,
    internal val dispatcherProvider: DispatcherProvider,
    internal val scope: CoroutineScope,
    private val trustedClock: TrustedClock,
    private val timeAnchor: ElapsedRealtimeAnchor,
) {
    internal val mutex = Mutex()
    private val initialRestoreCompleted = CompletableDeferred<Unit>()
    @Volatile internal var snapshot: RewardSnapshot? = null
    @Volatile internal var lastMessage: String? = null
    @Volatile private var lastKnownNowMs = 0L
    @Volatile private var lastPersistedNowMs = 0L

    @Volatile internal var localMutationGeneration = 0L
    internal val mutableVipState = MutableStateFlow(VipState.Initial)
    val vipState: StateFlow<VipState> = mutableVipState.asStateFlow()
    val isVipEffectiveForCurrentSession: Boolean get() = refreshFromMemoryClock().isUnlocked
    val isBackendConfigured: Boolean get() = backend.isConfigured

    init {
        scope.launch(dispatcherProvider.io) {
            try {
                mutex.withLock {
                    backend.loadLastKnownNowMs()?.let {
                        lastKnownNowMs = maxOf(lastKnownNowMs, it)
                        lastPersistedNowMs = lastKnownNowMs
                    }
                    if (snapshot == null) {
                        val generationBeforeRestore = localMutationGeneration

                        val restored = backend.restoreCached()
                        restoreSnapshotIfUnchanged(restored, generationBeforeRestore)
                    }
                }
            } finally {
                initialRestoreCompleted.complete(Unit)
            }
        }
    }

    suspend fun awaitInitialRestore(timeoutMillis: Long = INITIAL_RESTORE_TIMEOUT_MS): VipState {
        withTimeoutOrNull(timeoutMillis) {
            initialRestoreCompleted.await()
        }
        return refreshFromMemoryClock()
    }

    internal fun restoreSnapshotIfUnchanged(restored: RewardSnapshot?, generationBeforeRestore: Long) {
        if (restored == null || snapshot != null || generationBeforeRestore != localMutationGeneration) return
        acceptRewardSnapshot(restored)
    }

    fun refreshFromMemoryClock(): VipState {
        val record = snapshot
        if (record == null) {
            return VipState.Initial.copy(
                statusMessage = lastMessage ?: context.getString(R.string
                    .rewards_message_connect_to_the_internet_to_check_your_vip_balance_46),
            ).also { mutableVipState.value = it }
        }
        val elapsed = SystemClock.elapsedRealtime() - record.anchorElapsedMs
        val bootNow = backend.currentBootCount()
        val anchorValid = elapsed in 0L until MAX_ANCHOR_AGE_MS && (bootNow < 0 || record.bootCount == bootNow)
        val now = if (anchorValid) {
            record.issuedAtMs + elapsed
        } else {
            val reading = trustedClock.readNow()
            maxOf(if (reading.isTrusted) reading.timeMillis else 0L, System.currentTimeMillis(), lastKnownNowMs)
        }
        trackKnownNow(now, anchorValid)
        val remaining = (record.expiresAtMs - now).coerceAtLeast(0L)
        val today = if (now / VipPolicy.MILLIS_PER_DAY == record.day) record.adsToday else 0
        val cooldown = ((record.lastGrantMs + VipPolicy.MIN_COOLDOWN_BETWEEN_ADS_MILLIS - now + 999L)
            .coerceAtLeast(0L) / 1000L).toInt()
        val status = when {
            remaining > 0 -> VipStatus.ACTIVE
            record.expiresAtMs > 0 -> VipStatus.EXPIRED
            else -> VipStatus.INACTIVE
        }
        val message = when {
            record.pendingIntentId != null && now <= record.pendingUntilMs ->
                context.getString(R.string.rewards_message_reward_awaiting_confirmation_tap_refresh_you_do_not_nee_47)
            !anchorValid -> context.getString(R.string
                .rewards_message_vip_could_not_be_verified_after_a_restart_connect_to_the_internet_58)
            remaining > 0 -> context.getString(R.string.gb3_vip_active_message)
            record.expiresAtMs > 0 -> context.getString(R.string.gb3_vip_expired_message)
            else -> context.getString(R.string.gb3_vip_inactive_message)
        }
        return VipState(
            status = status,
            expiresAtMillis = record.expiresAtMs,
            remainingMillis = remaining,
            totalAdsWatched = record.totalAds,
            adsWatchedToday = today,
            maxAdsPerDay = VipPolicy.MAX_ADS_PER_DAY,
            cooldownRemainingSeconds = cooldown,
            isClockTrusted = anchorValid && backend.isConfigured && trustedClock.isSynchronized() &&
                trustedClock.readNow().isTrusted,
            statusMessage = if (remaining == 0L) message else lastMessage ?: message,
        ).also { mutableVipState.value = it }
    }

    suspend fun synchronizeRewardState(intentId: String? = null): RewardSnapshot = withContext(dispatcherProvider.io) {
        mutex.withLock { backend.readRewardStatus(intentId).also { acceptRewardSnapshot(it) } }
    }

    suspend fun prepareReward(): RewardTicket = withContext(dispatcherProvider.io) {
        mutex.withLock { backend.prepare().also { acceptRewardSnapshot(it.snapshot) } }
    }

    suspend fun markPresenting(ticket: RewardTicket) = withContext(dispatcherProvider.io) {
        mutex.withLock { acceptRewardSnapshot(backend.markPresenting(ticket)) }
    }

    suspend fun closePresentation(ticket: RewardTicket) = withContext(dispatcherProvider.io) {
        mutex.withLock { acceptRewardSnapshot(backend.closePresentation(ticket)) }
    }

    suspend fun awaitReward(ticket: RewardTicket): Boolean = awaitConfirmation(ticket)

    suspend fun refreshOnVipScreenOpened(): VipState {
        try {
            if (backend.isConfigured) synchronizeRewardState()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            lastMessage = error.message ?: context.getString(R.string
                .rewards_message_could_not_check_the_vip_balance_52)
        }
        if (!trustedClock.isSynchronized()) trustedClock.nowTrustedOrSync()
        return refreshFromMemoryClock()
    }

    suspend fun isVipEffectiveAfterRestore(): Boolean {
        awaitInitialRestore()
        return refreshFromMemoryClock().isUnlocked
    }

    suspend fun preflightCheckBeforeAd(): VipGrantEvaluation {
        if (!gameSessionManager.isSessionIdle()) {
            return VipGrantEvaluation.DeniedGameSessionActive(context.getString(R.string
                .rewards_message_ads_are_disabled_during_a_game_54))
        }
        val record = try {
            synchronizeRewardState()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return VipGrantEvaluation.DeniedUntrustedClock(error.message ?: context.getString(R.string
                .rewards_message_could_not_reach_the_rewards_service_55))
        }
        if (record.pendingIntentId != null && record.issuedAtMs <= record.pendingUntilMs) {
            return VipGrantEvaluation.DeniedPendingReward(context.getString(R.string
                .rewards_message_a_reward_is_pending_tap_refresh_to_retrieve_it_56))
        }
        return vipPolicy.evaluateGrant(
            currentExpiresAtMillis = record.expiresAtMs,
            trustedNowMillis = record.issuedAtMs,
            isClockTrusted = true,
            isGameSessionActive = false,
            lastAdGrantedAtMillis = record.lastGrantMs,
            adsWatchedInWindow = record.adsToday,
            windowDayIndex = record.day,
        )
    }

    private fun trackKnownNow(now: Long, anchorValid: Boolean) {
        lastKnownNowMs = if (anchorValid) now else maxOf(lastKnownNowMs, now)
        val known = lastKnownNowMs
        val delta = known - lastPersistedNowMs
        if (!initialRestoreCompleted.isCompleted || delta in 0L until CLOCK_PERSIST_INTERVAL_MS) return
        lastPersistedNowMs = known
        scope.launch(dispatcherProvider.io) { backend.saveLastKnownNowMs(known) }
    }

    internal fun acceptRewardSnapshot(value: RewardSnapshot) {
        snapshot = value
        lastMessage = null
        if (value.bootCount >= 0 && value.bootCount == backend.currentBootCount()) {
            timeAnchor.updateManualAnchor(value.issuedAtMs, value.anchorElapsedMs, RECEIPT_ANCHOR_HOST)
        }
        refreshFromMemoryClock()
    }

    companion object {
        private const val INITIAL_RESTORE_TIMEOUT_MS = 3_000L
        private const val MAX_ANCHOR_AGE_MS = 365L * 24L * 3600L * 1000L
        private const val CLOCK_PERSIST_INTERVAL_MS = 60_000L
        private const val RECEIPT_ANCHOR_HOST = "reward-receipt"
    }
}
