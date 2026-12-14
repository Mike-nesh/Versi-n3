package com.thapp.gamebooster.domain.models.compat

data class DeviceProfile(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val deviceCodeName: String,
    val productName: String,
    val androidRelease: String,
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val isLowRamDevice: Boolean,
    val totalMemoryBytes: Long?,
    val kernelVersion: String?,
    val gpuRenderer: String?,
    val socName: String?,
    val romName: String?,
    val dataSources: List<DeviceDataSource>,
    val hardwareTopology: HardwareTopology? = null,
    val gpuDriver: String? = null,
    val platformCapabilities: PlatformCapabilities? = null,
    val hardwareChannel: AuthorizationMode = AuthorizationMode.NORMAL,
)
