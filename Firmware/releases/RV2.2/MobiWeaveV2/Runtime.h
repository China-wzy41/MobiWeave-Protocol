#pragma once
#include "Board.h"

namespace hardware {
mw::Time nowMs();
class EspPort final : public mw::Platform {
public:
  bool save(const mw::Settings& next) override;
  uint32_t randomWord() override;
  bool radio(const mw::Frame& f) override;
  void event(const char* name, const mw::Key& key = {}, uint32_t a = 0, uint32_t b = 0) override;
  void flushRx() override;
  bool notify(uint16_t conn, const uint8_t* p, size_t n) override;
  void compare(uint16_t conn, bool allow) override;
};
extern EspPort port;
extern mw::Board board;

bool startBle(const char* name);
bool bleReady();
void eraseBonds();
void restartSoon();
void service();
} // namespace hardware
