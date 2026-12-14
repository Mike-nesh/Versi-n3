#include "subsystems/08_gfx_daemon/GraphicsSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"

#include <algorithm>
#include <cstdint>
#include <limits>
#include <optional>
#include <string>
#include <string_view>
#include <unistd.h>
#include <utility>
#include <vector>

namespace gb::subsystems {
namespace {

bool safeGpuPath(std::string_view path) noexcept {
    constexpr std::string_view roots[] = {
        "/sys/class/devfreq/", "/sys/class/kgsl/"};
    for (const auto root : roots) {
        if (!path.starts_with(root)) continue;
        const auto leaf = path.substr(root.size());
        if (leaf.empty() || leaf.size() > 120 ||
            leaf == "." || leaf == "..") return false;
        for (const unsigned char ch : leaf) {
            if (!((ch >= 'a' && ch <= 'z') ||
                  (ch >= 'A' && ch <= 'Z') ||
                  (ch >= '0' && ch <= '9') ||
                  ch == '_' || ch == '-' || ch == '.' || ch == ':'))
                return false;
        }
        return true;
    }
    return false;
}

std::optional<std::uint64_t> readRawFrequency(
    core::NodeSafetyValidator& validator, const std::string& path) {
    std::string value;
    std::uint64_t result{};
    if (!validator.readNodeString(path, value) ||
        !core::SafeStringOps::parseUnsigned(value, result) ||
        result == 0) return std::nullopt;
    return result;
}

std::optional<GraphicsObservation> inspectGraphics(
    core::NodeSafetyValidator& validator,
    const std::vector<std::string>& paths) {
    GraphicsObservation sample;
    constexpr std::size_t kGpuNodeBudget = 64;

    for (const auto& base : paths) {
        if (sample.discoveredGpuNodes >= kGpuNodeBudget) break;
        if (!safeGpuPath(base)) continue;

        ++sample.discoveredGpuNodes;
        const bool kgsl = base.starts_with("/sys/class/kgsl/");
        auto current = readRawFrequency(
            validator, base + (kgsl ? "/gpuclk" : "/cur_freq"));
        auto maximum = readRawFrequency(
            validator, base + (kgsl ? "/max_gpuclk" : "/max_freq"));

        if (kgsl && !current)
            current = readRawFrequency(validator, base + "/cur_freq");
        if (kgsl && !maximum)
            maximum = readRawFrequency(validator, base + "/max_freq");

        bool readable = current.has_value() || maximum.has_value();
        if (!readable && !kgsl) {
            std::string label;
            readable = validator.readNodeString(base + "/name", label) &&
                       !label.empty();
        }
        if (!readable) continue;

        ++sample.readableGpuNodes;
        if (current) {
            ++sample.readableCurrentFrequencies;
            if (!sample.firstCurrentFrequencyRaw)
                sample.firstCurrentFrequencyRaw = *current;
        }
        if (maximum) ++sample.readableMaximumFrequencies;
    }

    if (sample.readableGpuNodes == 0) return std::nullopt;
    return sample;
}

}

GraphicsSubsystem::GraphicsSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId GraphicsSubsystem::id() const noexcept {
    return core::SubsystemId::Graphics;
}

std::string_view GraphicsSubsystem::name() const noexcept {
    return "read_only_graphics";
}

bool GraphicsSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;
    validator_ = &validator;
    if (!sampler_) {
        std::vector<std::string> candidates;
        candidates.reserve(std::min<std::size_t>(
            topology.gpuDevices.size(), 64));

        for (const auto& gpu : topology.gpuDevices) {
            if (candidates.size() >= 64) break;
            if (safeGpuPath(gpu.sysfsPath) &&
                std::find(candidates.begin(), candidates.end(),
                          gpu.sysfsPath) == candidates.end())
                candidates.push_back(gpu.sysfsPath);
        }
        sampler_ = [&validator, paths = std::move(candidates)] {
            return inspectGraphics(validator, paths);
        };
    }
    return initializeSampledLocked();
}

void GraphicsSubsystem::stop() noexcept {
    std::lock_guard guard(mutex_);
    static_cast<void>(restoreAppliedLocked());
    state_ = core::SubsystemState::Stopped;
}

bool GraphicsSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_ || !validator_) return false;
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        return replyRestoredLocked(reply);
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning) ||
        ::geteuid() != 0) {
        return false;
    }
    std::size_t applied = 0;
    for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(payload)) {
        if (key == "force_rail_on" || key == "force_no_nap" || key == "bus_split") {
            const std::string path = "/sys/class/kgsl/kgsl-3d0/" + std::string(key);
            if (validator_->writeBacked(appliedNodes_, path, value)) ++applied;
        } else if (key == "simple_gpu_activate") {
            if (validator_->writeBacked(
                    appliedNodes_,
                    "/sys/module/simple_gpu_algorithm/parameters/simple_gpu_activate",
                    value)) {
                ++applied;
            }
        } else if (key == "mali_power_policy") {
            if (validator_->writeBacked(
                    appliedNodes_,
                    "/sys/class/misc/mali0/device/power_policy",
                    value)) {
                ++applied;
            }
        }
    }
    if (applied == 0) return false;
    const std::string text = "applied=" + std::to_string(applied);
    reply.assign(text.begin(), text.end());
    return true;
}

bool GraphicsSubsystem::acceptable(const GraphicsObservation& r) const {
    return r.readableGpuNodes != 0 &&
           r.readableGpuNodes <= r.discoveredGpuNodes &&
           r.readableCurrentFrequencies <= r.readableGpuNodes &&
           r.readableMaximumFrequencies <= r.readableGpuNodes &&
           !(r.firstCurrentFrequencyRaw && r.readableCurrentFrequencies == 0);
}

core::SubsystemDiagnostics GraphicsSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kMinimumSampleInterval);
    auto info = sampledHeaderLocked();
    info.writePermission = ::geteuid() == 0 && validator_ != nullptr &&
        (validator_->canWrite("/sys/class/kgsl/kgsl-3d0/force_rail_on") ||
         validator_->canWrite("/sys/class/misc/mali0/device/power_policy"));
    info.summary = info.writePermission ? "active; " : "read-only; ";
    if (observation_) {
        info.summary += "gpu_nodes_detected=" +
                        std::to_string(observation_->discoveredGpuNodes);
        info.summary += "; gpu_nodes_readable=" +
                        std::to_string(observation_->readableGpuNodes);
        info.summary += "; observation_frequency_nodes=" +
                        std::to_string(observation_->readableCurrentFrequencies);
        info.summary += "; max_frequency_nodes=" +
                        std::to_string(observation_->readableMaximumFrequencies);
        info.summary += "; first_observation_frequency_raw=" +
            (observation_->firstCurrentFrequencyRaw
                ? std::to_string(*observation_->firstCurrentFrequencyRaw)
                : "unknown");
        info.summary += "; raw_units=driver_defined";
    } else {
        info.summary += "live=unavailable";
    }
    return info;
}

}
