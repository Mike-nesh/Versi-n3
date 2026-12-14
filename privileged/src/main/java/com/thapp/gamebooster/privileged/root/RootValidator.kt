package com.thapp.gamebooster.privileged.root

import android.content.Context
import com.thapp.gamebooster.privileged.R
import android.os.SystemClock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class RootProbeResult(
    val available: Boolean,
    val uid: Int?,
    val suBinaryPath: String?,
    val reason: String,
    val implementation: RootImplementation = RootImplementation.UNKNOWN,
    val versionEvidence: String? = null,
    val status: RootVerificationStatus = if (available && uid == 0) {
        RootVerificationStatus.VERIFIED
    } else {
        RootVerificationStatus.PROVIDER_NOT_FOUND
    },
    val selinuxMode: String? = null,
    val rootServiceAvailable: Boolean = false,
)

enum class RootVerificationStatus {
    DISCONNECTED,
    CONNECTING,
    VERIFIED,
    PROVIDER_NOT_FOUND,
    AUTHORIZATION_REQUIRED,
    WRONG_UID,
    ROOT_SERVICE_UNAVAILABLE,
    ERROR,
}

@Singleton
class RootValidator @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
    private val client: com.thapp.gamebooster.privileged.ipc.PrivilegedServiceClient,
    private val shell: RootLibsuShell,
) {

    private val probeMutex = Mutex()

    @Volatile
    private var cachedProbe: RootProbeResult? = null

    @Volatile
    private var cachedAtElapsedMillis: Long = 0L

    fun cachedVerifiedAuthorization(): RootProbeResult? {
        val result = cachedProbe ?: return null
        val age = SystemClock.elapsedRealtime() - cachedAtElapsedMillis
        return result.takeIf {
            it.available && it.uid == 0 && age >= 0L && age < CACHE_TTL_MILLIS
        }
    }

    suspend fun probe(forceRefresh: Boolean = false): RootProbeResult = withContext(Dispatchers.IO) {
        val now = SystemClock.elapsedRealtime()
        val currentCached = cachedProbe
        if (!forceRefresh && currentCached != null && (now - cachedAtElapsedMillis) < CACHE_TTL_MILLIS) {
            return@withContext currentCached
        }

        probeMutex.withLock {
            val recheckNow = SystemClock.elapsedRealtime()
            val recheckCached = cachedProbe
            if (!forceRefresh && recheckCached != null && (recheckNow - cachedAtElapsedMillis) < CACHE_TTL_MILLIS) {
                return@withLock recheckCached
            }

            val suPath = RootIdentity.findSu()
            val shellIdentity = shell.execute(
                com.thapp.gamebooster.privileged.command.SystemCommand.Identity,
                PROBE_TIMEOUT_MILLIS,
            )
            val shellUid = shellIdentity.takeIf { it.isSuccess }?.stdout?.let { parseUid(it) }
            if (shellUid == null) {
                return@withLock RootProbeResult(
                    available = false,
                    uid = null,
                    suBinaryPath = suPath,
                    reason = if (suPath == null) {
                        context.getString(R.string.root_probe_0)
                    } else {
                        context.getString(R.string.root_probe_1) +
                            " [exit=${shellIdentity.exitCode}, " +
                            "output=${shellIdentity.stdout.trim().take(120)}, " +
                            "error=${shellIdentity.failureReason.orEmpty().take(120)}]"
                    },
                    status = if (suPath == null) {
                        RootVerificationStatus.PROVIDER_NOT_FOUND
                    } else {
                        RootVerificationStatus.AUTHORIZATION_REQUIRED
                    },
                ).also { result ->
                    cachedProbe = result
                    cachedAtElapsedMillis = SystemClock.elapsedRealtime()
                }
            }

            if (shellUid != 0) {
                return@withLock RootProbeResult(
                    available = false,
                    uid = shellUid,
                    suBinaryPath = suPath,
                    reason = context.getString(R.string.root_probe_3, shellUid),
                    status = RootVerificationStatus.WRONG_UID,
                ).also { result ->
                    cachedProbe = result
                    cachedAtElapsedMillis = SystemClock.elapsedRealtime()
                }
            }

            val serviceIdentity = client.execute(
                com.thapp.gamebooster.privileged.command.SystemCommand.Identity,
                true,
                PROBE_TIMEOUT_MILLIS,
            )
            val serviceUid = serviceIdentity.takeIf { it.isSuccess }?.stdout?.let { parseUid(it) }
            if (serviceUid != 0) {
                return@withLock RootProbeResult(
                    available = false,
                    uid = shellUid,
                    suBinaryPath = suPath,
                    reason = context.getString(R.string.root_probe_4),
                    status = RootVerificationStatus.ROOT_SERVICE_UNAVAILABLE,
                ).also { result ->
                    cachedProbe = result
                    cachedAtElapsedMillis = SystemClock.elapsedRealtime()
                }
            }

            val version = shell.execute(
                com.thapp.gamebooster.privileged.command.SystemCommand.RootVersion,
                PROBE_TIMEOUT_MILLIS,
            ).takeIf { it.isSuccess }?.stdout?.take(512)
            val selinuxMode = client.execute(
                com.thapp.gamebooster.privileged.command.SystemCommand.SelinuxStatus,
                true,
                PROBE_TIMEOUT_MILLIS,
            ).takeIf { it.isSuccess }?.stdout?.trim()
                ?.takeIf { it == "Enforcing" || it == "Permissive" }
            val identified = RootProbeResult(
                available = true,
                uid = 0,
                suBinaryPath = suPath ?: "su",
                reason = context.getString(R.string.root_probe_2),
                implementation = RootIdentity.classify(version),
                versionEvidence = version,
                status = RootVerificationStatus.VERIFIED,
                selinuxMode = selinuxMode,
                rootServiceAvailable = true,
            )
            cachedProbe = identified
            cachedAtElapsedMillis = SystemClock.elapsedRealtime()
            identified
        }
    }

    suspend fun invalidate() = probeMutex.withLock {
        cachedProbe = null
        cachedAtElapsedMillis = 0L
    }

    companion object {
        fun parseUid(rawOutput: String): Int? {
            UID_ONLY_REGEX.matchEntire(rawOutput.trim())?.groupValues?.getOrNull(1)
                ?.toIntOrNull()?.let { return it }
            val values = UID_FIELD_REGEX.findAll(rawOutput).mapNotNull {
                it.groupValues.getOrNull(1)?.toIntOrNull()
            }.toList()
            return values.singleOrNull()
        }

        private const val PROBE_TIMEOUT_MILLIS = 3000L
        private const val CACHE_TTL_MILLIS = 15_000L
        private val UID_ONLY_REGEX = Regex("^([0-9]{1,7})$")
        private val UID_FIELD_REGEX = Regex("(?:^|\\s)uid=([0-9]{1,7})(?:\\(|\\s|$)")
    }
}
