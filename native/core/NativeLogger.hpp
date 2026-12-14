#pragma once
#include <atomic>
#include <cstdint>
#include <mutex>
#include <string_view>

namespace gb::core {

enum class LogLevel : std::uint8_t {
    Debug,
    Info,
    Warning,
    Error
};

class NativeLogger final {
public:
    static NativeLogger& instance() noexcept;
    void setMinimumLevel(LogLevel level) noexcept;
    void setStderrEnabled(bool enabled) noexcept;
    void write(LogLevel level, std::string_view component,
               std::string_view message) noexcept;

private:
    NativeLogger() = default;
    std::atomic<LogLevel> minimum_{LogLevel::Info};
    std::atomic<bool> stderrEnabled_{false};
    std::mutex outputMutex_;
};

}
