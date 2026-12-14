package com.thapp.gamebooster.ads.backend

import com.thapp.gamebooster.R

import android.os.SystemClock
import android.util.Base64
import com.thapp.gamebooster.BuildConfig
import com.thapp.gamebooster.ads.security.SignatureVerifier
import com.thapp.gamebooster.infrastructure.security.PlayIntegrityAdapter
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Singleton
class RewardBackend @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val credentials: RewardCredentials,
    private val integrity: PlayIntegrityAdapter,
    private val dispatchers: DispatcherProvider,
    private val receiptCache: RewardReceiptCache,
    private val http: RewardHttpClient,
    private val signatureVerifier: SignatureVerifier,
) {
    val isConfigured: Boolean
        get() = BuildConfig.REWARDS_API_BASE_URL.startsWith("https://") &&
            BuildConfig.REWARDS_RECEIPT_PUBLIC_KEY.isNotBlank() &&
            BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER.toLongOrNull()?.let { it > 0L } == true

    suspend fun restoreCached(): RewardSnapshot? = withContext(dispatchers.io) {
        try {
            val cached = receiptCache.load() ?: return@withContext null
            decodeVerified(cached.envelope, cached.nonce, cached.started, cached.boot, false)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("RewardBackend", context.getString(R.string
                .rewards_message_could_not_verify_the_vip_cache_connect_to_the_network_25), error)
            null
        }
    }

    fun currentBootCount(): Int = receiptCache.currentBoot()

    fun loadLastKnownNowMs(): Long? = runCatching { receiptCache.loadLastKnownNowMs() }.getOrNull()

    fun saveLastKnownNowMs(nowMs: Long) {
        runCatching { receiptCache.saveLastKnownNowMs(nowMs) }
    }

    suspend fun readRewardStatus(intentId: String? = null): RewardSnapshot = withContext(dispatchers.io) {
        val nonce = RewardCredentials.nonce()
        val pending = intentId ?: credentials.readPendingIntentId()
        val query = "/v1/status?nonce=$nonce" + (pending?.let { "&intentId=$it" } ?: "")
        val started = SystemClock.elapsedRealtime()
        decode(request(query), nonce, started).also { remember(it) }
    }

    suspend fun prepare(): RewardTicket = withContext(dispatchers.io) {
        check(isConfigured) { context.getString(R.string
            .rewards_message_cloudflare_and_play_integrity_require_configuration_liv_26) }
        val signature = signatureVerifier.verify()
        if (!BuildConfig.DEBUG && !signature.isExpectedCertificate) {
            throw RewardServiceException("SIGNATURE_MISMATCH", signature.details)
        }
        val challengeResponse = request("/v1/challenge", JSONObject())
        val challenge = challengeResponse.optString("challenge").takeIf { it.isNotBlank() }
            ?: throw RewardServiceException("INVALID_RESPONSE", context.getString(R.string
                .rewards_message_the_service_did_not_return_valid_authorization_27))
        val token = integrity.requestToken(sha256(challenge))
        val nonce = RewardCredentials.nonce()
        val started = SystemClock.elapsedRealtime()
        val result = request("/v1/prepare", JSONObject().put("challenge", challenge).put("integrityToken",
            token).put("nonce", nonce))
        val id = result.optString("intentId")
        val user = result.optString("userId")
        val envelope = result.optJSONObject("receipt") ?: throw RewardServiceException("INVALID_RECEIPT",
            context.getString(R.string.rewards_message_the_signed_receipt_is_missing_28))
        val snapshot = decode(envelope, nonce, started)
        check(id.matches(Regex("[0-9a-f-]{36}")) && user == sha256(credentials.bearer()) && snapshot
            .pendingIntentId == id) { context.getString(R.string.rewards_message_invalid_authorization_response_29) }
        credentials.savePending(id)
        RewardTicket(id, user, snapshot)
    }

    suspend fun markPresenting(ticket: RewardTicket): RewardSnapshot = withContext(dispatchers.io) {
        val nonce = RewardCredentials.nonce()
        val started = SystemClock.elapsedRealtime()
        decode(request("/v1/present", JSONObject().put("intentId", ticket.intentId).put("nonce", nonce)), nonce,
            started).also { remember(it) }
    }

    suspend fun closePresentation(ticket: RewardTicket): RewardSnapshot = withContext(dispatchers.io) {
        val nonce = RewardCredentials.nonce()
        val started = SystemClock.elapsedRealtime()
        decode(request("/v1/cancel", JSONObject().put("intentId", ticket.intentId).put("nonce", nonce)), nonce,
            started).also { remember(it) }
    }

    private fun remember(snapshot: RewardSnapshot) {
        credentials.savePending(snapshot.pendingIntentId)
    }

    private suspend fun request(path: String, body: JSONObject? = null): JSONObject {
        check(isConfigured) { context.getString(R.string.rewards_message_configure_the_rewards_service_first_30) }
        val base = URL(BuildConfig.REWARDS_API_BASE_URL)
        check(base.protocol == "https" && base.userInfo == null && base.query == null && base.ref == null &&
            base.path in listOf("", "/"))
        val reply = http.request(base.toString().trimEnd('/') + path, credentials.bearer(), body?.toString())
        val value = try { JSONObject(reply.text) } catch (error: org.json.JSONException) {
            throw RewardServiceException("INVALID_RESPONSE", context.getString(R.string
                .rewards_message_the_rewards_service_returned_an_invalid_response_31))
        }
        if (reply.status !in 200..299) {
            val code = value.optString("error", "SERVICE_UNAVAILABLE")
            throw RewardServiceException(code, messageFor(code))
        }
        return value
    }

    private fun decode(envelope: JSONObject, nonce: String, started: Long): RewardSnapshot = try {
        decodeVerified(envelope, nonce, started, receiptCache.currentBoot()).also {
            try { receiptCache.save(envelope, nonce, started) }
            catch (error: Exception) { android.util.Log.w("RewardBackend", context.getString(R.string
                .rewards_message_vip_confirmed_in_memory_the_cache_could_not_be_saved_32), error) }
        }
    } catch (error: org.json.JSONException) {
        throw RewardServiceException("INVALID_RECEIPT", context.getString(R.string
            .rewards_message_the_service_returned_an_incomplete_or_malformed_receipt_33))
    } catch (error: IllegalArgumentException) {
        throw RewardServiceException("INVALID_RECEIPT", context.getString(R.string
            .rewards_message_the_receipt_has_invalid_encoding_vip_was_not_credited_34))
    }

    private fun decodeVerified(envelope: JSONObject, nonce: String, started: Long, bootCount: Int,
        requireFreshResponse: Boolean = true): RewardSnapshot {
        val payload = envelope.getString("payload")
        val signature = envelope.getString("signature")
        val key = KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(Base64.decode(BuildConfig.REWARDS_RECEIPT_PUBLIC_KEY, Base64.DEFAULT)),
        )
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(key)
        verifier.update(payload.toByteArray(Charsets.UTF_8))
        check(verifier.verify(Base64.decode(signature, Base64.URL_SAFE or Base64.NO_WRAP))) { context.getString(
            R.string.rewards_message_invalid_reward_signature_35) }
        val value = JSONObject(String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8))
        check(value.getInt("v") == 1 && value.getString("sub") == sha256(credentials.bearer()) && value
            .getString("nonce") == nonce) { context.getString(R.string
            .rewards_message_the_reward_response_does_not_match_this_request_36) }
        val received = SystemClock.elapsedRealtime()
        val sameBoot = bootCount < 0 || bootCount == receiptCache.currentBoot()
        check(started >= 0L && (received >= started || !sameBoot) && (!requireFreshResponse ||
            received - started <= 60_000L)) { context.getString(R.string
            .rewards_message_the_reward_response_timed_out_37) }
        val issued = value.getLong("issuedAtMs")
        val expires = value.getLong("expiresAtMs")
        val total = value.getInt("totalAds")
        val today = value.getInt("adsToday")
        val pending = value.getString("pendingIntentId").takeIf { it.isNotBlank() }
        check(issued > 0L && expires >= 0L && expires <= issued + 72L * 3_600_000L && total >= 0 && today in 0..24)
        check(pending == null || pending.matches(Regex("[0-9a-f-]{36}")))
        return RewardSnapshot(
            issued, expires, total, today, value.getLong("day"), value.getLong("lastGrantMs"), pending,
            value.getLong("pendingUntilMs"), value.getString("intentState"), value.getBoolean("appVerified"),
            value.getBoolean("deviceOk"), started, bootCount,
        )
    }

    private fun messageFor(code: String): String = when (code) {
        "PENDING_REWARD" -> context.getString(R.string
            .rewards_message_a_reward_is_pending_tap_refresh_to_check_its_status_you_38)
        "DAILY_LIMIT" -> context.getString(R.string
            .rewards_message_you_reached_the_daily_quota_of_24_rewards_or_pending_at_39)
        "VIP_CAP" -> context.getString(R.string.gb3_vip_cap_reached)
        "COOLDOWN", "RATE_LIMIT" -> context.getString(R.string.rewards_message_wait_one_minute_before_trying_again_41)
        "APP_NOT_RECOGNIZED", "PLAY_LICENSE_REQUIRED" -> context.getString(R.string
            .rewards_message_install_or_update_the_official_version_from_google_play_42)
        "DEVICE_INTEGRITY_REQUIRED" -> context.getString(R.string
            .rewards_message_this_device_does_not_meet_the_configured_reward_integri_43)
        "SERVER_CONFIGURATION" -> context.getString(R.string
            .rewards_message_the_developer_needs_to_configure_the_rewards_service_44)
        else -> context.getString(R.string.rewards_message_could_not_confirm_the_reward_yet_check_your_connection_45)
    }

    companion object {
        fun sha256(text: String): String = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
    }
}
