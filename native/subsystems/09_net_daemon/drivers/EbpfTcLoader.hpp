#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct TcInterfaceInfo {
    std::string name;
    std::uint32_t interfaceIndex{};
    std::uint32_t mtu{};
    bool operational{};
    bool bpfFilesystemAvailable{};
    bool tcProgramAttachedByGamebooster{};
};

struct BpfObjectInfo {
    std::string path;
    std::uint64_t sizeBytes{};
    std::uint16_t machine{};
    bool regularRootOwned{};
    bool elfObject{};
};

class EbpfTcLoader final {
public:
    [[nodiscard]] std::optional<TcInterfaceInfo> inspectInterface(
        std::string_view networkInterface) const;

    [[nodiscard]] std::optional<BpfObjectInfo> inspectObject(
        std::string_view objectFile) const;

    [[nodiscard]] bool attach(
        std::string_view networkInterface,
        std::string_view objectFile) const;

    [[nodiscard]] bool detach(
        std::string_view networkInterface) const;

    [[nodiscard]] static bool validInterface(
        std::string_view networkInterface) noexcept;
};

}
