#pragma once

#include "core/SubsystemBase.hpp"
#include "subsystems/09_net_daemon/drivers/IptablesDriver.hpp"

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

struct NetworkObservation {
    std::uint32_t discoveredInterfaces{};
    std::uint32_t knownLinkStates{};
    std::uint32_t upInterfaces{};
    std::uint32_t wirelessInterfaces{};
    std::uint32_t readableCounterPairs{};
};

class NetworkSubsystem final : public core::SampledSubsystem<NetworkObservation> {
public:
    explicit NetworkSubsystem(Sampler sampler = {});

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
    struct VpnMetricsSnapshot {
        std::uint64_t packets{};
        std::uint64_t bytes{};
        std::uint64_t dropped{};
        std::uint64_t refused{};
        std::uint64_t uploadBytes{};
        std::uint64_t downloadBytes{};
        std::uint64_t activeTcp{};
        std::uint64_t activeUdp{};
        std::uint64_t dnsHits{};
        std::uint64_t dnsBlocked{};
        std::uint64_t ipv4Packets{};
        std::uint64_t ipv6Packets{};
    };

    [[nodiscard]] bool acceptable(const NetworkObservation&) const override;

    static constexpr auto kMinimumSampleInterval = std::chrono::seconds{8};

    std::unique_ptr<gamebooster::native::IptablesDriver> qosDriver_;
    std::uint32_t sessionUid_{};
    VpnMetricsSnapshot vpnMetrics_{};
};

}
