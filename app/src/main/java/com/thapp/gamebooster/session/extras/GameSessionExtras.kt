package com.thapp.gamebooster.session.extras

import com.thapp.gamebooster.infrastructure.persistence.normal.NormalPreferencesStore
import android.app.NotificationManager
import android.content.Context
import android.net.VpnService
import com.thapp.gamebooster.R
import com.thapp.gamebooster.engines.dnd.DndEngine
import com.thapp.gamebooster.engines.dnd.DndResult
import com.thapp.gamebooster.infrastructure.normal.NormalActionsEngine
import com.thapp.gamebooster.infrastructure.system_apis.LoopbackVpnFirewallService
import com.thapp.gamebooster.engines.vpn.policy.AppNetPolicyRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import androidx.core.content.edit

@Singleton
@android.annotation.SuppressLint("ApplySharedPref", "UseKtx")
class GameSessionExtras @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dnd: DndEngine,
    private val networkPolicies: AppNetPolicyRepository,
    private val normalActions: NormalActionsEngine,
    private val preferences: NormalPreferencesStore,
) {
    private val prefs =
        context.getSharedPreferences("gb3_session_extras", Context.MODE_PRIVATE)

    var focusEnabled: Boolean
        get() = prefs.getBoolean("focus_enabled", false)
        set(value) { prefs.edit { putBoolean("focus_enabled", value) } }

    var autoShieldEnabled: Boolean
        get() = prefs.getBoolean("auto_shield_enabled", false)
        set(value) { prefs.edit { putBoolean("auto_shield_enabled", value) } }

    fun hasPendingExtrasRestore(): Boolean =
        prefs.getBoolean("owns_dnd", false) ||
            prefs.getBoolean("owns_vpn", false) ||
            normalActions.hasPendingControls()

    suspend fun prepareForGame(gamePackage: String): List<String> {
        val notes = mutableListOf<String>()
        if (focusEnabled) {
            val mode = preferences.dndProfile().targetMode
            val desired = mode.interruptionFilter
            val snapshot = dnd.readState()
            when {
                prefs.getBoolean("owns_dnd", false) ->
                    notes += context.getString(R.string.gb3_focus_not_allowed)
                !snapshot.isKnown || !snapshot.hasPolicyAccess ->
                    notes += context.getString(R.string.gb3_focus_not_allowed)
                snapshot.interruptionFilter == desired -> Unit
                !prefs.edit()
                    .putInt("restore_dnd_filter", snapshot.interruptionFilter)
                    .putInt("set_dnd_filter", desired)
                    .putBoolean("owns_dnd", true)
                    .commit() ->
                    notes += context.getString(R.string.gb3_focus_not_allowed)
                else -> {

                    val result = try {
                        dnd.enableIfUnchanged(
                            mode,
                            snapshot.interruptionFilter,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        DndResult.Failed(error.message.orEmpty())
                    }
                    when (result) {
                        is DndResult.Applied ->
                            notes += context.getString(R.string.gb3_focus_applied)
                        is DndResult.Failed ->
                            notes += result.reason
                        is DndResult.PolicyAccessMissing,
                        is DndResult.VerificationFailed ->
                            notes += context.getString(R.string.gb3_focus_not_allowed)
                        is DndResult.AlreadyActive,
                        is DndResult.Restored -> Unit
                    }
                    if (result !is DndResult.Applied) {
                        val current = runCatching { dnd.readState() }.getOrNull()

                        if (current?.isKnown == true &&
                            current.interruptionFilter != desired) {
                            prefs.edit().putBoolean("owns_dnd", false).commit()
                        }
                    }
                }
            }
        }

        if (autoShieldEnabled) {
            if (VpnService.prepare(context) != null) {
                notes += context.getString(R.string.gb3_shield_unavailable)
            } else {

                val blocked = try {
                    networkPolicies.blockedPackages() -
                        context.packageName - gamePackage
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    notes += context.getString(R.string.gb3_shield_unavailable)
                    emptySet()
                }
                if (blocked.isEmpty() ||
                    prefs.getBoolean("owns_vpn", false) ||
                    LoopbackVpnFirewallService.status.value.running) {
                    notes += context.getString(R.string.gb3_shield_unavailable)
                } else if (!prefs.edit()
                        .putBoolean("owns_vpn", true).commit()) {
                    notes += context.getString(R.string.gb3_shield_unavailable)
                } else {

                    try {
                        LoopbackVpnFirewallService.startTemporary(context, blocked)
                        notes += context.getString(R.string.gb3_shield_requested)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        notes += error.message ?:
                            context.getString(R.string.gb3_shield_unavailable)
                        if (!LoopbackVpnFirewallService.isTemporary(context) &&
                            !LoopbackVpnFirewallService.status.value.running) {
                            prefs.edit().putBoolean("owns_vpn", false).commit()
                        }
                    }
                }
            }
        }
        return notes
    }

    suspend fun restore() {
        if (prefs.getBoolean("owns_dnd", false)) {
            try {
            val previous = prefs.getInt(
                "restore_dnd_filter",
                NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
            )
            val applied = prefs.getInt(
                "set_dnd_filter",
                NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
            )
            val current = dnd.readState()
            if (current.isKnown && current.interruptionFilter == applied &&
                previous != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
                when (dnd.restore(previous)) {
                    is DndResult.Restored,
                    is DndResult.AlreadyActive -> {
                        val verified = dnd.readState()
                        if (verified.isKnown &&
                            verified.interruptionFilter == previous) {
                            prefs.edit().putBoolean("owns_dnd", false).commit()
                        }
                    }
                    else -> Unit
                }
            } else if (current.isKnown && current.interruptionFilter != applied) {

                prefs.edit().putBoolean("owns_dnd", false).commit()
            }

            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {

                android.util.Log.w(
                    "GameSessionExtras", "DND recovery remains pending", error)
            }
        }

        if (prefs.getBoolean("owns_vpn", false)) {
            try {
                if (LoopbackVpnFirewallService.isTemporary(context)) {
                    if (LoopbackVpnFirewallService.stopAndAwait(context, temporaryOnly = true) &&
                        !LoopbackVpnFirewallService.isTemporary(context)) {
                        prefs.edit().putBoolean("owns_vpn", false).commit()
                    }
                } else {

                    prefs.edit().putBoolean("owns_vpn", false).commit()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w(
                    "GameSessionExtras",
                    "VPN cleanup incomplete; ownership record retained",
                    error,
                )
            }
        }
        restoreNormalSafely()
    }

    private suspend fun restoreNormalSafely() {
        try {
            normalActions.restoreAllNormal()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("GameSessionExtras", "Normal action recovery incomplete", error)
        }
    }
}
