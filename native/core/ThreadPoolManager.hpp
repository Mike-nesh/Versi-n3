#pragma once
#include "core/LockFreeRingBuffer.hpp"
#include <atomic>
#include <condition_variable>
#include <cstddef>
#include <functional>
#include <mutex>
#include <thread>
#include <vector>

namespace gb::core {

class ThreadPoolManager final {
public:
    explicit ThreadPoolManager(std::size_t workerCount);
    ~ThreadPoolManager();
    ThreadPoolManager(const ThreadPoolManager&) = delete;
    ThreadPoolManager& operator=(const ThreadPoolManager&) = delete;
    [[nodiscard]] bool submit(std::function<void()> task);
    void stop() noexcept;
    [[nodiscard]] std::size_t workerCount() const noexcept;

private:
    struct Job {
        std::function<void()> callback;
    };

    void workerLoop() noexcept;

    LockFreeRingBuffer<Job*, 128> queue_{};
    std::vector<std::thread> workers_;
    std::atomic<bool> stopping_{false};
    std::mutex submissionMutex_;
    std::mutex waitMutex_;
    std::condition_variable wake_;
};

}
