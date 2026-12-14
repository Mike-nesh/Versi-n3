#pragma once

#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>

namespace gamebooster::native {

struct CgroupTaskSnapshot {
    std::int32_t processId{};
    std::uint32_t processUid{};
    std::uint64_t startTicks{};
    std::string unifiedGroup;
    std::string cpusetGroup;
    std::string schedtuneGroup;
};

class CgroupTaskDriver final {
public:
    CgroupTaskDriver() = default;
    ~CgroupTaskDriver();

    CgroupTaskDriver(const CgroupTaskDriver&) = delete;
    CgroupTaskDriver& operator=(const CgroupTaskDriver&) = delete;

    [[nodiscard]] std::optional<std::string> readGroup(
        std::int32_t processId) const;

    [[nodiscard]] std::optional<CgroupTaskSnapshot> inspectProcess(
        std::int32_t processId) const;

    [[nodiscard]] bool prepareSession(
        std::int32_t processId,
        std::uint32_t expectedUid,
        std::string journalPath);

    [[nodiscard]] bool moveToGroup(
        std::int32_t processId,
        std::string_view groupPath);

    [[nodiscard]] bool restore() noexcept;
    [[nodiscard]] bool recoverPending(std::string journalPath);

private:
    struct Migration {
        CgroupTaskSnapshot identity;
        std::string journalPath;
        std::string sourceFile;
        std::string targetFile;
    };

    [[nodiscard]] static std::optional<std::string> groupForTarget(
        const CgroupTaskSnapshot& snapshot,
        std::string_view targetPath);

    [[nodiscard]] static bool validTarget(std::string_view path) noexcept;
    [[nodiscard]] static bool validJournal(std::string_view path) noexcept;
    [[nodiscard]] static bool journalSave(const Migration& migration);
    [[nodiscard]] static bool journalDelete(const std::string& path) noexcept;
    [[nodiscard]] static std::optional<Migration> journalLoad(std::string_view path);
    [[nodiscard]] static bool writeMembership(
        std::string_view path, std::int32_t processId) noexcept;
    [[nodiscard]] bool restoreLocked() noexcept;
    [[nodiscard]] bool identityMatches(const Migration& migration) const;

    mutable std::mutex mutex_;
    std::optional<Migration> migration_;
};

}
