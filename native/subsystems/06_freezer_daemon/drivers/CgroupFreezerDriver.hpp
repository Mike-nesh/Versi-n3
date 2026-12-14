#pragma once

#include "core/NodeSafetyValidator.hpp"
#include "subsystems/06_freezer_daemon/domain/FreezeTargetList.hpp"
#include <chrono>
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <atomic>
#include <thread>
#include <vector>

namespace gamebooster::native {

enum class FreezerLayout : std::uint8_t {
    Unknown,
    CgroupV1,
    CgroupV2
};

struct FreezerTargetSnapshot {
    FreezeTargetIdentity identity;
    std::uint64_t processStartTicks{};
    std::string groupPath;
    std::string controlPath;
    FreezerLayout layout{FreezerLayout::Unknown};
    bool frozen{};
};

class CgroupFreezerDriver final {
public:
    explicit CgroupFreezerDriver(
        gb::core::NodeSafetyValidator& validator) noexcept;
    ~CgroupFreezerDriver();

    CgroupFreezerDriver(const CgroupFreezerDriver&) = delete;
    CgroupFreezerDriver& operator=(const CgroupFreezerDriver&) = delete;

    [[nodiscard]] std::optional<bool> isFrozen(
        std::string_view groupPath) const;

    [[nodiscard]] bool authorizeTarget(
        FreezeTargetIdentity identity,
        std::string groupPath,
        const std::vector<std::string>& excludedPackages);

    [[nodiscard]] bool setFrozen(
        std::string_view groupPath, bool frozen);

    [[nodiscard]] bool restore() noexcept;
    [[nodiscard]] bool recoverPending() noexcept;

private:
    [[nodiscard]] static FreezerLayout detectLayout(
        std::string_view groupPath) noexcept;
    [[nodiscard]] static std::string controlFile(
        std::string_view groupPath, FreezerLayout layout);
    [[nodiscard]] static std::optional<std::uint64_t> processStartTicks(
        std::int32_t processId);
    [[nodiscard]] static std::optional<std::uint32_t> processUid(
        std::int32_t processId);
    [[nodiscard]] static bool processNameMatches(
        std::int32_t processId, std::string_view packageName);
    [[nodiscard]] static bool memberOfGroup(
        std::int32_t processId, std::string_view groupPath,
        FreezerLayout layout);
    [[nodiscard]] static bool groupContainsOnly(
        std::string_view groupPath, std::int32_t processId);
    [[nodiscard]] bool identityMatches(
        const FreezerTargetSnapshot& target) const;
    [[nodiscard]] bool restoreLocked() noexcept;
    void timeoutLoop() noexcept;

    gb::core::NodeSafetyValidator& validator_;
    FreezeTargetList targets_;
    mutable std::mutex mutex_;
    std::optional<FreezerTargetSnapshot> target_;
    std::chrono::steady_clock::time_point deadline_{};
    std::mutex lifecycleMutex_;
    std::atomic<bool> stopRequested_{false};
    std::thread timeoutWorker_;
};

}
