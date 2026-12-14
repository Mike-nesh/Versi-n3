#pragma once

#include "core/SubsystemBase.hpp"

#include <cstdint>
#include <string_view>

namespace gb::subsystems {

struct TeeInventory {
    std::uint32_t genericCharNodes{};
    std::uint32_t qseecomCharNodes{};
    std::uint32_t readPermissionHints{};
};

class TeeSubsystem final : public core::SampledSubsystem<
    TeeInventory, const core::HardwareTopologySnapshot&> {
public:
    explicit TeeSubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot&,
                    core::NodeSafetyValidator&) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;

private:
    [[nodiscard]] bool acceptable(const TeeInventory&) const override;
};

}
