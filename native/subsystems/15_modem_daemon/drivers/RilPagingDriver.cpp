#include "subsystems/15_modem_daemon/drivers/RilPagingDriver.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cctype>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <dirent.h>
#include <fcntl.h>
#include <net/if.h>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

namespace gamebooster::native {
namespace {

std::optional<std::string> readSmallFile(std::string_view path) {
    if (!path.starts_with("/sys/class/net/") ||
        path.size() > 180 ||
        path.find("..") != std::string_view::npos ||
        path.find("//") != std::string_view::npos)
        return std::nullopt;

    const int descriptor = ::open(
        std::string(path).c_str(),
        O_RDONLY | O_NONBLOCK | O_NOFOLLOW | O_CLOEXEC);
    if (descriptor < 0) return std::nullopt;
    struct stat info {};
    if (::fstat(descriptor, &info) != 0 ||
        !S_ISREG(info.st_mode)) {
        ::close(descriptor);
        return std::nullopt;
    }

    std::array<char, 128> bytes{};
    ssize_t count = -1;
    do {
        count = ::read(descriptor, bytes.data(), bytes.size());
    } while (count < 0 && errno == EINTR);
    ::close(descriptor);
    if (count <= 0 || count >= static_cast<ssize_t>(bytes.size()))
        return std::nullopt;
    return std::string(gb::core::SafeStringOps::trim(
        std::string_view(bytes.data(), static_cast<std::size_t>(count))));
}

std::string lowercase(std::string_view text) {
    std::string copy(text);
    std::transform(copy.begin(), copy.end(), copy.begin(),
        [](unsigned char symbol) {
            return static_cast<char>(std::tolower(symbol));
        });
    return copy;
}

bool hasToken(std::string_view text, std::string_view token) {
    std::size_t offset = 0;
    while (offset <= text.size()) {
        const auto end = text.find_first_of(",/| ", offset);
        const auto part = text.substr(offset,
            end == std::string_view::npos
                ? text.size() - offset : end - offset);
        if (part == token) return true;
        if (end == std::string_view::npos) break;
        offset = end + 1;
    }
    return false;
}

}

std::optional<std::string> RilPagingDriver::readProperty(
    std::string_view name) {
#ifdef __ANDROID__
    if (name != "gsm.network.type" &&
        name != "gsm.sim.state" &&
        name != "gsm.operator.isroaming" &&
        name != "ro.build.version.sdk") return std::nullopt;
    std::array<char, PROP_VALUE_MAX> value{};
    if (__system_property_get(std::string(name).c_str(),
                              value.data()) <= 0)
        return std::nullopt;
    return std::string(value.data());
#else
    static_cast<void>(name);
    return std::nullopt;
#endif
}

bool RilPagingDriver::validMobileInterface(
    std::string_view name) noexcept {
    if (name.empty() || name.size() >= IFNAMSIZ)
        return false;
    const bool knownFamily =
        name.starts_with("rmnet") ||
        name.starts_with("ccmni") ||
        name.starts_with("pdp") ||
        name.starts_with("wwan") ||
        name.starts_with("v4-rmnet");
    if (!knownFamily) return false;
    return std::all_of(name.begin(), name.end(),
        [](unsigned char symbol) {
            return (symbol >= 'a' && symbol <= 'z') ||
                   (symbol >= 'A' && symbol <= 'Z') ||
                   (symbol >= '0' && symbol <= '9') ||
                   symbol == '_' || symbol == '-';
        });
}

std::optional<std::uint64_t> RilPagingDriver::readSysfsUnsigned(
    std::string_view path) {
    const auto text = readSmallFile(path);
    std::uint64_t number{};
    if (!text ||
        !gb::core::SafeStringOps::parseUnsigned(*text, number))
        return std::nullopt;
    return number;
}

CellularAccessTechnology RilPagingDriver::classifyTechnology(
    std::string_view networkType) {
    const std::string value = lowercase(networkType);
    if (hasToken(value, "nr") ||
        hasToken(value, "nr_sa") ||
        hasToken(value, "nr_nsa") ||
        hasToken(value, "5g"))
        return CellularAccessTechnology::FifthGeneration;
    if (hasToken(value, "lte") ||
        hasToken(value, "lte_ca") ||
        hasToken(value, "4g"))
        return CellularAccessTechnology::FourthGeneration;
    if (hasToken(value, "umts") ||
        hasToken(value, "hsdpa") ||
        hasToken(value, "hspa") ||
        hasToken(value, "hspap") ||
        hasToken(value, "evdo") ||
        hasToken(value, "td-scdma"))
        return CellularAccessTechnology::ThirdGeneration;
    if (hasToken(value, "edge") ||
        hasToken(value, "gprs") ||
        hasToken(value, "gsm") ||
        hasToken(value, "cdma") ||
        hasToken(value, "1xrtt"))
        return CellularAccessTechnology::SecondGeneration;
    return CellularAccessTechnology::Unknown;
}

std::vector<CellularInterfaceSnapshot>
RilPagingDriver::discoverMobileInterfaces(
    std::size_t maximumInterfaces) const {
    std::vector<CellularInterfaceSnapshot> results;
    maximumInterfaces = std::min<std::size_t>(maximumInterfaces, 16);
    if (maximumInterfaces == 0) return results;

    DIR* directory = ::opendir("/sys/class/net");
    if (directory == nullptr) return results;

    std::size_t scanned = 0;
    while (auto* entry = ::readdir(directory)) {
        if (++scanned > 256 || results.size() >= maximumInterfaces)
            break;
        const std::string_view name(entry->d_name);
        if (!validMobileInterface(name)) continue;
        const auto index = ::if_nametoindex(
            std::string(name).c_str());
        if (index == 0) continue;

        CellularInterfaceSnapshot snapshot;
        snapshot.interfaceName = std::string(name);
        snapshot.interfaceIndex = index;
        const std::string prefix =
            "/sys/class/net/" + snapshot.interfaceName + "/";

        const auto mtu = readSysfsUnsigned(prefix + "mtu");
        if (mtu && *mtu >= 68 && *mtu <= 65535)
            snapshot.mtu = static_cast<std::uint32_t>(*mtu);

        const auto status = readSmallFile(prefix + "operstate");
        snapshot.operational =
            status && (*status == "up" || *status == "unknown");

        snapshot.receivedBytes = readSysfsUnsigned(
            prefix + "statistics/rx_bytes");
        snapshot.transmittedBytes = readSysfsUnsigned(
            prefix + "statistics/tx_bytes");
        results.push_back(std::move(snapshot));
    }

    ::closedir(directory);
    std::sort(results.begin(), results.end(),
        [](const auto& lhs, const auto& rhs) {
            return lhs.interfaceName < rhs.interfaceName;
        });
    return results;
}

RadioStatusSnapshot RilPagingDriver::inspectRadio() const {
    RadioStatusSnapshot result;
    const auto sdk = readProperty("ro.build.version.sdk");
    std::uint64_t androidApi{};
    if (sdk &&
        gb::core::SafeStringOps::parseUnsigned(
            *sdk, androidApi) && androidApi <= 1000)
        result.androidApi = static_cast<std::uint32_t>(androidApi);

    const auto networkType = readProperty("gsm.network.type");
    if (networkType) {
        result.radioPropertiesAvailable = true;
        result.reportedNetworkType =
            networkType->substr(0, 64);
        result.accessTechnology = classifyTechnology(
            result.reportedNetworkType);
    }

    const auto simState = readProperty("gsm.sim.state");
    if (simState) {
        const std::string value = lowercase(*simState);
        if (value == "ready")
            result.simReady = true;
        else if (value == "absent" ||
                 value == "not_ready" ||
                 value == "pin_required" ||
                 value == "puk_required")
            result.simReady = false;
    }

    const auto roaming = readProperty("gsm.operator.isroaming");
    if (roaming) {
        const std::string value = lowercase(*roaming);
        if (value == "true")
            result.roaming = true;
        else if (value == "false")
            result.roaming = false;
    }

    result.interfaces = discoverMobileInterfaces();
    result.vendorPagingControlAvailable = false;
    return result;
}

RadioLatencyRecommendation RilPagingDriver::recommend(
    const RadioStatusSnapshot& snapshot) const noexcept {
    RadioLatencyRecommendation result;
    result.cellularLinkDetected = std::any_of(
        snapshot.interfaces.begin(), snapshot.interfaces.end(),
        [](const CellularInterfaceSnapshot& network) {
            return network.operational;
        });
    result.preferStableWifi =
        !result.cellularLinkDetected ||
        snapshot.roaming.value_or(false) ||
        snapshot.accessTechnology ==
            CellularAccessTechnology::SecondGeneration ||
        snapshot.accessTechnology ==
            CellularAccessTechnology::ThirdGeneration;

    result.cellularDataMayBeMetered = true;
    result.modemSettingsChangeRequired = false;
    return result;
}

}
