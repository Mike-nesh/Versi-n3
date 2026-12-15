#include "subsystems/09_net_daemon/domain/QosPacketRules.hpp"
#include "subsystems/09_net_daemon/drivers/EbpfTcLoader.hpp"
#include "subsystems/09_net_daemon/NetworkSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"
#include <unistd.h>

#include <cstdint>
#include <cstdlib>
#include <initializer_list>
#include <limits>
#include <memory>
#include <net/if.h>
#include <optional>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <utility>

#include "core/FsUtil.hpp"

using gb::core::fsutil::exists;

namespace gb::subsystems {
namespace {

bool validInterface(std::string_view name) noexcept {
    if (name.empty() || name.size() >= IFNAMSIZ ||
        name == "." || name == "..") return false;
    for (const unsigned char ch : name) {
        if (!((ch >= 'a' && ch <= 'z') ||
              (ch >= 'A' && ch <= 'Z') ||
              (ch >= '0' && ch <= '9') ||
              ch == '_' || ch == '-' || ch == '.' || ch == ':'))
            return false;
    }
    return true;
}

std::optional<std::uint64_t> readUnsigned(
    core::NodeSafetyValidator& validator, const std::string& path) {
    std::string raw;
    std::uint64_t parsed{};
    if (!validator.readNodeString(path, raw) ||
        !core::SafeStringOps::parseUnsigned(raw, parsed))
        return std::nullopt;
    return parsed;
}

std::optional<NetworkObservation> inspectInterfaces(
    core::NodeSafetyValidator& validator) {

    std::unique_ptr<struct if_nameindex, decltype(&::if_freenameindex)> list(
        ::if_nameindex(), &::if_freenameindex);
    if (!list) return std::nullopt;

    NetworkObservation result;
    constexpr std::uint32_t kInterfaceBudget = 256;

    for (const struct if_nameindex* item = list.get();
         item->if_index != 0 && item->if_name != nullptr; ++item) {
        if (result.discoveredInterfaces >= kInterfaceBudget) break;
        const std::string_view name(item->if_name);
        if (!validInterface(name)) continue;
        ++result.discoveredInterfaces;
        const std::string base = "/sys/class/net/" + std::string(name) + "/";

        std::string operational;
        if (validator.readNodeString(base + "operstate", operational) &&
            (operational == "up" || operational == "down" ||
             operational == "dormant" || operational == "lowerlayerdown" ||
             operational == "notpresent" || operational == "testing")) {
            ++result.knownLinkStates;
            if (operational == "up") ++result.upInterfaces;
        }

        if (exists(base + "wireless") || exists(base + "phy80211"))
            ++result.wirelessInterfaces;

        const auto received = readUnsigned(
            validator, base + "statistics/rx_bytes");
        const auto transmitted = readUnsigned(
            validator, base + "statistics/tx_bytes");
        if (received && transmitted) ++result.readableCounterPairs;
    }

    if (result.discoveredInterfaces == 0) return std::nullopt;
    return result;
}

constexpr const char* kQosJournal =
    "/data/local/tmp/gamebooster/qos-session.journal";

using Transport = gamebooster::native::NetworkTransport;

Transport transportFromName(std::string_view name) noexcept {
    if (name == "wifi") return Transport::WiFi;
    if (name == "cellular") return Transport::Cellular;
    if (name == "ethernet") return Transport::Ethernet;
    return Transport::Unknown;
}

const char* transportName(Transport transport) noexcept {
    switch (transport) {
        case Transport::WiFi: return "wifi";
        case Transport::Cellular: return "cellular";
        case Transport::Ethernet: return "ethernet";
        case Transport::Unknown: break;
    }
    return "unknown";
}

bool startsWithAny(std::string_view name,
                   std::initializer_list<std::string_view> prefixes) noexcept {
    for (const auto prefix : prefixes)
        if (name.starts_with(prefix)) return true;
    return false;
}

Transport detectTransport(core::NodeSafetyValidator& validator) {
    std::unique_ptr<struct if_nameindex, decltype(&::if_freenameindex)> list(
        ::if_nameindex(), &::if_freenameindex);
    if (!list) return Transport::Unknown;
    bool wifi = false;
    bool cellular = false;
    bool ethernet = false;
    for (const struct if_nameindex* item = list.get();
         item->if_index != 0 && item->if_name != nullptr; ++item) {
        const std::string_view name(item->if_name);
        if (!validInterface(name) || name == "lo") continue;
        const std::string base = "/sys/class/net/" + std::string(name) + "/";
        std::string flagsText;
        if (!validator.readNodeString(base + "flags", flagsText)) continue;
        const auto flags = std::strtoull(flagsText.c_str(), nullptr, 16);
        std::string state;
        if ((flags & IFF_UP) == 0 ||
            !validator.readNodeString(base + "operstate", state) ||
            (state != "up" && state != "unknown")) continue;
        if (exists(base + "wireless") || exists(base + "phy80211")) {
            if (state == "up") wifi = true;
        } else if (startsWithAny(name, {"rmnet", "ccmni", "wwan", "v4-rmnet"})) {
            cellular = true;
        } else if (startsWithAny(name, {"eth", "usb", "rndis", "enp"})) {
            ethernet = true;
        }
    }
    if (ethernet) return Transport::Ethernet;
    if (wifi) return Transport::WiFi;
    if (cellular) return Transport::Cellular;
    return Transport::Unknown;
}

struct QosOutcome {
    bool applied{};
    std::uint8_t dscp{};
    const char* reason{"none"};
};

QosOutcome applyClassifiedQos(gamebooster::native::IptablesDriver& driver,
                              std::uint32_t uid, Transport transport,
                              bool metered, bool thermalConstrained) {
    static_cast<void>(driver.disableQos());
    const std::uint32_t approved[] = {uid};
    const gamebooster::native::QosPacketRules rules;
    const auto advice = rules.classifyUid(
        uid, transport, metered, thermalConstrained, approved);
    if (!advice) return {false, 0, "unclassified"};
    if (advice->dscp == 0) return {false, 0, "thermal"};
    if (!driver.prepareQosSession(uid, advice->dscp, {uid}, kQosJournal))
        return {false, advice->dscp, "prepare_failed"};
    if (!driver.enableQos()) return {false, advice->dscp, "enable_failed"};
    return {true, advice->dscp, "ok"};
}

std::string describeQos(const QosOutcome& outcome, Transport transport) {
    return std::string("qos_applied=") + (outcome.applied ? "1" : "0") +
           ";dscp=" + std::to_string(outcome.dscp) +
           ";transport=" + transportName(transport) +
           ";reason=" + outcome.reason;
}

}

NetworkSubsystem::NetworkSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId NetworkSubsystem::id() const noexcept {
    return core::SubsystemId::Network;
}

std::string_view NetworkSubsystem::name() const noexcept {
    return "read_only_network";
}

bool NetworkSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;
    validator_ = &validator;
    qosDriver_ = std::make_unique<gamebooster::native::IptablesDriver>();
    if (::geteuid() == 0) {
        static_cast<void>(qosDriver_->recoverPending(kQosJournal));
    }
    if (!sampler_) sampler_ = [&validator] {
        return inspectInterfaces(validator);
    };
    return initializeSampledLocked();
}

void NetworkSubsystem::stop() noexcept {
    std::lock_guard guard(mutex_);
    if (qosDriver_) static_cast<void>(qosDriver_->disableQos());
    static_cast<void>(restoreAppliedLocked());
    state_ = core::SubsystemState::Stopped;
}

void NetworkSubsystem::onSessionUpdated(
    const core::SessionTargetContext& session) {
    std::lock_guard guard(mutex_);
    sessionUid_ = 0;
    if (session.active && session.targetPid > 1) {
        struct stat info {};
        const auto path = "/proc/" + std::to_string(session.targetPid);
        if (::stat(path.c_str(), &info) == 0 &&
            gamebooster::native::QosPacketRules::validApplicationUid(
                static_cast<std::uint32_t>(info.st_uid)))
            sessionUid_ = static_cast<std::uint32_t>(info.st_uid);
    }
    if (!initialized_ || !qosDriver_) return;
    if (!session.active) {
        static_cast<void>(qosDriver_->disableQos());
        return;
    }
    if (sessionUid_ != 0 && ::geteuid() == 0 && validator_) {
        static_cast<void>(applyClassifiedQos(
            *qosDriver_, sessionUid_, detectTransport(*validator_),
            false, false));
    }
}

bool NetworkSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_ || !validator_) return false;
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::PublishVpnMetrics)) {
        using core::SafeStringOps;
        const auto pairs = SafeStringOps::parseKeyValues(payload);
        const auto parseMetric = [&pairs](std::string_view key, std::uint64_t& value) {
            return SafeStringOps::parseUnsigned(SafeStringOps::valueOf(pairs, key), value);
        };
        VpnMetricsSnapshot next;
        if (!parseMetric("packets", next.packets) ||
            !parseMetric("bytes", next.bytes) ||
            !parseMetric("dropped", next.dropped) ||
            !parseMetric("refused", next.refused) ||
            !parseMetric("upload_bytes", next.uploadBytes) ||
            !parseMetric("download_bytes", next.downloadBytes) ||
            !parseMetric("active_tcp", next.activeTcp) ||
            !parseMetric("active_udp", next.activeUdp) ||
            !parseMetric("dns_hits", next.dnsHits) ||
            !parseMetric("dns_blocked", next.dnsBlocked) ||
            !parseMetric("ipv4", next.ipv4Packets) ||
            !parseMetric("ipv6", next.ipv6Packets)) {
            return false;
        }
        vpnMetrics_ = next;
        return replyText(reply, "vpn_metrics=stored");
    }
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        if (qosDriver_) static_cast<void>(qosDriver_->disableQos());
        return replyRestoredLocked(reply);
    }
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query) || opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Control)) {
        using core::SafeStringOps;
        const auto pairs = SafeStringOps::parseKeyValues(payload);
        const auto interface = SafeStringOps::valueOf(pairs, "interface");
        const gamebooster::native::EbpfTcLoader loader;
        if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Control)) {
            if (::geteuid() != 0) return false;
            if (const auto qos = SafeStringOps::valueOf(pairs, "qos"); !qos.empty()) {
                if (!qosDriver_) return false;
                if (qos == "off")
                    return replyText(reply, qosDriver_->disableQos()
                        ? "qos_applied=0;reason=off" : "qos_off_failed=1");
                if (qos != "apply") return false;
                std::uint64_t uid{};
                if (!SafeStringOps::parseUnsigned(
                        SafeStringOps::valueOf(pairs, "uid"), uid) ||
                    uid > 999999999ULL) return false;
                if (sessionUid_ == 0 || uid != sessionUid_)
                    return replyText(reply, "qos_applied=0;reason=uid_not_in_session");
                auto transport = transportFromName(
                    SafeStringOps::valueOf(pairs, "transport"));
                if (transport == Transport::Unknown)
                    transport = detectTransport(*validator_);
                const auto outcome = applyClassifiedQos(
                    *qosDriver_, sessionUid_, transport,
                    SafeStringOps::valueOf(pairs, "metered") == "1",
                    SafeStringOps::valueOf(pairs, "thermal") == "1");
                return replyText(reply, describeQos(outcome, transport));
            }
            if (interface.empty()) return false;
            if (SafeStringOps::valueOf(pairs, "detach") == "1")
                return replyText(reply, loader.detach(interface)
                    ? "detached=1" : "detached=0");
            const auto object = SafeStringOps::valueOf(pairs, "object");
            if (object.empty()) return false;
            return replyText(reply, loader.attach(interface, object)
                ? "attached=1" : "attached=0");
        }
        std::uint64_t uid{};
        std::uint64_t protocol{};
        std::uint64_t port{};
        if (!SafeStringOps::parseUnsigned(SafeStringOps::valueOf(pairs, "uid"), uid) ||
            !SafeStringOps::parseUnsigned(
                SafeStringOps::valueOf(pairs, "protocol"), protocol) ||
            !SafeStringOps::parseUnsigned(SafeStringOps::valueOf(pairs, "port"), port) ||
            uid > 999999999ULL || protocol > 255 || port > 65535) return false;
        const auto name = SafeStringOps::valueOf(pairs, "transport");
        gamebooster::native::QosTrafficContext traffic;
        traffic.uid = static_cast<std::uint32_t>(uid);
        traffic.protocol = static_cast<std::uint8_t>(protocol);
        traffic.remotePort = static_cast<std::uint16_t>(port);
        traffic.transport = transportFromName(name);
        traffic.metered = SafeStringOps::valueOf(pairs, "metered") == "1";
        traffic.thermalConstrained = SafeStringOps::valueOf(pairs, "thermal") == "1";
        const std::uint32_t approved[] = {sessionUid_};
        const gamebooster::native::QosPacketRules rules;
        const auto advice = rules.classify(traffic, approved);
        return replyText(reply, advice
            ? "dscp=" + std::to_string(advice->dscp) + ";latency_sensitive=" +
                (advice->latencySensitive ? "1" : "0")
            : std::string("classification=none"));
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning) ||
        ::geteuid() != 0) {
        return false;
    }
    std::size_t applied = 0;
    const auto pairs = core::SafeStringOps::parseKeyValues(payload);
    for (const auto& [key, value] : pairs) {
        if (key == "qos_uid" && qosDriver_) {
            std::uint64_t uid{};
            if (core::SafeStringOps::parseUnsigned(value, uid) && uid >= 10000 &&
                uid <= 999999999ULL) {
                auto transport = transportFromName(
                    core::SafeStringOps::valueOf(pairs, "qos_transport"));
                if (transport == Transport::Unknown)
                    transport = detectTransport(*validator_);
                const auto outcome = applyClassifiedQos(
                    *qosDriver_, static_cast<std::uint32_t>(uid), transport,
                    core::SafeStringOps::valueOf(pairs, "qos_metered") == "1",
                    core::SafeStringOps::valueOf(pairs, "qos_thermal") == "1");
                if (outcome.applied || std::string_view(outcome.reason) == "thermal")
                    ++applied;
            }
        } else if (key == "qos_disable" && value == "1" && qosDriver_) {
            if (qosDriver_->disableQos()) ++applied;
        } else if (key == "tcp_congestion") {
            if (validator_->writeBacked(
                    appliedNodes_, "/proc/sys/net/ipv4/tcp_congestion_control", value)) {
                ++applied;
            }
        } else if (key == "tcp_low_latency" || key == "tcp_fastopen" ||
                   key == "tcp_timestamps" || key == "tcp_sack" ||
                   key == "tcp_dsack" || key == "tcp_notsent_lowat") {
            const std::string path = "/proc/sys/net/ipv4/" + std::string(key);
            if (validator_->writeBacked(appliedNodes_, path, value)) ++applied;
        }
    }
    if (applied == 0) return false;
    const std::string text = "applied=" + std::to_string(applied);
    reply.assign(text.begin(), text.end());
    return true;
}

bool NetworkSubsystem::acceptable(const NetworkObservation& r) const {
    return r.discoveredInterfaces != 0 &&
           r.knownLinkStates <= r.discoveredInterfaces &&
           r.upInterfaces <= r.knownLinkStates &&
           r.wirelessInterfaces <= r.discoveredInterfaces &&
           r.readableCounterPairs <= r.discoveredInterfaces;
}

core::SubsystemDiagnostics NetworkSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kMinimumSampleInterval);
    auto result = sampledHeaderLocked();
    result.writePermission = ::geteuid() == 0 && validator_ != nullptr &&
        (validator_->canWrite("/proc/sys/net/ipv4/tcp_fastopen") ||
         validator_->canWrite("/proc/sys/net/ipv4/tcp_congestion_control"));
    result.summary = result.writePermission ? "active; " : "read-only; ";
    if (observation_) {
        result.summary += "interfaces=" +
            std::to_string(observation_->discoveredInterfaces);
        result.summary += "; link_states_known=" +
            std::to_string(observation_->knownLinkStates);
        result.summary += "; up=" +
            std::to_string(observation_->upInterfaces);
        result.summary += "; wireless_evidenced=" +
            std::to_string(observation_->wirelessInterfaces);
        result.summary += "; counter_pairs_readable=" +
            std::to_string(observation_->readableCounterPairs);
    } else {
        result.summary += "live=unavailable";
    }
    result.summary += ";vpn_packets=" + std::to_string(vpnMetrics_.packets);
    result.summary += ";vpn_bytes=" + std::to_string(vpnMetrics_.bytes);
    result.summary += ";vpn_dropped=" + std::to_string(vpnMetrics_.dropped);
    result.summary += ";vpn_refused=" + std::to_string(vpnMetrics_.refused);
    result.summary += ";vpn_upload_bytes=" + std::to_string(vpnMetrics_.uploadBytes);
    result.summary += ";vpn_download_bytes=" + std::to_string(vpnMetrics_.downloadBytes);
    result.summary += ";vpn_active_tcp=" + std::to_string(vpnMetrics_.activeTcp);
    result.summary += ";vpn_active_udp=" + std::to_string(vpnMetrics_.activeUdp);
    result.summary += ";vpn_dns_hits=" + std::to_string(vpnMetrics_.dnsHits);
    result.summary += ";vpn_dns_blocked=" + std::to_string(vpnMetrics_.dnsBlocked);
    result.summary += ";vpn_ipv4=" + std::to_string(vpnMetrics_.ipv4Packets);
    result.summary += ";vpn_ipv6=" + std::to_string(vpnMetrics_.ipv6Packets);
    return result;
}

}
