#pragma once

#include "core/SubsystemBase.hpp"
#include "subsystems/04_mem_daemon/drivers/VmCacheDriver.hpp"
#include <chrono>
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

struct MemoryObservation {
    std::uint64_t totalKiB{};
    std::optional<std::uint64_t> availableKiB;
    std::optional<std::uint64_t> swapTotalKiB;
    std::optional<std::uint64_t> swapFreeKiB;
    std::optional<double> psiSomeAverage10;
    std::optional<double> psiFullAverage10;
};

class MemorySubsystem final : public core::SampledSubsystem<MemoryObservation> {
public:

    explicit MemorySubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot& topology,
                    core::NodeSafetyValidator& validator) override;
    void stop() noexcept override;
    void onSessionUpdated(const core::SessionTargetContext& session) override;
    bool handleCommand(std::uint16_t opcode,
                       std::span<const std::uint8_t> payload,
                       std::vector<std::uint8_t>& reply) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;

private:
    [[nodiscard]] bool acceptable(const MemoryObservation&) const override;
    [[nodiscard]] bool supportedWith(bool hasObservation) const override;

    static constexpr auto kMinimumSampleInterval = std::chrono::seconds{5};

    bool initialRamKnown_{false};
    std::uint64_t initialTotalKiB_{0};
    std::unique_ptr<gamebooster::native::VmCacheDriver> vmDriver_;
    mutable std::vector<double> stallHistory_;
    mutable std::chrono::steady_clock::time_point recordedAt_{};
};

}
