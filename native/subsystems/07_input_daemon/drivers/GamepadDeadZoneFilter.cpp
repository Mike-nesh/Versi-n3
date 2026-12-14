#include "subsystems/07_input_daemon/drivers/GamepadDeadZoneFilter.hpp"
#include "subsystems/07_input_daemon/drivers/EvdevReader.hpp"

#include <array>
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <poll.h>
#include <string>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

namespace gamebooster::native {
namespace {

constexpr unsigned int kBitsPerLong = sizeof(unsigned long) * 8;
constexpr int kPollMilliseconds = 50;
constexpr int kWriteRetries = 20;

template <std::size_t Count>
bool bitSet(const std::array<unsigned long, Count>& bits,
            unsigned int bit) noexcept {
    const auto index = bit / kBitsPerLong;
    return index < bits.size() &&
           (bits[index] & (1UL << (bit % kBitsPerLong))) != 0;
}

using EventBits = std::array<unsigned long, EV_MAX / kBitsPerLong + 1>;
using KeyBits = std::array<unsigned long, KEY_MAX / kBitsPerLong + 1>;
using AbsBits = std::array<unsigned long, ABS_MAX / kBitsPerLong + 1>;
using MscBits = std::array<unsigned long, MSC_MAX / kBitsPerLong + 1>;

input_event makeEvent(std::uint16_t type, std::uint16_t code,
                      std::int32_t value) noexcept {
    input_event event{};
    event.type = type;
    event.code = code;
    event.value = value;
    return event;
}

bool writeEvents(int fd, const std::vector<input_event>& events) noexcept {
    const auto* bytes = reinterpret_cast<const char*>(events.data());
    std::size_t remaining = events.size() * sizeof(input_event);
    int stalls = 0;
    while (remaining > 0) {
        const ssize_t written = ::write(fd, bytes, remaining);
        if (written > 0) {
            bytes += written;
            remaining -= static_cast<std::size_t>(written);
            stalls = 0;
            continue;
        }
        if (written < 0 && errno == EINTR) continue;
        if (written < 0 && errno == EAGAIN && ++stalls <= kWriteRetries) {
            pollfd pending{fd, POLLOUT, 0};
            static_cast<void>(::poll(&pending, 1, kPollMilliseconds));
            continue;
        }
        return false;
    }
    return true;
}

// Estado del mando en este instante: ejes (con zona muerta) y botones.
struct DeviceState {
    std::vector<std::uint16_t> absCodes;
    std::vector<std::uint16_t> keyCodes;

    void append(int inputFd, const GamepadAxisFilter& filter,
                std::vector<input_event>& out) const {
        for (const auto code : absCodes) {
            input_absinfo info{};
            if (::ioctl(inputFd, EVIOCGABS(code), &info) == 0)
                out.push_back(makeEvent(EV_ABS, code,
                                        filter.apply(code, info.value)));
        }
        KeyBits pressed{};
        if (::ioctl(inputFd, EVIOCGKEY(sizeof(pressed)), pressed.data()) == 0) {
            for (const auto code : keyCodes)
                out.push_back(makeEvent(EV_KEY, code, bitSet(pressed, code) ? 1 : 0));
        }
        out.push_back(makeEvent(EV_SYN, SYN_REPORT, 0));
    }
};

int openPhysical(std::string_view path) noexcept {
    const std::string name(path);
    const int fd = ::open(name.c_str(), O_RDONLY | O_NONBLOCK |
                                        O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return -1;
    struct stat info {};
    if (::fstat(fd, &info) != 0 || !S_ISCHR(info.st_mode)) {
        ::close(fd);
        return -1;
    }
    return fd;
}

int openUinput() noexcept {
    for (const char* path : {"/dev/uinput", "/dev/input/uinput"}) {
        const int fd = ::open(path, O_WRONLY | O_NONBLOCK |
                                    O_CLOEXEC | O_NOFOLLOW);
        if (fd < 0) continue;
        struct stat info {};
        if (::fstat(fd, &info) == 0 && S_ISCHR(info.st_mode)) return fd;
        ::close(fd);
    }
    return -1;
}

}

GamepadDeadZoneFilter::~GamepadDeadZoneFilter() {
    stop();
}

void GamepadDeadZoneFilter::forward(
    int inputFd, int outputFd, const GamepadAxisFilter& filter,
    const std::atomic<bool>& stopRequested,
    std::atomic<std::uint64_t>& forwarded,
    std::atomic<std::uint64_t>& adjusted,
    const Resync& resync) noexcept {
    try {
        std::array<input_event, 64> buffer{};
        std::vector<input_event> out;
        out.reserve(buffer.size() + 128);
        while (!stopRequested.load(std::memory_order_relaxed)) {
            pollfd ready{inputFd, POLLIN, 0};
            const int available = ::poll(&ready, 1, kPollMilliseconds);
            if (available < 0) {
                if (errno == EINTR) continue;
                return;
            }
            if (available == 0) continue;
            if ((ready.revents & POLLIN) == 0) return;  // desconectado
            const ssize_t bytes = ::read(inputFd, buffer.data(), sizeof(buffer));
            if (bytes < 0) {
                if (errno == EAGAIN || errno == EINTR) continue;
                return;                                  // ENODEV, etc.
            }
            if (bytes == 0) return;
            const auto count = static_cast<std::size_t>(bytes) / sizeof(input_event);
            out.clear();
            for (std::size_t index = 0; index < count; ++index) {
                input_event event = buffer[index];
                if (event.type == EV_SYN && event.code == SYN_DROPPED) {
                    out.clear();                         // descarta el lote
                    if (resync) resync(out);
                    break;
                }
                if (event.type != EV_SYN && event.type != EV_KEY &&
                    event.type != EV_ABS && event.type != EV_MSC) continue;
                if (event.type == EV_ABS && filter.filters(event.code)) {
                    const auto adjustedValue = filter.apply(event.code, event.value);
                    if (adjustedValue != event.value)
                        adjusted.fetch_add(1, std::memory_order_relaxed);
                    event.value = adjustedValue;
                }
                out.push_back(event);
            }
            if (out.empty()) continue;
            if (!writeEvents(outputFd, out)) return;
            forwarded.fetch_add(out.size(), std::memory_order_relaxed);
        }
    } catch (...) {
    }
}

bool GamepadDeadZoneFilter::start(std::string_view devicePath, float deadZone) {
    if (!GamepadAxisFilter::validDeadZone(deadZone) ||
        !EvdevReader::validDevicePath(devicePath)) return false;
    std::lock_guard guard(mutex_);
    if (running_.load()) return false;
    cleanupLocked();

    const EvdevReader reader;
    const auto capability = reader.inspect(devicePath);
    if (!capability || !capability->supportsGamepad) return false;

    const int input = openPhysical(devicePath);
    if (input < 0) return false;

    EventBits events{};
    KeyBits keys{};
    AbsBits absolutes{};
    MscBits misc{};
    input_id identity{};
    std::array<char, 256> name{};
    if (::ioctl(input, EVIOCGBIT(0, sizeof(events)), events.data()) < 0 ||
        !bitSet(events, EV_KEY) || !bitSet(events, EV_ABS) ||
        ::ioctl(input, EVIOCGBIT(EV_KEY, sizeof(keys)), keys.data()) < 0 ||
        ::ioctl(input, EVIOCGBIT(EV_ABS, sizeof(absolutes)), absolutes.data()) < 0 ||
        ::ioctl(input, EVIOCGID, &identity) < 0 ||
        ::ioctl(input, EVIOCGNAME(name.size() - 1), name.data()) < 0) {
        ::close(input);
        return false;
    }
    const bool hasMisc = bitSet(events, EV_MSC) &&
        ::ioctl(input, EVIOCGBIT(EV_MSC, sizeof(misc)), misc.data()) >= 0;

    auto filter = std::make_unique<GamepadAxisFilter>(deadZone);
    DeviceState state;
    uinput_user_dev setup{};
    std::strncpy(setup.name, name.data(), UINPUT_MAX_NAME_SIZE - 1);
    setup.id = identity;

    const int output = openUinput();
    if (output < 0) {
        ::close(input);
        return false;
    }
    bool configured =
        ::ioctl(output, UI_SET_EVBIT, EV_SYN) == 0 &&
        ::ioctl(output, UI_SET_EVBIT, EV_KEY) == 0 &&
        ::ioctl(output, UI_SET_EVBIT, EV_ABS) == 0 &&
        (!hasMisc || ::ioctl(output, UI_SET_EVBIT, EV_MSC) == 0);
    for (unsigned int code = 0; configured && code <= KEY_MAX; ++code) {
        if (!bitSet(keys, code)) continue;
        configured = ::ioctl(output, UI_SET_KEYBIT, code) == 0;
        state.keyCodes.push_back(static_cast<std::uint16_t>(code));
    }
    for (unsigned int code = 0; configured && code <= ABS_MAX; ++code) {
        if (!bitSet(absolutes, code)) continue;
        input_absinfo info{};
        if (::ioctl(input, EVIOCGABS(code), &info) != 0 ||
            ::ioctl(output, UI_SET_ABSBIT, code) != 0) {
            configured = false;
            break;
        }
        setup.absmin[code] = info.minimum;
        setup.absmax[code] = info.maximum;
        setup.absfuzz[code] = info.fuzz;
        setup.absflat[code] = info.flat;
        state.absCodes.push_back(static_cast<std::uint16_t>(code));
        filter->addAxis(static_cast<std::uint16_t>(code), info.minimum,
                        info.maximum, info.value);
    }
    for (unsigned int code = 0; configured && hasMisc && code <= MSC_MAX; ++code)
        if (bitSet(misc, code))
            configured = ::ioctl(output, UI_SET_MSCBIT, code) == 0;

    if (!configured ||
        ::write(output, &setup, sizeof(setup)) !=
            static_cast<ssize_t>(sizeof(setup)) ||
        ::ioctl(output, UI_DEV_CREATE) != 0) {
        ::close(output);
        ::close(input);
        return false;
    }

    // Estado inicial: sin esto el mando virtual arranca con todos los ejes
    // en 0 (un stick 0..255 apareceria desviado al maximo hasta moverse).
    std::vector<input_event> initial;
    state.append(input, *filter, initial);
    if (!writeEvents(output, initial) ||
        ::ioctl(input, EVIOCGRAB, 1) != 0) {
        ::ioctl(output, UI_DEV_DESTROY);
        ::close(output);
        ::close(input);
        return false;
    }

    inputFd_ = input;
    outputFd_ = output;
    filter_ = std::move(filter);
    stopRequested_.store(false);
    forwarded_.store(0);
    adjusted_.store(0);
    running_.store(true);
    const Resync resync = [input, this, state](std::vector<input_event>& out) {
        state.append(input, *filter_, out);
    };
    worker_ = std::thread([this, input, output, resync] {
        forward(input, output, *filter_, stopRequested_,
                forwarded_, adjusted_, resync);
        running_.store(false);
    });
    return true;
}

void GamepadDeadZoneFilter::cleanupLocked() noexcept {
    stopRequested_.store(true);
    if (worker_.joinable()) worker_.join();
    if (inputFd_ >= 0) {
        static_cast<void>(::ioctl(inputFd_, EVIOCGRAB, 0));
        ::close(inputFd_);
    }
    if (outputFd_ >= 0) {
        static_cast<void>(::ioctl(outputFd_, UI_DEV_DESTROY));
        ::close(outputFd_);
    }
    inputFd_ = -1;
    outputFd_ = -1;
    filter_.reset();
    running_.store(false);
}

void GamepadDeadZoneFilter::stop() noexcept {
    std::lock_guard guard(mutex_);
    cleanupLocked();
}

GamepadFilterStats GamepadDeadZoneFilter::stats() const noexcept {
    return GamepadFilterStats{running_.load(), forwarded_.load(), adjusted_.load()};
}

}
