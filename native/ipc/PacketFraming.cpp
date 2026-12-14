#include "ipc/PacketFraming.hpp"

#include <algorithm>
#include <arpa/inet.h>
#include <array>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <sys/socket.h>
#include <utility>

namespace gb::ipc {
namespace {

constexpr std::size_t kMaximumEncodedV2Bytes =
    kV2HeaderBytes + kV2MaxPayloadBytes + kV2TrailerBytes;

bool recvExact(int fd, std::uint8_t* bytes, std::size_t remaining) noexcept {
    if (fd < 0) return false;
    while (remaining > 0) {
        const ssize_t amount = ::recv(fd, bytes, remaining, 0);
        if (amount < 0 && errno == EINTR) continue;
        if (amount <= 0) return false;
        bytes += static_cast<std::size_t>(amount);
        remaining -= static_cast<std::size_t>(amount);
    }
    return true;
}

bool sendExact(int fd, const std::uint8_t* bytes, std::size_t remaining) noexcept {
    if (fd < 0) return false;
    while (remaining > 0) {
        const ssize_t amount = ::send(fd, bytes, remaining, MSG_NOSIGNAL);
        if (amount < 0 && errno == EINTR) continue;
        if (amount <= 0) return false;
        bytes += static_cast<std::size_t>(amount);
        remaining -= static_cast<std::size_t>(amount);
    }
    return true;
}

void put16(std::uint8_t* destination, std::uint16_t value) noexcept {
    destination[0] = static_cast<std::uint8_t>(value);
    destination[1] = static_cast<std::uint8_t>(value >> 8);
}

void put32(std::uint8_t* destination, std::uint32_t value) noexcept {
    for (int index = 0; index < 4; ++index)
        destination[index] = static_cast<std::uint8_t>(value >> (8 * index));
}

std::uint16_t get16(const std::uint8_t* source) noexcept {
    return static_cast<std::uint16_t>(
        static_cast<std::uint16_t>(source[0]) |
        (static_cast<std::uint16_t>(source[1]) << 8));
}

std::uint32_t get32(const std::uint8_t* source) noexcept {
    std::uint32_t result = 0;
    for (int index = 0; index < 4; ++index)
        result |= static_cast<std::uint32_t>(source[index]) << (8 * index);
    return result;
}

}

bool readFrame(int fd, const std::array<std::uint8_t, 4>& lengthPrefix,
               std::vector<std::uint8_t>& data) {
    data.clear();
    std::uint32_t networkLength = 0;
    std::memcpy(&networkLength, lengthPrefix.data(), sizeof(networkLength));
    const std::uint32_t size = ntohl(networkLength);
    if (size < 4 || size > kMaxFrameBytes) return false;
    try {
        std::vector<std::uint8_t> incoming(size);
        if (!recvExact(fd, incoming.data(), incoming.size())) return false;
        data = std::move(incoming);
        return true;
    } catch (...) {
        data.clear();
        return false;
    }
}

bool writeFrame(int fd, const std::vector<std::uint8_t>& data) {
    if (fd < 0 || data.size() < 4 || data.size() > kMaxFrameBytes)
        return false;
    const std::uint32_t networkLength =
        htonl(static_cast<std::uint32_t>(data.size()));
    return sendExact(fd,
                     reinterpret_cast<const std::uint8_t*>(&networkLength),
                     sizeof(networkLength)) &&
           sendExact(fd, data.data(), data.size());
}

bool readTransportFrame(int fd, IncomingFrame& incoming) {
    incoming = {};
    std::array<std::uint8_t, 4> prefix{};
    if (!recvExact(fd, prefix.data(), prefix.size())) return false;

    if (prefix == std::array<std::uint8_t, 4>{'G', 'B', 'M', 'D'}) {
        std::array<std::uint8_t, kV2HeaderBytes> header{};
        std::copy(prefix.begin(), prefix.end(), header.begin());
        if (!recvExact(fd, header.data() + prefix.size(),
                       kV2HeaderBytes - prefix.size())) return false;
        if (header[4] != kProtocolVersionTwo ||
            header[10] != 0 || header[11] != 0) return false;

        const std::uint32_t payloadBytes = get32(header.data() + 16);

        if (payloadBytes > kV2MaxPayloadBytes) return false;
        try {
            const std::size_t total =
                kV2HeaderBytes + static_cast<std::size_t>(payloadBytes) +
                kV2TrailerBytes;
            std::vector<std::uint8_t> raw(total);
            std::copy(header.begin(), header.end(), raw.begin());
            if (!recvExact(fd, raw.data() + kV2HeaderBytes,
                           total - kV2HeaderBytes)) return false;
            PacketFramer decoder;
            V2Packet parsed;
            if (!decoder.appendBytes(raw) ||
                decoder.extract(parsed) != FrameDecodeStatus::Complete)
                return false;
            incoming.format = TransportFormat::GbmdV2;
            incoming.v2 = std::move(parsed);
            return true;
        } catch (...) {
            return false;
        }
    }

    if (!readFrame(fd, prefix, incoming.legacy)) return false;
    incoming.format = TransportFormat::LegacyV1;
    return true;
}

bool writeV2Frame(int fd, const V2Packet& packet) {
    if (fd < 0 || packet.flags != 0x80 ||
        packet.payload.size() > kV2MaxPayloadBytes) return false;
    const auto encoded = PacketFramer::encode(packet);
    return encoded.size() >= kV2HeaderBytes + kV2TrailerBytes &&
           sendExact(fd, encoded.data(), encoded.size());
}

std::uint32_t PacketFramer::crc32(
    std::span<const std::uint8_t> data) noexcept {
    std::uint32_t checksum = 0xFFFFFFFFU;
    for (const auto byte : data) {
        checksum ^= byte;
        for (int bit = 0; bit < 8; ++bit)
            checksum = (checksum >> 1) ^
                (0xEDB88320U & (0U - (checksum & 1U)));
    }
    return checksum ^ 0xFFFFFFFFU;
}

std::vector<std::uint8_t> PacketFramer::encode(const V2Packet& packet) {

    if (packet.payload.size() > kV2MaxPayloadBytes) return {};
    try {
        const std::size_t payloadLength = packet.payload.size();
        std::vector<std::uint8_t> bytes(
            kV2HeaderBytes + payloadLength + kV2TrailerBytes, 0);
        bytes[0] = 'G';
        bytes[1] = 'B';
        bytes[2] = 'M';
        bytes[3] = 'D';
        bytes[4] = kProtocolVersionTwo;
        bytes[5] = packet.flags;
        put16(bytes.data() + 6, packet.subsystemId);
        put16(bytes.data() + 8, packet.opcode);
        put32(bytes.data() + 12, packet.sequence);
        put32(bytes.data() + 16, static_cast<std::uint32_t>(payloadLength));
        std::copy(packet.payload.begin(), packet.payload.end(),
                  bytes.begin() + static_cast<std::ptrdiff_t>(kV2HeaderBytes));
        put32(bytes.data() + kV2HeaderBytes + payloadLength,
              crc32(std::span(bytes.data(), kV2HeaderBytes + payloadLength)));
        return bytes;
    } catch (...) {
        return {};
    }
}

bool PacketFramer::appendBytes(std::span<const std::uint8_t> bytes) {
    if (bytes.size() > kMaximumEncodedV2Bytes ||
        buffer_.size() > kMaximumEncodedV2Bytes - bytes.size()) {
        clear();
        return false;
    }
    try {
        buffer_.insert(buffer_.end(), bytes.begin(), bytes.end());
        return true;
    } catch (...) {
        clear();
        return false;
    }
}

FrameDecodeStatus PacketFramer::extract(V2Packet& packet) {
    if (buffer_.size() < kV2HeaderBytes) return FrameDecodeStatus::Waiting;
    if (buffer_[0] != 'G' || buffer_[1] != 'B' ||
        buffer_[2] != 'M' || buffer_[3] != 'D' ||
        buffer_[4] != kProtocolVersionTwo ||
        buffer_[10] != 0 || buffer_[11] != 0) {
        clear();
        return FrameDecodeStatus::Invalid;
    }
    const std::uint32_t payloadLength = get32(buffer_.data() + 16);
    if (payloadLength > kV2MaxPayloadBytes) {
        clear();
        return FrameDecodeStatus::Oversized;
    }
    const std::size_t total =
        kV2HeaderBytes + static_cast<std::size_t>(payloadLength) +
        kV2TrailerBytes;
    if (buffer_.size() < total) return FrameDecodeStatus::Waiting;

    const std::uint32_t expected =
        get32(buffer_.data() + kV2HeaderBytes + payloadLength);
    const std::uint32_t actual = crc32(
        std::span(buffer_.data(), total - kV2TrailerBytes));
    if (expected != actual) {
        clear();
        return FrameDecodeStatus::IntegrityFailure;
    }
    try {
        V2Packet decoded;
        decoded.flags = buffer_[5];
        decoded.subsystemId = get16(buffer_.data() + 6);
        decoded.opcode = get16(buffer_.data() + 8);
        decoded.sequence = get32(buffer_.data() + 12);
        decoded.payload.assign(
            buffer_.begin() + static_cast<std::ptrdiff_t>(kV2HeaderBytes),
            buffer_.begin() +
                static_cast<std::ptrdiff_t>(total - kV2TrailerBytes));
        packet = std::move(decoded);
        buffer_.erase(buffer_.begin(),
                      buffer_.begin() + static_cast<std::ptrdiff_t>(total));
        return FrameDecodeStatus::Complete;
    } catch (...) {
        clear();
        return FrameDecodeStatus::Invalid;
    }
}

void PacketFramer::clear() noexcept {
    buffer_.clear();
}

}
