#pragma once

#include <cstdint>
#include <optional>

namespace gamebooster::native {

struct NamespaceProbeResult {
    bool separateMountNamespace{};
    bool privateMountPropagation{};
    bool childExitedNormally{};
    std::int32_t systemError{};
    std::int32_t childExitCode{-1};
};

class NamespaceIsolator final {
public:
    [[nodiscard]] NamespaceProbeResult probeMountIsolation(
        std::uint32_t timeoutMilliseconds = 2000) const noexcept;

    [[nodiscard]] bool kernelSupportsMountNamespaces() const noexcept;

private:
    struct ChildMessage {
        std::int32_t namespaceEntered{};
        std::int32_t mountPrivate{};
        std::int32_t systemError{};
    };

    struct ChildArgs {
        int writeDescriptor{-1};
    };

    static int isolatedChild(void* argument) noexcept;
};

}
