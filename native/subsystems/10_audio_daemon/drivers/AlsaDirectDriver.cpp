#include "subsystems/10_audio_daemon/drivers/AlsaDirectDriver.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cstdint>
#include <fcntl.h>
#include <sound/asound.h>
#include <sys/ioctl.h>
#include <utility>
#include <initializer_list>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <unistd.h>

namespace gamebooster::native {
namespace {

std::optional<std::string> readParameters(
    std::string_view path) {
    const int fd = ::open(std::string(path).c_str(),
                          O_RDONLY | O_NONBLOCK |
                          O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return std::nullopt;
    struct stat info {};
    if (::fstat(fd, &info) != 0 || !S_ISREG(info.st_mode)) {
        ::close(fd);
        return std::nullopt;
    }
    std::array<char, 2048> buffer{};
    const auto length = ::read(fd, buffer.data(), buffer.size());
    ::close(fd);
    if (length <= 0 || length >= static_cast<ssize_t>(buffer.size()))
        return std::nullopt;
    return std::string(buffer.data(),
                       static_cast<std::size_t>(length));
}

std::optional<std::uint32_t> parseNumericField(
    std::string_view source, std::string_view prefix) {
    for (const auto line :
         gb::core::SafeStringOps::split(source, '\n')) {
        const auto trimmed = gb::core::SafeStringOps::trim(line);
        if (!trimmed.starts_with(prefix)) continue;
        const auto value = gb::core::SafeStringOps::trim(
            trimmed.substr(prefix.size()));
        const auto space = value.find(' ');
        const auto number = value.substr(
            0, space == std::string_view::npos ? value.size() : space);
        std::uint64_t parsed{};
        if (!gb::core::SafeStringOps::parseUnsigned(number, parsed) ||
            parsed > UINT32_MAX) return std::nullopt;
        return static_cast<std::uint32_t>(parsed);
    }
    return std::nullopt;
}

std::string parseStringField(
    std::string_view source, std::string_view prefix) {
    for (const auto line :
         gb::core::SafeStringOps::split(source, '\n')) {
        const auto trimmed = gb::core::SafeStringOps::trim(line);
        if (trimmed.starts_with(prefix)) {
            return std::string(gb::core::SafeStringOps::trim(
                trimmed.substr(prefix.size())));
        }
    }
    return {};
}

}

bool AlsaDirectDriver::parseDeviceIndices(
    std::string_view path, std::uint16_t& cardIndex,
    std::uint16_t& pcmIndex, bool& playback) noexcept {
    constexpr std::string_view prefix{"/dev/snd/pcmC"};
    if (!path.starts_with(prefix) || path.size() > 32)
        return false;
    const auto remainder = path.substr(prefix.size());
    const auto devicePrefix = remainder.find('D');
    if (devicePrefix == std::string_view::npos ||
        devicePrefix == 0 || devicePrefix > 3 ||
        remainder.size() <= devicePrefix + 2) return false;

    const auto last = remainder.back();
    if (last != 'p' && last != 'c') return false;
    const auto devicePart = remainder.substr(
        devicePrefix + 1,
        remainder.size() - devicePrefix - 2);
    if (devicePart.empty() || devicePart.size() > 3)
        return false;
    std::uint64_t card{};
    std::uint64_t pcm{};
    if (!gb::core::SafeStringOps::parseUnsigned(
            remainder.substr(0, devicePrefix), card) ||
        !gb::core::SafeStringOps::parseUnsigned(devicePart, pcm) ||
        card > 255 || pcm > 255) return false;
    cardIndex = static_cast<std::uint16_t>(card);
    pcmIndex = static_cast<std::uint16_t>(pcm);
    playback = last == 'p';
    return true;
}

bool AlsaDirectDriver::validDevicePath(
    std::string_view path) noexcept {
    std::uint16_t card{};
    std::uint16_t pcm{};
    bool playback{};
    return parseDeviceIndices(path, card, pcm, playback);
}

std::optional<AlsaPcmDeviceInfo> AlsaDirectDriver::inspectDevice(
    std::string_view devicePath) const {
    std::uint16_t card{};
    std::uint16_t pcm{};
    bool playback{};
    if (!parseDeviceIndices(devicePath, card, pcm, playback))
        return std::nullopt;
    struct stat info {};
    const std::string node(devicePath);
    if (::lstat(node.c_str(), &info) != 0 ||
        !S_ISCHR(info.st_mode)) return std::nullopt;

    AlsaPcmDeviceInfo result;
    result.devicePath = node;
    result.cardIndex = card;
    result.pcmIndex = pcm;
    result.playback = playback;
    result.deviceAccessible = ::access(node.c_str(), R_OK) == 0;

    const auto path = "/proc/asound/card" + std::to_string(card) +
        "/pcm" + std::to_string(pcm) +
        (playback ? "p" : "c") + "/sub0/hw_params";
    const auto params = readParameters(path);
    if (!params) return result;
    result.streamActive = params->find("closed") == std::string::npos;
    if (!result.streamActive) return result;
    const auto rate = parseNumericField(*params, "rate:");
    if (rate && *rate >= 8000 && *rate <= 384000)
        result.activeSampleRateHz = *rate;
    const auto channels = parseNumericField(*params, "channels:");
    if (channels && *channels >= 1 && *channels <= 32)
        result.activeChannels = *channels;
    result.activeFormat = parseStringField(*params, "format:");
    return result;
}

std::optional<std::uint32_t> AlsaDirectDriver::readSampleRate(
    std::string_view devicePath) const {
    const auto found = inspectDevice(devicePath);
    if (!found || !found->streamActive)
        return std::nullopt;
    return found->activeSampleRateHz;
}

// La frecuencia solo existe mientras el PCM está abierto: se mantiene el
// descriptor hasta pedir 0 Hz o cerrar el daemon. Si el HAL lo usa, falla.
bool AlsaDirectDriver::setSampleRate(
    std::string_view devicePath,
    std::uint32_t sampleRateHz) const {
    static int held = -1;
    if (held >= 0) { ::close(held); held = -1; }
    if (sampleRateHz == 0) return true;
    if (::geteuid() != 0 || !validDevicePath(devicePath) ||
        sampleRateHz < 8000 || sampleRateHz > 384000) return false;
    const int fd = ::open(std::string(devicePath).c_str(),
                          O_RDWR | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    snd_pcm_hw_params params {};
    for (auto& mask : params.masks)
        for (auto& bits : mask.bits) bits = ~0U;
    for (auto& interval : params.intervals) interval.max = ~0U;
    params.rmask = ~0U;
    const auto only = [&params](int which, unsigned value) {
        auto& mask = params.masks[which - SNDRV_PCM_HW_PARAM_FIRST_MASK];
        for (auto& bits : mask.bits) bits = 0;
        mask.bits[value / 32] = 1U << (value % 32);
    };
    only(SNDRV_PCM_HW_PARAM_ACCESS, SNDRV_PCM_ACCESS_RW_INTERLEAVED);
    only(SNDRV_PCM_HW_PARAM_FORMAT, SNDRV_PCM_FORMAT_S16_LE);
    auto& rate = params.intervals[SNDRV_PCM_HW_PARAM_RATE - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL];
    rate.min = rate.max = sampleRateHz;
    rate.integer = 1;
    if (::ioctl(fd, SNDRV_PCM_IOCTL_HW_PARAMS, &params) != 0) {
        ::close(fd);
        return false;
    }
    held = fd;
    return true;
}

std::vector<AlsaPcmDeviceInfo> AlsaDirectDriver::discoverDevices(
    std::uint16_t maximumCardIndex,
    std::uint16_t maximumPcmIndex) const {
    std::vector<AlsaPcmDeviceInfo> devices;
    const auto cardLimit = std::min<std::uint16_t>(
        maximumCardIndex, 15);
    const auto pcmLimit = std::min<std::uint16_t>(
        maximumPcmIndex, 15);
    for (std::uint16_t card = 0; card <= cardLimit; ++card) {
        for (std::uint16_t pcm = 0; pcm <= pcmLimit; ++pcm) {
            for (const char channel : {'p', 'c'}) {
                const auto path = "/dev/snd/pcmC" +
                    std::to_string(card) + "D" +
                    std::to_string(pcm) + channel;
                auto result = inspectDevice(path);
                if (result) devices.push_back(std::move(*result));
            }
        }
    }
    return devices;
}

}
