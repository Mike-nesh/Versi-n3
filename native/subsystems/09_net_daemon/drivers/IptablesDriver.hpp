#pragma once

#include "subsystems/09_net_daemon/domain/QosPacketRules.hpp"
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct QosFirewallSession {
    std::uint32_t uid{};
    std::uint8_t dscp{};
    std::string journalPath;
    std::string ruleTag;
    bool journalCommitted{};
};

class IptablesDriver final {
public:
    IptablesDriver() = default;
    ~IptablesDriver();
    IptablesDriver(const IptablesDriver&) = delete;
    IptablesDriver& operator=(const IptablesDriver&) = delete;

    [[nodiscard]] bool prepareQosSession(
        std::uint32_t uid, std::uint8_t dscp,
        const std::vector<std::uint32_t>& approvedGameUids,
        std::string journalPath);

    [[nodiscard]] bool enableQos();
    [[nodiscard]] bool disableQos() noexcept;
    [[nodiscard]] bool recoverPending(
        std::string journalPath);
private:
    [[nodiscard]] static bool validJournal(
        std::string_view path) noexcept;
    [[nodiscard]] static bool trustedParent(
        const std::string& path) noexcept;
    [[nodiscard]] static bool persist(
        const QosFirewallSession& session);
    [[nodiscard]] static std::optional<QosFirewallSession> load(
        const std::string& journalPath);
    [[nodiscard]] static bool eraseJournal(
        const std::string& journalPath) noexcept;
    [[nodiscard]] static bool validBinary(
        std::string_view path) noexcept;
    [[nodiscard]] static std::optional<int> execute(
        std::string_view executable,
        const std::vector<std::string>& arguments) noexcept;
    [[nodiscard]] static std::optional<int> runRule(
        std::string_view executable,
        const QosFirewallSession& session,
        std::string_view operation) noexcept;
    [[nodiscard]] bool restoreLocked() noexcept;

    mutable std::mutex mutex_;
    QosPacketRules rules_;
    std::optional<QosFirewallSession> session_;
};

}
