#pragma once
#include <cstdint>
#include <span>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace gb::core {

class SafeStringOps final {
public:
    SafeStringOps() = delete;
    [[nodiscard]] static std::string_view trim(std::string_view value) noexcept;
    [[nodiscard]] static std::vector<std::string_view> split(std::string_view value,
                                                             char delimiter);
    [[nodiscard]] static std::vector<std::pair<std::string_view, std::string_view>>
    parseKeyValues(std::span<const std::uint8_t> payload);
    [[nodiscard]] static bool parseUnsigned(std::string_view value,
                                            std::uint64_t& result,
                                            int base = 10) noexcept;
    [[nodiscard]] static bool parseSigned(std::string_view value,
                                          std::int64_t& result,
                                          int base = 10) noexcept;
    [[nodiscard]] static std::string_view valueOf(
        const std::vector<std::pair<std::string_view, std::string_view>>& pairs,
        std::string_view key) noexcept;
    [[nodiscard]] static bool parseDecimal(std::string_view value, double& result);
    [[nodiscard]] static std::string joinPath(std::string_view base,
                                              std::string_view child);
};

}
