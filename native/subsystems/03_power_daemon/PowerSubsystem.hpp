#pragma once

#include "core/SubsystemBase.hpp"
#include "subsystems/03_power_daemon/drivers/PowerSupplyDriver.hpp"
#include <atomic>
#include <chrono>
#include <thread>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace gb::subsystems {

struct PowerObservation {
    std::uint32_t readableSupplies{};
    std::uint32_t batterySupplies{};
    std::uint32_t onlineSupplies{};
    std::uint32_t knownOnlineSupplies{};
    std::optional<std::uint32_t> batteryPercent;
};

class PowerSubsystem final : public core::SampledSubsystem<PowerObservation> {
public:
    explicit PowerSubsystem(Sampler sampler = {});

    ~PowerSubsystem() override { stopWatch(); }

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot& topology,
                    core::NodeSafetyValidator& validator) override;
    void stop() noexcept override;
    bool handleCommand(std::uint16_t opcode,
                       std::span<const std::uint8_t> payload,
                       std::vector<std::uint8_t>& reply) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;

private:
    [[nodiscard]] bool acceptable(const PowerObservation&) const override;

    void stopWatch() noexcept;
    void startWatch(std::string node);
    std::thread watch_;
    std::atomic<bool> watching_{false};

    static constexpr auto kMinimumSampleInterval = std::chrono::seconds{8};

    std::vector<std::string> powerSupplies_;
    std::unique_ptr<gamebooster::native::PowerSupplyDriver> powerDriver_;
};

}
