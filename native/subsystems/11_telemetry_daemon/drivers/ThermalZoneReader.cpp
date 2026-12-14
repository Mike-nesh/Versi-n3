#include "subsystems/11_telemetry_daemon/drivers/ThermalZoneReader.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdint>
#include <dirent.h>
#include <fcntl.h>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>
#include <vector>

namespace gamebooster::native {

bool ThermalZoneReader::validZonePath(
    std::string_view path) noexcept {
    constexpr std::string_view prefix{
        "/sys/class/thermal/thermal_zone"};
    if (!path.starts_with(prefix)) return false;
    const auto suffix = path.substr(prefix.size());

    if (suffix.empty() || suffix.size() > 10) return false;
    std::uint64_t parsed{};
    return gb::core::SafeStringOps::parseUnsigned(suffix, parsed) &&
           parsed <= 0xFFFFFFFFULL;
}

std::optional<std::string> ThermalZoneReader::readSmallNode(
    const std::string& path) {
    const int fd = ::open(path.c_str(),
                          O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return std::nullopt;
    struct stat info {};
    if (::fstat(fd, &info) != 0 || !S_ISREG(info.st_mode)) {
        ::close(fd);
        return std::nullopt;
    }
    std::array<char, 256> buffer{};
    ssize_t count = -1;
    do {
        count = ::read(fd, buffer.data(), buffer.size());
    } while (count < 0 && errno == EINTR);
    ::close(fd);
    if (count <= 0 || count >= static_cast<ssize_t>(buffer.size()))
        return std::nullopt;
    return std::string(gb::core::SafeStringOps::trim(
        std::string_view(buffer.data(), static_cast<std::size_t>(count))));
}

std::optional<std::int64_t> ThermalZoneReader::readMilliCelsius(
    std::string_view thermalZonePath) const {
    if (!validZonePath(thermalZonePath)) return std::nullopt;
    const auto source = readSmallNode(std::string(thermalZonePath) + "/temp");
    if (!source) return std::nullopt;
    std::int64_t raw{};
    if (!gb::core::SafeStringOps::parseSigned(*source, raw))
        return std::nullopt;
    if (raw >= -40 && raw <= 150)
        raw *= 1000;
    if (raw < -40000 || raw > 150000)
        return std::nullopt;
    return raw;
}

std::optional<ThermalZoneSample> ThermalZoneReader::inspect(
    std::string_view thermalZonePath) const {
    if (!validZonePath(thermalZonePath)) return std::nullopt;
    const auto value = readMilliCelsius(thermalZonePath);
    if (!value) return std::nullopt;
    ThermalZoneSample sample;
    sample.zonePath = std::string(thermalZonePath);
    sample.milliCelsius = *value;
    sample.capturedAt = std::chrono::steady_clock::now();
    const auto type = readSmallNode(sample.zonePath + "/type");
    sample.sensorType = type ? *type : "unknown";
    if (sample.sensorType.size() > 120)
        sample.sensorType.resize(120);
    return sample;
}

std::vector<ThermalZoneSample> ThermalZoneReader::sampleAll(
    std::size_t maximumZones) const {
    std::vector<ThermalZoneSample> results;
    if (maximumZones == 0) return results;
    maximumZones = std::min<std::size_t>(maximumZones, 128);
    DIR* opened = ::opendir("/sys/class/thermal");
    if (opened == nullptr) return results;
    std::vector<std::string> names;
    std::size_t scanned = 0;
    while (auto* entry = ::readdir(opened)) {
        if (++scanned > 2048) break;
        const std::string name(entry->d_name);
        const auto path = "/sys/class/thermal/" + name;
        if (validZonePath(path))
            names.push_back(std::move(path));
    }
    ::closedir(opened);
    std::sort(names.begin(), names.end());
    names.erase(std::unique(names.begin(), names.end()), names.end());
    for (const auto& path : names) {
        if (results.size() >= maximumZones) break;
        auto sample = inspect(path);
        if (sample) results.push_back(std::move(*sample));
    }
    return results;
}

}
