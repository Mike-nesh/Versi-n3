package com.thapp.gamebooster.infrastructure.normal

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.engines.dnd.DndEngine
import com.thapp.gamebooster.engines.dnd.DndResult
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.infrastructure.persistence.normal.NormalPreferencesStore
import com.thapp.gamebooster.infrastructure.persistence.profile.GameProfileBinaryCodec
import com.thapp.gamebooster.infrastructure.normal.actions.NormalDeviceControllers
import com.thapp.gamebooster.infrastructure.normal.actions.NormalPowerActions
import com.thapp.gamebooster.infrastructure.normal.actions.NormalSessionActions
import com.thapp.gamebooster.engines.vpn.policy.GameTrafficQosController
import com.thapp.gamebooster.monitor.overlay.OverlayConfigStore
import com.thapp.gamebooster.monitor.overlay.OverlayService
import com.thapp.gamebooster.session.profile.GameProfileRepository
import com.thapp.gamebooster.infrastructure.normal.actions.NormalFocusControllers
import com.thapp.gamebooster.ui.profiles.ActiveProfileBus
import com.thapp.gamebooster.ui.settings.AppearancePreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private const val DEFAULT_BREAK_MINUTES = 45
private const val DEFAULT_BRIGHTNESS_PERCENT = 80
private val PROFILE_PRESET_ACTIONS = setOf(OperationId.GAME_PROFILE_PRESET, OperationId.GAME_GENRE_PROFILE)
private val REVERSIBLE_NORMAL_ACTION_NUMBERS = listOf(
    OperationId.FIJAR_BRILLO_MANUAL_DESACTIVAR_ADAPTATIVO,
    OperationId.DESACTIVAR_VIBRACION_HAPTICA_EN_PARTIDA,
    OperationId.MODO_SOLO_ESTE_JUEGO_SCREEN_PINNING,
    OperationId.BLOQUEAR_NOTIFICACIONES_DE_APPS_NO_JUEGO,
    OperationId.SILENCIAR_APP_ESPECIFICA_POR_X_MINUTOS,
    OperationId.PAUSAR_SINCRONIZACION_AUTOMATICA_DE_CUENTAS,
    OperationId.GAME_TRAFFIC_PRIORITY,
    OperationId.MODO_CARGANDO_ADAPTA_BOOST_TERMICO,
    OperationId.MODO_POST_SESION_EXTENDER_DND_5_MIN,
    OperationId.MODO_INMERSIVO_PROPIA_APP,
    OperationId.DND_TEMPORAL_CON_TEMPORIZADOR_30M_1H_2H,
    OperationId.GAME_PROFILE_PRESET,
    OperationId.GAME_GENRE_PROFILE,
    OperationId.OVERLAY_CONFIGURATION,
    OperationId.RECORDING_PROTECTION,
).map { it.legacyNumber }

@Singleton
@Suppress("LongParameterList")
class NormalActionsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val power: NormalPowerActions,
    private val session: NormalSessionActions,
    private val controllers: NormalDeviceControllers,
    private val focus: NormalFocusControllers,
    private val trafficQos: GameTrafficQosController,
    private val dnd: DndEngine,
    private val prefsStore: NormalPreferencesStore,
    private val appearance: AppearancePreferences,
    private val profiles: GameProfileRepository,
    private val whitelist: NeverOptimizeList,
) {
    private val overlayConfig by lazy { OverlayConfigStore(context) }

    suspend fun executeActionByNumber(
        actionNumber: Int,
        targetPackage: String,
        value: String? = null,
    ): OperationReport = when (OperationId.fromLegacyNumber(actionNumber)) {
        OperationId.SILENCIAR_APP_ESPECIFICA_POR_X_MINUTOS -> focus.applyTimedPackageMute(value, targetPackage)
        OperationId.BLOQUEAR_NOTIFICACIONES_DE_APPS_NO_JUEGO -> controllers.applyNotificationFilter(value != "off")
        OperationId.PAUSAR_SINCRONIZACION_AUTOMATICA_DE_CUENTAS -> focus.applyMasterSyncPause(value != "off")
        OperationId.GAME_TRAFFIC_PRIORITY -> trafficQos.prioritizeGameTraffic(targetPackage, value != "off")
        OperationId.MODO_SOLO_ESTE_JUEGO_SCREEN_PINNING -> controllers.verifyKeepAliveService().let { keepAlive ->
            if (keepAlive.execution == OperationReport.ExecutionOutcome.APPLIED) {
                power.executeSingleGameKioskPinAdvisory(targetPackage)
            } else {
                keepAlive
            }
        }
        OperationId.MODO_BATERIA_CRITICA_DESACTIVA_BOOSTS_SI_15 -> power.evaluateBatteryCrisis(null)
        OperationId.MODO_CARGANDO_ADAPTA_BOOST_TERMICO -> power.evaluateChargingThermalAdaptation(value != "off")
        OperationId.RECORDATORIO_DE_PAUSA_SALUDABLE -> session.executeBreakReminderSchedule(
            value?.toIntOrNull() ?: DEFAULT_BREAK_MINUTES,
        )
        OperationId.DESACTIVAR_VIBRACION_HAPTICA_EN_PARTIDA -> controllers.applyTouchHapticsAndSoundsOff()
        OperationId.FIJAR_BRILLO_MANUAL_DESACTIVAR_ADAPTATIVO -> controllers.applyBrightnessLimit(
            value?.toIntOrNull() ?: DEFAULT_BRIGHTNESS_PERCENT,
        )
        else -> OperationReport.notExecuted(
            context.getString(R.string.remaining_message_normal_operation_1_s_60, actionNumber.toString()),
            context.getString(R.string.remaining_message_normal_mode_61),
            context.getString(R.string.remaining_message_no_executor_available_for_this_operation_62),
        )
    }

    private class ActionRecovery(val pending: () -> Boolean, val restore: suspend () -> Boolean)

    private fun recoveryFor(action: OperationId, targetPackage: String): ActionRecovery? = when {
        controllers.hasActionRecovery(action) -> ActionRecovery({ true }) { controllers.restoreAction(action) }
        focus.hasActionRecovery(action) -> ActionRecovery({ true }) { focus.restoreAction(action) }
        action == OperationId.GAME_TRAFFIC_PRIORITY ->
            ActionRecovery({ trafficQos.hasPendingQos() }) { trafficQos.restore() }
        action == OperationId.MODO_CARGANDO_ADAPTA_BOOST_TERMICO ->
            ActionRecovery({ power.hasPendingChargingAdaptation() }) { power.restoreChargingAdaptation() }
        action == OperationId.MODO_POST_SESION_EXTENDER_DND_5_MIN ->
            ActionRecovery({ postSessionDndActive() }) { restorePostSessionDnd() }
        action == OperationId.MODO_INMERSIVO_PROPIA_APP ->
            ActionRecovery({ appearance.state.value.immersiveMode }) { restoreImmersiveMode() }
        action == OperationId.DND_TEMPORAL_CON_TEMPORIZADOR_30M_1H_2H ->
            ActionRecovery({ timedDndPending() }) { restoreTimedDnd() }
        action in PROFILE_PRESET_ACTIONS ->
            ActionRecovery({ prefsStore.getString(previousProfileKey(targetPackage)) != null }) {
                restoreProfile(targetPackage)
            }
        action == OperationId.OVERLAY_CONFIGURATION ->
            ActionRecovery({ overlayConfig.hasPrevious() }) { restoreOverlayConfig() }
        action == OperationId.RECORDING_PROTECTION ->
            ActionRecovery({ prefsStore.recordingAddedPackages().isNotEmpty() }) { restoreRecordingProtection() }
        else -> null
    }

    fun hasActionRecovery(actionNumber: Int, targetPackage: String): Boolean {
        val action = OperationId.fromLegacyNumber(actionNumber) ?: return false
        return recoveryFor(action, targetPackage)?.pending?.invoke() == true
    }

    fun activeActionNumbers(targetPackage: String): Set<Int> =
        REVERSIBLE_NORMAL_ACTION_NUMBERS.filterTo(LinkedHashSet()) { hasActionRecovery(it, targetPackage) }

    suspend fun restoreAction(
        actionNumber: Int,
        targetPackage: String,
        report: OperationReport,
    ): OperationReport? {
        val action = OperationId.fromLegacyNumber(actionNumber) ?: return null
        val restored = (recoveryFor(action, targetPackage) ?: return null).restore()
        val details = context.getString(
            if (restored) R.string.boost_feature_restored
            else R.string.message_could_not_complete_the_operation_14,
        )
        return report.withRestoration(
            restored = restored,
            details = details,
            reversible = !restored,
            individuallyReversible = !restored && hasActionRecovery(actionNumber, targetPackage),
        )
    }

    suspend fun restoreAllNormal() {
        controllers.restoreAllNormalSettings()
        focus.restoreFocusControls()
        power.restoreChargingAdaptation()
        trafficQos.restore()
        restorePostSessionDnd()
        restoreImmersiveMode()
        restoreTimedDnd()
        restoreAllProfiles()
        restoreOverlayConfig()
        restoreRecordingProtection()
    }

    fun hasPendingControls(): Boolean =
        controllers.hasPendingSettings() || focus.hasPendingFocusControls() ||
            power.hasPendingChargingAdaptation() || trafficQos.hasPendingQos() ||
            postSessionDndActive() || appearance.state.value.immersiveMode || timedDndPending() ||
            prefsStore.keysWithPrefix(PREVIOUS_PROFILE_PREFIX).isNotEmpty() || overlayConfig.hasPrevious() ||
            prefsStore.recordingAddedPackages().isNotEmpty()

    private fun postSessionDndActive(): Boolean = prefsStore.getBoolean(POST_SESSION_DND_KEY, false)

    private fun restorePostSessionDnd(): Boolean =
        !postSessionDndActive() || prefsStore.putBooleanAndVerify(POST_SESSION_DND_KEY, false)

    private fun restoreImmersiveMode(): Boolean {
        if (!appearance.state.value.immersiveMode) return true
        appearance.setImmersiveMode(false)
        return !appearance.state.value.immersiveMode
    }

    private fun timedDndPending(): Boolean = prefsStore.getInt(TIMED_DND_FILTER_KEY, Int.MIN_VALUE) != Int.MIN_VALUE

    /** Restaura el No molestar vencido; devuelve la hora de vencimiento si aún falta. */
    suspend fun expireTimedDnd(): Long? {
        if (!timedDndPending()) return null
        val expiresAt = prefsStore.getLong(TIMED_DND_EXPIRES_KEY, 0L)
        if (expiresAt > System.currentTimeMillis()) return expiresAt
        if (expiresAt > 0L) restoreTimedDnd()
        return null
    }

    private suspend fun restoreTimedDnd(): Boolean {
        val previous = prefsStore.getInt(TIMED_DND_FILTER_KEY, Int.MIN_VALUE)
        if (previous == Int.MIN_VALUE) return true
        return when (dnd.restore(previous)) {
            is DndResult.Restored ->
                listOf(TIMED_DND_FILTER_KEY, TIMED_DND_EXPIRES_KEY).map(prefsStore::removeKeyAndVerify).all { it }
            else -> false
        }
    }

    private fun restoreProfile(packageName: String): Boolean {
        val key = previousProfileKey(packageName)
        val encoded = prefsStore.getString(key) ?: return true
        val previous = GameProfileBinaryCodec.decode(encoded)
        if (previous == null) {
            prefsStore.removeKeyAndVerify(key)
            return false
        }
        val restored = profiles.getProfile(packageName) == null ||
            (ActiveProfileBus.saveAndSelect(previous) is GameProfileRepository.ProfileSaveResult.Saved &&
                profiles.getProfile(packageName) == previous)
        return restored && prefsStore.removeKeyAndVerify(key)
    }

    private fun restoreAllProfiles() = prefsStore.keysWithPrefix(PREVIOUS_PROFILE_PREFIX)
        .forEach { restoreProfile(it.removePrefix(PREVIOUS_PROFILE_PREFIX)) }

    private suspend fun restoreOverlayConfig(): Boolean {
        val previous = overlayConfig.loadPrevious() ?: return true
        val running = OverlayService.status.value.running
        val applied = overlayConfig.save(previous) && (!running || pushOverlayConfig(context, previous, true))
        return applied && overlayConfig.clearPrevious()
    }

    private fun restoreRecordingProtection(): Boolean {
        val added = prefsStore.recordingAddedPackages()
        if (added.isEmpty()) return true
        val failed = added.filterNot { whitelist.updateAndVerify(it, false) }
        if (failed.isEmpty()) return prefsStore.removeKeyAndVerify(RECORDING_ADDED_KEY)
        prefsStore.putStringAndVerify(RECORDING_ADDED_KEY, failed.joinToString(","))
        return false
    }
}
