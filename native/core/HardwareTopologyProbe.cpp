#include "core/HardwareTopologyProbe.hpp"
#include "core/SafeStringOps.hpp"

#include <algorithm>
#include <array>
#include <cerrno>
#include <cctype>
#include <cstdint>
#include <dirent.h>
#include <fcntl.h>
#include <iterator>
#include <limits>
#include <map>
#include <optional>
#include <sstream>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <sys/sysinfo.h>
#include <sys/utsname.h>
#include <unistd.h>
#include <utility>
#include <vector>

#include "core/FsUtil.hpp"

using gb::core::fsutil::exists;

#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

namespace gb::core {
namespace {

constexpr std::size_t kMaxNodeBytes = 64 * 1024;
constexpr std::size_t kMaxDirectoryEntries = 4096;
constexpr std::uint64_t kMaxCpuId = 65535;
constexpr std::size_t kMaxParsedCpus = 4096;

std::optional<std::string> readText(const std::string& path,
                                    std::size_t limit = kMaxNodeBytes) {
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) return std::nullopt;
    std::string value;
    std::array<char, 1024> bytes{};
    bool valid = true;
    for (;;) {
        const ssize_t count = ::read(fd, bytes.data(), bytes.size());
        if (count < 0 && errno == EINTR) continue;
        if (count < 0) { valid = false; break; }
        if (count == 0) break;
        if (static_cast<std::size_t>(count) > limit - value.size()) {
            valid = false;
            break;
        }
        value.append(bytes.data(), static_cast<std::size_t>(count));
    }
    ::close(fd);
    if (!valid) return std::nullopt;
    return std::string(SafeStringOps::trim(value));
}

std::uint64_t readUnsigned(const std::string& path) {
    const auto text = readText(path);
    std::uint64_t value{};
    return text && SafeStringOps::parseUnsigned(*text, value) ? value : 0;
}

std::string readLink(const std::string& path) {
    std::array<char, 1024> buffer{};
    const ssize_t count = ::readlink(path.c_str(), buffer.data(), buffer.size());
    if (count <= 0 || static_cast<std::size_t>(count) == buffer.size()) return {};
    return std::string(buffer.data(), static_cast<std::size_t>(count));
}

bool acceptableName(std::string_view name) {
    if (name.empty() || name == "." || name == ".." || name.size() > 255)
        return false;
    for (const unsigned char ch : name) {
        if (ch == '/' || ch == '\\' || ch < 32 || ch == 127) return false;
    }
    return true;
}

std::vector<std::string> listEntries(const char* directory,
                                     std::string_view prefix = {}) {
    std::vector<std::string> result;
    DIR* opened = ::opendir(directory);
    if (opened == nullptr) return result;
    while (const auto* entry = ::readdir(opened)) {
        const std::string_view name(entry->d_name);
        if (!acceptableName(name)) continue;
        if (!prefix.empty() && !name.starts_with(prefix)) continue;
        if (result.size() == kMaxDirectoryEntries) break;
        result.emplace_back(name);
    }
    ::closedir(opened);
    std::sort(result.begin(), result.end());
    return result;
}

std::optional<std::uint32_t> suffixIndex(std::string_view name,
                                         std::string_view prefix) {
    if (!name.starts_with(prefix)) return std::nullopt;
    const auto suffix = name.substr(prefix.size());
    std::uint64_t value{};
    if (suffix.empty() || !SafeStringOps::parseUnsigned(suffix, value) ||
        value > kMaxCpuId) return std::nullopt;
    return static_cast<std::uint32_t>(value);
}

std::optional<std::vector<std::uint32_t>> parseCpuList(std::string_view source) {
    std::string normalized(source);
    for (char& ch : normalized) {
        if (ch == ',' || ch == '\n' || ch == '\r' || ch == '\t') ch = ' ';
    }
    std::vector<std::uint32_t> result;
    for (const auto token : SafeStringOps::split(normalized, ' ')) {
        const auto dash = token.find('-');
        const auto first = dash == std::string_view::npos ? token : token.substr(0, dash);
        const auto last = dash == std::string_view::npos ? token : token.substr(dash + 1);
        std::uint64_t begin{};
        std::uint64_t end{};
        if (!SafeStringOps::parseUnsigned(first, begin) ||
            !SafeStringOps::parseUnsigned(last, end) ||
            begin > end || end > kMaxCpuId ||
            end - begin + 1 > kMaxParsedCpus - result.size())
            return std::nullopt;
        for (std::uint64_t id = begin; id <= end; ++id)
            result.push_back(static_cast<std::uint32_t>(id));
    }
    std::sort(result.begin(), result.end());
    result.erase(std::unique(result.begin(), result.end()), result.end());
    return result;
}

std::vector<std::uint32_t> readCpuList(const std::string& path) {
    const auto text = readText(path);
    if (!text) return {};
    auto result = parseCpuList(*text);
    return result ? std::move(*result) : std::vector<std::uint32_t>{};
}

void addUniqueCpu(std::vector<std::uint32_t>& cpus, std::uint32_t id) {
    if (cpus.size() < kMaxParsedCpus) cpus.push_back(id);
}

void normalizeCpus(std::vector<std::uint32_t>& cpus) {
    std::sort(cpus.begin(), cpus.end());
    cpus.erase(std::unique(cpus.begin(), cpus.end()), cpus.end());
}

std::vector<std::uint32_t> discoverPresentCpus() {
    constexpr std::string_view base{"/sys/devices/system/cpu"};
    auto result = readCpuList(std::string(base) + "/present");
    if (result.empty()) result = readCpuList(std::string(base) + "/possible");
    if (result.empty()) {
        for (const auto& name : listEntries(base.data(), "cpu")) {
            if (const auto id = suffixIndex(name, "cpu")) addUniqueCpu(result, *id);
        }
        normalizeCpus(result);
    }
    if (!result.empty()) return result;
    const long count = ::sysconf(_SC_NPROCESSORS_CONF);
    if (count > 0 && count <= static_cast<long>(kMaxParsedCpus)) {
        for (long id = 0; id < count; ++id)
            result.push_back(static_cast<std::uint32_t>(id));
    }
    return result;
}

std::vector<std::uint32_t> discoverOnlineCpus(
    const std::vector<std::uint32_t>& present) {
    const auto listed = readText("/sys/devices/system/cpu/online");
    if (listed) {
        const auto parsed = parseCpuList(*listed);
        if (parsed && !parsed->empty()) {
            std::vector<std::uint32_t> online;
            std::set_intersection(present.begin(), present.end(),
                                  parsed->begin(), parsed->end(),
                                  std::back_inserter(online));
            return online;
        }
    }
    std::vector<std::uint32_t> online;
    for (const auto id : present) {
        const std::string path = "/sys/devices/system/cpu/cpu" +
                                 std::to_string(id) + "/online";
        const auto status = readText(path);

        if (!status || *status == "1") online.push_back(id);
    }
    return online;
}

std::optional<std::uint64_t> meminfoMetric(std::string_view source,
                                           std::string_view key) {
    std::size_t begin = 0;
    while (begin < source.size()) {
        const auto lineEnd = source.find('\n', begin);
        auto line = source.substr(begin, lineEnd == std::string_view::npos
                                ? source.size() - begin : lineEnd - begin);
        if (line.starts_with(key) && line.size() > key.size() &&
            line[key.size()] == ':') {
            line = SafeStringOps::trim(line.substr(key.size() + 1));
            const auto end = line.find_first_of(" \t");
            std::uint64_t kib{};
            if (SafeStringOps::parseUnsigned(line.substr(0, end), kib))
                return kib;
            return std::nullopt;
        }
        if (lineEnd == std::string_view::npos) break;
        begin = lineEnd + 1;
    }
    return std::nullopt;
}

void discoverMemory(HardwareTopologySnapshot& snapshot) {
    const auto data = readText("/proc/meminfo");
    if (data) {
        if (const auto total = meminfoMetric(*data, "MemTotal"); total && *total) {
            snapshot.totalRamKb = *total;
            snapshot.ramKnown = true;
        }
        snapshot.availableRamKb = meminfoMetric(*data, "MemAvailable").value_or(0);
        snapshot.totalSwapKb = meminfoMetric(*data, "SwapTotal").value_or(0);
    }
    if (!snapshot.ramKnown) {
        struct sysinfo info {};
        if (::sysinfo(&info) == 0 && info.totalram > 0 && info.mem_unit != 0) {
            const std::uint64_t ram = static_cast<std::uint64_t>(info.totalram);
            const std::uint64_t unit = static_cast<std::uint64_t>(info.mem_unit);
            if (ram <= std::numeric_limits<std::uint64_t>::max() / unit) {
                snapshot.totalRamKb = ram * unit / 1024U;
                snapshot.ramKnown = snapshot.totalRamKb != 0;
            }
        }
    }

    if (snapshot.ramKnown) {
        constexpr std::uint64_t kibPerGiB = 1024ULL * 1024ULL;
        snapshot.memoryTier = snapshot.totalRamKb < 5 * kibPerGiB
            ? MemoryTier::Low
            : snapshot.totalRamKb < 10 * kibPerGiB
              ? MemoryTier::Medium : MemoryTier::High;
    }
}

void discoverCpuFrequencies(HardwareTopologySnapshot& snapshot) {
    constexpr const char* policyDir = "/sys/devices/system/cpu/cpufreq";
    std::map<std::uint32_t, std::uint64_t> perCoreMaximum;
    for (const auto& name : listEntries(policyDir, "policy")) {
        const auto policy = suffixIndex(name, "policy");
        if (!policy) continue;
        CpuClusterInfo cluster;
        cluster.policyIndex = *policy;
        const std::string base = SafeStringOps::joinPath(policyDir, name);
        cluster.minimumKhz = readUnsigned(base + "/cpuinfo_min_freq");
        cluster.maximumKhz = readUnsigned(base + "/cpuinfo_max_freq");
        if (!cluster.maximumKhz)
            cluster.maximumKhz = readUnsigned(base + "/scaling_max_freq");
        cluster.relatedCpus = readCpuList(base + "/related_cpus");
        if (cluster.relatedCpus.empty())
            cluster.relatedCpus = readCpuList(base + "/affected_cpus");
        if (cluster.relatedCpus.empty() &&
            std::binary_search(snapshot.presentCpus.begin(),
                               snapshot.presentCpus.end(), *policy))
            cluster.relatedCpus.push_back(*policy);
        for (const auto cpu : cluster.relatedCpus) {
            if (!std::binary_search(snapshot.presentCpus.begin(),
                                    snapshot.presentCpus.end(), cpu)) continue;
            auto& maximum = perCoreMaximum[cpu];
            maximum = std::max(maximum, cluster.maximumKhz);
        }
        snapshot.maximumCpuFrequencyKhz =
            std::max(snapshot.maximumCpuFrequencyKhz, cluster.maximumKhz);
        snapshot.cpuClusters.push_back(std::move(cluster));
    }

    snapshot.cpuCores.reserve(snapshot.presentCpus.size());
    for (const auto id : snapshot.presentCpus) {
        const bool online = std::binary_search(snapshot.onlineCpus.begin(),
                                               snapshot.onlineCpus.end(), id);
        std::uint64_t maximum = perCoreMaximum[id];
        if (!maximum) {
            const std::string base = "/sys/devices/system/cpu/cpu" +
                                     std::to_string(id) + "/cpufreq";
            maximum = readUnsigned(base + "/cpuinfo_max_freq");
            if (!maximum) maximum = readUnsigned(base + "/scaling_max_freq");
        }
        snapshot.cpuCores.push_back(CpuCoreInfo{id, online, maximum});
        snapshot.maximumCpuFrequencyKhz =
            std::max(snapshot.maximumCpuFrequencyKhz, maximum);
    }

    if (!snapshot.maximumCpuFrequencyKhz) return;
    const auto isolated = readCpuList("/sys/devices/system/cpu/isolated");
    const std::uint64_t minimumPerformanceKhz =
        snapshot.maximumCpuFrequencyKhz -
        snapshot.maximumCpuFrequencyKhz * 15 / 100;
    for (const auto& core : snapshot.cpuCores) {
        if (core.online && core.maximumKhz >= minimumPerformanceKhz &&
            !std::binary_search(isolated.begin(), isolated.end(), core.cpuId))
            snapshot.highPerformanceCpus.push_back(core.cpuId);
    }

}

bool indicatesGpu(std::string_view hint) {
    std::string lower;
    lower.reserve(hint.size());
    for (const unsigned char ch : hint)
        lower.push_back(static_cast<char>(std::tolower(ch)));
    constexpr std::array<std::string_view, 7> tags{
        "gpu", "kgsl", "mali", "adreno", "powervr", "vivante", "g3d"};
    return std::any_of(tags.begin(), tags.end(), [&](std::string_view tag) {
        return lower.find(tag) != std::string::npos;
    });
}

void discoverGraphics(HardwareTopologySnapshot& snapshot) {
    constexpr const char* devfreqDir = "/sys/class/devfreq";
    for (const auto& name : listEntries(devfreqDir)) {
        const std::string base = SafeStringOps::joinPath(devfreqDir, name);
        const std::string label = readText(base + "/name").value_or("");
        const std::string link = readLink(base);
        const std::string driver = readLink(base + "/device/driver");
        const std::string hint = name + " " + label + " " + link + " " + driver;
        if (!indicatesGpu(hint)) continue;
        GpuDeviceInfo info;
        info.sysfsPath = base;
        info.driverHint = label.empty() ? (driver.empty() ? name : driver) : label;
        info.currentFrequencyRaw = readUnsigned(base + "/cur_freq");
        info.minimumFrequencyRaw = readUnsigned(base + "/min_freq");
        info.maximumFrequencyRaw = readUnsigned(base + "/max_freq");
        snapshot.gpuDevices.push_back(std::move(info));
    }

    for (const auto& name : listEntries("/sys/class/kgsl")) {
        if (!indicatesGpu(name)) continue;
        const std::string base = "/sys/class/kgsl/" + name;
        GpuDeviceInfo info;
        info.sysfsPath = base;
        info.driverHint = name;
        info.currentFrequencyRaw = readUnsigned(base + "/gpuclk");
        info.maximumFrequencyRaw = readUnsigned(base + "/max_gpuclk");
        snapshot.gpuDevices.push_back(std::move(info));
    }
}

void discoverNetwork(HardwareTopologySnapshot& snapshot) {
    for (const auto& name : listEntries("/sys/class/net")) {
        const std::string base = "/sys/class/net/" + name;
        NetworkInterfaceInfo info;
        info.name = name;
        info.wireless = exists(base + "/wireless") || exists(base + "/phy80211");
        info.up = readText(base + "/operstate").value_or("") == "up";
        const auto index = readUnsigned(base + "/ifindex");
        if (index <= std::numeric_limits<std::uint32_t>::max())
            info.interfaceIndex = static_cast<std::uint32_t>(index);
        snapshot.networkInterfaces.push_back(std::move(info));
    }
}

bool isSwapActive(const std::string& swaps, std::string_view name) {
    std::istringstream stream(swaps);
    std::string line;
    while (std::getline(stream, line)) {
        std::istringstream entry(line);
        std::string source;
        if (!(entry >> source)) continue;
        if (source.size() > name.size() &&
            source.compare(source.size() - name.size(), name.size(), name) == 0 &&
            source[source.size() - name.size() - 1] == '/')
            return true;
    }
    return false;
}

void discoverZram(HardwareTopologySnapshot& snapshot) {
    const auto swaps = readText("/proc/swaps");
    for (const auto& name : snapshot.blockDevices) {
        if (!suffixIndex(name, "zram")) continue;
        ZramDeviceInfo info;
        info.name = name;
        info.diskSizeBytes = readUnsigned("/sys/block/" + name + "/disksize");
        info.swapActivityKnown = swaps.has_value();
        info.swapActive = swaps && isSwapActive(*swaps, name);
        snapshot.zramDevices.push_back(std::move(info));
    }
}

void discoverSecurityDevices(HardwareTopologySnapshot& snapshot) {
    for (const auto& name : listEntries("/dev")) {
        SecurityDeviceKind kind{};
        if (name == "kvm") kind = SecurityDeviceKind::Kvm;
        else if (name == "qseecom") kind = SecurityDeviceKind::Qseecom;
        else if (suffixIndex(name, "tee")) kind = SecurityDeviceKind::Tee;
        else continue;

        const std::string path = "/dev/" + name;
        struct stat info {};

        if (::lstat(path.c_str(), &info) != 0 || !S_ISCHR(info.st_mode))
            continue;
        SecurityDeviceInfo node;
        node.kind = kind;
        node.path = path;
        node.readable = ::access(path.c_str(), R_OK) == 0;
        node.writable = ::access(path.c_str(), W_OK) == 0;
        snapshot.securityDevices.push_back(std::move(node));
    }
}

void discoverThermal(HardwareTopologySnapshot& snapshot) {
    snapshot.thermalZones = listEntries("/sys/class/thermal", "thermal_zone");
    for (const auto& name : snapshot.thermalZones) {
        if (!suffixIndex(name, "thermal_zone")) continue;
        const std::string base = "/sys/class/thermal/" + name;
        ThermalSensorInfo sensor;
        sensor.zone = name;
        sensor.type = readText(base + "/type").value_or("");
        const auto raw = readText(base + "/temp");
        sensor.temperatureKnown = raw &&
            SafeStringOps::parseSigned(*raw, sensor.rawTemperature);
        snapshot.thermalSensors.push_back(std::move(sensor));
    }
}

std::uint32_t readAndroidApi() {
#ifdef __ANDROID__
    std::array<char, PROP_VALUE_MAX> buffer{};
    if (__system_property_get("ro.build.version.sdk", buffer.data()) > 0) {
        std::uint64_t value{};
        if (SafeStringOps::parseUnsigned(buffer.data(), value) &&
            value < 1000) return static_cast<std::uint32_t>(value);
    }
#endif
    return 0;
}

}

HardwareTopologySnapshot HardwareTopologyProbe::probe() const {
    HardwareTopologySnapshot snapshot;
    snapshot.androidApi = readAndroidApi();
    struct utsname system {};
    if (::uname(&system) == 0) {
        snapshot.kernelRelease = system.release;
        snapshot.machineArchitecture = system.machine;
    }

    snapshot.presentCpus = discoverPresentCpus();
    snapshot.onlineCpus = discoverOnlineCpus(snapshot.presentCpus);
    snapshot.cpuCount = static_cast<std::uint32_t>(snapshot.presentCpus.size());
    if (snapshot.cpuCount == 0) {
        const long count = ::sysconf(_SC_NPROCESSORS_CONF);
        if (count > 0 &&
            static_cast<std::uint64_t>(count) <=
                std::numeric_limits<std::uint32_t>::max())
            snapshot.cpuCount = static_cast<std::uint32_t>(count);
    }

    if (snapshot.cpuCount == 0) snapshot.cpuCount = 1;

    discoverCpuFrequencies(snapshot);
    discoverMemory(snapshot);
    discoverGraphics(snapshot);
    discoverNetwork(snapshot);
    snapshot.powerSupplies = listEntries("/sys/class/power_supply");
    snapshot.blockDevices = listEntries("/sys/block");
    discoverZram(snapshot);
    discoverThermal(snapshot);
    discoverSecurityDevices(snapshot);

    const bool versionTwo = exists("/sys/fs/cgroup/cgroup.controllers");
    const bool versionOne = exists("/dev/stune") || exists("/dev/cpuset") ||
                            exists("/sys/fs/cgroup/freezer");
    snapshot.cgroups = versionOne && versionTwo ? CgroupLayout::Hybrid :
                       versionTwo ? CgroupLayout::VersionTwo :
                       versionOne ? CgroupLayout::VersionOne :
                       CgroupLayout::Unknown;
    return snapshot;
}

}
