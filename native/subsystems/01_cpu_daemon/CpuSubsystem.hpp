#pragma once

#include "core/SubsystemBase.hpp"
#include "subsystems/01_cpu_daemon/drivers/CgroupTaskDriver.hpp"
#include "subsystems/01_cpu_daemon/drivers/CpuFreqDriver.hpp"

#include <chrono>
#include <cstddef>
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

struct CpuObservation {
    std::optional<std::uint32_t> onlineCount;
    std::uint32_t discoveredPolicies{};
    std::uint32_t readablePolicies{};
    std::optional<std::uint64_t> highestCurrentKhz;
    std::optional<std::uint64_t> highestHardwareMaxKhz;
};

class CpuSubsystem final : public core::SampledSubsystem<CpuObservation> {
public:
    explicit CpuSubsystem(Sampler sampler = {});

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
    [[nodiscard]] bool acceptable(const CpuObservation&) const override;
    [[nodiscard]] bool supportedWith(bool hasObservation) const override;
    bool applyGovernorLocked(std::string_view requested);
    bool applyFrequencyPercentLocked(bool minimum, std::uint64_t percent);

    static constexpr auto kMinimumSampleInterval = std::chrono::seconds{7};

    bool initialCpuKnown_{false};
    std::uint32_t initialCpuCount_{};
    std::vector<std::string> policyPaths_;
    std::unique_ptr<gamebooster::native::CpuFreqDriver> freqDriver_;
    std::unique_ptr<gamebooster::native::CgroupTaskDriver> taskDriver_;
};

}
