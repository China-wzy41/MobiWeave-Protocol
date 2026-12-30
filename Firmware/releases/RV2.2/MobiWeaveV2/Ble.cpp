// Uses the board package's ESP-IDF NimBLE host. No external BLE library.
#include "Runtime.h"
#include <Arduino.h>
#include <array>
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "nimble/nimble_port.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include <mbedtls/sha256.h>
#include <mbedtls/platform_util.h>

extern "C" void ble_store_config_init(void);
extern "C" bool btInUse(void) { return true; }
static_assert(CONFIG_BT_NIMBLE_MAX_CONNECTIONS >= mw::Links &&
              CONFIG_BT_NIMBLE_MAX_BONDS >= mw::Links);
#if !CONFIG_BT_NIMBLE_NVS_PERSIST
#error NimBLE bond persistence is required
#endif

namespace hardware {
namespace {
using mw::Attr;
uint16_t txHandle;
const char* deviceName;
uint8_t addressType;
ble_npl_callout timer;
bool ready = false;
// Do not advertise during security negotiation. ESP-IDF must be able to
// update the controller's identity resolving list when it stores an IRK.
uint16_t securing = mw::NoLink;
mw::Time securityUntil = 0;
mw::Time nextAdvertise = 0;

// NimBLE uses reversed UUID byte order. 0002..0006 are the V2 service's
// provisioning, identity, clear, terminal and business capability suffixes.
constexpr ble_uuid128_t uart(uint8_t n) {
  return BLE_UUID128_INIT(0x9e, 0xca, 0xdc, 0x24, 0x0e, 0xe5, 0xa9, 0xe0, 0x93, 0xf3, 0xa3, 0xb5, n,
                          0, 0x40, 0x6e);
}
constexpr ble_uuid128_t control(uint8_t n) {
  return BLE_UUID128_INIT(n, 0x00, 0x97, 0x37, 0xa1, 0xe8, 0xf1, 0xbc, 0xa9, 0x41, 0xab, 0x6f, 0x01,
                          0x00, 0x27, 0xa1);
}
constexpr auto serviceId = uart(1);
constexpr ble_uuid128_t ids[] = {uart(2),    uart(3),    control(2), control(3),
                                 control(4), control(5), control(6)};

bool authenticated(uint16_t conn, ble_gap_conn_desc& desc) {
  return !ble_gap_conn_find(conn, &desc) && desc.sec_state.encrypted &&
         desc.sec_state.authenticated && desc.sec_state.bonded && desc.sec_state.key_size == 16;
}
bool verifyBond(uint16_t conn) {
  ble_gap_conn_desc desc{};
  if (!authenticated(conn, desc))
    return false;
  // Link a registration to the actual stored bond. A random OTA address can
  // rotate, and re-pairing the same MAC must not inherit the old phone's UUID.
  ble_store_key_sec key{};
  key.peer_addr = desc.peer_id_addr;
  key.peer_addr.type &= 1; // PUBLIC_ID / RANDOM_ID -> PUBLIC / RANDOM
  ble_store_value_sec sec{};
  uint8_t digest[32]{};
  bool ok = !ble_store_read_our_sec(&key, &sec) && sec.ltk_present && sec.sc && sec.authenticated &&
            sec.key_size == 16 && !mbedtls_sha256(sec.ltk, 16, digest, 0);
  mw::Id token;
  if (ok)
    memcpy(token.bytes, digest, sizeof token.bytes);
  mbedtls_platform_zeroize(&sec, sizeof sec);
  mbedtls_platform_zeroize(digest, sizeof digest);
  return ok && board.secure(conn, token);
}
int access(uint16_t conn, uint16_t, ble_gatt_access_ctxt* ctx, void* arg) {
  Attr attr = Attr(uintptr_t(arg));
  uint8_t data[mw::RecordMax + 6];
  if (ctx->op == BLE_GATT_ACCESS_OP_READ_CHR) {
    size_t n = 0;
    auto status = board.read(conn, attr, data, n, nowMs());
    if (status != mw::Att::Ok)
      return int(status);
    return os_mbuf_append(ctx->om, data, n) ? BLE_ATT_ERR_INSUFFICIENT_RES : 0;
  }
  if (ctx->op != BLE_GATT_ACCESS_OP_WRITE_CHR)
    return BLE_ATT_ERR_WRITE_NOT_PERMITTED;
  if (!verifyBond(conn)) {
    board.insecure(conn);
    return BLE_ATT_ERR_INSUFFICIENT_AUTHEN;
  }
  size_t n = OS_MBUF_PKTLEN(ctx->om);
  // Pass oversized writes to the length checks to abandon any partial RX.
  if (n <= sizeof data && os_mbuf_copydata(ctx->om, 0, n, data))
    return BLE_ATT_ERR_UNLIKELY;
  board.mtu(conn, ble_att_mtu(conn));
  return int(board.write(conn, attr, data, n, nowMs()));
}
const auto characteristics = [] {
  std::array<ble_gatt_chr_def, 8> list{};
  constexpr auto write =
      BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_ENC | BLE_GATT_CHR_F_WRITE_AUTHEN;
  constexpr auto read = BLE_GATT_CHR_F_READ;
  constexpr unsigned flags[] = {write, BLE_GATT_CHR_F_NOTIFY, read | write, read, write, write,
                                read};
  for (size_t i = 0; i < 7; ++i) {
    auto& c = list[i];
    c.uuid = &ids[i].u;
    c.access_cb = access;
    c.arg = reinterpret_cast<void*>(i);
    c.flags = flags[i];
  }
  list[size_t(Attr::Tx)].val_handle = &txHandle;
  return list;
}();
const auto services = [] {
  std::array<ble_gatt_svc_def, 2> list{};
  list[0].type = BLE_GATT_SVC_TYPE_PRIMARY;
  list[0].uuid = &serviceId.u;
  list[0].characteristics = characteristics.data();
  return list;
}();
void endLink(uint16_t conn) { ble_gap_terminate(conn, BLE_ERR_REM_USER_CONN_TERM); }
int gap(ble_gap_event* e, void*) {
  switch (e->type) {
  case BLE_GAP_EVENT_CONNECT: {
    nextAdvertise = nowMs() + 200;
    if (e->connect.status)
      break;
    auto h = e->connect.conn_handle;
    if (!board.open(h)) {
      endLink(h);
      break;
    }
    securing = h;
    securityUntil = nowMs() + mw::GrantMs;
    int rc = ble_gap_security_initiate(h);
    if (rc && rc != BLE_HS_EALREADY) {
      port.event("SECURITY_START_FAIL", {}, h, rc);
      endLink(h);
    }
    break;
  }
  case BLE_GAP_EVENT_DISCONNECT:
    if (e->disconnect.conn.conn_handle == securing)
      securing = mw::NoLink;
    board.close(e->disconnect.conn.conn_handle);
    nextAdvertise = nowMs() + 200;
    break;
  case BLE_GAP_EVENT_PASSKEY_ACTION: {
    auto h = e->passkey.conn_handle;
    if (e->passkey.params.action != BLE_SM_IOACT_NUMCMP) {
      endLink(h);
      break;
    }
    if (!board.requestPair(h, nowMs())) {
      port.compare(h, false);
      break;
    }
    securityUntil = nowMs() + mw::GrantMs;
    port.event("COMPARE_6_DIGITS", {}, h, e->passkey.params.numcmp);
    break;
  }
  case BLE_GAP_EVENT_REPEAT_PAIRING:
    // Do not allow silent replacement of a stored bond.
    return BLE_GAP_REPEAT_PAIRING_IGNORE;
  case BLE_GAP_EVENT_ENC_CHANGE: {
    auto h = e->enc_change.conn_handle;
    if (h == securing)
      securing = mw::NoLink;
    nextAdvertise = nowMs() + 200;
    if (e->enc_change.status || !verifyBond(h)) {
      port.event("BOND_FAILED", {}, h, e->enc_change.status);
      board.insecure(h);
      endLink(h);
    } else
      port.event("BOND_READY", {}, h);
    break;
  }
  case BLE_GAP_EVENT_PARING_COMPLETE:
    port.event("PAIR_STATUS", {}, e->pairing_complete.conn_handle, e->pairing_complete.status);
    if (e->pairing_complete.status) {
      board.insecure(e->pairing_complete.conn_handle);
      endLink(e->pairing_complete.conn_handle);
    }
    break;
  case BLE_GAP_EVENT_SUBSCRIBE:
    if (e->subscribe.attr_handle == txHandle)
      board.subscribe(e->subscribe.conn_handle, e->subscribe.cur_notify);
    break;
  case BLE_GAP_EVENT_MTU:
    board.mtu(e->mtu.conn_handle, e->mtu.value);
    break;
  case BLE_GAP_EVENT_ADV_COMPLETE:
    nextAdvertise = nowMs() + 200;
    break;
  }
  return 0;
}
void advertise() {
  if (!ready || securing != mw::NoLink || !board.hasSpace() || nowMs() < nextAdvertise ||
      ble_gap_adv_active())
    return;
  nextAdvertise = nowMs() + 1000;
  ble_hs_adv_fields ad{}, scan{};
  ad.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
  ad.uuids128 = const_cast<ble_uuid128_t*>(&serviceId);
  ad.num_uuids128 = 1;
  ad.uuids128_is_complete = 1;
  scan.name = (uint8_t*)deviceName;
  scan.name_len = strlen(deviceName);
  scan.name_is_complete = 1;
  ble_gap_adv_params params{};
  params.conn_mode = BLE_GAP_CONN_MODE_UND;
  params.disc_mode = BLE_GAP_DISC_MODE_GEN;
  int rc = ble_hs_util_ensure_addr(0);
  if (!rc)
    rc = ble_hs_id_infer_auto(0, &addressType);
  if (!rc)
    rc = ble_gap_adv_set_fields(&ad);
  if (!rc)
    rc = ble_gap_adv_rsp_set_fields(&scan);
  if (!rc)
    rc = ble_gap_adv_start(addressType, nullptr, BLE_HS_FOREVER, &params, gap, nullptr);
  port.event(rc ? "ADV_RETRY" : "ADVERTISING", {}, rc);
}
void pump(ble_npl_event*) {
  service();
  if (securing != mw::NoLink && nowMs() >= securityUntil) {
    endLink(securing);
    securing = mw::NoLink;
  }
  if (ble_hs_synced())
    advertise();
  if (ble_npl_callout_reset(&timer, ble_npl_time_ms_to_ticks32(10)))
    port.event("TIMER_FAILED");
}
void reset(int reason) {
  ready = false;
  securing = mw::NoLink;
  board.closeAll();
  port.event("BLE_RESET", {}, reason);
}
void synced() {
  ready = true;
  nextAdvertise = 0;
  advertise();
}
void host(void*) {
  nimble_port_run();
  vTaskDelete(nullptr);
}
} // namespace

bool bleReady() { return ready && ble_hs_synced(); }

void EspPort::compare(uint16_t conn, bool allow) {
  ble_sm_io io{};
  io.action = BLE_SM_IOACT_NUMCMP;
  io.numcmp_accept = allow;
  int rc = ble_sm_inject_io(conn, &io);
  if (rc || !allow)
    endLink(conn);
}
bool EspPort::notify(uint16_t conn, const uint8_t* p, size_t n) {
  ble_gap_conn_desc d{};
  if (!authenticated(conn, d) || n + 3 > ble_att_mtu(conn))
    return false;
  auto* packet = ble_hs_mbuf_from_flat(p, n);
  // NimBLE consumes the mbuf even if notify_custom returns an error.
  return packet && !ble_gatts_notify_custom(conn, txHandle, packet);
}
void eraseBonds() {
  // ble_gap_unpair can return EBUSY while advertising. Clear only the
  // Bluetooth store. Never erase the NVS partition or reset boot counters.
  if (ble_gap_adv_active() && ble_gap_adv_stop()) {
    port.event("UNPAIR_BUSY");
    return;
  }
  board.closeAll();
  ble_addr_t peers[mw::Links]{};
  int count = 0;
  int rc = ble_store_util_bonded_peers(peers, &count, mw::Links);
  if (!rc)
    for (int i = 0; i < count; ++i)
      if (ble_gap_unpair(&peers[i]))
        ++rc;
  int left = 0;
  if (ble_store_util_bonded_peers(peers, &left, mw::Links) || left)
    ++rc;
  port.event(rc ? "UNPAIR_ERROR" : "BONDS_CLEARED", {}, count, rc);
  // Return to the host queue, give the console time to drain and reboot.
  ready = false;
  restartSoon();
}
bool startBle(const char* name) {
  deviceName = name;
  if (nimble_port_init() != ESP_OK)
    return false;
  ble_svc_gap_init();
  ble_svc_gatt_init();
  ble_hs_cfg.reset_cb = reset;
  ble_hs_cfg.sync_cb = synced;
  ble_hs_cfg.sm_io_cap = BLE_SM_IO_CAP_DISP_YES_NO;
  ble_hs_cfg.sm_bonding = 1;
  ble_hs_cfg.sm_mitm = 1;
  ble_hs_cfg.sm_sc = 1;
  ble_hs_cfg.sm_sc_only = 1;
  ble_hs_cfg.sm_our_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
  ble_hs_cfg.sm_their_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
  ble_store_config_init();
  if (ble_svc_gap_device_name_set(name) || ble_att_set_preferred_mtu(247) ||
      ble_gatts_count_cfg(services.data()) || ble_gatts_add_svcs(services.data()) ||
      ble_npl_callout_init(&timer, nimble_port_get_dflt_eventq(), pump, nullptr) ||
      ble_npl_callout_reset(&timer, ble_npl_time_ms_to_ticks32(20)))
    return false;
  // Use a larger stack than the default host task for NVS commits and crypto.
  return xTaskCreatePinnedToCore(host, "mw_host", 12288, nullptr, configMAX_PRIORITIES - 4, nullptr,
                                 CONFIG_BT_NIMBLE_PINNED_TO_CORE) == pdPASS;
}
} // namespace hardware
