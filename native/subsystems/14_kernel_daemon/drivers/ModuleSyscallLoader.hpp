#pragma once

#include "core/NodeSafetyValidator.hpp"
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct KernelSchedulerSettings {
    std::string release;
    std::optional<std::int32_t> autogroupEnabled;
    std::optional<std::int32_t> childRunsFirst;
    std::optional<std::int32_t> modulesDisabled;
    bool moduleRegistryReadable{};
    bool moduleSysfsAvailable{};
};

struct KernelModuleReading {
    std::string name;
    std::optional<bool> listedAsLoaded;
    bool sysfsEntryExists{};
    bool builtInOrLoaded{};
};

class ModuleSyscallLoader final {
public:
    explicit ModuleSyscallLoader(
        gb::core::NodeSafetyValidator& validator) noexcept;

    [[nodiscard]] KernelSchedulerSettings inspectKernel() const;

private:
    [[nodiscard]] std::optional<std::int32_t> readFlag(
        std::string_view path) const;

    gb::core::NodeSafetyValidator& validator_;
};

}
