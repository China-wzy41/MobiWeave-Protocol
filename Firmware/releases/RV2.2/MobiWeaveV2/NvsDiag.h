#pragma once

#include "Storage.h"
#include <esp_err.h>
#include <nvs.h>
#include <cstdarg>
#include <cstdio>

namespace rvdiag {

// Keep only a text report in RAM. In particular, do not save logs to the NVS
// partition under test. A null buffer collects just the first runtime failure.
struct Trace {
  char* buffer;
  size_t capacity;
  size_t used = 0;
  const char* failure = nullptr;
  esp_err_t error = ESP_OK;
  bool missing = false;
  bool truncated = false;

  void line(const char* format, ...) {
    if (!buffer || truncated)
      return;
    va_list args;
    va_start(args, format);
    const int n = vsnprintf(buffer + used, capacity - used, format, args);
    va_end(args);
    if (n < 0 || size_t(n) >= capacity - used) {
      truncated = true;
      return;
    }
    used += size_t(n);
  }

  bool fail(const char* stage, esp_err_t rc = ESP_OK) {
    if (!failure) {
      failure = stage;
      error = rc;
      if (rc == ESP_OK)
        line("DIAG FAIL step=%s check=local\n", stage);
      else
        line("DIAG FAIL step=%s rc=0x%04X %s\n", stage, unsigned(rc), esp_err_to_name(rc));
    }
    return false;
  }

  bool result(const char* stage, esp_err_t rc) {
    if (rc != ESP_OK)
      return fail(stage, rc);
    line("DIAG OK step=%s\n", stage);
    return true;
  }
};

static_assert(sizeof(mw::Storage) == 134, "Unexpected V2 record size");

// The original firmware reads directly into a 134-byte buffer. A size-only
// lookup is needed only on INVALID_LENGTH, where len may be unchanged.
inline bool readRecord(Trace& t, nvs_handle_t handle, mw::Storage& record, bool verify) {
  const char* step = verify ? "READBACK" : "READ_OLD";
  const char* lengthStep = verify ? "READBACK_LENGTH" : "OLD_LENGTH";
  size_t len = sizeof record;
  const esp_err_t rc = nvs_get_blob(handle, "state", &record, &len);
  if (!verify && rc == ESP_ERR_NVS_NOT_FOUND) {
    t.missing = true;
    t.line("DIAG WARN step=READ_OLD rc=0x%04X ESP_ERR_NVS_NOT_FOUND next=1\n", unsigned(rc));
    return true;  // Original blank-board path, never allowed for readback.
  }
  if (rc == ESP_ERR_NVS_INVALID_LENGTH) {
    size_t actual = 0;
    const auto sizeRc = nvs_get_blob(handle, "state", nullptr, &actual);
    if (sizeRc == ESP_OK)
      t.line("DIAG length expected=%u actual=%u\n", unsigned(sizeof record), unsigned(actual));
    else
      t.line("DIAG length expected=%u actual=unknown size_rc=0x%04X\n",
             unsigned(sizeof record), unsigned(sizeRc));
    return t.fail(lengthStep, rc);
  }
  if (rc != ESP_OK)
    return t.fail(step, rc);
  t.line("DIAG OK step=%s bytes=%u expected=%u\n", step, unsigned(len), unsigned(sizeof record));
  if (len != sizeof record)
    return t.fail(lengthStep);
  return true;
}

// Keep the original validation authoritative. Only diagnose why it rejected
// a record. Never print the record, IDs of phones or Bluetooth credentials.
inline bool decodeOld(Trace& t, const mw::Storage& record, uint32_t& boot,
                      mw::Settings& settings) {
  if (record.unpack(boot, settings)) {
    t.line("DIAG OK step=UNPACK magic=MW02 crc16=OK settings=OK previous=%lu\n",
           (unsigned long)boot);
    return true;
  }
  const auto* p = record.bytes;
  if (memcmp(p, "MW02", 4))
    return t.fail("OLD_MAGIC");
  const size_t n = sizeof record.bytes - 2;
  const uint16_t stored = mw::get16(p + n), calculated = mw::crc16(p, n);
  if (stored != calculated) {
    t.line("DIAG crc16 stored=0x%04X calculated=0x%04X\n", unsigned(stored), unsigned(calculated));
    return t.fail("OLD_CRC16");
  }
  return t.fail(mw::get32(p + 4) == 0 ? "OLD_BOOT_ZERO" : "OLD_SETTINGS");
}

inline bool save(Trace& t, nvs_handle_t handle, uint32_t boot, const mw::Settings& next) {
  if (!boot)
    return t.fail("SAVE_BOOT_ZERO");
  if (!next.valid())
    return t.fail("SAVE_SETTINGS");
  mw::Storage data, readback;
  data.pack(boot, next);
  t.line("DIAG OK step=PACK boot=%lu bytes=%u\n", (unsigned long)boot, unsigned(sizeof data));
  if (!t.result("SET_BLOB", nvs_set_blob(handle, "state", &data, sizeof data)))
    return false;
  if (!t.result("COMMIT", nvs_commit(handle)))
    return false;
  if (!readRecord(t, handle, readback, true))
    return false;
  for (size_t i = 0; i < sizeof data.bytes; ++i) {
    if (data.bytes[i] == readback.bytes[i])
      continue;
    const char* field = i < 4 ? "magic" : i < 8 ? "boot" :
                        i < sizeof data.bytes - 2 ? "settings" : "crc16";
    t.line("DIAG first_difference offset=%u field=%s\n", unsigned(i), field);
    return t.fail("COMPARE");
  }
  t.line("DIAG OK step=COMPARE identical=1\n");
  return true;
}

// A console check must never initialize missing data or advance the boot counter.
inline bool check(Trace& t, nvs_handle_t handle, const mw::Board& board) {
  mw::Storage record;
  mw::Settings settings;
  uint32_t boot = 0;
  if (!readRecord(t, handle, record, true) || !decodeOld(t, record, boot, settings))
    return false;
  return board.matchesStored(boot, settings) || t.fail("STATE_MISMATCH");
}

inline bool reserve(Trace& t, nvs_handle_t& handle, uint32_t& boot, mw::Settings& settings) {
  if (!t.result("OPEN", nvs_open("mw-v2", NVS_READWRITE, &handle)))
    return false;
  mw::Storage record;
  if (!readRecord(t, handle, record, false))
    return false;
  if (!t.missing && !decodeOld(t, record, boot, settings))
    return false;
  if (boot == UINT32_MAX)
    return t.fail("BOOT_LIMIT");
  ++boot;
  return save(t, handle, boot, settings);
}

} // namespace rvdiag
