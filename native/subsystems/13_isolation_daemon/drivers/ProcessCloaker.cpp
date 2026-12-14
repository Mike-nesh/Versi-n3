#include "subsystems/13_isolation_daemon/drivers/ProcessCloaker.hpp"
#include <array>
#include <cstdint>
#include <string>
#include <sys/prctl.h>
#include <unistd.h>

namespace gamebooster::native {

ProcessCloaker::~ProcessCloaker() {
    static_cast<void>(restoreLocalProtection());
}

bool ProcessCloaker::beginLocalProtection() {
    std::lock_guard guard(mutex_);
    if (active_) return false;
    const int original = ::prctl(PR_GET_DUMPABLE, 0, 0, 0, 0);
    if (original < 0 || original > 1) return false;
    if (::prctl(PR_SET_DUMPABLE, 0, 0, 0, 0) != 0)
        return false;
    if (::prctl(PR_GET_DUMPABLE, 0, 0, 0, 0) != 0) {
        static_cast<void>(
            ::prctl(PR_SET_DUMPABLE, original, 0, 0, 0));
        return false;
    }
    previousDumpable_ = original;
    ownerProcessId_ = ::getpid();
    active_ = true;
    return true;
}

bool ProcessCloaker::restoreLocalProtection() noexcept {
    std::lock_guard guard(mutex_);
    if (!active_) return true;
    if (ownerProcessId_ != ::getpid() ||
        previousDumpable_ < 0 || previousDumpable_ > 1)
        return false;
    if (::prctl(PR_SET_DUMPABLE,
                previousDumpable_, 0, 0, 0) != 0)
        return false;
    if (::prctl(PR_GET_DUMPABLE, 0, 0, 0, 0) != previousDumpable_)
        return false;
    active_ = false;
    previousDumpable_ = -1;
    ownerProcessId_ = -1;
    return true;
}

bool ProcessCloaker::protectionActive() const noexcept {
    std::lock_guard guard(mutex_);
    return active_ && ownerProcessId_ == ::getpid();
}

}
