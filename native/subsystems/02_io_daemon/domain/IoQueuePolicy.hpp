#pragma once

#include "core/ISubsystem.hpp"
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct IoQueueDecision {
    std::string scheduler;
    std::uint32_t readAheadKb{};
    bool switchRequired{};
};

class IoQueuePolicy final {
public:
    [[nodiscard]] bool isSupported(
        std::string_view scheduler,
        const std::vector<std::string>& available) const noexcept;

    [[nodiscard]] std::optional<IoQueueDecision> recommend(
        gb::core::PerformanceProfile profile,
        std::string_view current,
        const std::vector<std::string>& available,
        bool rotational,
        std::uint32_t originalReadAheadKb,
        bool thermalLimited) const;

    [[nodiscard]] static bool validName(std::string_view scheduler) noexcept;
    [[nodiscard]] static bool safeReadAhead(std::uint32_t value) noexcept;
};

}
