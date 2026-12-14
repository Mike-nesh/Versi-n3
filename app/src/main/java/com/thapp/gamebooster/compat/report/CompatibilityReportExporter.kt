package com.thapp.gamebooster.compat.report

import com.thapp.gamebooster.R

import android.content.Context
import android.content.Intent
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CompatibilityReportExporter @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
) {
    private val formatter = CompatibilityFormatter(context)

    fun formatAsPlainText(report: CompatibilityReport): String {
        val profile = report.deviceProfile
        val auth = report.authorizationState
        val oem = report.oemCompatibility
        val display = report.displayCapabilities

        return buildString(2048) {
            val networkFormatter = NetworkBackendFormatter(context)
            appendLine(networkFormatter.authorization(auth))
            report.networkBackend?.let { appendLine(networkFormatter.network(it)) }
            appendLine(context.getString(R.string.export_message_gamebooster_compatibility_report_0))
            appendLine(context.getString(R.string.export_message_timestamp_1_s_1, (report.generatedAtMillis)
                .toString()))
            appendLine()

            appendLine(context.getString(R.string.export_message_device_2))
            appendLine(context.getString(R.string.export_message_device_1_s_3, formatter.deviceName(profile)))
            appendLine(context.getString(R.string.export_message_brand_product_1_s_2_s_3_s_4, profile.brand,
                profile.productName, profile.deviceCodeName))
            appendLine(context.getString(R.string.export_message_android_1_s_5, formatter.androidVersion(profile)))
            appendLine(context.getString(R.string.export_message_rom_1_s_6, formatter.romName(profile)))
            appendLine(context.getString(R.string.export_message_soc_1_s_7, formatter.socName(profile)))
            appendLine(context.getString(R.string.export_message_gpu_1_s_8, formatter.gpuRenderer(profile)))
            appendLine(context.getString(R.string.export_message_kernel_1_s_9, formatter.kernelVersion(profile)))
            appendLine(context.getString(R.string.export_message_total_ram_1_s_low_ram_2_s_10, formatter
                .totalMemory(profile), formatter.lowRamDevice(profile)))
            appendLine(context.getString(R.string.export_message_abis_1_s_11, formatter.supportedAbis(profile)))
            appendLine(HardwareTopologyFormatter(context).format(profile))
            appendLine()

            appendLine(context.getString(R.string.export_message_display_12))
            appendLine(context.getString(R.string.export_message_active_resolution_1_s_13, display.currentResolution))
            appendLine(context.getString(R.string.export_message_current_maximum_refresh_rate_1_s_hz_2_s_hz_14,
                (display.currentRefreshRateHz).toString(), (display.maxRefreshRateHz).toString()))
            appendLine(context.getString(R.string.export_message_supported_refresh_rates_1_s_15, display
                .supportedRatesHz.joinToString { "$it Hz" }))
            appendLine(context.getString(R.string.export_message_ltpo_assessment_1_s_16, display.ltpoAssessment.name))
            appendLine(context.getString(R.string.export_message_refresh_rate_locks_1_s_17, display.lockSummary))
            appendLine()

            appendLine(context.getString(R.string.export_message_authorization_and_kernel_18))
            appendLine(context.getString(R.string.export_message_mode_1_s_19, formatter.authorizationMode(auth.mode)))
            appendLine(context.getString(R.string.export_message_details_1_s_20, auth.details))
            appendLine(context.getString(R.string.export_message_kernel_locks_1_s_21, report.kernelLockStatus.summary))
            appendLine()

            appendLine(context.getString(R.string.export_message_oem_adapter_22))
            appendLine(context.getString(R.string.export_message_adapter_1_s_2_s_23, oem.displayName, oem.adapterId))
            appendLine(context.getString(R.string.export_message_verification_1_s_24, formatter
                .oemVerificationState(oem)))
            oem.notes.forEach { note ->
                appendLine(context.getString(R.string.export_message_1_s_25, note))
            }
            appendLine()

            appendLine(context.getString(R.string.export_message_feature_matrix_1_s_2_s_supported_26, (report
                .supportedFeatureCount).toString(), (report.totalFeatureCount).toString()))
            oem.supportedFeatures.values.forEach { item ->
                val name = formatter.featureName(item.featureId)
                val status = formatter.featureSupport(item.support)
                appendLine(context.getString(R.string.export_message_1_s_2_s_27, name, status))
                appendLine(context.getString(R.string.export_message_reason_1_s_28, item.reason))
                appendLine(context.getString(R.string.export_message_method_1_s_29, item.verificationMethod))
            }
        }
    }

    fun buildShareIntent(report: CompatibilityReport): Intent {
        val text = formatAsPlainText(report)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string
                .export_message_compatibility_report_gamebooster_30))
            putExtra(Intent.EXTRA_TEXT, text)
        }
        return Intent.createChooser(sendIntent, context.getString(R.string
            .export_message_export_compatibility_report_31))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun shareReport(context: Context, report: CompatibilityReport): Boolean {
        return try {
            context.startActivity(buildShareIntent(report))
            true
        } catch (_: Exception) { false }
    }
}
