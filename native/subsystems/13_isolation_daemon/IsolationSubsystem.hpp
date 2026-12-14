#pragma once

#include "core/SubsystemBase.hpp"
#include "subsystems/13_isolation_daemon/drivers/ProcessCloaker.hpp"

#include <memory>
#include <string_view>

namespace gb::subsystems {

struct IsolationInventory {
    bool selfMountNamespaceVisible{};
    bool selfPidNamespaceVisible{};
    bool selfUserNamespaceVisible{};
    bool selfUidMappingReadable{};
};

class IsolationSubsystem final
    : public core::SampledSubsystem<IsolationInventory> {
public:
    explicit IsolationSubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot&,
                    core::NodeSafetyValidator&) override;
    void stop() noexcept override;
    void onSessionUpdated(const core::SessionTargetContext&) override;
    bool handleCommand(std::uint16_t, std::span<const std::uint8_t>,
                       std::vector<std::uint8_t>&) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;

private:
    [[nodiscard]] bool acceptable(const IsolationInventory&) const override;

    std::unique_ptr<gamebooster::native::ProcessCloaker> cloaker_;
};

}
