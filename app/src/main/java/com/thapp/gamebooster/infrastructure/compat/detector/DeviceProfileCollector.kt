package com.thapp.gamebooster.infrastructure.compat.detector

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.system.Os
import com.thapp.gamebooster.domain.models.compat.DeviceDataSource
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeviceProfileCollector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val socDetector: SocDetector,
    private val gpuDetector: GpuDetector,
    private val romDetector: RomDetector,
    private val topologyDetector: HardwareTopologyDetector,
) {

    fun collect(): DeviceProfile {
        val activityManager = context.getSystemService(
            ActivityManager::class.java,
        )

        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memoryInfo)

        val kernelVersion = readKernelVersion()
        val socName = socDetector.detectSocName()
        val gpuRenderer = gpuDetector.detectGpuRenderer()
        val romName = romDetector.detectRomName()

        val dataSources = buildList {
            add(DeviceDataSource.PUBLIC_BUILD_API)

            if (activityManager != null) {
                add(DeviceDataSource.ACTIVITY_MANAGER)
            }

            if (kernelVersion != null || socName != null) {
                add(DeviceDataSource.OS_FILE_READ)
            }

            if (gpuRenderer != null) {
                add(DeviceDataSource.OPENGL_CONTEXT)
            }
        }

        return DeviceProfile(
            manufacturer = Build.MANUFACTURER.orEmpty().ifBlank {
                "Unknown"
            },
            brand = Build.BRAND.orEmpty().ifBlank {
                "Unknown"
            },
            model = Build.MODEL.orEmpty().ifBlank {
                "Unknown"
            },
            deviceCodeName = Build.DEVICE.orEmpty().ifBlank {
                "Unknown"
            },
            productName = Build.PRODUCT.orEmpty().ifBlank {
                "Unknown"
            },
            androidRelease = Build.VERSION.RELEASE.orEmpty().ifBlank {
                "Unknown"
            },
            sdkInt = Build.VERSION.SDK_INT,
            supportedAbis = Build.SUPPORTED_ABIS
                .filter { abi -> abi.isNotBlank() },
            isLowRamDevice = activityManager?.isLowRamDevice ?: false,
            totalMemoryBytes = activityManager?.let {
                memoryInfo.totalMem.takeIf { totalMemory -> totalMemory > 0L }
            },
            kernelVersion = kernelVersion,
            gpuRenderer = gpuRenderer,
            socName = socName,
            romName = romName,
            dataSources = dataSources,
            hardwareTopology = topologyDetector.detect(),
            gpuDriver = gpuDetector.detectGpuDriver(),
        )
    }

    private fun readKernelVersion(): String? {
        return try {
            Os.uname().release
                .takeIf { kernelRelease -> kernelRelease.isNotBlank() }
        } catch (_: Exception) { null }
    }
}
