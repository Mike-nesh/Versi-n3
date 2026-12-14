#include "ipc/VpnMetricsClient.hpp"

#include "ipc/PacketFraming.hpp"

#include <atomic>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/un.h>
#include <unistd.h>

namespace gb::vpn {
namespace {

constexpr std::uint16_t kNetworkSubsystemId = 9;
constexpr std::uint16_t kPublishVpnMetricsOpcode = 8;
constexpr std::size_t kMaxControlPayloadBytes = 256;
std::atomic<std::uint32_t> sequence{1};

bool sendAll(int fd, const std::uint8_t* data, std::size_t length) noexcept {
    while (length > 0) {
        const auto sent = ::send(fd, data, length, MSG_NOSIGNAL);
        if (sent < 0 && errno == EINTR) continue;
        if (sent <= 0) return false;
        data += static_cast<std::size_t>(sent);
        length -= static_cast<std::size_t>(sent);
    }
    return true;
}

}  // namespace

bool publish_vpn_metrics(
    std::uint64_t packets,
    std::uint64_t bytes,
    std::uint64_t dropped,
    std::uint64_t refused,
    std::uint64_t upload_bytes,
    std::uint64_t download_bytes) noexcept {
    try {
        const std::string payload =
            "packets=" + std::to_string(packets) +
            ";bytes=" + std::to_string(bytes) +
            ";dropped=" + std::to_string(dropped) +
            ";refused=" + std::to_string(refused) +
            ";upload_bytes=" + std::to_string(upload_bytes) +
            ";download_bytes=" + std::to_string(download_bytes);
        if (payload.empty() || payload.size() > kMaxControlPayloadBytes) return false;

        const auto uid = static_cast<std::uint32_t>(::getuid());
        const std::string name = "gamebooster_master_v1_" + std::to_string(uid);
        if (name.size() + 1 > sizeof(sockaddr_un::sun_path)) return false;

        const int fd = ::socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (fd < 0) return false;

        timeval timeout{};
        timeout.tv_sec = 0;
        timeout.tv_usec = 150'000;
        static_cast<void>(::setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout)));
        static_cast<void>(::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)));

        sockaddr_un address{};
        address.sun_family = AF_UNIX;
        address.sun_path[0] = '\0';
        std::memcpy(address.sun_path + 1, name.data(), name.size());
        const auto address_length = static_cast<socklen_t>(
            offsetof(sockaddr_un, sun_path) + 1 + name.size());
        if (::connect(fd, reinterpret_cast<const sockaddr*>(&address), address_length) != 0) {
            ::close(fd);
            return false;
        }

        gb::ipc::V2Packet packet;
        packet.flags = 0;
        packet.subsystemId = kNetworkSubsystemId;
        packet.opcode = kPublishVpnMetricsOpcode;
        packet.sequence = sequence.fetch_add(1, std::memory_order_relaxed);
        if (packet.sequence == 0) {
            packet.sequence = sequence.fetch_add(1, std::memory_order_relaxed);
        }
        packet.payload.assign(payload.begin(), payload.end());
        const auto encoded = gb::ipc::PacketFramer::encode(packet);
        const bool sent = !encoded.empty() && sendAll(fd, encoded.data(), encoded.size());
        ::close(fd);
        return sent;
    } catch (...) {
        return false;
    }
}

}  // namespace gb::vpn
