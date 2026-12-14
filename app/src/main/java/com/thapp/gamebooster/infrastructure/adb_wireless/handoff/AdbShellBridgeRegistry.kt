package com.thapp.gamebooster.infrastructure.adb_wireless.handoff

import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import com.thapp.gamebooster.core.shell.AdbShellHandoffProtocol
import com.thapp.gamebooster.privileged.adb.IAdbPrivilegedService
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object AdbShellBridgeRegistry {
    const val AUTHORITY = AdbShellHandoffProtocol.AUTHORITY
    const val REGISTER = AdbShellHandoffProtocol.REGISTER
    const val EXTRA_BINDER = AdbShellHandoffProtocol.EXTRA_BINDER
    const val EXTRA_GENERATION = AdbShellHandoffProtocol.EXTRA_GENERATION
    const val PROTOCOL = 2
    private val issued = AtomicLong(0L)
    private val appProcessLease = Binder()
    fun appProcessLease(): IBinder = appProcessLease
    private val mutableService = MutableStateFlow<IAdbPrivilegedService?>(null)
    val service = mutableService.asStateFlow()
    private var expectedToken: ByteArray? = null
    private var expiresAt: Long = 0L
    private var expectedGeneration: Long = -1L
    private var death: IBinder.DeathRecipient? = null

    @Synchronized
    fun expect(token: String): Long {
        require(AdbShellHandoffProtocol.acceptsToken(token))
        revokeShellBridge()
        val generation = issued.incrementAndGet()
        expectedToken = token.toByteArray(Charsets.US_ASCII)
        expectedGeneration = generation
        expiresAt = SystemClock.elapsedRealtime() + 30_000L
        return generation
    }

    @Synchronized
    fun register(callerUid: Int, token: String?, generation: Long, binder: IBinder?): Boolean {
        val candidate = token?.toByteArray(Charsets.US_ASCII) ?: return false
        val validToken = expectedToken?.let {
            MessageDigest.isEqual(it, candidate)
        } ?: false
        if (callerUid != Process.SHELL_UID || binder == null ||
            !validToken || generation != expectedGeneration ||
            SystemClock.elapsedRealtime() > expiresAt || !binder.isBinderAlive
        ) return false
        val typed = IAdbPrivilegedService.Stub.asInterface(binder) ?: return false
        if (runCatching {
                typed.protocolVersion == PROTOCOL && typed.serverUid == Process.SHELL_UID &&
                    typed.sessionGeneration == generation && typed.ping(generation)
            }.getOrDefault(false).not()
        ) return false
        val onDeath = IBinder.DeathRecipient {
            synchronized(this) {
                if (mutableService.value?.asBinder() === binder) {
                    mutableService.value = null
                }
            }
        }
        if (runCatching { binder.linkToDeath(onDeath, 0) }.isFailure) return false
        death = onDeath
        expectedToken?.fill(0)
        expectedToken = null
        expiresAt = 0L
        mutableService.value = typed
        return true
    }

    @Synchronized
    fun revokeShellBridge() {
        mutableService.value?.asBinder()?.let { old ->
            death?.let { runCatching { old.unlinkToDeath(it, 0) } }
        }
        mutableService.value = null
        death = null
        expectedToken?.fill(0)
        expectedToken = null
        expiresAt = 0L
    }

    @Synchronized
    fun pendingGeneration(): Long = expectedGeneration

    @Synchronized
    fun activeGeneration(): Long = mutableService.value?.let {
        runCatching { it.sessionGeneration }.getOrDefault(-1L)
    } ?: -1L
}
