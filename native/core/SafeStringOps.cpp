#include <cmath>
#include <cstdlib>
#include "core/SafeStringOps.hpp"
#include <charconv>

namespace gb::core {

std::string_view SafeStringOps::trim(std::string_view value) noexcept {
    constexpr std::string_view whitespace{" \t\r\n\v\f\0", 7};
    const auto start = value.find_first_not_of(whitespace);
    if (start == std::string_view::npos) return {};
    const auto last = value.find_last_not_of(whitespace);
    return value.substr(start, last - start + 1);
}

std::vector<std::string_view> SafeStringOps::split(std::string_view value, char delimiter) {
    std::vector<std::string_view> parts;
    std::size_t offset = 0;
    while (offset <= value.size()) {
        const auto next = value.find(delimiter, offset);
        const auto end = next == std::string_view::npos ? value.size() : next;
        if (end != offset) parts.push_back(value.substr(offset, end - offset));
        if (next == std::string_view::npos) break;
        offset = next + 1;
    }
    return parts;
}

std::vector<std::pair<std::string_view, std::string_view>>
SafeStringOps::parseKeyValues(std::span<const std::uint8_t> payload) {
    std::vector<std::pair<std::string_view, std::string_view>> pairs;
    if (payload.empty()) return pairs;
    const std::string_view raw(
        reinterpret_cast<const char*>(payload.data()), payload.size());
    for (const auto part : split(raw, ';')) {
        const auto eq = part.find('=');
        if (eq == std::string_view::npos) continue;
        const auto key = trim(part.substr(0, eq));
        const auto value = trim(part.substr(eq + 1));
        if (!key.empty() && !value.empty()) pairs.emplace_back(key, value);
    }
    return pairs;
}

bool SafeStringOps::parseUnsigned(std::string_view value,
                                  std::uint64_t& result, int base) noexcept {
    value = trim(value);
    if (value.empty()) return false;
    std::uint64_t number{};
    const auto parsed = std::from_chars(value.data(), value.data() + value.size(),
                                         number, base);
    if (parsed.ec != std::errc{} || parsed.ptr != value.data() + value.size()) return false;
    result = number;
    return true;
}

bool SafeStringOps::parseSigned(std::string_view value,
                                std::int64_t& result, int base) noexcept {
    value = trim(value);
    if (value.empty()) return false;
    std::int64_t number{};
    const auto parsed = std::from_chars(value.data(), value.data() + value.size(),
                                         number, base);
    if (parsed.ec != std::errc{} || parsed.ptr != value.data() + value.size()) return false;
    result = number;
    return true;
}

std::string_view SafeStringOps::valueOf(
    const std::vector<std::pair<std::string_view, std::string_view>>& pairs,
    std::string_view key) noexcept {
    for (const auto& [name, value] : pairs)
        if (name == key) return value;
    return {};
}

bool SafeStringOps::parseDecimal(std::string_view value, double& result) {
    value = trim(value);
    if (value.empty() || value.size() > 32) return false;
    const std::string copy(value);
    char* end = nullptr;
    const double number = std::strtod(copy.c_str(), &end);
    if (end != copy.c_str() + copy.size() || !std::isfinite(number)) return false;
    result = number;
    return true;
}

std::string SafeStringOps::joinPath(std::string_view base, std::string_view child) {
    if (base.empty()) return std::string(child);
    if (child.empty()) return std::string(base);
    std::string combined(base);
    if (combined.back() == '/' && child.front() == '/') child.remove_prefix(1);
    else if (combined.back() != '/' && child.front() != '/') combined.push_back('/');
    combined.append(child);
    return combined;
}

}
