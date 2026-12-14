#include "subsystems/01_cpu_daemon/CpuSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <dirent.h>
#include <limits>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <unistd.h>
#include <utility>

namespace gb::subsystems {
namespace {

std::optional<std::uint32_t> parsePolicyIndex(std::string_view name) {
    if (!name.starts_with("policy")) return std::nullopt;
    const auto value = name.substr(6);
    if (value.empty() || value.size() > 10) return std::nullopt;
    for (const unsigned char ch : value)
        if (ch < '0' || ch > '9') return std::nullopt;
    std::uint64_t parsed{};
    if (!core::SafeStringOps::parseUnsigned(value, parsed) ||
        parsed > std::numeric_limits<std::uint32_t>::max())
        return std::nullopt;
    return static_cast<std::uint32_t>(parsed);
}

std::optional<std::uint64_t> readKhz(
    core::NodeSafetyValidator& validator, const std::string& path) {
    std::string value;
    std::uint64_t number{};
    if (!validator.readNodeString(path, value) ||
        !core::SafeStringOps::parseUnsigned(value, number) ||
        number == 0) return std::nullopt;
    return number;
}

std::optional<CpuObservation> inspectCpu(
    core::NodeSafetyValidator& validator) {
    CpuObservation observed;
    const long online = ::sysconf(_SC_NPROCESSORS_ONLN);
    if (online > 0 &&
        static_cast<std::uint64_t>(online) <=
            std::numeric_limits<std::uint32_t>::max())
        observed.onlineCount = static_cast<std::uint32_t>(online);

    constexpr const char* kBase = "/sys/devices/system/cpu/cpufreq";
    std::unique_ptr<DIR, decltype(&::closedir)> dir(
        ::opendir(kBase), &::closedir);
    if (dir) {
        constexpr std::size_t kMaxEntries = 4096;
        constexpr std::uint32_t kPolicyBudget = 128;
        std::size_t visited = 0;
        while (const auto* entry = ::readdir(dir.get())) {
            if (++visited > kMaxEntries ||
                observed.discoveredPolicies >= kPolicyBudget) break;
            const std::string_view name(entry->d_name);
            if (!parsePolicyIndex(name)) continue;
            ++observed.discoveredPolicies;
            const std::string path = std::string(kBase) + "/" +
                                     std::string(name) + "/";
            const auto current = readKhz(
                validator, path + "scaling_cur_freq");
            const auto hardware = readKhz(
                validator, path + "cpuinfo_max_freq");

            if (current || hardware) ++observed.readablePolicies;
            if (current &&
                (!observed.highestCurrentKhz ||
                 *current > *observed.highestCurrentKhz))
                observed.highestCurrentKhz = *current;
            if (hardware &&
                (!observed.highestHardwareMaxKhz ||
                 *hardware > *observed.highestHardwareMaxKhz))
                observed.highestHardwareMaxKhz = *hardware;
        }
    }

    if (!observed.onlineCount && observed.readablePolicies == 0)
        return std::nullopt;
    return observed;
}

}

CpuSubsystem::CpuSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId CpuSubsystem::id() const noexcept {
    return core::SubsystemId::Cpu;
}

std::string_view CpuSubsystem::name() const noexcept {
    return "read_only_cpu";
}

bool CpuSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;

    initialCpuKnown_ = topology.cpuCount != 0;
    initialCpuCount_ = initialCpuKnown_ ? topology.cpuCount : 0;
    validator_ = &validator;
    policyPaths_.clear();
    for (const auto& cluster : topology.cpuClusters) {
        policyPaths_.push_back(
            "/sys/devices/system/cpu/cpufreq/policy" +
            std::to_string(cluster.policyIndex));
    }
    freqDriver_ = std::make_unique<gamebooster::native::CpuFreqDriver>(validator);
    taskDriver_ = std::make_unique<gamebooster::native::CgroupTaskDriver>();
    if (::geteuid() == 0) {
        static_cast<void>(taskDriver_->recoverPending(
            "/data/local/tmp/gamebooster/cgroup-session.journal"));
    }
    if (!sampler_)
        sampler_ = [&validator] { return inspectCpu(validator); };
    return initializeSampledLocked();
}

void CpuSubsystem::stop() noexcept {
    std::lock_guard guard(mutex_);
    if (taskDriver_) static_cast<void>(taskDriver_->restore());
    static_cast<void>(restoreAppliedLocked());
    state_ = core::SubsystemState::Stopped;
}

void CpuSubsystem::onSessionUpdated(
    const core::SessionTargetContext& session) {
    std::lock_guard guard(mutex_);
    if (!initialized_) return;
    if (taskDriver_) static_cast<void>(taskDriver_->restore());
    if (!session.active || session.targetPid <= 1 || ::geteuid() != 0 || !taskDriver_) {
        return;
    }
    const auto snapshot = taskDriver_->inspectProcess(session.targetPid);
    if (!snapshot || snapshot->processUid < 10000) return;
    if (!taskDriver_->prepareSession(
            session.targetPid, snapshot->processUid,
            "/data/local/tmp/gamebooster/cgroup-session.journal")) {
        return;
    }
    if (!taskDriver_->moveToGroup(session.targetPid, "/dev/cpuset/top-app/cgroup.procs") &&
        !taskDriver_->moveToGroup(session.targetPid, "/sys/fs/cgroup/top-app/cgroup.procs") &&
        !taskDriver_->moveToGroup(session.targetPid, "/dev/stune/top-app/cgroup.procs")) {
        static_cast<void>(taskDriver_->restore());
    }
}

bool CpuSubsystem::applyGovernorLocked(std::string_view requested) {
    if (!validator_ || !freqDriver_) return false;
    std::size_t applied = 0;
    for (const auto& policy : policyPaths_) {
        const auto info = freqDriver_->inspectPolicy(policy);
        std::string chosen(requested);
        if (info && std::find(info->supportedGovernors.begin(),
                              info->supportedGovernors.end(), chosen) ==
                        info->supportedGovernors.end()) {
            if (requested == "performance" &&
                std::find(info->supportedGovernors.begin(),
                          info->supportedGovernors.end(), "schedutil") !=
                    info->supportedGovernors.end()) {
                chosen = "schedutil";
            } else {
                continue;
            }
        }
        if (validator_->writeBacked(appliedNodes_, policy + "/scaling_governor", chosen)) {
            ++applied;
        }
    }
    return applied > 0;
}

bool CpuSubsystem::applyFrequencyPercentLocked(bool minimum, std::uint64_t percent) {
    if (!validator_ || !freqDriver_ || percent > 100) return false;
    std::size_t applied = 0;
    for (const auto& policy : policyPaths_) {
        const auto info = freqDriver_->inspectPolicy(policy);
        if (!info || info->hardwareMaximumKhz <= info->hardwareMinimumKhz) continue;
        const std::uint64_t span = info->hardwareMaximumKhz - info->hardwareMinimumKhz;
        const std::uint64_t targetKhz = info->hardwareMinimumKhz + (span * percent) / 100ULL;
        const std::string path = policy + (minimum ? "/scaling_min_freq" : "/scaling_max_freq");
        if (validator_->writeBackedInt64(
                appliedNodes_, path, static_cast<std::int64_t>(targetKhz))) {
            ++applied;
        }
    }
    return applied > 0;
}

bool CpuSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_ || !validator_) return false;
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        if (taskDriver_) static_cast<void>(taskDriver_->restore());
        return replyRestoredLocked(reply);
    }
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) {
        const auto pairs = core::SafeStringOps::parseKeyValues(payload);
        std::uint64_t pid{};
        if (!taskDriver_ || !core::SafeStringOps::parseUnsigned(
                core::SafeStringOps::valueOf(pairs, "pid"), pid) ||
            pid <= 1 || pid > 4194304) return false;
        const auto group = taskDriver_->readGroup(static_cast<std::int32_t>(pid));
        return replyText(reply, "cgroup=" + group.value_or("unavailable"));
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning) ||
        ::geteuid() != 0) {
        return false;
    }
    std::size_t applied = 0;
    for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(payload)) {
        if (key == "governor") {
            if (applyGovernorLocked(value)) ++applied;
        } else if (key == "min_pct") {
            std::uint64_t pct{};
            if (core::SafeStringOps::parseUnsigned(value, pct) &&
                applyFrequencyPercentLocked(true, pct)) {
                ++applied;
            }
        } else if (key == "max_pct") {
            std::uint64_t pct{};
            if (core::SafeStringOps::parseUnsigned(value, pct) &&
                pct >= 20 && applyFrequencyPercentLocked(false, pct)) {
                ++applied;
            }
        } else if (key == "profile") {
            std::uint64_t p{};
            if (!core::SafeStringOps::parseUnsigned(value, p) || p > 3) continue;
            if (p == 2 || p == 3) {
                if (applyGovernorLocked("performance")) ++applied;
                if (applyFrequencyPercentLocked(true, p == 3 ? 65 : 45)) ++applied;
            } else if (p == 1) {
                if (applyGovernorLocked("schedutil")) ++applied;
                if (applyFrequencyPercentLocked(false, 80)) ++applied;
            } else {
                if (applyGovernorLocked("schedutil")) ++applied;
                if (applyFrequencyPercentLocked(true, 0)) ++applied;
                if (applyFrequencyPercentLocked(false, 100)) ++applied;
            }
        }
    }
    if (applied == 0) return false;
    const std::string text = "applied=" + std::to_string(applied);
    reply.assign(text.begin(), text.end());
    return true;
}

bool CpuSubsystem::acceptable(const CpuObservation& r) const {
    return r.readablePolicies <= r.discoveredPolicies &&
           !(r.onlineCount && *r.onlineCount == 0);
}

bool CpuSubsystem::supportedWith(bool hasObservation) const {
    return initialCpuKnown_ || hasObservation;
}

core::SubsystemDiagnostics CpuSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kMinimumSampleInterval);
    auto data = sampledHeaderLocked();
    data.writePermission = ::geteuid() == 0 && validator_ != nullptr &&
        !policyPaths_.empty() &&
        validator_->canWrite(policyPaths_.front() + "/scaling_governor");
    data.summary = std::string(data.writePermission ? "active; " : "read-only; ") +
        "initial_cpus=" +
        (initialCpuKnown_ ? std::to_string(initialCpuCount_) : "unknown");
    if (observation_) {
        data.summary += "; online_cpus=" +
            (observation_->onlineCount
                ? std::to_string(*observation_->onlineCount) : "unknown");
        data.summary += "; discovered_policies=" +
            std::to_string(observation_->discoveredPolicies);
        data.summary += "; readable_policies=" +
            std::to_string(observation_->readablePolicies);
        data.summary += "; highest_observation_kHz=" +
            (observation_->highestCurrentKhz
                ? std::to_string(*observation_->highestCurrentKhz) : "unknown");
        data.summary += "; highest_hardware_max_kHz=" +
            (observation_->highestHardwareMaxKhz
                ? std::to_string(*observation_->highestHardwareMaxKhz) : "unknown");
    } else {
        data.summary += "; live=unavailable";
    }
    return data;
}

}
