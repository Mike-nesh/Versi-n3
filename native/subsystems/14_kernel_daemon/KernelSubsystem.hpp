#pragma once

#include "core/SubsystemBase.hpp"
#include "subsystems/14_kernel_daemon/drivers/ModuleSyscallLoader.hpp"
#include <chrono>
#include <cstdint>
#include <memory>
#include <optional>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace gb::subsystems {

struct KernelObservation {
    std::string release;
    std::optional<bool> schedAutogroup;
    std::optional<bool> schedChildRunsFirst;
    std::optional<bool> moduleLoadingDisabled;
    std::optional<bool> moduleListReadable;
    std::optional<std::uint32_t> exposedModuleDirectories;
    bool modulesTruncated{};
};

class KernelSubsystem final : public core::SampledSubsystem<KernelObservation> {
public:
    explicit KernelSubsystem(Sampler sampler = {});

    [[nodiscard]] core::SubsystemId id() const noexcept override;
    [[nodiscard]] std::string_view name() const noexcept override;
    bool initialize(const core::HardwareTopologySnapshot&,
                    core::NodeSafetyValidator&) override;
    void stop() noexcept override;
    bool handleCommand(std::uint16_t, std::span<const std::uint8_t>,
                       std::vector<std::uint8_t>&) override;
    [[nodiscard]] core::SubsystemDiagnostics diagnostics() const override;

private:
    [[nodiscard]] bool acceptable(const KernelObservation&) const override;
    static constexpr auto kSampleInterval = std::chrono::seconds{30};

    std::unique_ptr<gamebooster::native::ModuleSyscallLoader> kernelDriver_;
};

}
