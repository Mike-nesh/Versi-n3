#include "subsystems/07_input_daemon/drivers/UinputInjector.hpp"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <fcntl.h>
#include <cstdint>
#include <linux/input.h>
#include <linux/uinput.h>
#include <string>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

namespace gamebooster::native {

UinputInjector::~UinputInjector() {
    stopSession();
}

bool UinputInjector::emitEvent(
    int descriptor, std::uint16_t type,
    std::uint16_t code, std::int32_t value) noexcept {
    input_event event{};
    event.type = type;
    event.code = code;
    event.value = value;
    return ::write(descriptor, &event, sizeof(event)) ==
           static_cast<ssize_t>(sizeof(event));
}

bool UinputInjector::startSession(
    std::string devicePath, std::uint32_t width,
    std::uint32_t height) {
    if ((devicePath != "/dev/uinput" &&
         devicePath != "/dev/input/uinput") ||
        width < 2 || height < 2 ||
        width > 8192 || height > 8192) return false;

    std::lock_guard guard(mutex_);
    if (descriptor_ >= 0) return false;

    const int fd = ::open(devicePath.c_str(),
                          O_WRONLY | O_NONBLOCK |
                          O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;

    struct stat statData {};
    if (::fstat(fd, &statData) != 0 || !S_ISCHR(statData.st_mode) ||
        ::ioctl(fd, UI_SET_EVBIT, EV_SYN) != 0 ||
        ::ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT) != 0 ||
        ::ioctl(fd, UI_SET_EVBIT, EV_KEY) != 0 ||
        ::ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH) != 0 ||
        ::ioctl(fd, UI_SET_EVBIT, EV_ABS) != 0 ||
        ::ioctl(fd, UI_SET_ABSBIT, ABS_X) != 0 ||
        ::ioctl(fd, UI_SET_ABSBIT, ABS_Y) != 0) {
        ::close(fd);
        return false;
    }

    uinput_user_dev setup{};
    const std::string name = "Gamebooster Virtual Touch";
    std::memcpy(setup.name, name.data(), name.size());
    setup.id.bustype = BUS_VIRTUAL;
    setup.id.vendor = 0x4755;
    setup.id.product = 0x0001;
    setup.id.version = 1;
    setup.absmin[ABS_X] = 0;
    setup.absmax[ABS_X] = static_cast<std::int32_t>(width - 1);
    setup.absmin[ABS_Y] = 0;
    setup.absmax[ABS_Y] = static_cast<std::int32_t>(height - 1);

    if (::write(fd, &setup, sizeof(setup)) !=
            static_cast<ssize_t>(sizeof(setup)) ||
        ::ioctl(fd, UI_DEV_CREATE) != 0) {
        ::close(fd);
        return false;
    }

    descriptor_ = fd;
    devicePath_ = std::move(devicePath);
    width_ = width;
    height_ = height;
    pressed_ = false;
    return true;
}

bool UinputInjector::injectTouch(
    std::string_view devicePath, float x,
    float y, bool pressed) const {
    if (!std::isfinite(x) || !std::isfinite(y) ||
        x < 0.0F || x > 1.0F ||
        y < 0.0F || y > 1.0F) return false;

    std::lock_guard guard(mutex_);
    if (descriptor_ < 0 || devicePath != devicePath_) return false;

    const auto horizontal = static_cast<std::int32_t>(
        std::lround(x * static_cast<float>(width_ - 1)));
    const auto vertical = static_cast<std::int32_t>(
        std::lround(y * static_cast<float>(height_ - 1)));

    const bool sent = emitEvent(descriptor_, EV_ABS, ABS_X, horizontal) &&
        emitEvent(descriptor_, EV_ABS, ABS_Y, vertical) &&
        emitEvent(descriptor_, EV_KEY, BTN_TOUCH, pressed ? 1 : 0) &&
        emitEvent(descriptor_, EV_SYN, SYN_REPORT, 0);
    if (sent) {
        pressed_ = pressed;
        return true;
    }
    static_cast<void>(emitEvent(descriptor_, EV_KEY, BTN_TOUCH, 0));
    static_cast<void>(emitEvent(descriptor_, EV_SYN, SYN_REPORT, 0));
    pressed_ = false;
    return false;
}

bool UinputInjector::active() const noexcept {
    std::lock_guard guard(mutex_);
    return descriptor_ >= 0;
}

void UinputInjector::stopSession() noexcept {
    std::lock_guard guard(mutex_);
    if (descriptor_ >= 0) {
        if (pressed_) {
            static_cast<void>(
                emitEvent(descriptor_, EV_KEY, BTN_TOUCH, 0));
            static_cast<void>(
                emitEvent(descriptor_, EV_SYN, SYN_REPORT, 0));
        }
        ::ioctl(descriptor_, UI_DEV_DESTROY);
        ::close(descriptor_);
    }
    descriptor_ = -1;
    devicePath_.clear();
    width_ = 0;
    height_ = 0;
    pressed_ = false;
}

}
