#include "subsystems/07_input_daemon/drivers/EvdevReader.hpp"
#include <algorithm>
#include <array>
#include <cerrno>
#include <chrono>
#include <cstddef>
#include <cstring>
#include <fcntl.h>
#include <linux/input.h>
#include <poll.h>
#include <string>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

namespace gamebooster::native {
namespace {

template <std::size_t Count>
bool bitEnabled(const std::array<unsigned long, Count>& bitmap,
                unsigned int bit) noexcept {
    constexpr unsigned int width = sizeof(unsigned long) * 8;
    const auto index = bit / width;
    return index < bitmap.size() &&
           (bitmap[index] & (1UL << (bit % width))) != 0;
}

int openInput(std::string_view path) noexcept {
    const std::string name(path);
    const int fd = ::open(name.c_str(), O_RDONLY | O_NONBLOCK |
                            O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return -1;
    struct stat info {};
    int version = 0;
    if (::fstat(fd, &info) != 0 || !S_ISCHR(info.st_mode) ||
        ::ioctl(fd, EVIOCGVERSION, &version) != 0) {
        ::close(fd);
        return -1;
    }
    return fd;
}

}

EvdevReader::~EvdevReader() {
    closeSession();
}

bool EvdevReader::validDevicePath(std::string_view path) noexcept {
    constexpr std::string_view prefix{"/dev/input/event"};
    if (!path.starts_with(prefix)) return false;
    const auto remainder = path.substr(prefix.size());
    if (remainder.empty() || remainder.size() > 3) return false;
    unsigned int number = 0;
    for (const unsigned char value : remainder) {
        if (value < '0' || value > '9') return false;
        number = number * 10 + static_cast<unsigned int>(value - '0');
    }
    return number <= 255;
}

std::optional<InputDeviceCapabilities> EvdevReader::inspect(
    std::string_view path) const {
    if (!validDevicePath(path)) return std::nullopt;
    const int fd = openInput(path);
    if (fd < 0) return std::nullopt;
    std::array<char, 256> name{};
    std::array<unsigned long, 8> events{};
    std::array<unsigned long,
        (KEY_MAX / (sizeof(unsigned long) * 8)) + 1> keys{};
    const bool valid = ::ioctl(fd, EVIOCGNAME(name.size()), name.data()) >= 0 &&
        ::ioctl(fd, EVIOCGBIT(0, sizeof(events)), events.data()) >= 0;
    if (!valid) {
        ::close(fd);
        return std::nullopt;
    }
    const bool keyInfo = ::ioctl(
        fd, EVIOCGBIT(EV_KEY, sizeof(keys)), keys.data()) >= 0;
    ::close(fd);
    InputDeviceCapabilities result;
    result.path = std::string(path);
    result.deviceName = std::string(name.data());
    result.hasKeys = bitEnabled(events, EV_KEY);
    result.hasRelativeAxes = bitEnabled(events, EV_REL);
    result.hasAbsoluteAxes = bitEnabled(events, EV_ABS);
    result.supportsGamepad = result.hasKeys && keyInfo &&
        (bitEnabled(keys, BTN_GAMEPAD) || bitEnabled(keys, BTN_JOYSTICK));
    result.supportsMouse = result.hasRelativeAxes && result.hasKeys &&
        keyInfo && bitEnabled(keys, BTN_MOUSE);
    return result;
}

bool EvdevReader::readKernelEvent(
    int fd, PhysicalInputEvent& event,
    std::chrono::milliseconds timeout) noexcept {
    const auto duration = std::clamp<std::int64_t>(
        static_cast<std::int64_t>(timeout.count()), 0, 100);
    pollfd descriptor{fd, POLLIN, 0};
    int available = -1;
    do {
        available = ::poll(&descriptor, 1, static_cast<int>(duration));
    } while (available < 0 && errno == EINTR);
    if (available != 1 || (descriptor.revents & POLLIN) == 0) return false;
    input_event raw{};
    const auto bytes = ::read(fd, &raw, sizeof(raw));
    if (bytes != static_cast<ssize_t>(sizeof(raw))) return false;
    if (raw.type != EV_SYN && raw.type != EV_KEY &&
        raw.type != EV_REL && raw.type != EV_ABS &&
        raw.type != EV_MSC) return false;
    event.type = raw.type;
    event.code = raw.code;
    event.value = raw.value;
    event.seconds = raw.time.tv_sec;
    event.microseconds = raw.time.tv_usec;
    return true;
}

bool EvdevReader::openSession(std::string devicePath) {
    if (!validDevicePath(devicePath)) return false;
    const auto capability = inspect(devicePath);
    if (!capability || (!capability->supportsGamepad &&
                        !capability->supportsMouse)) return false;
    const int fd = openInput(devicePath);
    if (fd < 0) return false;
    std::lock_guard guard(mutex_);
    if (descriptor_ >= 0) {
        ::close(fd);
        return false;
    }
    descriptor_ = fd;
    selectedPath_ = std::move(devicePath);
    return true;
}

std::optional<PhysicalInputEvent> EvdevReader::readNext(
    std::chrono::milliseconds timeout) {
    std::lock_guard guard(mutex_);
    if (descriptor_ < 0) return std::nullopt;
    PhysicalInputEvent event;
    if (!readKernelEvent(descriptor_, event, timeout))
        return std::nullopt;
    return event;
}

std::optional<std::vector<std::uint8_t>> EvdevReader::readEvent(
    std::string_view devicePath) const {
    if (!validDevicePath(devicePath)) return std::nullopt;
    const auto capability = inspect(devicePath);
    if (!capability || (!capability->supportsGamepad &&
                        !capability->supportsMouse)) return std::nullopt;
    const int fd = openInput(devicePath);
    if (fd < 0) return std::nullopt;
    input_event raw{};
    pollfd ready{fd, POLLIN, 0};
    const int available = ::poll(&ready, 1, 25);
    const ssize_t amount = available == 1 && (ready.revents & POLLIN)
        ? ::read(fd, &raw, sizeof(raw)) : -1;
    ::close(fd);
    if (amount != static_cast<ssize_t>(sizeof(raw)) ||
        (raw.type != EV_SYN && raw.type != EV_KEY &&
         raw.type != EV_REL && raw.type != EV_ABS &&
         raw.type != EV_MSC)) return std::nullopt;
    std::vector<std::uint8_t> data(sizeof(raw));
    std::memcpy(data.data(), &raw, sizeof(raw));
    return data;
}

void EvdevReader::closeSession() noexcept {
    std::lock_guard guard(mutex_);
    if (descriptor_ >= 0) ::close(descriptor_);
    descriptor_ = -1;
    selectedPath_.clear();
}

}
