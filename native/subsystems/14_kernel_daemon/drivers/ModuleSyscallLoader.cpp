#include "subsystems/14_kernel_daemon/drivers/ModuleSyscallLoader.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdint>
#include <fcntl.h>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <sys/utsname.h>
#include <unistd.h>
#include <utility>

namespace gamebooster::native {
namespace {

constexpr std::string_view kAutogroup{
    "/proc/sys/kernel/sched_autogroup_enabled"};
constexpr std::string_view kChildRunsFirst{
    "/proc/sys/kernel/sched_child_runs_first"};
constexpr std::string_view kModulesDisabled{
    "/proc/sys/kernel/modules_disabled"};

bool moduleRegistryAvailable() {
    const int fd = ::open(
        "/proc/modules", O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    struct stat info {};
    const bool readable = ::fstat(fd, &info) == 0 &&
                          S_ISREG(info.st_mode);
    ::close(fd);
    return readable;
}

bool moduleSysfsAvailable() {
    struct stat info {};
    return ::lstat("/sys/module", &info) == 0 &&
           S_ISDIR(info.st_mode);
}

}

ModuleSyscallLoader::ModuleSyscallLoader(
    gb::core::NodeSafetyValidator& validator) noexcept
    : validator_(validator) {}

std::optional<std::int32_t> ModuleSyscallLoader::readFlag(
    std::string_view path) const {
    std::int64_t value{};
    if (!validator_.readNodeInt64(path, value) ||
        (value != 0 && value != 1)) return std::nullopt;
    return static_cast<std::int32_t>(value);
}

KernelSchedulerSettings ModuleSyscallLoader::inspectKernel() const {
    KernelSchedulerSettings state;
    struct utsname kernel {};
    if (::uname(&kernel) == 0)
        state.release = kernel.release;
    state.autogroupEnabled = readFlag(kAutogroup);
    state.childRunsFirst = readFlag(kChildRunsFirst);
    state.modulesDisabled = readFlag(kModulesDisabled);
    state.moduleRegistryReadable = moduleRegistryAvailable();
    state.moduleSysfsAvailable = moduleSysfsAvailable();
    return state;
}

}
