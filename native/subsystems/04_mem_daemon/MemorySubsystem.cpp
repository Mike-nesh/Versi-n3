#include "subsystems/04_mem_daemon/MemorySubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"
#include "subsystems/04_mem_daemon/domain/PsiPressureMath.hpp"
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstdint>
#include <limits>
#include <optional>
#include <string>
#include <string_view>
#include <utility>

namespace gb::subsystems {
namespace {

std::optional<std::uint64_t> readMeminfoKey(
    std::string_view content, std::string_view key) {
    std::size_t start = 0;
    while (start < content.size()) {
        const auto end = content.find('\n', start);
        const auto line = content.substr(start,
            end == std::string_view::npos ? content.size() - start : end - start);
        if (line.size() > key.size() && line.starts_with(key) &&
            line[key.size()] == ':') {
            const auto value = core::SafeStringOps::trim(line.substr(key.size() + 1));
            const auto last = value.find_first_of(" \t\r");
            std::uint64_t number{};
            if (core::SafeStringOps::parseUnsigned(value.substr(0, last), number))
                return number;
            return std::nullopt;
        }
        if (end == std::string_view::npos) break;
        start = end + 1;
    }
    return std::nullopt;
}

std::optional<MemoryObservation> readPassiveMemory(
    core::NodeSafetyValidator& validator) {
    std::string data;
    if (!validator.readNodeString("/proc/meminfo", data))
        return std::nullopt;

    const auto total = readMeminfoKey(data, "MemTotal");
    if (!total || *total == 0) return std::nullopt;
    MemoryObservation observed;
    observed.totalKiB = *total;
    const auto available = readMeminfoKey(data, "MemAvailable");

    if (available && *available <= *total)
        observed.availableKiB = *available;

    const auto swap = readMeminfoKey(data, "SwapTotal");
    const auto swapFree = readMeminfoKey(data, "SwapFree");
    if (swap && swapFree && *swapFree <= *swap) {
        observed.swapTotalKiB = *swap;
        observed.swapFreeKiB = *swapFree;
    }

    std::string pressure;
    if (validator.readNodeString("/proc/pressure/memory", pressure)) {
        const gamebooster::native::PsiPressureMath math;
        const auto psi = math.parsePsi(pressure);
        if (psi) {
            if (psi->some) observed.psiSomeAverage10 = psi->some->average10;
            if (psi->full) observed.psiFullAverage10 = psi->full->average10;
        }
    }
    return observed;
}

}

MemorySubsystem::MemorySubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId MemorySubsystem::id() const noexcept {
    return core::SubsystemId::Memory;
}

std::string_view MemorySubsystem::name() const noexcept {
    return "read_only_memory";
}

bool MemorySubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    std::lock_guard lock(mutex_);
    if (!canInitializeLocked()) return false;

    initialRamKnown_ = topology.ramKnown && topology.totalRamKb > 0;
    initialTotalKiB_ = initialRamKnown_ ? topology.totalRamKb : 0;
    validator_ = &validator;
    vmDriver_ = std::make_unique<gamebooster::native::VmCacheDriver>(validator);
    if (::geteuid() == 0) {
        static_cast<void>(vmDriver_->recoverOomScoreAdj(
            "/data/local/tmp/gamebooster/oom-session.journal"));
    }

    if (!sampler_) {
        sampler_ = [&validator]() { return readPassiveMemory(validator); };
    }
    return initializeSampledLocked();
}

void MemorySubsystem::stop() noexcept {
    std::lock_guard lock(mutex_);
    if (vmDriver_) static_cast<void>(vmDriver_->restoreOomScoreAdj());
    static_cast<void>(restoreAppliedLocked());
    state_ = core::SubsystemState::Stopped;
}

void MemorySubsystem::onSessionUpdated(
    const core::SessionTargetContext& session) {
    std::lock_guard lock(mutex_);
    if (!initialized_ || !vmDriver_) return;
    static_cast<void>(vmDriver_->restoreOomScoreAdj());
    if (!session.active || session.targetPid <= 1 || ::geteuid() != 0) return;
    struct stat procInfo {};
    const std::string procDir = "/proc/" + std::to_string(session.targetPid);
    if (::stat(procDir.c_str(), &procInfo) != 0 || !S_ISDIR(procInfo.st_mode) ||
        procInfo.st_uid < 10000) {
        return;
    }
    if (vmDriver_->prepareOomAdjustment(
            session.targetPid, static_cast<std::uint32_t>(procInfo.st_uid),
            "/data/local/tmp/gamebooster/oom-session.journal")) {
        static_cast<void>(vmDriver_->writeOomScoreAdj(-100));
    }
}

bool MemorySubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard lock(mutex_);
    if (!initialized_ || !validator_) return false;
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        if (vmDriver_) static_cast<void>(vmDriver_->restoreOomScoreAdj());
        return replyRestoredLocked(reply);
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning) ||
        ::geteuid() != 0) {
        return false;
    }
    std::size_t applied = 0;
    for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(payload)) {
        if (key == "swappiness" || key == "vfs_cache_pressure" ||
            key == "dirty_ratio" || key == "dirty_background_ratio") {
            const std::string path = "/proc/sys/vm/" + std::string(key);
            if (validator_->writeBacked(appliedNodes_, path, value)) ++applied;
        } else if (key == "page_cluster" || key == "page-cluster") {
            if (validator_->writeBacked(appliedNodes_, "/proc/sys/vm/page-cluster", value)) {
                ++applied;
            }
        } else if (key == "drop_caches" && value == "1" && vmDriver_) {
            if (vmDriver_->dropCaches()) ++applied;
        } else if (key == "oom_adj" && vmDriver_) {
            std::int64_t adj{};
            if (core::SafeStringOps::parseSigned(value, adj) &&
                vmDriver_->writeOomScoreAdj(static_cast<std::int32_t>(adj))) {
                ++applied;
            }
        }
    }
    if (applied == 0) return false;
    const std::string text = "applied=" + std::to_string(applied);
    reply.assign(text.begin(), text.end());
    return true;
}

bool MemorySubsystem::acceptable(const MemoryObservation& r) const {
    return r.totalKiB != 0 &&
           !(r.availableKiB && *r.availableKiB > r.totalKiB) &&
           !(r.swapTotalKiB && r.swapFreeKiB &&
             *r.swapFreeKiB > *r.swapTotalKiB);
}

bool MemorySubsystem::supportedWith(bool hasObservation) const {
    return initialRamKnown_ || hasObservation;
}

core::SubsystemDiagnostics MemorySubsystem::diagnostics() const {
    std::lock_guard lock(mutex_);
    resampleIfDueLocked(kMinimumSampleInterval);
    auto info = sampledHeaderLocked();
    info.writePermission = ::geteuid() == 0 && validator_ != nullptr &&
        validator_->canWrite("/proc/sys/vm/swappiness");

    info.summary = info.writePermission ? "active; " : "read-only; ";
    if (observation_) {
        info.summary += "source=/proc/meminfo; total_KiB=" +
                        std::to_string(observation_->totalKiB);
        info.summary += "; available_KiB=" +
                        (observation_->availableKiB
                            ? std::to_string(*observation_->availableKiB)
                            : "unknown");
        info.summary += "; swap_total_KiB=" +
                        (observation_->swapTotalKiB
                            ? std::to_string(*observation_->swapTotalKiB)
                            : "unknown");
        info.summary += "; psi_some_avg10=" +
                        (observation_->psiSomeAverage10
                            ? std::to_string(*observation_->psiSomeAverage10)
                            : "unknown");

        std::optional<gamebooster::native::PsiMemorySample> sample;
        if (observation_->psiSomeAverage10 || observation_->psiFullAverage10) {
            sample.emplace();
            if (observation_->psiSomeAverage10)
                sample->some = gamebooster::native::PsiWindow{
                    *observation_->psiSomeAverage10, 0.0, 0.0, 0};
            if (observation_->psiFullAverage10)
                sample->full = gamebooster::native::PsiWindow{
                    *observation_->psiFullAverage10, 0.0, 0.0, 0};
        }
        if (observation_->availableKiB) {
            const gamebooster::native::PsiPressureMath math;
            const auto estimate = math.estimate(
                sample, *observation_->availableKiB, observation_->totalKiB);
            if (estimate.psiAvailable && sampledAt_ != recordedAt_) {
                recordedAt_ = sampledAt_;
                stallHistory_.push_back(estimate.recentStallPercent);
                if (stallHistory_.size() > 16)
                    stallHistory_.erase(stallHistory_.begin());
            }
            constexpr const char* kLevels[] = {
                "unknown", "normal", "elevated", "high", "critical"};
            info.summary += std::string("; pressure_level=") +
                kLevels[static_cast<std::size_t>(estimate.level)];
            info.summary += "; stall_mean=" +
                std::to_string(math.meanPressure(stallHistory_));
            info.summary += "; stall_trend=" +
                std::to_string(math.pressureTrend(stallHistory_));
        }
    } else {
        info.summary += "live=unavailable; initial_total_KiB=" +
                        (initialRamKnown_
                            ? std::to_string(initialTotalKiB_) : "unknown");
    }
    return info;
}

}
