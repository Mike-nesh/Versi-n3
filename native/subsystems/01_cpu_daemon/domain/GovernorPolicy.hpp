#pragma once

#include "core/ISubsystem.hpp"
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct GovernorDecision {
    std::string selected;
    bool changeRequired{};
    bool thermalProtection{};
};

class GovernorPolicy final {
public:
    [[nodiscard]] bool isSupported(
        std::string_view governor,
        const std::vector<std::string>& available) const noexcept;

    [[nodiscard]] std::optional<GovernorDecision> recommend(
        gb::core::PerformanceProfile profile,
        std::string_view current,
        const std::vector<std::string>& available,
        bool thermalLimited) const;

    [[nodiscard]] static bool validName(std::string_view governor) noexcept;
};

}
