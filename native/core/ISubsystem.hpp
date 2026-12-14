#pragma once
#include <cstdint>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace gb::core {

class NodeSafetyValidator;

enum class SubsystemId : std::uint16_t {
    Cpu = 1,
    Io = 2,
    Power = 3,
    Memory = 4,
    VirtualMemory = 5,
    Freezer = 6,
    Input = 7,
    Graphics = 8,
    Network = 9,
    Audio = 10,
    Telemetry = 11,
    Adaptive = 12,
    Isolation = 13,
    Kernel = 14,
    Modem = 15,
    TrustedExecution = 16,
    Hypervisor = 17
};

enum class PerformanceProfile : std::uint8_t {
    Balanced,
    ThermalSaver,
    Performance,
    Extreme
};

enum class SubsystemState : std::uint8_t {
    Uninitialized,
    Initialized,
    Running,
    Degraded,
    Stopped
};

enum class MemoryTier : std::uint8_t {
    Low,
    Medium,
    High
};

enum class CgroupLayout : std::uint8_t {
    Unknown,
    VersionOne,
    VersionTwo,
    Hybrid
};

struct CpuClusterInfo {
    std::uint32_t policyIndex{};
    std::vector<std::uint32_t> relatedCpus;
    std::uint64_t minimumKhz{};
    std::uint64_t maximumKhz{};
};

struct CpuCoreInfo {
    std::uint32_t cpuId{};
    bool online{};
    std::uint64_t maximumKhz{};
};

struct GpuDeviceInfo {
    std::string sysfsPath;
    std::string driverHint;
    std::uint64_t currentFrequencyRaw{};
    std::uint64_t minimumFrequencyRaw{};
    std::uint64_t maximumFrequencyRaw{};

};

struct NetworkInterfaceInfo {
    std::string name;
    bool wireless{};
    bool up{};
    std::uint32_t interfaceIndex{};
};

struct ZramDeviceInfo {
    std::string name;
    std::uint64_t diskSizeBytes{};
    bool swapActivityKnown{};
    bool swapActive{};
};

enum class SecurityDeviceKind : std::uint8_t {
    Tee,
    Qseecom,
    Kvm
};

struct SecurityDeviceInfo {
    SecurityDeviceKind kind{SecurityDeviceKind::Tee};
    std::string path;
    bool readable{};
    bool writable{};

};

struct ThermalSensorInfo {
    std::string zone;
    std::string type;
    std::int64_t rawTemperature{};
    bool temperatureKnown{};
};

struct HardwareTopologySnapshot {
    std::uint32_t androidApi{};
    std::uint32_t cpuCount{};
    std::uint64_t totalRamKb{};
    MemoryTier memoryTier{MemoryTier::Low};
    CgroupLayout cgroups{CgroupLayout::Unknown};
    std::string kernelRelease;
    std::string machineArchitecture;
    std::vector<CpuClusterInfo> cpuClusters;
    std::vector<std::string> thermalZones;
    std::vector<std::string> powerSupplies;
    std::vector<std::string> blockDevices;

    bool ramKnown{};
    std::uint64_t availableRamKb{};
    std::uint64_t totalSwapKb{};
    std::vector<std::uint32_t> presentCpus;
    std::vector<std::uint32_t> onlineCpus;
    std::vector<CpuCoreInfo> cpuCores;
    std::uint64_t maximumCpuFrequencyKhz{};

    std::vector<std::uint32_t> highPerformanceCpus;
    std::vector<GpuDeviceInfo> gpuDevices;
    std::vector<NetworkInterfaceInfo> networkInterfaces;
    std::vector<ZramDeviceInfo> zramDevices;
    std::vector<SecurityDeviceInfo> securityDevices;
    std::vector<ThermalSensorInfo> thermalSensors;
};

struct SessionTargetContext {
    bool active{};
    PerformanceProfile profile{PerformanceProfile::Balanced};
    std::int32_t targetPid{-1};
    std::string packageName;
};

struct SubsystemDiagnostics {
    SubsystemId id{SubsystemId::Cpu};
    SubsystemState state{SubsystemState::Uninitialized};
    bool supported{};
    bool writePermission{};
    std::uint64_t cycles{};
    std::uint64_t errors{};
    std::string summary;
};

class ISubsystem {
public:
    virtual ~ISubsystem() = default;
    [[nodiscard]] virtual SubsystemId id() const noexcept = 0;
    [[nodiscard]] virtual std::string_view name() const noexcept = 0;
    virtual bool initialize(const HardwareTopologySnapshot&, NodeSafetyValidator&) = 0;
    virtual bool start() = 0;
    virtual void stop() noexcept = 0;
    virtual void onSessionUpdated(const SessionTargetContext&) = 0;
    virtual bool handleCommand(std::uint16_t, std::span<const std::uint8_t>,
                               std::vector<std::uint8_t>&) = 0;
    [[nodiscard]] virtual SubsystemDiagnostics diagnostics() const = 0;
};

}
