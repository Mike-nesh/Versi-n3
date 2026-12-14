#pragma once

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

struct GraphicsObservation {

    std::uint32_t discoveredGpuNodes{};
    std::uint32_t readableGpuNodes{};
    std::uint32_t readableCurrentFrequencies{};
    std::uint32_t readableMaximumFrequencies{};

    std::optional<std::uint64_t> firstCurrentFrequencyRaw;
};

class GraphicsSubsystem final : public core::SampledSubsystem<GraphicsObservation> {
public:
    explicit GraphicsSubsystem(Sampler sampler = {});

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
    [[nodiscard]] bool acceptable(const GraphicsObservation&) const override;

    static constexpr auto kMinimumSampleInterval = std::chrono::seconds{10};
};

}
