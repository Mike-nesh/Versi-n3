#include "subsystems/05_vmem_daemon/drivers/ZramSysFsDriver.hpp"
#include "subsystems/05_vmem_daemon/domain/ZramSwapPolicy.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <sys/swap.h>
#include <unistd.h>
#include <cstdint>
#include <sstream>
#include <string>
#include <utility>

namespace gamebooster::native {
namespace {

bool activeSwap(const std::string& procSwaps, std::string_view device) {
    const auto target = "/dev/block/" + std::string(device);
    const auto alias = "/dev/" + std::string(device);
    std::istringstream lines(procSwaps);
    std::string line;
    while (std::getline(lines, line)) {
        std::istringstream fields(line);
        std::string path;
        if (!(fields >> path)) continue;
        if (path == target || path == alias) return true;
        if (path.size() >= device.size() + 1 &&
            path.substr(path.size() - device.size()) == device &&
            path[path.size() - device.size() - 1] == '/') return true;
    }
    return false;
}

std::vector<std::string> algorithms(
    std::string_view line, std::string& active) {
    std::string copy(line);
    std::replace(copy.begin(), copy.end(), '\t', ' ');
    std::vector<std::string> available;
    for (auto token : gb::core::SafeStringOps::split(copy, ' ')) {
        bool selected = token.size() > 2 &&
                        token.front() == '[' && token.back() == ']';
        if (selected) token = token.substr(1, token.size() - 2);
        if (!ZramSwapPolicy::validAlgorithm(token)) continue;
        if (std::find(available.begin(), available.end(), token) == available.end())
            available.emplace_back(token);
        if (selected) active = std::string(token);
    }
    return available;
}

}

ZramSysFsDriver::ZramSysFsDriver(
    gb::core::NodeSafetyValidator& validator) noexcept
    : validator_(validator) {}

bool ZramSysFsDriver::validDevicePath(
    std::string_view path) noexcept {
    constexpr std::string_view prefix{"/sys/block/zram"};
    if (!path.starts_with(prefix)) return false;
    const auto suffix = path.substr(prefix.size());
    if (suffix.empty() || suffix.size() > 2) return false;
    std::uint64_t index{};
    return gb::core::SafeStringOps::parseUnsigned(suffix, index) && index <= 31;
}

bool ZramSysFsDriver::readBytes(
    std::string_view path, std::uint64_t& value) const {
    std::string text;
    return validator_.readNodeString(path, text) &&
           gb::core::SafeStringOps::parseUnsigned(text, value);
}

std::optional<std::uint64_t> ZramSysFsDriver::readDisksizeBytes(
    std::string_view devicePath) const {
    if (!validDevicePath(devicePath)) return std::nullopt;
    std::uint64_t bytes{};
    if (!readBytes(std::string(devicePath) + "/disksize", bytes))
        return std::nullopt;
    return bytes;
}

std::optional<ZramDeviceReading> ZramSysFsDriver::inspectDevice(
    std::string_view devicePath) const {
    const auto bytes = readDisksizeBytes(devicePath);
    if (!bytes) return std::nullopt;
    ZramDeviceReading result;
    result.devicePath = std::string(devicePath);
    result.disksizeBytes = *bytes;
    std::string stats;
    if (validator_.readNodeString(
            result.devicePath + "/mm_stat", stats)) {
        std::istringstream fields(stats);
        result.memoryStatsAvailable = static_cast<bool>(
            fields >> result.originalBytes >>
            result.compressedBytes >> result.usedMemoryBytes);
    }
    std::string algorithmsText;
    if (validator_.readNodeString(
            result.devicePath + "/comp_algorithm", algorithmsText)) {
        result.availableAlgorithms = algorithms(
            algorithmsText, result.currentAlgorithm);
    }
    std::string swaps;
    if (validator_.readNodeString("/proc/swaps", swaps)) {
        result.swapActivityKnown = true;
        const auto separator = result.devicePath.find_last_of('/');
        result.swapActive = activeSwap(
            swaps, result.devicePath.substr(separator + 1));
    }
    return result;
}

namespace {

bool writeSys(const std::string& path, const std::string& value) {
    const int fd = ::open(path.c_str(), O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    const bool ok = ::write(fd, value.data(), value.size()) == static_cast<ssize_t>(value.size());
    return ::close(fd) == 0 && ok;
}

bool makeSwap(const std::string& node, std::uint64_t bytes) {
    const auto page = static_cast<std::size_t>(::sysconf(_SC_PAGESIZE));
    std::vector<char> header(page, 0);
    const std::uint32_t info[2] = {1, static_cast<std::uint32_t>(bytes / page - 1)};
    std::memcpy(header.data() + 1024, info, sizeof(info));
    std::memcpy(header.data() + page - 10, "SWAPSPACE2", 10);
    const int fd = ::open(node.c_str(), O_WRONLY | O_CLOEXEC);
    if (fd < 0) return false;
    const bool ok = ::write(fd, header.data(), page) == static_cast<ssize_t>(page) && ::fsync(fd) == 0;
    return ::close(fd) == 0 && ok;
}

std::uint64_t availableBytes() {
    std::ifstream meminfo("/proc/meminfo");
    std::string key, unit;
    std::uint64_t value{};
    while (meminfo >> key >> value >> unit)
        if (key == "MemAvailable:") return value * 1024;
    return 0;
}

// swapoff -> reset -> algoritmo -> tamaño -> mkswap -> swapon, con vuelta atrás.
bool reconfigure(const ZramDeviceReading& old, std::uint64_t size, const std::string& algorithm) {
    constexpr std::uint64_t kMib = 1024ULL * 1024;
    if (::geteuid() != 0 || !old.swapActivityKnown || size < 256 * kMib ||
        size > 16384 * kMib || size % 4096 != 0) return false;
    if (size == old.disksizeBytes && algorithm == old.currentAlgorithm) return true;
    const std::string name = old.devicePath.substr(old.devicePath.find_last_of('/') + 1);
    std::string node = "/dev/block/" + name;
    if (::access(node.c_str(), F_OK) != 0) node = "/dev/" + name;
    std::ifstream swaps("/proc/swaps");
    std::string line;
    std::uint64_t used{};
    int priority = -1;
    while (std::getline(swaps, line)) {
        std::istringstream fields(line);
        std::string path, type;
        std::uint64_t total{}, taken{};
        int level{};
        if (fields >> path >> type >> total >> taken >> level && path.ends_with("/" + name)) {
            used = taken * 1024;
            priority = level;
        }
    }
    // Las páginas en swap vuelven a RAM: sin margen no se toca.
    if (old.swapActive && used + 256 * kMib > availableBytes()) return false;
    if (old.swapActive && ::swapoff(node.c_str()) != 0) return false;
    const auto apply = [&](std::uint64_t bytes, const std::string& codec) {
        if (!writeSys(old.devicePath + "/reset", "1") ||
            !writeSys(old.devicePath + "/comp_algorithm", codec) ||
            !writeSys(old.devicePath + "/disksize", std::to_string(bytes)) ||
            !makeSwap(node, bytes)) return false;
        const int flags = priority >= 0 ? (SWAP_FLAG_PREFER | priority) : 0;
        return !old.swapActive || ::swapon(node.c_str(), flags) == 0;
    };
    if (apply(size, algorithm)) return true;
    if (old.disksizeBytes != 0) static_cast<void>(apply(old.disksizeBytes, old.currentAlgorithm));
    return false;
}

}

bool ZramSysFsDriver::setDisksizeBytes(
    std::string_view devicePath,
    std::uint64_t sizeBytes) const {
    const auto reading = inspectDevice(devicePath);
    return reading && reconfigure(*reading, sizeBytes, reading->currentAlgorithm);
}

bool ZramSysFsDriver::selectCompressionAlgorithm(
    std::string_view devicePath,
    std::string_view algorithm) const {
    const auto reading = inspectDevice(devicePath);
    if (!reading || std::find(reading->availableAlgorithms.begin(),
            reading->availableAlgorithms.end(), algorithm) ==
            reading->availableAlgorithms.end()) return false;
    return reconfigure(*reading, reading->disksizeBytes, std::string(algorithm));
}

}
