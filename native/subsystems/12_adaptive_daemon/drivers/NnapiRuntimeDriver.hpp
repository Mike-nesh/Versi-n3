#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace gamebooster::native {

struct NnapiRuntimeCapability {
    std::uint32_t androidApi{};
    bool libraryAvailable{};
    bool requiredSymbolsAvailable{};
    bool runtimeEligible{};
    std::string limitation;
};

class NnapiRuntimeDriver final {
public:
    [[nodiscard]] bool isAvailable() const noexcept;

    [[nodiscard]] NnapiRuntimeCapability inspect() const noexcept;

    [[nodiscard]] std::optional<std::vector<float>> infer(
        const std::vector<float>& input) const;
};

}
