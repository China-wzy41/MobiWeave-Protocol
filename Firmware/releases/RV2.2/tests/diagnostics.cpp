// Host-only fault injection. This directory is outside the Arduino sketch.
#ifdef NDEBUG
#undef NDEBUG  // These checks must execute even for an optimized host build.
#endif
#include "NvsDiag.h"
#include <cassert>

struct Fake {
  mw::Storage blob{};
  esp_err_t open = ESP_OK, read = ESP_OK, write = ESP_OK, commit = ESP_OK, verify = ESP_OK;
  size_t before = 134, after = 134;
  int flip = -1;
  unsigned writes = 0, commits = 0, reads = 0;
} db;

esp_err_t nvs_open(const char* name, int mode, nvs_handle_t* h) {
  assert(!strcmp(name, "mw-v2") && mode == NVS_READWRITE);
  *h = 42;
  return db.open;
}
esp_err_t nvs_get_blob(nvs_handle_t h, const char* key, void* out, size_t* len) {
  assert(h == 42 && !strcmp(key, "state"));
  const bool verify = db.commits != 0;
  const auto rc = verify ? db.verify : db.read;
  if (rc) return rc;
  const auto n = verify ? db.after : db.before;
  if (!out) {
    *len = n;
    return ESP_OK;
  }
  ++db.reads;
  if (*len < n) return ESP_ERR_NVS_INVALID_LENGTH;
  *len = n;
  memcpy(out, &db.blob, n);
  if (verify && db.flip >= 0)
    static_cast<unsigned char*>(out)[db.flip] ^= 1;
  return ESP_OK;
}
esp_err_t nvs_set_blob(nvs_handle_t h, const char* key, const void* in, size_t len) {
  assert(h == 42 && !strcmp(key, "state") && len == sizeof db.blob);
  ++db.writes;
  if (!db.write) memcpy(&db.blob, in, len);
  return db.write;
}
esp_err_t nvs_commit(nvs_handle_t h) {
  assert(h == 42 && db.writes == 1);
  ++db.commits;
  return db.commit;
}

unsigned checked = 0;
struct Offline final : mw::Platform {
  bool save(const mw::Settings&) override { assert(false); return false; }
  bool radio(const mw::Frame&) override { assert(false); return false; }
  bool notify(uint16_t, const uint8_t*, size_t) override { assert(false); return false; }
  void compare(uint16_t, bool) override {}
  void flushRx() override {}
  uint32_t randomWord() override { return 0; }
  void event(const char*, const mw::Key&, uint32_t, uint32_t) override {}
};
void reset(uint32_t boot = 1) {
  db = {};
  db.blob.pack(boot, {});
}
void run(const char* name, const char* fail, unsigned writes, unsigned commits,
         const char* detail = nullptr) {
  char text[1792]{};
  rvdiag::Trace t{text, sizeof text};
  mw::Settings cfg;
  uint32_t boot = 0;
  nvs_handle_t h = 0;
  bool ok = rvdiag::reserve(t, h, boot, cfg);
  assert(!t.truncated && ok == !fail);
  assert(db.writes == writes && db.commits == commits);
  assert(t.missing == (db.read == ESP_ERR_NVS_NOT_FOUND));
  if (fail) {
    assert(t.failure && !strcmp(fail, t.failure));
    assert(strstr(text, "DIAG FAIL step="));
    assert(!strstr(text, "identical=1"));
  } else {
    uint32_t saved = 0;
    mw::Settings restored;
    assert(!t.failure && strstr(text, "identical=1"));
    assert(db.blob.unpack(saved, restored) && saved == boot && !memcmp(&cfg, &restored, sizeof cfg));
    assert(boot == (t.missing ? 1u : 2u));
  }
  if (detail) assert(strstr(text, detail));
  printf("PASS %s\n", name);
  if (!strcmp(name, "readback-missing") || !strcmp(name, "normal")) printf("%s", text);
  ++checked;
}
void verifyReadOnly() {
  Offline io;
  mw::Board board(io);
  assert(board.begin(1, 42, {}, 0));
  auto check = [&](const char* name, const char* expected) {
    rvdiag::Trace t{nullptr, 0};
    assert(rvdiag::check(t, 42, board) == (expected == nullptr));
    assert(expected ? t.failure && !strcmp(expected, t.failure) : !t.failure);
    assert(!db.writes && !db.commits && board.net.bootId() == 1);
    ++checked;
    printf("PASS readonly-%s\n", name);
  };
  reset(); check("valid", nullptr);
  reset(); db.read = ESP_ERR_NVS_NOT_FOUND; check("missing", "READBACK");
  reset(); db.read = ESP_FAIL; check("read-error", "READBACK");
  reset(2); check("different-boot", "STATE_MISMATCH");
  reset(); db.blob.bytes[13] ^= 1; check("bad-crc", "OLD_CRC16");
  reset(); db.before = 80; check("short", "READBACK_LENGTH");
}
int main() {
  reset(); run("normal", nullptr, 1, 1, "previous=1");
  reset(); db.read = ESP_ERR_NVS_NOT_FOUND;
  run("missing-initial", nullptr, 1, 1, "WARN step=READ_OLD");
  reset(); mw::Settings cfg{};
  mw::put64(cfg.config, 1234); cfg.config[8] = cfg.config[9] = cfg.config[10] = 1;
  cfg.owner.bytes[0] = 17;
  db.blob.pack(1, cfg);
  run("configured", nullptr, 1, 1);
  assert(!memcmp(db.blob.bytes + 8, &cfg, sizeof cfg));
  reset(); db.open = ESP_FAIL; run("open", "OPEN", 0, 0);
  reset(); db.read = ESP_FAIL; run("read-old", "READ_OLD", 0, 0);
  reset(); db.before = 50; run("short-old", "OLD_LENGTH", 0, 0, "bytes=50");
  reset(); db.before = 150; run("long-old", "OLD_LENGTH", 0, 0, "actual=150");
  reset(); db.blob.bytes[0] ^= 1; run("magic", "OLD_MAGIC", 0, 0);
  reset(); db.blob.bytes[133] ^= 1; run("crc", "OLD_CRC16", 0, 0, "calculated=0x595E");
  reset(0); run("zero", "OLD_BOOT_ZERO", 0, 0);
  reset(UINT32_MAX); run("limit", "BOOT_LIMIT", 0, 0);
  reset(); cfg.config[9] = 2; db.blob.pack(1, cfg); run("config", "OLD_SETTINGS", 0, 0);
  reset(); db.write = ESP_FAIL; run("write", "SET_BLOB", 1, 0);
  reset(); db.commit = ESP_FAIL; run("commit", "COMMIT", 1, 1);
  reset(); db.read = ESP_ERR_NVS_NOT_FOUND; db.verify = ESP_FAIL;
  run("readback-esp-fail", "READBACK", 1, 1, "0xFFFFFFFF ESP_FAIL");
  reset(); db.verify = ESP_ERR_NVS_NOT_FOUND;
  run("readback-missing", "READBACK", 1, 1, "rc=0x1102 ESP_ERR_NVS_NOT_FOUND");
  reset(); db.read = db.verify = ESP_ERR_NVS_NOT_FOUND;
  run("both-missing", "READBACK", 1, 1, "WARN step=READ_OLD");
  reset(); db.after = 50; run("short-readback", "READBACK_LENGTH", 1, 1);
  reset(); db.after = 140; run("long-readback", "READBACK_LENGTH", 1, 1, "actual=140");
  reset(); db.flip = 0; run("compare-magic", "COMPARE", 1, 1, "offset=0 field=magic");
  reset(); db.flip = 4; run("compare-boot", "COMPARE", 1, 1, "offset=4 field=boot");
  reset(); db.flip = 8; run("compare-settings", "COMPARE", 1, 1, "offset=8 field=settings");
  reset(); db.flip = 133; run("compare-crc", "COMPARE", 1, 1, "offset=133 field=crc16");
  reset(); rvdiag::Trace invalid{nullptr, 0};
  assert(!rvdiag::save(invalid, 42, 1, cfg) && !strcmp(invalid.failure, "SAVE_SETTINGS"));
  assert(!db.writes); ++checked;
  reset(); rvdiag::Trace zero{nullptr, 0};
  assert(!rvdiag::save(zero, 42, 0, {}) && !strcmp(zero.failure, "SAVE_BOOT_ZERO"));
  assert(!db.writes); ++checked;
  reset(); rvdiag::Trace runtime{nullptr, 0};
  assert(rvdiag::save(runtime, 42, 3, {}) && !runtime.failure);
  assert(db.writes == 1 && db.commits == 1); ++checked;
  verifyReadOnly();
  printf("PASS %u diagnostic cases\n", checked);
}
