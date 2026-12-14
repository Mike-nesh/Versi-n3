#pragma once
#include "subsystems/07_input_daemon/drivers/EvdevReader.hpp"
#include "subsystems/07_input_daemon/drivers/GamepadDeadZoneFilter.hpp"
#include "subsystems/07_input_daemon/drivers/UinputInjector.hpp"
#include "core/SubsystemBase.hpp"

#include <chrono>
#include <cstdint>
#include <functional>
#include <mutex>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace gb::subsystems {

struct InputObservation {
    std::uint32_t eventNodes{};
    std::uint32_t readableCapabilityNodes{};
    std::uint32_t nodesWithKeys{};
    std::uint32_t nodesWithAbsoluteAxes{};
    std::uint32_t nodesWithRelativeAxes{};
    bool truncated{};
};

class InputSubsystem final : public core::SampledSubsystem<InputObservation> {
public:
    explicit InputSubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot&,
                    core::NodeSafetyValidator&) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;
    bool handleCommand(std::uint16_t, std::span<const std::uint8_t>,
                       std::vector<std::uint8_t>&) override;
    void onSessionUpdated(const core::SessionTargetContext&) override;
    void stop() noexcept override;

private:
    [[nodiscard]] bool acceptable(const InputObservation&) const override;
    static constexpr auto kSampleInterval = std::chrono::seconds{15};

    gamebooster::native::EvdevReader reader_;
    gamebooster::native::UinputInjector injector_;
    gamebooster::native::GamepadDeadZoneFilter gamepadFilter_;
};

}
