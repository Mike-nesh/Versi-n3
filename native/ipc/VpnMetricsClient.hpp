#pragma once

#include <cstdint>

namespace gb::vpn {

// Best-effort telemetry. This client never sends tuning or control operations.
[[nodiscard]] bool publish_vpn_metrics(
    std::uint64_t packets,
    std::uint64_t bytes,
    std::uint64_t dropped,
    std::uint64_t refused,
    std::uint64_t upload_bytes,
    std::uint64_t download_bytes) noexcept;

}  // namespace gb::vpn
