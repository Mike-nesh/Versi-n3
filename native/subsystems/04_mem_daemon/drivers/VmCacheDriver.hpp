#pragma once

#include "core/NodeSafetyValidator.hpp"
#include "subsystems/04_mem_daemon/domain/PsiPressureMath.hpp"
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>

namespace gamebooster::native {

struct MemoryRuntimeSnapshot {
    std::uint64_t totalKb{};
    std::uint64_t availableKb{};
    std::uint64_t freeKb{};
    std::uint64_t cachedKb{};
    std::uint64_t swapTotalKb{};
    std::uint64_t swapFreeKb{};
    std::optional<PsiMemorySample> psi;
    MemoryPressureEstimate pressure;
};

struct OomAdjustmentSnapshot {
    std::int32_t processId{};
    std::uint32_t ownerUid{};
    std::uint64_t startTicks{};
    std::int32_t originalScore{};
    std::int32_t appliedScore{};
    std::string journalPath;
};

class VmCacheDriver final {
public:
    explicit VmCacheDriver(gb::core::NodeSafetyValidator& validator) noexcept;
    ~VmCacheDriver();

    VmCacheDriver(const VmCacheDriver&) = delete;
    VmCacheDriver& operator=(const VmCacheDriver&) = delete;

    [[nodiscard]] std::optional<std::int32_t> readOomScoreAdj(
        std::int32_t processId, std::uint32_t expectedUid) const;

    [[nodiscard]] bool prepareOomAdjustment(
        std::int32_t processId, std::uint32_t expectedUid,
        std::string journalPath);

    [[nodiscard]] bool writeOomScoreAdj(std::int32_t score);
    [[nodiscard]] bool restoreOomScoreAdj() noexcept;
    [[nodiscard]] bool recoverOomScoreAdj(std::string journalPath);

    [[nodiscard]] bool dropCaches() const noexcept;

private:
    [[nodiscard]] static std::optional<std::uint64_t> startTicks(
        std::int32_t processId);
    [[nodiscard]] static std::optional<std::uint32_t> processOwner(
        std::int32_t processId);
    [[nodiscard]] static bool writeOom(
        std::int32_t processId, std::int32_t score);
    [[nodiscard]] static bool validJournal(std::string_view path) noexcept;
    [[nodiscard]] static bool journalSave(const OomAdjustmentSnapshot& snapshot);
    [[nodiscard]] static std::optional<OomAdjustmentSnapshot> journalLoad(
        std::string_view path);
    [[nodiscard]] static bool journalErase(std::string_view path) noexcept;
    [[nodiscard]] bool identityMatches(const OomAdjustmentSnapshot& snapshot) const;
    [[nodiscard]] bool restoreLocked() noexcept;

    gb::core::NodeSafetyValidator& validator_;
    PsiPressureMath pressureMath_;
    mutable std::mutex mutex_;
    std::optional<OomAdjustmentSnapshot> session_;
};

}
