#pragma once

#include "core/SubsystemBase.hpp"

#include <string_view>

namespace gb::subsystems {

struct HypervisorInventory {
    bool kvmCharNodePresent{};
    bool osReadPermissionHint{};
};

class HypervisorSubsystem final : public core::SampledSubsystem<
    HypervisorInventory, const core::HardwareTopologySnapshot&> {
public:
    explicit HypervisorSubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot&,
                    core::NodeSafetyValidator&) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;

private:
    [[nodiscard]] bool acceptable(const HypervisorInventory&) const override;
};

}
