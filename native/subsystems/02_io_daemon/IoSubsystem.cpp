#include "subsystems/02_io_daemon/IoSubsystem.hpp"
#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"
#include <unistd.h>

#include <cstdint>
#include <dirent.h>
#include <limits>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <utility>

namespace gb::subsystems {
namespace {

bool safeBlockName(std::string_view name) noexcept {
    if (name.empty() || name.size() > 127 ||
        name == "." || name == "..") return false;
    for (const unsigned char c : name) {
        if (!((c >= 'a' && c <= 'z') ||
              (c >= 'A' && c <= 'Z') ||
              (c >= '0' && c <= '9') ||
              c == '_' || c == '-' || c == '.'))
            return false;
    }
    return true;
}

bool readableScheduler(std::string_view value) noexcept {

    if (value.empty() || value.size() > 512) return false;
    bool hasToken = false;
    for (const unsigned char ch : value) {
        if ((ch >= 'a' && ch <= 'z') ||
            (ch >= 'A' && ch <= 'Z') ||
            (ch >= '0' && ch <= '9') ||
            ch == '_' || ch == '-' || ch == '.' ||
            ch == '[' || ch == ']') hasToken = true;
        else if (ch != ' ' && ch != '\t' && ch != '\r' && ch != '\n')
            return false;
    }
    return hasToken;
}

std::optional<std::uint64_t> readNumber(
    core::NodeSafetyValidator& validator, const std::string& path) {
    std::string value;
    std::uint64_t parsed{};
    if (!validator.readNodeString(path, value) ||
        !core::SafeStringOps::parseUnsigned(value, parsed))
        return std::nullopt;
    return parsed;
}

std::optional<IoObservation> inspectBlockQueues(
    core::NodeSafetyValidator& validator) {

    std::unique_ptr<DIR, decltype(&::closedir)> directory(
        ::opendir("/sys/block"), &::closedir);
    if (!directory) return std::nullopt;

    constexpr std::size_t kMaxEntriesScanned = 4096;
    constexpr std::uint32_t kMaxBlockNodesSampled = 256;
    std::size_t scanned = 0;
    IoObservation result;
    while (const auto* entry = ::readdir(directory.get())) {
        if (++scanned > kMaxEntriesScanned ||
            result.discoveredBlockNodes >= kMaxBlockNodesSampled) {
            result.truncated = true;
            break;
        }
        const std::string_view name(entry->d_name);
        if (!safeBlockName(name)) continue;
        ++result.discoveredBlockNodes;
        const std::string base = "/sys/block/" + std::string(name) +
                                 "/queue/";

        std::string scheduler;
        const bool hasScheduler =
            validator.readNodeString(base + "scheduler", scheduler) &&
            readableScheduler(scheduler);
        const auto ahead = readNumber(validator, base + "read_ahead_kb");
        const auto rotational = readNumber(validator, base + "rotational");
        const bool hasAhead = ahead && *ahead <= 1048576;
        const bool hasRotational = rotational && *rotational <= 1;
        if (hasScheduler) ++result.readableSchedulers;
        if (hasAhead) ++result.readableReadAhead;
        if (hasRotational) ++result.readableRotational;
        if (hasScheduler || hasAhead || hasRotational)
            ++result.readableQueueNodes;
    }

    if (result.readableQueueNodes == 0) return std::nullopt;
    return result;
}

}

IoSubsystem::IoSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId IoSubsystem::id() const noexcept {
    return core::SubsystemId::Io;
}

std::string_view IoSubsystem::name() const noexcept {
    return "read_only_io";
}

bool IoSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;
    validator_ = &validator;
    blockDevices_.clear();
    for (const auto& dev : topology.blockDevices) {
        if (!dev.starts_with("loop") && !dev.starts_with("ram") &&
            !dev.starts_with("zram")) {
            blockDevices_.push_back(dev);
        }
    }
    ioDriver_ = std::make_unique<gamebooster::native::BlockQueueDriver>(validator);
    if (::geteuid() == 0) {
        static_cast<void>(ioDriver_->recoverScheduler(
            "/data/local/tmp/gamebooster/io-session.journal"));
    }
    if (!sampler_) sampler_ = [&validator] {
        return inspectBlockQueues(validator);
    };
    return initializeSampledLocked();
}

void IoSubsystem::stop() noexcept {
    std::lock_guard guard(mutex_);
    if (ioDriver_) static_cast<void>(ioDriver_->restoreScheduler());
    static_cast<void>(restoreAppliedLocked());
    state_ = core::SubsystemState::Stopped;
}

bool IoSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_ || !validator_) return false;
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        bool ok = ioDriver_ ? ioDriver_->restoreScheduler() : true;
        const std::string text =
            "restored=" + std::to_string(restoreAppliedLocked());
        reply.assign(text.begin(), text.end());
        return ok;
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning) ||
        ::geteuid() != 0 || blockDevices_.empty()) {
        return false;
    }
    std::size_t applied = 0;
    for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(payload)) {
        if (key == "scheduler" && ioDriver_) {
            for (const auto& dev : blockDevices_) {
                if (ioDriver_->beginSchedulerSession(
                        dev, "/data/local/tmp/gamebooster/io-session.journal") &&
                    ioDriver_->selectScheduler(dev, value)) {
                    ++applied;
                    break;
                }
            }
        } else if (key == "read_ahead_kb" || key == "nr_requests") {
            std::uint64_t num{};
            if (!core::SafeStringOps::parseUnsigned(value, num)) continue;
            for (const auto& dev : blockDevices_) {
                const std::string path = "/sys/block/" + dev + "/queue/" + std::string(key);
                if (validator_->writeBackedInt64(
                        appliedNodes_, path, static_cast<std::int64_t>(num))) {
                    ++applied;
                }
            }
        } else if (key == "iostats" && (value == "0" || value == "1")) {
            for (const auto& dev : blockDevices_) {
                const std::string path = "/sys/block/" + dev + "/queue/iostats";
                if (validator_->writeBacked(appliedNodes_, path, value)) ++applied;
            }
        }
    }
    if (applied == 0) return false;
    const std::string text = "applied=" + std::to_string(applied);
    reply.assign(text.begin(), text.end());
    return true;
}

bool IoSubsystem::acceptable(const IoObservation& r) const {
    return r.readableQueueNodes != 0 &&
           r.readableQueueNodes <= r.discoveredBlockNodes &&
           r.readableSchedulers <= r.readableQueueNodes &&
           r.readableReadAhead <= r.readableQueueNodes &&
           r.readableRotational <= r.readableQueueNodes;
}

core::SubsystemDiagnostics IoSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kSampleInterval);
    auto info = sampledHeaderLocked();
    info.writePermission = ::geteuid() == 0 && validator_ != nullptr &&
        !blockDevices_.empty() &&
        validator_->canWrite("/sys/block/" + blockDevices_.front() + "/queue/read_ahead_kb");
    info.summary = info.writePermission ? "active; " : "read-only; ";
    if (observation_) {
        info.summary += "block_nodes=" +
            std::to_string(observation_->discoveredBlockNodes);
        info.summary += "; readable_queues=" +
            std::to_string(observation_->readableQueueNodes);
        info.summary += "; schedulers_visible=" +
            std::to_string(observation_->readableSchedulers);
        info.summary += "; read_ahead_visible=" +
            std::to_string(observation_->readableReadAhead);
        info.summary += "; rotational_visible=" +
            std::to_string(observation_->readableRotational);
        info.summary += "; sample_truncated=" +
            std::string(observation_->truncated ? "true" : "false");
    } else {
        info.summary += "live=unavailable";
    }
    return info;
}

}
