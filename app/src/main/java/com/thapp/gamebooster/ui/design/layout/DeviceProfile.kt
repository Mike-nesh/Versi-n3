package com.thapp.gamebooster.ui.design.layout

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.OemAlcatel
import com.thapp.gamebooster.ui.theme.OemGoogle
import com.thapp.gamebooster.ui.theme.OemHuawei
import com.thapp.gamebooster.ui.theme.OemMotorola
import com.thapp.gamebooster.ui.theme.OemOppo
import com.thapp.gamebooster.ui.theme.OemRedMagic
import com.thapp.gamebooster.ui.theme.OemSamsung
import com.thapp.gamebooster.ui.theme.OemVivo
import com.thapp.gamebooster.ui.theme.OemXiaomi
import java.util.Locale

private const val MEBIBYTES_PER_GIBIBYTE = 1_024.0
private const val BYTES_PER_MEBIBYTE = 1_024L * 1_024L
private const val DEFAULT_DEVICE_RAM_MB = 4_096L
private const val DEFAULT_DEVICE_CORES = 8
private const val LITE_RAM_THRESHOLD_MB = 3_000L
private const val LITE_MAX_CORES = 4
private const val ULTRA_RAM_THRESHOLD_MB = 5_000L
private const val ULTRA_MIN_CORES = 8

enum class PerformanceTier { LITE, BALANCED, ULTRA }

enum class OemBrand(val label: String, val accent: Color, val needsBackgroundGuide: Boolean) {
    SAMSUNG("Samsung", OemSamsung, true),
    XIAOMI("Xiaomi / Redmi / POCO", OemXiaomi, true),
    OPPO("OPPO / Realme / OnePlus", OemOppo, true),
    REDMAGIC("RedMagic", OemRedMagic, true),
    ALCATEL("Alcatel / TCL", OemAlcatel, false),
    HUAWEI("Huawei / Honor", OemHuawei, true),
    VIVO("vivo / iQOO", OemVivo, true),
    MOTOROLA("Motorola", OemMotorola, false),
    GOOGLE("Google Pixel", OemGoogle, false),
    OTHER("Android", BoosterCyan, false),
}

@Immutable
data class DeviceProfile(
    val sdk: Int,
    val brand: OemBrand,
    val ramMb: Long,
    val cores: Int,
    val lowRamFlag: Boolean,
    val reduceMotion: Boolean,
    val tier: PerformanceTier,
) {
    val ramGbLabel: String get() = "%.1f".format(Locale.US, ramMb / MEBIBYTES_PER_GIBIBYTE)

    companion object {
        val Default = DeviceProfile(
            sdk = Build.VERSION.SDK_INT, brand = OemBrand.OTHER, ramMb = DEFAULT_DEVICE_RAM_MB, cores =
                DEFAULT_DEVICE_CORES,
            lowRamFlag = false, reduceMotion = false, tier = PerformanceTier.BALANCED,
        )

        fun detect(context: Context): DeviceProfile {
            val am = context.getSystemService(ActivityManager::class.java)
            val info = ActivityManager.MemoryInfo()
            runCatching { am?.getMemoryInfo(info) }
            val ramMb = (info.totalMem / BYTES_PER_MEBIBYTE).coerceAtLeast(0L)
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val lowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)

            val reduce = runCatching {
                Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            }.getOrDefault(false)
            val sdk = Build.VERSION.SDK_INT

            val tier = when {
                reduce || lowRam || ramMb < LITE_RAM_THRESHOLD_MB || cores <= LITE_MAX_CORES ||
                    sdk < Build.VERSION_CODES.O -> PerformanceTier.LITE
                ramMb >= ULTRA_RAM_THRESHOLD_MB && cores >= ULTRA_MIN_CORES &&
                    sdk >= Build.VERSION_CODES.Q -> PerformanceTier.ULTRA
                else -> PerformanceTier.BALANCED
            }
            return DeviceProfile(sdk, detectBrand(), ramMb, cores, lowRam, reduce, tier)
        }

        @Suppress("CyclomaticComplexMethod")
        internal fun detectBrand(): OemBrand {
            val key = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)
            return when {
                "redmagic" in key || "red magic" in key || "nubia" in key -> OemBrand.REDMAGIC
                "samsung" in key -> OemBrand.SAMSUNG
                "xiaomi" in key || "redmi" in key || "poco" in key -> OemBrand.XIAOMI
                "oppo" in key || "realme" in key || "oneplus" in key -> OemBrand.OPPO
                "alcatel" in key || "tcl" in key -> OemBrand.ALCATEL
                "huawei" in key || "honor" in key -> OemBrand.HUAWEI
                "vivo" in key || "iqoo" in key -> OemBrand.VIVO
                "motorola" in key || "lenovo" in key -> OemBrand.MOTOROLA
                "google" in key -> OemBrand.GOOGLE
                else -> OemBrand.OTHER
            }
        }
    }
}

val LocalDeviceProfile = staticCompositionLocalOf { DeviceProfile.Default }

@Composable
fun rememberDeviceProfile(): DeviceProfile {
    val context = LocalContext.current
    return remember(context) { DeviceProfile.detect(context) }
}
