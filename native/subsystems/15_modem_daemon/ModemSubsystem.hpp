#pragma once

#include "core/SubsystemBase.hpp"

#include <chrono>
#include <cstdint>
#include <string_view>

namespace gb::subsystems {

struct ModemObservation {
    std::uint32_t wwanClassNodes{};
    std::uint32_t rfkillNodesRead{};
    std::uint32_t rfkillWwanNodes{};
    bool scanTruncated{};
};

class ModemSubsystem final : public core::SampledSubsystem<ModemObservation> {
public:
    explicit ModemSubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot&,
                    core::NodeSafetyValidator&) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;

private:
    [[nodiscard]] bool acceptable(const ModemObservation&) const override;
    static constexpr auto kSampleInterval = std::chrono::seconds{30};
};

}
