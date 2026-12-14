#pragma once

#include "subsystems/11_telemetry_daemon/drivers/SurfaceFlingerProbe.hpp"
#include <span>
#include <vector>
#include "core/SubsystemBase.hpp"
#include "subsystems/11_telemetry_daemon/drivers/ThermalZoneReader.hpp"

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>

namespace gb::subsystems {

class TelemetrySubsystem final : public core::SubsystemBase {
public:
    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot& topology,
                    core::NodeSafetyValidator& validator) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;
    bool handleCommand(std::uint16_t, std::span<const std::uint8_t>,
                       std::vector<std::uint8_t>&) override;
    void onSessionUpdated(const core::SessionTargetContext&) override;

private:
    void refreshThermalLocked(std::chrono::steady_clock::time_point now) const;

    static constexpr std::size_t kSampleBudget = 128;
    static constexpr auto kMinimumSampleInterval = std::chrono::seconds{3};

    gamebooster::native::ThermalZoneReader reader_;
    bool ramKnown_{false};
    bool thermalNamespacePresent_{false};
    mutable bool supported_{false};
    std::uint64_t totalRamKiB_{0};
    mutable std::size_t readableSensors_{0};
    mutable std::int64_t firstTemperatureMilliCelsius_{0};
    mutable bool hasTemperature_{false};
    mutable std::chrono::steady_clock::time_point sampledAt_{};
    gamebooster::native::SurfaceFlingerProbe frames_;
};

}
