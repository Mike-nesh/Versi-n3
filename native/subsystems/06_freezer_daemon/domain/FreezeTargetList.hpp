#pragma once

#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct FreezeTargetIdentity {
    std::string packageName;
    std::int32_t processId{};
    std::uint32_t processUid{};
    bool backgroundConfirmed{};
    bool userSelected{};
};

class FreezeTargetList final {
public:
    [[nodiscard]] bool mayFreeze(
        std::string_view packageName,
        const std::vector<std::string>& excludedPackages) const;

    [[nodiscard]] bool mayFreezeIdentity(
        const FreezeTargetIdentity& target,
        const std::vector<std::string>& excludedPackages) const;

    [[nodiscard]] static bool validPackageName(
        std::string_view packageName) noexcept;
};

}
