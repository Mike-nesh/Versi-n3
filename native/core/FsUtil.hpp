#pragma once

#include <optional>
#include <string>
#include <string_view>

namespace gb::core::fsutil {

bool writeAll(int fd, std::string_view text) noexcept;
bool syncParent(std::string_view path);
bool trustedParent(std::string_view path);
std::optional<std::string> readSmallFile(const std::string& path);
bool exists(const std::string& path) noexcept;

}
