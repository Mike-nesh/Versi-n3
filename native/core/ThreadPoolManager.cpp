#include "core/ThreadPoolManager.hpp"
#include "core/NativeLogger.hpp"
#include <algorithm>
#include <chrono>
#include <memory>
#include <new>
#include <utility>

namespace gb::core {

ThreadPoolManager::ThreadPoolManager(std::size_t workerCount) {
    workerCount = std::clamp<std::size_t>(workerCount, 1, 17);
    workers_.reserve(workerCount);
    for (std::size_t index = 0; index < workerCount; ++index)
        workers_.emplace_back([this] { workerLoop(); });
}

ThreadPoolManager::~ThreadPoolManager() {
    stop();
}

bool ThreadPoolManager::submit(std::function<void()> task) {
    if (!task) return false;
    auto job = std::unique_ptr<Job>(new (std::nothrow) Job{std::move(task)});
    if (!job) return false;
    std::lock_guard guard(submissionMutex_);
    if (stopping_.load(std::memory_order_acquire)) return false;
    if (!queue_.tryPush(job.get())) return false;
    job.release();
    {
        std::lock_guard wakeGuard(waitMutex_);
    }
    wake_.notify_one();
    return true;
}

void ThreadPoolManager::stop() noexcept {
    {
        std::lock_guard guard(submissionMutex_);
        stopping_.store(true, std::memory_order_release);
    }
    {
        std::lock_guard wakeGuard(waitMutex_);
    }
    wake_.notify_all();
    for (auto& worker : workers_) {
        if (worker.joinable()) worker.join();
    }
    workers_.clear();
    Job* pending = nullptr;
    while (queue_.tryPop(pending)) delete pending;
}

std::size_t ThreadPoolManager::workerCount() const noexcept {
    return workers_.size();
}

void ThreadPoolManager::workerLoop() noexcept {
    for (;;) {
        Job* queued = nullptr;
        if (queue_.tryPop(queued)) {
            std::unique_ptr<Job> owned(queued);
            try {
                owned->callback();
            } catch (...) {
                NativeLogger::instance().write(
                    LogLevel::Error, "gb.pool", "worker callback failed");
            }
            continue;
        }
        if (stopping_.load(std::memory_order_acquire)) return;
        std::unique_lock lock(waitMutex_);
        wake_.wait_for(lock, std::chrono::milliseconds(100), [this] {
            return stopping_.load(std::memory_order_acquire) || !queue_.empty();
        });
    }
}

}
