#pragma once
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace gb::core {

struct NodeAccessStatus {
    bool exists{};
    bool readable{};
    bool writable{};
    bool regularFile{};
    bool characterDevice{};
};

class NodeSafetyValidator final {
public:
    NodeSafetyValidator() = default;
    ~NodeSafetyValidator();

    NodeSafetyValidator(const NodeSafetyValidator&) = delete;
    NodeSafetyValidator& operator=(const NodeSafetyValidator&) = delete;

    [[nodiscard]] NodeAccessStatus probeNode(std::string_view path) const noexcept;
    [[nodiscard]] bool canRead(std::string_view path) const noexcept;

    [[nodiscard]] bool canWrite(std::string_view path) const noexcept;
    bool readNodeString(std::string_view path, std::string& value) const;
    bool readNodeInt64(std::string_view path, std::int64_t& value) const;

    [[nodiscard]] bool configureWrites(std::string journalFile,
                                       const std::vector<std::string>& allowlist);
    [[nodiscard]] bool writeNodeStringWithBackup(std::string_view path,
                                                 std::string_view value);
    [[nodiscard]] bool writeBacked(std::vector<std::string>& tracked,
                                   std::string_view path,
                                   std::string_view value);
    [[nodiscard]] bool writeBackedInt64(std::vector<std::string>& tracked,
                                        std::string_view path,
                                        std::int64_t value);
    [[nodiscard]] std::size_t restoreTracked(std::vector<std::string>& tracked) noexcept;
    [[nodiscard]] bool restoreNodeBackup(std::string_view path) noexcept;
    [[nodiscard]] std::size_t restoreAllBackups() noexcept;
    [[nodiscard]] bool recoverPendingBackups() noexcept;

private:
    struct NodeBackup {
        std::string canonicalPath;
        std::string original;
        std::string applied;
    };

    [[nodiscard]] static bool validReadablePath(std::string_view path) noexcept;
    [[nodiscard]] static bool validWritablePath(std::string_view path) noexcept;
    [[nodiscard]] static bool validValue(std::string_view value) noexcept;
    [[nodiscard]] static bool directWrite(std::string_view canonicalPath,
                                          std::string_view value) noexcept;
    [[nodiscard]] bool loadJournalLocked();
    [[nodiscard]] bool persistJournalLocked() const;
    [[nodiscard]] bool restoreOneLocked(const std::string& path,
                                        const NodeBackup& backup) const noexcept;
    [[nodiscard]] std::size_t restoreLocked() noexcept;

    mutable std::mutex mutex_;
    bool writesEnabled_{false};
    std::string journalFile_;
    std::unordered_set<std::string> writablePaths_;
    std::unordered_map<std::string, std::string> canonicalPaths_;
    std::unordered_map<std::string, NodeBackup> originalValues_;
};

}
