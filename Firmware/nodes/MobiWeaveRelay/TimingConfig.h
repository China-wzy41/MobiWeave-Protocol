#pragma once
#include <cstddef>
#include <cstdint>

namespace mw {
constexpr uint32_t kRadioBaud = 9600;
constexpr int kRadioRxPin = 18;
constexpr int kRadioTxPin = 17;
constexpr uint32_t kConsoleBaud = 115200;
constexpr uint32_t kLifetimeMs = 60000;
constexpr uint32_t kAckTimeoutMs = 2500;
constexpr uint32_t kRadioTurnaroundMs = 250;
constexpr uint32_t kRxQuietMs = 20;
constexpr uint32_t kOverhearGuardMs = 800;
constexpr uint32_t kStreamIdleMs = 1000;
constexpr uint32_t kRetryBackoffMs = 200;
constexpr uint8_t kMaxAttempts = 3;
constexpr uint32_t kForwardRetryDelayMs = 5000;
// Full immutable content is kept for exact duplicate/conflict checks. Never
// evict a live record to make room: a full cache returns BUSY explicitly.
constexpr size_t kCacheSlots = 256;
constexpr size_t kActiveSlots = 32;
constexpr size_t kAckQueueSlots = 16;
constexpr uint32_t kPhoneRetryMs = 250;
constexpr uint32_t kStatsPeriodMs = 5000;
constexpr uint32_t uartTimeMs(size_t length) {
  return static_cast<uint32_t>((length * 10000u + kRadioBaud - 1) / kRadioBaud);
}
static_assert(kActiveSlots <= kCacheSlots && kAckQueueSlots > 0);
}  // namespace mw
