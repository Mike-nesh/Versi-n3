#include <thread>
#include "ipc/LocalSocketServer.hpp"
#include "core/NativeLogger.hpp"
#include "ipc/PacketFraming.hpp"

#include <cerrno>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <sys/epoll.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/time.h>
#include <unistd.h>
#include <vector>

namespace gb::ipc {
namespace {

std::uint64_t monotonicSeconds() {
    return static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::seconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count());
}

bool readPeerCredentials(int fd, PeerCredentials& peer) noexcept {
    ucred native{};
    socklen_t size = sizeof(native);
    if (::getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &native, &size) != 0 ||
        size != sizeof(native) || native.pid <= 0) return false;
    peer.pid = static_cast<std::int32_t>(native.pid);
    peer.uid = static_cast<std::uint32_t>(native.uid);
    peer.gid = static_cast<std::uint32_t>(native.gid);
    return true;
}

bool allowedClient(const PeerCredentials& peer,
                   std::uint32_t authorizedAppUid) noexcept {
    return authorizedAppUid >= 10000 && peer.pid > 0 &&
           (peer.uid == authorizedAppUid || peer.uid == 0);
}

bool sameCredentials(const PeerCredentials& left,
                     const PeerCredentials& right) noexcept {
    return left.pid == right.pid && left.uid == right.uid &&
           left.gid == right.gid;
}

}

LocalSocketServer::LocalSocketServer(
    std::uint32_t expectedClientUid,
    core::ThreadPoolManager& workers,
    CommandDispatcher& dispatcher)
    : expectedClientUid_(expectedClientUid), workers_(workers),
      dispatcher_(dispatcher) {}

LocalSocketServer::~LocalSocketServer() {
    if (listeningSocket_ >= 0) {
        reactor_.unwatch(listeningSocket_);
        ::close(listeningSocket_);
    }
}

std::string LocalSocketServer::socketName(std::uint32_t uid) {

    return "gamebooster_master_v1_" + std::to_string(uid);
}

bool LocalSocketServer::run(const std::atomic<bool>& externalStop) {
    if (!reactor_.valid() || (::geteuid() != 0 && ::geteuid() != 2000) ||
        expectedClientUid_ < 10000) return false;
    const std::string name = socketName(expectedClientUid_);
    sockaddr_un address{};
    if (name.size() + 1 > sizeof(address.sun_path)) return false;
    listeningSocket_ = ::socket(
        AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (listeningSocket_ < 0) return false;
    address.sun_family = AF_UNIX;
    address.sun_path[0] = '\0';
    std::memcpy(address.sun_path + 1, name.data(), name.size());
    const auto addressLength = static_cast<socklen_t>(
        offsetof(sockaddr_un, sun_path) + 1 + name.size());
    if (::bind(listeningSocket_, reinterpret_cast<sockaddr*>(&address),
               addressLength) != 0 ||
        ::listen(listeningSocket_, 16) != 0) return false;

    if (!reactor_.watch(
            listeningSocket_, EPOLLIN | EPOLLET | EPOLLERR | EPOLLHUP,
            [this](int fd, std::uint32_t events) {
                acceptReady(fd, events);
            })) return false;

    startTimeSeconds_ = monotonicSeconds();
    const bool result = reactor_.run(externalStop);
    reactor_.unwatch(listeningSocket_);
    ::close(listeningSocket_);
    listeningSocket_ = -1;

    workers_.stop();
    return result;
}

void LocalSocketServer::acceptReady(int listeningSocket, std::uint32_t events) {
    if ((events & EPOLLIN) == 0) return;

    for (;;) {
        const int client = ::accept4(
            listeningSocket, nullptr, nullptr, SOCK_CLOEXEC);
        if (client < 0) {
            if (errno == EINTR) continue;
            if (errno == EAGAIN || errno == EWOULDBLOCK) return;
            if (errno == EMFILE || errno == ENFILE ||
                errno == ENOBUFS || errno == ENOMEM) {
                std::this_thread::sleep_for(std::chrono::milliseconds{100});
                if (!reactor_.modify(
                        listeningSocket, EPOLLIN | EPOLLET | EPOLLERR | EPOLLHUP)) {
                    core::NativeLogger::instance().write(
                        core::LogLevel::Error, "gb.socket", "listener re-arm failed");
                }
            }
            return;
        }

        PeerCredentials peer{};
        if (!readPeerCredentials(client, peer) ||
            !allowedClient(peer, expectedClientUid_)) {
            ::close(client);
            continue;
        }
        if (!workers_.submit([this, client, peer] {
                processClient(client, peer);
            })) {
            ::close(client);
        }
    }
}

void LocalSocketServer::processClient(
    int clientSocket, PeerCredentials acceptedPeer) noexcept {
    const timeval timeout{3, 0};
    if (::setsockopt(clientSocket, SOL_SOCKET, SO_RCVTIMEO,
                     &timeout, sizeof(timeout)) != 0 ||
        ::setsockopt(clientSocket, SOL_SOCKET, SO_SNDTIMEO,
                     &timeout, sizeof(timeout)) != 0) {
        ::close(clientSocket);
        return;
    }
    try {

        PeerCredentials current{};
        if (readPeerCredentials(clientSocket, current) &&
            sameCredentials(current, acceptedPeer) &&
            allowedClient(current, expectedClientUid_)) {
            IncomingFrame incoming;
            if (readTransportFrame(clientSocket, incoming)) {

                PeerCredentials atDispatch{};
                if (readPeerCredentials(clientSocket, atDispatch) &&
                    sameCredentials(atDispatch, acceptedPeer) &&
                    allowedClient(atDispatch, expectedClientUid_)) {
                    if (incoming.format == TransportFormat::GbmdV2) {

                        const auto reply = dispatcher_.dispatchV2Packet(
                            incoming.v2, atDispatch, expectedClientUid_);
                        if (reply) {
                            static_cast<void>(writeV2Frame(clientSocket, *reply));
                        }
                    } else {
                        const std::uint64_t now = monotonicSeconds();
                        const auto uptime = now >= startTimeSeconds_
                            ? now - startTimeSeconds_ : std::uint64_t{0};
                        const DispatchResult result = dispatcher_.dispatchPacket(
                            incoming.legacy, uptime, atDispatch, expectedClientUid_);
                        if (!result.reply.empty() &&
                            writeFrame(clientSocket, result.reply) && result.shutdown) {
                            stopRequested_.store(true, std::memory_order_release);
                            reactor_.requestStop();
                        }
                    }
                }
            }
        }
    } catch (...) {
        core::NativeLogger::instance().write(
            core::LogLevel::Warning, "gb.socket", "request processing rejected");
    }
    ::close(clientSocket);
}

}
