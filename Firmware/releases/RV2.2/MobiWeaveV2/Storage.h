#pragma once
#include "Board.h"

namespace mw {
// One versioned NVS blob includes the group and all its phone registrations.
// Bytes, not the compiler's representation of integers, define this format.
struct Storage {
  uint8_t bytes[10 + sizeof(Settings)]{};
  void pack(uint32_t boot, const Settings& settings) {
    memcpy(bytes, "MW02", 4);
    put32(bytes + 4, boot);
    memcpy(bytes + 8, &settings, sizeof settings);
    put16(bytes + sizeof(bytes) - 2, crc16(bytes, sizeof(bytes) - 2));
  }
  bool unpack(uint32_t& boot, Settings& settings) const {
    if (memcmp(bytes, "MW02", 4) ||
        get16(bytes + sizeof(bytes) - 2) != crc16(bytes, sizeof(bytes) - 2))
      return false;
    Settings next{};
    memcpy(&next, bytes + 8, sizeof next);
    if (!get32(bytes + 4) || !next.valid())
      return false;
    boot = get32(bytes + 4);
    settings = next;
    return true;
  }
};
} // namespace mw
