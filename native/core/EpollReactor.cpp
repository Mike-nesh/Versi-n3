#include "core/EpollReactor.hpp"
#include <array>
#include <cerrno>
#include <cstdint>
#include <sys/epoll.h>
#include <sys/eventfd.h>
#include <unistd.h>
#include <utility>

namespace gb::core {

EpollReactor::EpollReactor() {
    epollFd_ = ::epoll_create1(EPOLL_CLOEXEC);
    if (epollFd_ < 0) return;
    wakeFd_ = ::eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (wakeFd_ < 0) return;
    epoll_event event{};
    event.events = EPOLLIN;
    event.data.fd = wakeFd_;
    if (::epoll_ctl(epollFd_, EPOLL_CTL_ADD, wakeFd_, &event) < 0) {
        ::close(wakeFd_);
        wakeFd_ = -1;
    }
}

EpollReactor::~EpollReactor() {
    requestStop();
    if (wakeFd_ >= 0) ::close(wakeFd_);
    if (epollFd_ >= 0) ::close(epollFd_);
}

bool EpollReactor::valid() const noexcept {
    return wakeFd_ >= 0 && epollFd_ >= 0;
}

bool EpollReactor::watch(int fd, std::uint32_t events, EventHandler handler) {
    if (!valid() || fd < 0 || !handler || fd == wakeFd_) return false;
    std::lock_guard guard(handlersMutex_);
    if (handlers_.contains(fd)) return false;
    epoll_event value{};
    value.events = events;
    value.data.fd = fd;
    if (::epoll_ctl(epollFd_, EPOLL_CTL_ADD, fd, &value) != 0) return false;
    handlers_.emplace(fd, std::move(handler));
    return true;
}

bool EpollReactor::modify(int fd, std::uint32_t events) {
    std::lock_guard guard(handlersMutex_);
    if (!handlers_.contains(fd)) return false;
    epoll_event value{};
    value.events = events;
    value.data.fd = fd;
    return ::epoll_ctl(epollFd_, EPOLL_CTL_MOD, fd, &value) == 0;
}

void EpollReactor::unwatch(int fd) noexcept {
    std::lock_guard guard(handlersMutex_);
    handlers_.erase(fd);
    if (epollFd_ >= 0) ::epoll_ctl(epollFd_, EPOLL_CTL_DEL, fd, nullptr);
}

void EpollReactor::requestStop() noexcept {
    stopping_.store(true, std::memory_order_release);
    if (wakeFd_ < 0) return;
    std::uint64_t value = 1;
    const auto ignored = ::write(wakeFd_, &value, sizeof(value));
    static_cast<void>(ignored);
}

bool EpollReactor::run(const std::atomic<bool>& shutdownRequested) {
    if (!valid()) return false;
    std::array<epoll_event, 16> events{};
    while (!stopping_.load(std::memory_order_acquire) &&
           !shutdownRequested.load(std::memory_order_acquire)) {
        const int count = ::epoll_wait(epollFd_, events.data(),
                                        static_cast<int>(events.size()), 1000);
        if (count < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        for (int index = 0; index < count; ++index) {
            const auto& event = events[static_cast<std::size_t>(index)];
            if (event.data.fd == wakeFd_) {
                std::uint64_t value{};
                while (::read(wakeFd_, &value, sizeof(value)) > 0) {}
                continue;
            }
            EventHandler handler;
            {
                std::lock_guard guard(handlersMutex_);
                const auto iterator = handlers_.find(event.data.fd);
                if (iterator != handlers_.end()) handler = iterator->second;
            }
            if (handler) {
                try { handler(event.data.fd, event.events); }
                catch (...) { return false; }
            }
        }
    }
    return true;
}

}
