#include "subsystems/16_tee_daemon/drivers/TeeClientDriver.hpp"
#include <array>
#include <cerrno>
#include <cstdint>
#include <fcntl.h>
#include <string>
#include <string_view>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

#if __has_include(<linux/tee.h>)
#include <linux/tee.h>
#define GB_TEE_UAPI_PRESENT 1
#else
#define GB_TEE_UAPI_PRESENT 0
#endif

namespace gamebooster::native {

bool TeeClientDriver::validDevicePath(
    std::string_view path) noexcept {
    return path == "/dev/tee0" ||
           path == "/dev/tee1" ||
           path == "/dev/qseecom";
}

std::optional<TrustedEnvironmentReading>
TeeClientDriver::inspectDevice(
    std::string_view path) const {
    if (!validDevicePath(path)) return std::nullopt;

    TrustedEnvironmentReading state;
    state.devicePath = std::string(path);
    state.kind = path == "/dev/qseecom"
        ? TrustedEnvironmentKind::QualcommQseecom
        : TrustedEnvironmentKind::GenericTee;

    struct stat info {};
    if (::lstat(state.devicePath.c_str(), &info) != 0) {
        state.systemError = errno;
        return state;
    }
    if (!S_ISCHR(info.st_mode)) {
        state.systemError = ENODEV;
        return state;
    }

    state.present = true;
    state.readable =
        ::access(state.devicePath.c_str(), R_OK) == 0;

    if (state.kind == TrustedEnvironmentKind::QualcommQseecom ||
        !state.readable)
        return state;

#if GB_TEE_UAPI_PRESENT && defined(TEE_IOC_VERSION)
    const int descriptor = ::open(
        state.devicePath.c_str(),
        O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (descriptor < 0) {
        state.systemError = errno;
        return state;
    }
    struct stat opened {};
    if (::fstat(descriptor, &opened) != 0 ||
        !S_ISCHR(opened.st_mode)) {
        state.systemError = ENODEV;
        ::close(descriptor);
        return state;
    }

    tee_ioctl_version_data version{};
    const int outcome = ::ioctl(
        descriptor, TEE_IOC_VERSION, &version);
    const int operationError = outcome == 0 ? 0 : errno;
    ::close(descriptor);

    if (outcome == 0) {
        state.versionQuerySucceeded = true;
        state.implementationId = version.impl_id;
        state.implementationCapabilities = version.impl_caps;
        state.genericCapabilities = version.gen_caps;
    } else {
        state.systemError = operationError;
    }
#else
    state.systemError = ENOTSUP;
#endif
    return state;
}

std::vector<TrustedEnvironmentReading>
TeeClientDriver::discoverDevices() const {
    std::vector<TrustedEnvironmentReading> result;
    result.reserve(3);
    for (const std::string_view path : {
             std::string_view{"/dev/tee0"},
             std::string_view{"/dev/tee1"},
             std::string_view{"/dev/qseecom"}}) {
        auto reading = inspectDevice(path);
        if (reading && reading->present)
            result.push_back(std::move(*reading));
    }
    return result;
}

bool TeeClientDriver::supportsGenericTeeVersionQuery() const {
    for (const auto& device : discoverDevices()) {
        if (device.kind == TrustedEnvironmentKind::GenericTee &&
            device.versionQuerySucceeded)
            return true;
    }
    return false;
}

}
