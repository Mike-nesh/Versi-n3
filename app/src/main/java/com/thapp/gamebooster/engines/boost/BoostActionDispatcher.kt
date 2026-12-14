package com.thapp.gamebooster.engines.boost

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.operation.OperationMode
import com.thapp.gamebooster.core.operation.OperationRegistry
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.infrastructure.normal.CatalogNormalActions
import com.thapp.gamebooster.infrastructure.normal.NormalActionsEngine
import com.thapp.gamebooster.engines.session.RootSessionController
import com.thapp.gamebooster.engines.session.SessionTuningEngine
import com.thapp.gamebooster.engines.session.hasActionRecovery
import com.thapp.gamebooster.engines.session.recoveryActionNumbers
import com.thapp.gamebooster.engines.session.restoreAction
import com.thapp.gamebooster.engines.session.restoreExtendedAction
import com.thapp.gamebooster.engines.session.executeExtendedShell
import com.thapp.gamebooster.presentation.catalog.catalogText
import com.thapp.gamebooster.core.operation.CatalogExecutionPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BoostActionDispatcher @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val normal: NormalActionsEngine,
    private val tuning: SessionTuningEngine,
    private val catalogNormal: CatalogNormalActions,
    private val rootController: RootSessionController,
) {
    suspend fun dispatch(actionNumber: Int, targetPackage: String, value: String? = null,
        manualConfirmed: Boolean = false): OperationReport {
        val id = OperationId.fromLegacyNumber(actionNumber)
            ?: return OperationReport.notExecuted(
                context.getString(R.string.message_unknown_action_35),
                context.getString(R.string.message_catalog_36),
                context.getString(R.string.message_not_executed_37),
            )
        val descriptor = OperationRegistry.get(id)
        fun denied(reason: String, status: VerificationStatus = VerificationStatus.NOT_SUPPORTED) =
            OperationReport.notExecuted(
            context.catalogText(descriptor.advertisedTitle),
            context.catalogText(descriptor.advertisedMechanism),
            reason,
            authorizationRequirement = requirement(id),
            verificationStatus = status,
            operationId = id.name,
        )
        CatalogExecutionPolicy.blockReason(descriptor)?.let { return denied(context.catalogText(it)) }
        if (
            actionNumber !in CatalogExecutionPolicy.adapterValidatedInputs && !descriptor.acceptsOperationInput(value)
        ) {
            return denied(context.getString(R.string.message_select_a_valid_value_for_this_function_38))
        }
        val requiresManualConfirm = CatalogExecutionPolicy.requiresManualConfirmation(descriptor)
        if (requiresManualConfirm && !manualConfirmed) {
            return denied(context.getString(R.string.message_confirm_the_manual_setting_warning_first_39))
        }
        if (id.requiredMode == OperationMode.ROOT && tuning.selectedMode != AuthorizationMode.ROOT_DIRECT) {
            return denied(context.getString(R.string
                .message_select_root_explicitly_the_channel_will_not_change_auto_40), VerificationStatus.REQUIRES_ROOT)
        }
        if (id.requiredMode == OperationMode.SHELL && tuning.selectedMode == AuthorizationMode.NORMAL &&
            id !in setOf(OperationId.DESACTIVAR_VIBRACION_HAPTICA_EN_PARTIDA,
                OperationId.FIJAR_BRILLO_MANUAL_DESACTIVAR_ADAPTATIVO)) {
            return denied(context.getString(R.string.message_select_shell_or_root_explicitly_41),
                VerificationStatus.REQUIRES_SHELL)
        }
        if (id in setOf(OperationId.MODO_BATERIA_CRITICA_DESACTIVA_BOOSTS_SI_15,
            OperationId.THERMAL_SESSION_GUARD)) tuning.enforceSessionLimits()
        val report = when {
            id in setOf(
                OperationId.SILENCIAR_APP_ESPECIFICA_POR_X_MINUTOS,
                OperationId.BLOQUEAR_NOTIFICACIONES_DE_APPS_NO_JUEGO,
                OperationId.PAUSAR_SINCRONIZACION_AUTOMATICA_DE_CUENTAS,
                OperationId.GAME_TRAFFIC_PRIORITY,
                OperationId.MODO_SOLO_ESTE_JUEGO_SCREEN_PINNING,
                OperationId.MODO_BATERIA_CRITICA_DESACTIVA_BOOSTS_SI_15,
                OperationId.MODO_CARGANDO_ADAPTA_BOOST_TERMICO,
                OperationId.RECORDATORIO_DE_PAUSA_SALUDABLE,
                OperationId.DESACTIVAR_VIBRACION_HAPTICA_EN_PARTIDA,
                OperationId.FIJAR_BRILLO_MANUAL_DESACTIVAR_ADAPTATIVO,
            ) -> normal.executeActionByNumber(actionNumber, targetPackage, value)

            id in setOf(OperationId.GAME_MODE_API_MODO_PERFORMANCE,
                OperationId.REDUCCION_DE_RESOLUCION_AL_85_SAFE_TEST,
                    OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE,
                        OperationId.ACTIVAR_CACHED_APPS_FREEZER_ANDROID_11,
                            OperationId.DESACTIVAR_BLUETOOTH_CON_CONFIRMACION) ->
                tuning.applyCatalogAction(actionNumber, targetPackage, value, manualConfirmed)
            id in setOf(
                OperationId.PROTEGER_EL_PROCESO_DEL_JUEGO_CONTRA_OOM_KILLER,
                OperationId.ACTIVAR_BYPASS_CHARGING_ALIMENTACION_DIRECTA,
                OperationId.AFINIDAD_DE_CPU_TASKSET_A_NUCLEOS_BIG_PRIME,
                OperationId.PRIORIDAD_MAXIMA_DE_CPU_E_I_O_RENICE_15_IONICE,
                OperationId.ADRENO_ACTIVAR_SIMPLE_GPU_ALGORITHM,
                OperationId.MALI_POLITICA_DVFS_ALWAYS_ON_COARSE_DEMAND,
                OperationId.DESACTIVAR_AHORRO_DE_ENERGIA_WIFI_POWER_SAVE_OFF,
                OperationId.EJECUTAR_FSTRIM_EN_DATA,
                OperationId.LIMPIAR_CACHE_DE_RUTAS_Y_DNS_DEL_SISTEMA,
                OperationId.LIMPIAR_CACHE_DE_SHADERS_VULKAN_OPENGL_Y_DALVIK,
                OperationId.ELEVAR_FRECUENCIA_MINIMA_DE_CPU_AL_60,
                OperationId.ELEVAR_TOP_APP_UCLAMP_MIN_AL_60,
                OperationId.CAMBIAR_ALGORITMO_ZRAM_A_LZ4_BAJA_LATENCIA,
                OperationId.AJUSTAR_VM_SWAPPINESS_A_100_OPTIMIZADO_ZRAM,
                OperationId.AJUSTAR_VM_VFS_CACHE_PRESSURE_A_50,
                OperationId.AJUSTAR_VM_DIRTY_RATIO_15_Y_BACKGROUND_RATIO_5,
                OperationId.LIBERAR_PAGECACHE_LIMPIA_DROP_CACHES_1,
                OperationId.CAMBIAR_PLANIFICADOR_I_O_A_MQ_DEADLINE,
                OperationId.OPTIMIZAR_READ_AHEAD_KB_A_512_KB,
                OperationId.AUMENTAR_COLA_DE_PETICIONES_I_O_NR_REQUESTS_256,
                OperationId.DESACTIVAR_ESTADISTICAS_I_O_DE_DISCO_IOSTATS_0,
                OperationId.ALGORITMO_DE_CONGESTION_TCP_A_BBR_CUBIC,
                OperationId.ACTIVAR_TCP_LOW_LATENCY_TCP_LOW_LATENCY_1,
                OperationId.ACTIVAR_TCP_FAST_OPEN_TCP_FASTOPEN_3,
                OperationId.ACTIVAR_TCP_TIMESTAMPS_PRECISOS,
                OperationId.ACTIVAR_TCP_SACK_Y_DSACK,
                OperationId.REDUCIR_BUFFER_BLOAT_TCP_TCP_NOTSENT_LOWAT_16KB,
                OperationId.SILENCIAR_LOGS_VERBOSOS_DEL_KERNEL_PRINTK,
                OperationId.CONFIGURAR_KERNEL_PANIC_5_PARA_AUTO_REINICIO_SEGURO,
                OperationId.NETWORK_PROFILE,
            ) -> rootController.executeRootAction(actionNumber, targetPackage, value, manualConfirmed)
            id in setOf(
                OperationId.RESTRINGIR_RED_EN_2O_PLANO_POR_APP,
                OperationId.WIFI_SCAN_THROTTLING_ACTIVADO,
                OperationId.DESACTIVAR_ESCANEO_BLE_EN_SEGUNDO_PLANO,
                OperationId.OPTIMIZAR_COLA_DE_PAQUETES_WIFI,
                OperationId.HIBERNAR_APPS_PESADAS_SELECCIONADAS,
                OperationId.TRIM_DE_MEMORIA_A_PROCESOS_EN_CACHE,
                OperationId.LIMITAR_PROCESOS_EN_2O_PLANO_MAX_4,
                OperationId.SENSIBILIDAD_TACTIL_ALTA_TOUCH_BOOST,
                OperationId.VELOCIDAD_DE_PUNTERO_MUESTREO_TACTIL_7,
                OperationId.REDUCIR_SENSIBILIDAD_DE_GESTOS_DE_BORDE,
                OperationId.DESACTIVAR_CAPTURA_CON_3_DEDOS_EN_PARTIDA,
                OperationId.XIAOMI_POCO_TOUCH_SAMPLING_ALTO_EN_GAME_TURBO,
                OperationId.SAMSUNG_ONE_UI_FORZAR_MODO_DE_REFRESCO_ALTO,
                OperationId.REALME_ONEPLUS_OPPO_MODO_ALTO_RENDIMIENTO,
                OperationId.MOTOROLA_PERFIL_RENDIMIENTO_MOTO_GAMETIME,
                OperationId.PAUSE_APP_UPDATES,
                OperationId.LIMPIAR_CACHE_CODE_CACHE_DEL_JUEGO,
                OperationId.FORZAR_DOZE_LIGERO_INMEDIATO_A_APPS_DE_FONDO,
                OperationId.COMPILACION_AOT_GUIADA_POR_PERFIL_SPEED_PROFILE,
            ) -> tuning.executeExtendedShell(actionNumber, targetPackage, value, manualConfirmed)
            id == OperationId.FREEZE_SELECTED_APPS -> {
                val rootFrozen = if (tuning.selectedMode == AuthorizationMode.ROOT_DIRECT) {
                    rootController.executeRootAction(actionNumber, targetPackage, value, manualConfirmed)
                        .takeIf { it.wasVerified }
                } else {
                    null
                }
                rootFrozen ?: tuning.executeExtendedShell(actionNumber, targetPackage, value, manualConfirmed)
            }
            id in setOf(OperationId.WHITELIST_DE_USUARIO_APPS_QUE_NUNCA_SE_TOCAN,
                OperationId.SNAPSHOT_Y_ROLLBACK_AUTOMATICO_EN_BOOT_EMERGENCY, OperationId.AIRPLANE_SETTINGS,
                    OperationId.GAME_PROFILE_PRESET, OperationId.GAME_GENRE_PROFILE,
                        OperationId.THERMAL_SESSION_GUARD, OperationId.OVERLAY_METRICS,
                            OperationId.OVERLAY_CONFIGURATION, OperationId.RECORDING_PROTECTION,
                                OperationId.SAFE_REVERSIBLE_MODE, OperationId.CONNECTION_DIAGNOSTIC,
                                    OperationId.PERMISSION_DIAGNOSTIC, OperationId.GAME_DIAGNOSTIC,
                                        OperationId.DND_TEMPORAL_CON_TEMPORIZADOR_30M_1H_2H,
                                        OperationId.MODO_POST_SESION_EXTENDER_DND_5_MIN,
                                        OperationId.CONSULTAR_GAMEMANAGER_ANDROID_12,
                                        OperationId.MODO_INMERSIVO_PROPIA_APP,
                                        OperationId.KILLBACKGROUNDPROCESSES_DE_APPS_NO_EXENTAS,
                                        OperationId.HISTORIAL_DE_SESIONES_CON_METRICAS,
                                        OperationId.COMPARATIVA_ANTES_DESPUES_POR_BOOST,
                                        OperationId.THERMAL_DIAGNOSTIC) ->
                catalogNormal.executeCatalogAction(actionNumber, targetPackage, value)
            else -> tuning.applyCatalogAction(actionNumber, targetPackage, value, manualConfirmed)
        }
        return report.copy(
            action = context.catalogText(descriptor.advertisedTitle),
            operationId = id.name,
            method = "${context.catalogText(descriptor.advertisedMechanism)}\n${report.method}",
            individuallyReversible = tuning.hasActionRecovery(actionNumber) ||
                normal.hasActionRecovery(actionNumber, targetPackage),
        )
    }

    fun activeActionNumbers(targetPackage: String): Set<Int> =
        tuning.recoveryActionNumbers() + normal.activeActionNumbers(targetPackage)

    suspend fun expireTimedActions() {
        normal.expireTimedDnd()
    }

    suspend fun restoreNormalControls() = normal.restoreAllNormal()

    suspend fun restoreAction(
        actionNumber: Int,
        targetPackage: String,
        previousReport: OperationReport?,
    ): OperationReport? {
        val report = previousReport ?: recoveryReport(actionNumber) ?: return null
        val results = listOfNotNull(
            tuning.restoreAction(actionNumber, report),
            normal.restoreAction(actionNumber, targetPackage, report),
            tuning.restoreExtendedAction(actionNumber, report),
        )
        if (results.isEmpty()) return null

        val restored = results.all { it.restoration?.success == true }
        val pending = results.any { it.individuallyReversible }
        val details = results.mapNotNull { it.restoration?.details }
            .distinct()
            .joinToString("\n")
        return report.withRestoration(restored = restored, details = details, reversible = pending)
    }

    private fun recoveryReport(actionNumber: Int): OperationReport? {
        val id = OperationId.fromLegacyNumber(actionNumber) ?: return null
        val descriptor = OperationRegistry.get(id)
        return OperationReport.notExecuted(
            context.catalogText(descriptor.advertisedTitle),
            context.catalogText(descriptor.advertisedMechanism),
            "",
            authorizationRequirement = requirement(id),
            verificationStatus = VerificationStatus.NOT_VERIFIED,
            operationId = id.name,
        )
    }

    private fun requirement(id: OperationId) = when (id.requiredMode) {
        OperationMode.NORMAL -> OperationReport.AuthorizationRequirement.NORMAL
        OperationMode.SHELL -> OperationReport.AuthorizationRequirement.SHELL
        OperationMode.ROOT -> OperationReport.AuthorizationRequirement.ROOT
    }
}
