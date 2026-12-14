#pragma once

#include "core/SubsystemBase.hpp"
#include "subsystems/02_io_daemon/drivers/BlockQueueDriver.hpp"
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

struct IoObservation {
    std::uint32_t discoveredBlockNodes{};
    std::uint32_t readableQueueNodes{};
    std::uint32_t readableSchedulers{};
    std::uint32_t readableReadAhead{};
    std::uint32_t readableRotational{};
    bool truncated{};
};

class IoSubsystem final : public core::SampledSubsystem<IoObservation> {
public:
    explicit IoSubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot&,
                    core::NodeSafetyValidator&) override;
    void stop() noexcept override;
    bool handleCommand(std::uint16_t, std::span<const std::uint8_t>,
                       std::vector<std::uint8_t>&) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;

private:
    [[nodiscard]] bool acceptable(const IoObservation&) const override;
    static constexpr auto kSampleInterval = std::chrono::seconds{12};
    std::vector<std::string> blockDevices_;
    std::unique_ptr<gamebooster::native::BlockQueueDriver> ioDriver_;
};

}
