#include "core/FsUtil.hpp"

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <array>
#include <cerrno>
#include <cstddef>

namespace gb::core::fsutil {

bool writeAll(int fd, std::string_view text) noexcept {
    while (!text.empty()) {
        const ssize_t amount = ::write(fd, text.data(), text.size());
        if (amount < 0 && errno == EINTR) continue;
        if (amount <= 0) return false;
        text.remove_prefix(static_cast<std::size_t>(amount));
    }
    return true;
}

bool syncParent(std::string_view path) {
    const auto slash = path.rfind('/');
    if (slash == std::string_view::npos) return false;
    const int fd = ::open(std::string(path.substr(0, slash)).c_str(),
                          O_DIRECTORY | O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    const bool okay = ::fsync(fd) == 0;
    ::close(fd);
    return okay;
}

bool trustedParent(std::string_view path) {
    const auto slash = path.rfind('/');
    if (slash == std::string_view::npos) return false;
    const int fd = ::open(std::string(path.substr(0, slash)).c_str(),
                          O_DIRECTORY | O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    struct stat info {};
    const bool okay = ::fstat(fd, &info) == 0 && S_ISDIR(info.st_mode) &&
                      info.st_uid == ::geteuid() && (info.st_mode & 0022) == 0;
    ::close(fd);
    return okay;
}

std::optional<std::string> readSmallFile(const std::string& path) {
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return std::nullopt;
    std::string data;
    std::array<char, 1024> buffer{};
    bool valid = true;
    for (;;) {
        const ssize_t amount = ::read(fd, buffer.data(), buffer.size());
        if (amount < 0 && errno == EINTR) continue;
        if (amount < 0) valid = false;
        if (amount <= 0) break;
        data.append(buffer.data(), static_cast<std::size_t>(amount));
        if (data.size() > 16384) { valid = false; break; }
    }
    ::close(fd);
    if (!valid) return std::nullopt;
    return data;
}

bool exists(const std::string& path) noexcept {
    struct stat info {};
    return ::stat(path.c_str(), &info) == 0;
}

}
