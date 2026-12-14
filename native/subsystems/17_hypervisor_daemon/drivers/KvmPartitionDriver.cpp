#include "subsystems/17_hypervisor_daemon/drivers/KvmPartitionDriver.hpp"
#include <algorithm>
#include <cerrno>
#include <cstdint>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

#if __has_include(<linux/kvm.h>) && __has_include(<asm/kvm.h>)
#include <linux/kvm.h>
#define GB_KVM_UAPI_PRESENT 1
#else
#define GB_KVM_UAPI_PRESENT 0
#endif

namespace gamebooster::native {

bool KvmPartitionDriver::validDevicePath(
    const std::string& path) noexcept {
    return path == "/dev/kvm";
}

KvmDeviceCapability KvmPartitionDriver::inspect() const noexcept {
    KvmDeviceCapability result;
    struct stat info {};
    if (::lstat(result.devicePath.c_str(), &info) != 0) {
        result.systemError = errno;
        return result;
    }

    if (!S_ISCHR(info.st_mode)) {
        result.systemError = ENODEV;
        return result;
    }

    result.nodePresent = true;
    result.readable =
        ::access(result.devicePath.c_str(), R_OK) == 0;
    if (!result.readable) {
        result.systemError = EACCES;
        return result;
    }

#if GB_KVM_UAPI_PRESENT && defined(KVM_GET_API_VERSION)
    const int descriptor = ::open(
        result.devicePath.c_str(),
        O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (descriptor < 0) {
        result.systemError = errno;
        return result;
    }
    struct stat opened {};
    if (::fstat(descriptor, &opened) != 0 ||
        !S_ISCHR(opened.st_mode)) {
        result.systemError = ENODEV;
        ::close(descriptor);
        return result;
    }

    errno = 0;
    const int version =
        ::ioctl(descriptor, KVM_GET_API_VERSION, 0);
    if (version >= 0) {
        result.apiVersion = version;
        result.apiCompatible = version == 12;
    } else {
        result.systemError = errno;
    }

#if defined(KVM_CHECK_EXTENSION) && defined(KVM_CAP_NR_VCPUS)
    if (result.apiCompatible) {
        errno = 0;
        const int capacity = ::ioctl(
            descriptor, KVM_CHECK_EXTENSION, KVM_CAP_NR_VCPUS);
        if (capacity > 0)
            result.supportedVcpuCount = capacity;
    }
#endif

#if defined(KVM_CHECK_EXTENSION) && defined(KVM_CAP_USER_MEMORY)
    if (result.apiCompatible) {
        errno = 0;
        const int available = ::ioctl(
            descriptor, KVM_CHECK_EXTENSION, KVM_CAP_USER_MEMORY);
        if (available >= 0)
            result.userMemorySupported = available > 0;
    }
#endif

    ::close(descriptor);
#else
    result.systemError = ENOTSUP;
#endif

    return result;
}

bool KvmPartitionDriver::supported() const noexcept {
    return inspect().apiCompatible;
}

std::optional<std::uint32_t>
KvmPartitionDriver::recommendedVcpuCount(
    std::uint32_t physicalCpuCount) const noexcept {
    if (physicalCpuCount < 2) return std::nullopt;
    const auto capability = inspect();
    if (!capability.apiCompatible ||
        !capability.supportedVcpuCount ||
        *capability.supportedVcpuCount <= 0)
        return std::nullopt;

    const auto maximum = static_cast<std::uint32_t>(
        *capability.supportedVcpuCount);
    const auto suggested = std::min({
        maximum, physicalCpuCount - 1, std::uint32_t{8}});
    if (suggested == 0) return std::nullopt;
    return suggested;
}

}
