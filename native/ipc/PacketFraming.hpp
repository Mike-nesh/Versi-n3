#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <span>
#include <vector>

namespace gb::ipc {

inline constexpr std::uint32_t kMaxFrameBytes = 4096;
inline constexpr std::uint8_t kProtocolVersion = 1;
inline constexpr std::uint8_t kProtocolVersionTwo = 2;
inline constexpr std::size_t kV2HeaderBytes = 20;
inline constexpr std::size_t kV2TrailerBytes = 4;
inline constexpr std::size_t kV2MaxPayloadBytes = 65536;

[[nodiscard]] bool readFrame(int fd,
                             const std::array<std::uint8_t, 4>& lengthPrefix,
                             std::vector<std::uint8_t>& data);
[[nodiscard]] bool writeFrame(int fd, const std::vector<std::uint8_t>& data);

enum class TransportFormat : std::uint8_t { LegacyV1, GbmdV2 };

struct V2Packet {
    std::uint8_t flags{};
    std::uint16_t subsystemId{};
    std::uint16_t opcode{};
    std::uint32_t sequence{};
    std::vector<std::uint8_t> payload;
};

struct IncomingFrame {
    TransportFormat format{TransportFormat::LegacyV1};
    std::vector<std::uint8_t> legacy;
    V2Packet v2;
};

[[nodiscard]] bool readTransportFrame(int fd, IncomingFrame& incoming);
[[nodiscard]] bool writeV2Frame(int fd, const V2Packet& packet);

enum class FrameDecodeStatus : std::uint8_t {
    Waiting,
    Complete,
    Invalid,
    Oversized,
    IntegrityFailure
};

class PacketFramer final {
public:
    [[nodiscard]] static std::uint32_t crc32(std::span<const std::uint8_t> data) noexcept;
    [[nodiscard]] static std::vector<std::uint8_t> encode(const V2Packet& packet);
    [[nodiscard]] bool appendBytes(std::span<const std::uint8_t> bytes);
    [[nodiscard]] FrameDecodeStatus extract(V2Packet& packet);
    void clear() noexcept;

private:
    std::vector<std::uint8_t> buffer_;
};

}
