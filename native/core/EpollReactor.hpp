#pragma once
#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <unordered_map>

namespace gb::core {

class EpollReactor final {
public:
    using EventHandler = std::function<void(int, std::uint32_t)>;

    EpollReactor();
    ~EpollReactor();
    EpollReactor(const EpollReactor&) = delete;
    EpollReactor& operator=(const EpollReactor&) = delete;

    [[nodiscard]] bool valid() const noexcept;
    [[nodiscard]] bool watch(int fd, std::uint32_t events, EventHandler handler);
    [[nodiscard]] bool modify(int fd, std::uint32_t events);
    void unwatch(int fd) noexcept;
    [[nodiscard]] bool run(const std::atomic<bool>& shutdownRequested);
    void requestStop() noexcept;

private:
    int epollFd_{-1};
    int wakeFd_{-1};
    std::atomic<bool> stopping_{false};
    std::mutex handlersMutex_;
    std::unordered_map<int, EventHandler> handlers_;
};

}
