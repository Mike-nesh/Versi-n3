#include "subsystems/03_power_daemon/domain/BypassRules.hpp"
#include "subsystems/03_power_daemon/PowerSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"
#include <unistd.h>

#include <algorithm>
#include <cctype>
#include <cstddef>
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

bool validSupplyName(std::string_view name) noexcept {
    if (name.empty() || name.size() > 128 ||
        name == "." || name == "..") return false;
    for (const unsigned char ch : name)
        if (!((ch >= 'a' && ch <= 'z') ||
              (ch >= 'A' && ch <= 'Z') ||
              (ch >= '0' && ch <= '9') ||
              ch == '-' || ch == '_' || ch == '.'))
            return false;
    return true;
}

std::optional<std::uint64_t> readNumber(
    core::NodeSafetyValidator& validator, const std::string& path) {
    std::string value;
    std::uint64_t number{};
    if (!validator.readNodeString(path, value) ||
        !core::SafeStringOps::parseUnsigned(value, number))
        return std::nullopt;
    return number;
}

std::optional<PowerObservation> readPassivePower(
    core::NodeSafetyValidator& validator) {

    std::unique_ptr<DIR, decltype(&::closedir)> opened(
        ::opendir("/sys/class/power_supply"), &::closedir);
    if (!opened) return std::nullopt;

    PowerObservation result;
    std::size_t scanned = 0;
    constexpr std::size_t kMaxEntriesScanned = 2048;
    constexpr std::size_t kMaxReadableSupplies = 128;

    while (const auto* entry = ::readdir(opened.get())) {
        if (++scanned > kMaxEntriesScanned ||
            result.readableSupplies >= kMaxReadableSupplies)
            break;
        const std::string_view name(entry->d_name);
        if (!validSupplyName(name)) continue;
        const std::string base = "/sys/class/power_supply/" +
                                 std::string(name) + "/";

        std::string type;
        if (!validator.readNodeString(base + "type", type) ||
            type.empty() || type.size() > 64) continue;

        ++result.readableSupplies;
        std::transform(type.begin(), type.end(), type.begin(),
                       [](unsigned char ch) {
                           return static_cast<char>(std::tolower(ch));
                       });
        const bool isBattery = type == "battery";
        if (isBattery) {
            ++result.batterySupplies;

            const auto percent = readNumber(validator, base + "capacity");
            if (percent && *percent <= 100 &&
                !result.batteryPercent) {
                result.batteryPercent =
                    static_cast<std::uint32_t>(*percent);
            }
        } else {
            const auto online = readNumber(validator, base + "online");
            if (online && *online <= 1) {
                ++result.knownOnlineSupplies;
                if (*online == 1) ++result.onlineSupplies;
            }
        }
    }
    if (result.readableSupplies == 0) return std::nullopt;
    return result;
}

}

PowerSubsystem::PowerSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId PowerSubsystem::id() const noexcept {
    return core::SubsystemId::Power;
}

std::string_view PowerSubsystem::name() const noexcept {
    return "read_only_power";
}

bool PowerSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {

    std::lock_guard lock(mutex_);
    if (!canInitializeLocked()) return false;
    validator_ = &validator;
    powerSupplies_ = topology.powerSupplies;
    powerDriver_ = std::make_unique<gamebooster::native::PowerSupplyDriver>(validator);
    if (!sampler_) {
        sampler_ = [&validator]() { return readPassivePower(validator); };
    }
    return initializeSampledLocked();
}

void PowerSubsystem::stop() noexcept {
    stopWatch();
    std::lock_guard lock(mutex_);
    static_cast<void>(restoreAppliedLocked());
    state_ = core::SubsystemState::Stopped;
}

bool PowerSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard lock(mutex_);
    if (!initialized_ || !validator_) return false;
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Control)) {
        if (::geteuid() != 0 || !powerDriver_) return false;
        const auto pairs = core::SafeStringOps::parseKeyValues(payload);
        const auto wanted = core::SafeStringOps::valueOf(pairs, "bypass");
        if (wanted != "0" && wanted != "1") return false;
        const gamebooster::native::BypassRules rules;
        for (const char* file : {"battery_charging_enabled", "charging_enabled"}) {
            const std::string node = std::string("/sys/class/power_supply/battery/") + file;
            if (!validator_->canWrite(node) || !rules.allowsBypass("device", node)) continue;
            stopWatch();
            if (wanted == "0")
                return replyText(reply, validator_->restoreNodeBackup(node)
                    ? "bypass=off" : "bypass=restore_failed");
            const auto sample = powerDriver_->readSafetySample();
            if (!sample || !rules.chargingSafe(*sample))
                return replyText(reply, "bypass=unsafe (charger, 10-90%, <=38C)");
            if (!validator_->writeBacked(appliedNodes_, node, "0"))
                return replyText(reply, "bypass=write_failed");
            startWatch(node);
            return replyText(reply, "bypass=on");
        }
        return replyText(reply, "bypass=no_node");
    }
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        stopWatch();
        return replyRestoredLocked(reply);
    }
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) {
        const auto pairs = core::SafeStringOps::parseKeyValues(payload);
        const auto model = core::SafeStringOps::valueOf(pairs, "model");
        const auto node = core::SafeStringOps::valueOf(pairs, "node");
        if (model.empty() || node.empty()) return false;
        const gamebooster::native::BypassRules bypass;
        return replyText(reply, bypass.allowsBypass(model, node)
            ? "bypass=allowed" : "bypass=denied");
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning) ||
        ::geteuid() != 0 || !powerDriver_) {
        return false;
    }
    const auto safety = powerDriver_->readSafetySample();
    if (!safety || safety->thermalEmergency) return false;
    gamebooster::native::BypassRules rules;
    std::size_t applied = 0;
    for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(payload)) {
        if (key == "current_max" || key == "observation_max") {
            std::int64_t requested{};
            if (!core::SafeStringOps::parseSigned(value, requested)) continue;
            for (const auto& sup : powerSupplies_) {
                for (const char* attr : {"/current_max", "/constant_charge_current"}) {
                    const std::string path = "/sys/class/power_supply/" + sup + attr;
                    const auto cur = powerDriver_->readCurrentLimitMicroamps(path);
                    if (cur && rules.permitsCurrentReduction(*safety, *cur, requested) &&
                        validator_->writeBackedInt64(appliedNodes_, path, requested)) {
                        ++applied;
                    }
                }
            }
        }
    }
    if (applied == 0) return false;
    const std::string text = "applied=" + std::to_string(applied);
    reply.assign(text.begin(), text.end());
    return true;
}

void PowerSubsystem::stopWatch() noexcept {
    watching_ = false;
    if (watch_.joinable()) watch_.join();
}

// Devuelve la carga si se desenchufa, la batería baja del 15 % o pasa de 40 °C.
void PowerSubsystem::startWatch(std::string node) {
    watching_ = true;
    watch_ = std::thread([this, node = std::move(node)] {
        for (int tick = 0; watching_; ++tick) {
            std::this_thread::sleep_for(std::chrono::milliseconds{200});
            if (tick % 25 != 0 || !watching_) continue;
            const auto sample = powerDriver_->readSafetySample();
            if (!sample || !sample->chargerOnline || sample->thermalEmergency ||
                sample->batteryPercent < 15) {
                if (validator_->restoreNodeBackup(node)) watching_ = false;
            }
        }
    });
}

bool PowerSubsystem::acceptable(const PowerObservation& r) const {
    return r.readableSupplies != 0 &&
           r.knownOnlineSupplies <= r.readableSupplies &&
           r.onlineSupplies <= r.knownOnlineSupplies &&
           r.batterySupplies <= r.readableSupplies &&
           !(r.batteryPercent && *r.batteryPercent > 100);
}

core::SubsystemDiagnostics PowerSubsystem::diagnostics() const {
    std::lock_guard lock(mutex_);
    resampleIfDueLocked(kMinimumSampleInterval);

    bool canWrite = false;
    if (::geteuid() == 0 && validator_ != nullptr) {
        for (const auto& sup : powerSupplies_) {
            const std::string base = "/sys/class/power_supply/" + sup;
            if (validator_->canWrite(base + "/current_max") ||
                validator_->canWrite(base + "/constant_charge_current")) {
                canWrite = true;
                break;
            }
        }
    }
    auto result = sampledHeaderLocked();
    result.writePermission = canWrite;
    result.summary = std::string(canWrite ? "active; " : "read-only; ") + "power_supply=";
    if (!observation_) {
        result.summary += "unavailable";
    } else {
        result.summary += std::to_string(observation_->readableSupplies);
        result.summary += "; batteries=" +
                          std::to_string(observation_->batterySupplies);
        result.summary += "; charger_online=" +
            (observation_->knownOnlineSupplies
                ? std::to_string(observation_->onlineSupplies)
                : "unknown");
        result.summary += "; battery_percent=" +
            (observation_->batteryPercent
                ? std::to_string(*observation_->batteryPercent)
                : "unknown");
    }
    return result;
}

}
