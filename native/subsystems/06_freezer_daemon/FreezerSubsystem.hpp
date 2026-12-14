#pragma once

#include "core/SubsystemBase.hpp"
#include "subsystems/06_freezer_daemon/drivers/CgroupFreezerDriver.hpp"

#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace gb::subsystems {

struct FreezerInventory {
    bool v2ControllersReadable{};
    bool v2RootFreezeReadable{};
    bool v1FreezerMountVisible{};
    bool selfCgroupReadable{};
};

class FreezerSubsystem final : public core::SampledSubsystem<FreezerInventory> {
public:
    explicit FreezerSubsystem(Sampler sampler = {});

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
    [[nodiscard]] bool acceptable(const FreezerInventory&) const override;

    std::unique_ptr<gamebooster::native::CgroupFreezerDriver> freezerDriver_;
};

}
