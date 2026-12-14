#pragma once

#include "core/NodeSafetyValidator.hpp"
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct BlockQueueReading {
    std::string device;
    std::string activeScheduler;
    std::vector<std::string> availableSchedulers;
    std::uint32_t readAheadKb{};
    bool rotational{};
};

class BlockQueueDriver final {
public:
    explicit BlockQueueDriver(gb::core::NodeSafetyValidator& validator) noexcept;
    ~BlockQueueDriver();

    BlockQueueDriver(const BlockQueueDriver&) = delete;
    BlockQueueDriver& operator=(const BlockQueueDriver&) = delete;

    [[nodiscard]] std::optional<std::string> readScheduler(
        std::string_view blockDevice) const;

    [[nodiscard]] std::optional<BlockQueueReading> inspectQueue(
        std::string_view blockDevice) const;

    [[nodiscard]] bool beginSchedulerSession(
        std::string_view blockDevice,
        std::string journalFile);

    [[nodiscard]] bool selectScheduler(
        std::string_view blockDevice,
        std::string_view scheduler);

    [[nodiscard]] bool restoreScheduler() noexcept;
    [[nodiscard]] bool recoverScheduler(std::string journalFile);

    [[nodiscard]] static bool validDeviceName(
        std::string_view name) noexcept;

private:
    struct SchedulerJournal {
        std::string path;
        std::string device;
        std::string original;
        std::string applied;
    };

    [[nodiscard]] static bool allowedJournalPath(std::string_view path) noexcept;
    [[nodiscard]] static bool persist(const SchedulerJournal& journal);
    [[nodiscard]] static std::optional<SchedulerJournal> load(std::string_view path);
    [[nodiscard]] static bool erase(const std::string& path) noexcept;
    [[nodiscard]] static bool writeSchedulerNode(
        std::string_view device, std::string_view selected) noexcept;
    [[nodiscard]] bool restoreLocked() noexcept;

    gb::core::NodeSafetyValidator& validator_;
    mutable std::mutex mutex_;
    std::optional<SchedulerJournal> activeJournal_;
};

}
