#pragma once
#include <span>
#include <vector>
#include "core/SubsystemBase.hpp"

#include <chrono>
#include <cstdint>
#include <string_view>

namespace gb::subsystems {

struct AudioObservation {
    std::uint32_t pcmEndpoints{};
    std::uint32_t playbackEndpoints{};
    std::uint32_t captureEndpoints{};
    bool fromProcAsound{};
    bool truncated{};
};

class AudioSubsystem final : public core::SampledSubsystem<AudioObservation> {
public:
    explicit AudioSubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot&,
                    core::NodeSafetyValidator&) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;
    bool handleCommand(std::uint16_t, std::span<const std::uint8_t>,
                       std::vector<std::uint8_t>&) override;

private:
    [[nodiscard]] bool acceptable(const AudioObservation&) const override;
    static constexpr auto kSampleInterval = std::chrono::seconds{15};
};

}
