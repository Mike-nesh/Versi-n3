#pragma once
#include "core/ISubsystem.hpp"
#include "ipc/PacketFraming.hpp"
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <optional>
#include <vector>

namespace gb::ipc {

enum class Operation : std::uint8_t {
    Ping = 1,
    Status = 2,
    Shutdown = 3
};

struct PeerCredentials {
    std::int32_t pid{-1};
    std::uint32_t uid{};
    std::uint32_t gid{};
};

struct DispatchResult {
    std::vector<std::uint8_t> reply;
    bool shutdown{false};
};

class CommandDispatcher final {
public:
    [[nodiscard]] bool registerSubsystem(std::unique_ptr<core::ISubsystem> subsystem);
    [[nodiscard]] std::size_t initializeAll(
        const core::HardwareTopologySnapshot& topology,
        core::NodeSafetyValidator& validator);
    [[nodiscard]] std::size_t startAll();
    void stopAll() noexcept;
    void onSessionUpdated(const core::SessionTargetContext& session);
    [[nodiscard]] std::vector<core::SubsystemDiagnostics> diagnostics() const;
    [[nodiscard]] std::size_t registeredCount() const noexcept;

    [[nodiscard]] DispatchResult dispatchPacket(
        const std::vector<std::uint8_t>& request,
        std::uint64_t uptimeSeconds,
        const PeerCredentials& peer,
        std::uint32_t authorizedAppUid,
        bool allowShutdown = true) const;

    [[nodiscard]] std::optional<V2Packet> dispatchV2Packet(
        const V2Packet& request,
        const PeerCredentials& peer,
        std::uint32_t authorizedAppUid) const;

private:
    mutable std::mutex mutex_;
    std::vector<std::unique_ptr<core::ISubsystem>> subsystems_;
    std::vector<bool> initialized_;
};

}
