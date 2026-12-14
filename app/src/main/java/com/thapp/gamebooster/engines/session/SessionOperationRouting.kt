package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.R

import android.app.NotificationManager
import android.os.Build
import com.thapp.gamebooster.core.command.SessionDeviceSpec
import com.thapp.gamebooster.core.command.TuningSpec

private const val DENSITY_PCT_MIN = 70
private const val DENSITY_PCT_MAX = 100
private const val DEFAULT_DENSITY_PCT = 85
private const val INTERVENTION_FPS_90 = 90

internal suspend fun SessionTuningEngine.dispatchOperation(number: Int, pkg: String,
    value: String?): TuningOutcome = when (val operation = OperationId.fromLegacyNumber(number)) {
    OperationId.AUTO_DND_AL_DETECTAR_JUEGO -> dnd.enable(if (value == "alarms") NotificationManager
        .INTERRUPTION_FILTER_ALARMS else NotificationManager.INTERRUPTION_FILTER_PRIORITY)
    OperationId.MODO_CONCENTRACION_DND_SILENCIAR_MENSAJERIA -> dnd.enable(
        NotificationManager.INTERRUPTION_FILTER_ALARMS)
    OperationId.PERFILES_AUTOMATICOS_POR_JUEGO -> {
        setAuto(pkg, !autoEnabled(pkg))
        TuningOutcome(
            true,
            false,
            if (autoEnabled(pkg)) context.getString(R.string
                .session_message_automatic_profile_enabled_when_launching_from_games_26) else context.getString(
                R.string.session_message_automatic_profile_disabled_27),
        )
    }
    OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE, OperationId.FORZAR_90HZ_EQUILIBRADO,
        OperationId.FORZAR_60HZ_AHORRO_TERMICO -> refreshRate(
        value?.toFloatOrNull() ?: when (operation) {
            OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE -> 120f
            OperationId.FORZAR_90HZ_EQUILIBRADO -> 90f
            else -> 60f
        },
    )
    OperationId.REDUCCION_DE_RESOLUCION_AL_85_SAFE_TEST,
        OperationId.REDUCCION_DE_RESOLUCION_AL_75_SAFE_TEST -> intervention(pkg, when (value) {
        "100" -> "1.0"
        "85" -> "0.85"
        "75" -> "0.75"
        else -> if (operation == OperationId.REDUCCION_DE_RESOLUCION_AL_85_SAFE_TEST) "0.85" else "0.75"
    }, null)
    OperationId.TARGET_FPS -> intervention(pkg, null, requireNotNull(value?.toIntOrNull()))
    OperationId.ADAPTIVE_FPS, OperationId.FRAME_STABILITY, OperationId.PREVENTIVE_THERMAL_PROFILE ->
        startAdaptive(number, pkg, requireNotNull(value?.toIntOrNull()))
    OperationId.APP_STANDBY_BUCKET_WORKING_SET -> transaction.applyTuningChanges(
        listOf("standby:${currentUser()}:$pkg" to "20"), boot())
    OperationId.DESACTIVAR_BLUETOOTH_CON_CONFIRMACION -> transaction.applyTuningChanges(
        listOf("radio:bluetooth" to "0"), boot()
    )
    OperationId.DESACTIVAR_NFC_DURANTE_LA_SESION -> transaction.applyTuningChanges(listOf("radio:nfc" to "0"), boot())
    OperationId.DNS_PRIVADO_CLOUDFLARE_1_1_1_1 -> when (value) {
        "google" -> applyDns("dns.google")
        "quad9" -> applyDns("dns.quad9.net")
        "opportunistic" -> transaction.applyTuningChanges(listOf("private_dns_mode" to "opportunistic"), boot())
        else -> applyDns("one.one.one.one")
    }
    OperationId.DNS_PRIVADO_GOOGLE_8_8_8_8 -> applyDns("dns.google")
    OperationId.DNS_PRIVADO_QUAD9_9_9_9_9 -> applyDns("dns.quad9.net")
    OperationId.DNS_PRIVADO_MODO_OPORTUNISTA_DOT -> transaction.applyTuningChanges(
        listOf("private_dns_mode" to "opportunistic"), boot())
    OperationId.GAME_MODE_API_MODO_PERFORMANCE, OperationId.GAME_MODE_API_MODO_BATTERY -> applyGameMode(pkg,
        value?.toIntOrNull() ?: if (operation == OperationId.GAME_MODE_API_MODO_PERFORMANCE) 2 else 3)
    OperationId.GAME_INTERVENTION_DOWNSCALE_0_85_120_FPS -> {
        val profile = requireNotNull(profiles.getProfile(pkg)) {
            context.getString(R.string.session_message_no_profile_is_saved_for_this_game_28)
        }
        intervention(
            pkg = pkg,
            scale = when (profile.preferredResolution) {
                "85%" -> "0.85"
                "75%" -> "0.75"
                else -> "1.0"
            },
            fps = profile.targetFps,
            desiredMode = profile.gameMode.systemValue,
            clearFps = profile.targetFps == null,
        )
    }
    OperationId.SUPRIMIR_HEADS_UP_NOTIFICATIONS_BANNERS -> transaction.applyTuningChanges(
        listOf("heads_up_notifications_enabled" to "0"), boot())
    OperationId.DESACTIVAR_SONIDOS_TACTILES_DEL_SISTEMA -> transaction.applyTuningChanges(
        listOf("sound_effects_enabled" to "0"), boot())
    OperationId.DESACTIVAR_VIBRACION_HAPTICA_EN_PARTIDA -> transaction.applyTuningChanges(
        listOf("haptic_feedback_enabled" to "0"), boot())
    OperationId.GOBERNADOR_CPU_A_PERFORMANCE_EN_TODOS_LOS_CLUSTERES -> cpuGovernor(value ?: "performance")
    OperationId.GOBERNADOR_CPU_A_SCHEDUTIL_BALANCE_TERMICO -> cpuGovernor("schedutil")
    OperationId.LIMITAR_FRECUENCIA_MAXIMA_AL_85_ANTI_THROTTLING -> cpuFrequencyCap()
    OperationId.ACTIVAR_EAS_SCHEDTUNE_UCLAMP_BOOST -> {
        val max = readHardware("/dev/cpuctl/top-app/cpu.uclamp.max")
        require(max == "max" || max?.toDoubleOrNull()?.let { it >= 60.0 } == true) { context.getString(R.string
            .session_message_the_uclamp_limit_does_not_allow_60_29) }
        transaction.applyTuningChanges(listOf("/dev/cpuctl/top-app/cpu.uclamp.min" to "60.00"), boot())
    }
    OperationId.CPU_PROFILE -> transaction.applyTuningChanges(cpuPresetChanges(requireNotNull(value)), boot())
    OperationId.LIMITAR_CORRIENTE_DE_CARGA_MIENTRAS_SE_JUEGA_1_5A -> transaction.applyTuningChanges(
        chargingChanges(), boot()
    )
    OperationId.CHARGING_PROFILE -> transaction.applyTuningChanges(
        chargingChanges() + cpuPresetChanges("equilibrado"), boot()
    )
    OperationId.AJUSTE_DE_DENSIDAD_DPI_PROPORCIONAL -> {
        val target = when (value) {
            "reset" -> "reset"
            else -> {
                val pct = value?.toIntOrNull()?.coerceIn(DENSITY_PCT_MIN, DENSITY_PCT_MAX) ?: DEFAULT_DENSITY_PCT
                val physical = SessionDeviceSpec.physicalDensity(command("wm density", false).stdout)
                    ?: return TuningOutcome(
                        false,
                        false,
                        context.getString(R.string.phase6_reason_node_incompatible),
                        unsupported = true,
                    )
                ((physical * pct) / DENSITY_PCT_MAX).coerceIn(SessionDeviceSpec.DENSITY_MIN_APPLY, SessionDeviceSpec.DENSITY_MAX).toString()
            }
        }
        transaction.applyTuningChanges(listOf("wm:density" to target), boot())
    }
    OperationId.MODO_INMERSIVO_DEL_SISTEMA_PARA_EL_JUEGO -> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            TuningOutcome(
                false,
                false,
                context.getString(R.string.phase6_reason_node_incompatible),
                unsupported = true,
            )
        } else {
            transaction.applyTuningChanges(listOf("policy_control" to "immersive.full=$pkg"), boot())
        }
    }
    OperationId.GAME_INTERVENTION_DOWNSCALE_0_75_90_FPS -> intervention(pkg, "0.75", INTERVENTION_FPS_90)
    OperationId.PHYSICAL_RESOLUTION -> {
        val scale = when (value) {
            "100" -> "1.0"
            "75" -> "0.75"
            else -> "0.85"
        }
        intervention(pkg, scale, null)
    }
    OperationId.DRIVER_GRAFICO_ANGLE_POR_PAQUETE -> {
        val choice = value?.takeIf { it in TuningSpec.angleDriverValues } ?: "angle"
        val currentPkgs = transport.read("angle_gl_driver_selection_pkgs")
            ?.takeIf { it.isNotBlank() && it != "null" }?.split(',') ?: emptyList()
        val currentVals = transport.read("angle_gl_driver_selection_values")
            ?.takeIf { it.isNotBlank() && it != "null" }?.split(',') ?: emptyList()
        val updated = LinkedHashMap<String, String>()
        currentPkgs.forEachIndexed { index, existingPkg ->
            if (existingPkg.isNotBlank()) {
                updated[existingPkg] = currentVals.getOrNull(index)
                    ?.takeIf { it in TuningSpec.angleDriverValues } ?: "default"
            }
        }
        if (choice == "default") {
            updated.remove(pkg)
        } else {
            updated[pkg] = choice
        }
        val pkgsOut = if (updated.isEmpty()) "null" else updated.keys.joinToString(",")
        val valsOut = if (updated.isEmpty()) "null" else updated.values.joinToString(",")
        transaction.applyTuningChanges(
            listOf(
                "angle_gl_driver_selection_pkgs" to pkgsOut,
                "angle_gl_driver_selection_values" to valsOut,
            ),
            boot(),
        )
    }
    OperationId.ESCALAS_GLOBALES_DE_ANIMACION_0_5X -> transaction.applyTuningChanges(
        listOf(
            "window_animation_scale" to "0.5",
            "transition_animation_scale" to "0.5",
            "animator_duration_scale" to "0.5",
        ),
        boot(),
    )
    OperationId.DESACTIVAR_ANIMACIONES_GLOBALES_0_0X -> transaction.applyTuningChanges(
        listOf(
            "window_animation_scale" to "0.0",
            "transition_animation_scale" to "0.0",
            "animator_duration_scale" to "0.0",
        ),
        boot(),
    )
    OperationId.EXTENDER_TIEMPO_DE_APAGADO_DE_PANTALLA_10M -> transaction.applyTuningChanges(
        listOf("screen_off_timeout" to "600000"),
        boot(),
    )
    OperationId.EXIMIR_AL_JUEGO_DE_DOZE_APP_STANDBY -> transaction.applyTuningChanges(
        listOf("idle:$pkg" to "1"),
        boot(),
    )
    OperationId.GOBERNADOR_GPU_DEVFREQ_A_PERFORMANCE -> gpuProfile()
    OperationId.ADRENO_MANTENER_RAILES_DE_ENERGIA_GPU_ACTIVOS,
        OperationId.ADRENO_DESACTIVAR_GPU_NAP_THROTTLING_PREMATURO,
            OperationId.ADRENO_ACTIVAR_BUS_SPLIT_PARA_ANCHO_DE_BANDA,
                OperationId.FIJAR_FRECUENCIA_MINIMA_DE_GPU_AL_ESCALON_MEDIO, OperationId.GPU_PROFILE ->
                    gpuControls(number, value)
    else -> TuningOutcome(false, false, context.getString(R.string
        .session_message_operation_1_s_is_not_enabled_on_this_device_30, (number).toString()))
}
