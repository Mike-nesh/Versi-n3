#include "core/NativeLogger.hpp"
#include <cstdio>
#include <string>
#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace gb::core {

NativeLogger& NativeLogger::instance() noexcept {
    static NativeLogger logger;
    return logger;
}

void NativeLogger::setMinimumLevel(LogLevel level) noexcept {
    minimum_.store(level, std::memory_order_relaxed);
}

void NativeLogger::setStderrEnabled(bool enabled) noexcept {
    stderrEnabled_.store(enabled, std::memory_order_relaxed);
}

void NativeLogger::write(LogLevel level, std::string_view component,
                         std::string_view message) noexcept {
    if (static_cast<std::uint8_t>(level) <
        static_cast<std::uint8_t>(minimum_.load(std::memory_order_relaxed))) return;
    try {
        const std::string tag(component);
        const std::string value(message);
        std::lock_guard guard(outputMutex_);
#ifdef __ANDROID__
        int priority = ANDROID_LOG_INFO;
        if (level == LogLevel::Debug) priority = ANDROID_LOG_DEBUG;
        if (level == LogLevel::Warning) priority = ANDROID_LOG_WARN;
        if (level == LogLevel::Error) priority = ANDROID_LOG_ERROR;
        __android_log_write(priority, tag.c_str(), value.c_str());
#endif
        if (stderrEnabled_.load(std::memory_order_relaxed)) {
            std::fprintf(stderr, "[%s] %s\n", tag.c_str(), value.c_str());
            std::fflush(stderr);
        }
    } catch (...) {
    }
}

}
