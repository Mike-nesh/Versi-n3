#pragma once

#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <sys/types.h>

namespace gamebooster::native {

struct ProcessProtectionState {
    pid_t processId{};
    uid_t realUid{};
    uid_t effectiveUid{};
    std::int32_t dumpable{};
    std::string threadName;
    bool protectionActive{};
};

class ProcessCloaker final {
public:
    ProcessCloaker() = default;
    ~ProcessCloaker();

    ProcessCloaker(const ProcessCloaker&) = delete;
    ProcessCloaker& operator=(const ProcessCloaker&) = delete;

    [[nodiscard]] bool beginLocalProtection();
    [[nodiscard]] bool restoreLocalProtection() noexcept;
    [[nodiscard]] bool protectionActive() const noexcept;

private:
    mutable std::mutex mutex_;
    bool active_{false};
    std::int32_t previousDumpable_{-1};
    pid_t ownerProcessId_{-1};
};

}
