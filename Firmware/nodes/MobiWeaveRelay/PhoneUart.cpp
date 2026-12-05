#include "PhoneUart.h"

#include <Arduino.h>
#include <atomic>
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include "NetworkConfig.h"
#include "Diagnostics.h"

// Exported by the NimBLE store in the ESP32 board package.
extern "C" void ble_store_config_init(void);

// Arduino checks this during initArduino(), before setup(). The direct
// NimBLE API does not mark Bluetooth as used on the Arduino side.
#if __has_include(<esp32-hal-alloc-ble-mem.h>)
extern "C" bool bleInUse(void) {
#else
extern "C" bool btInUse(void) {
#endif
  return config::local.bleName != nullptr;
}

namespace phone {
namespace {
constexpr const char* kBleName=config::local.bleName ? config::local.bleName : "MobiWeave";

// NimBLE stores 128-bit UUIDs in little-endian byte order.
constexpr ble_uuid128_t uartUuid(uint8_t n) {
  return BLE_UUID128_INIT(0x9e,0xca,0xdc,0x24,0x0e,0xe5,0xa9,0xe0,
                          0x93,0xf3,0xa3,0xb5,n,0x00,0x40,0x6e);
}
constexpr auto serviceId = uartUuid(1);
constexpr auto rxId = uartUuid(2);
constexpr auto txId = uartUuid(3);
constexpr ble_uuid128_t destId = BLE_UUID128_INIT(0x01,0x00,0x97,0x37,0xa1,0xe8,0xf1,0xbc,
                                                  0xa9,0x41,0xab,0x6f,0x01,0x00,0x27,0xa1);
Submit submitMessage;
std::atomic<uint16_t> selected{config::local.defaultPeer};
uint16_t txHandle;
std::atomic<uint16_t> subscriber{BLE_HS_CONN_HANDLE_NONE};
uint8_t addressType;
std::atomic<uint16_t> connection{BLE_HS_CONN_HANDLE_NONE};
std::atomic<uint16_t> negotiatedMtu{23};
std::atomic<bool> initialized{false}, advertising{false};
bool advertisingConfigured=false;
ble_npl_callout advertisingTimer;
constexpr uint32_t kAdvRetryDelayMs = 200;
unsigned advAttempts;

int access(uint16_t, uint16_t, ble_gatt_access_ctxt* ctx, void*) {
  if (ble_uuid_cmp(ctx->chr->uuid, &destId.u) == 0) {
    const uint16_t peer=selected.load();
    uint8_t le[] = {uint8_t(peer), uint8_t(peer >> 8)};
    if (ctx->op == BLE_GATT_ACCESS_OP_READ_CHR) {
      return os_mbuf_append(ctx->om, le, sizeof(le)) ? BLE_ATT_ERR_INSUFFICIENT_RES : 0;
    }
    if (OS_MBUF_PKTLEN(ctx->om) != 2 || os_mbuf_copydata(ctx->om, 0, 2, le)) {
      diag::event("BLE_DEST_REJECT","reason=BAD_LENGTH");
      return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    }
    uint16_t dest = le[0] | (uint16_t(le[1]) << 8);
    if (!config::reachablePhone(dest)) {
      diag::event("BLE_DEST_REJECT","reason=NO_ROUTE dst=%u",dest);
      return BLE_ATT_ERR_VALUE_NOT_ALLOWED;
    }
    selected = dest;
    diag::event("BLE_DEST_CHANGED","dst=%u",dest);
    return 0;
  }

  if (ctx->op != BLE_GATT_ACCESS_OP_WRITE_CHR) return BLE_ATT_ERR_READ_NOT_PERMITTED;
  const uint16_t length = OS_MBUF_PKTLEN(ctx->om);
  uint8_t bytes[mw::kFrameMax];
  if (length > sizeof(bytes)) {
    diag::event("BLE_WRITE_REJECT","reason=BAD_LENGTH bytes=%u max=%u",length,unsigned(sizeof(bytes)));
    return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
  }
  if (os_mbuf_copydata(ctx->om, 0, length, bytes)) {
    diag::event("BLE_WRITE_REJECT","reason=MBUF_COPY"); return BLE_ATT_ERR_UNLIKELY;
  }

  uint16_t destination = selected.load();
  uint8_t payloadType = 1;
  const uint8_t* payload = bytes;
  size_t payloadLen = length;
  uint8_t extracted[mw::kPayloadMax];
  // Only the first two bytes choose the path. A5 5A is a submit frame.
  // Anything else, including nRF Connect text such as "A1 你好", stays plaintext.
  const bool submitFrame = mw::startsWithV1Magic(bytes, length);
  if (submitFrame) {
    const auto parsed = mw::parseSubmitFrame(bytes, length, destination, payloadType,
                                             extracted, sizeof(extracted), payloadLen);
    if (parsed != mw::SubmitParse::Ok) {
      diag::event("BLE_WRITE_REJECT","reason=%s bytes=%u",mw::submitParseName(parsed),length);
      if (parsed == mw::SubmitParse::BadLength) return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
      return BLE_ATT_ERR_VALUE_NOT_ALLOWED;
    }
    payload = extracted;
  }

  const auto result=submitMessage(destination,payloadType,payload,payloadLen);
  diag::event("BLE_WRITE_RESULT","dst=%u type=%u bytes=%u frame=%u result=%s",
      destination,payloadType,unsigned(payloadLen),submitFrame?1u:0u,mw::submitResultName(result));
  switch (result) {
    case mw::SubmitResult::Accepted: return 0;
    case mw::SubmitResult::Busy: return BLE_ATT_ERR_INSUFFICIENT_RES;
    case mw::SubmitResult::BadLength: return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    case mw::SubmitResult::NoRoute:
    case mw::SubmitResult::BadText:
    case mw::SubmitResult::BadPayload: return BLE_ATT_ERR_VALUE_NOT_ALLOWED;
    case mw::SubmitResult::NoIdentity: return BLE_ATT_ERR_UNLIKELY;
  }
  return BLE_ATT_ERR_UNLIKELY;
}

const auto characteristics=[] {
  std::array<ble_gatt_chr_def,4> result{};
  result[0].uuid=&rxId.u; result[0].access_cb=access; result[0].flags=BLE_GATT_CHR_F_WRITE;
  result[1].uuid=&txId.u; result[1].access_cb=access; result[1].flags=BLE_GATT_CHR_F_NOTIFY; result[1].val_handle=&txHandle;
  result[2].uuid=&destId.u; result[2].access_cb=access; result[2].flags=BLE_GATT_CHR_F_READ|BLE_GATT_CHR_F_WRITE;
  return result;
}();
const auto services=[] {
  std::array<ble_gatt_svc_def,2> result{};
  result[0].type=BLE_GATT_SVC_TYPE_PRIMARY; result[0].uuid=&serviceId.u; result[0].characteristics=characteristics.data();
  return result;
}();

int gapEvent(ble_gap_event* event, void*);
bool configureAdvertising();

void scheduleAdvertising() {
  // Run after the current GAP callback and let the controller finish cleanup.
  const auto rc = ble_npl_callout_reset(&advertisingTimer,
                                       ble_npl_time_ms_to_ticks32(kAdvRetryDelayMs + (advAttempts<24 ? advAttempts*200 : 4800)));
  if (rc) diag::event("BLE_ADV_TIMER_ERROR","rc=%d",int(rc));
}

void advertise(ble_npl_event*) {
  if (!ble_hs_synced() || connection != BLE_HS_CONN_HANDLE_NONE || ble_gap_adv_active()) return;
  if(!advertisingConfigured && !configureAdvertising()) {
    if(advAttempts<UINT32_MAX) ++advAttempts;
    scheduleAdvertising(); return;
  }
  ble_gap_adv_params params{};
  params.conn_mode = BLE_GAP_CONN_MODE_UND;
  params.disc_mode = BLE_GAP_DISC_MODE_GEN;
  const int rc = ble_gap_adv_start(addressType, nullptr, BLE_HS_FOREVER, &params, gapEvent, nullptr);
  if (!rc) {
    advertising=true; advAttempts=0;
    diag::event("BLE_READY","name=%s",kBleName);
    return;
  }
  if(advAttempts<UINT32_MAX) ++advAttempts;
  diag::event("BLE_ADV_ERROR","rc=%d attempt=%u",rc,advAttempts);
  scheduleAdvertising();
}

int gapEvent(ble_gap_event* event, void*) {
  switch (event->type) {
    case BLE_GAP_EVENT_CONNECT:
      if (event->connect.status) {
        advertising=false;
        diag::event("BLE_CONNECT_FAILED","status=%d",event->connect.status);
        if (connection == BLE_HS_CONN_HANDLE_NONE) {
          advAttempts = 0;
          scheduleAdvertising();
        }
      } else {
        connection = event->connect.conn_handle;
        subscriber=BLE_HS_CONN_HANDLE_NONE; negotiatedMtu=23; advertising=false;
        selected = config::local.defaultPeer;
        diag::event("BLE_CONNECTED","name=%s conn=%u dst=%u",kBleName,connection.load(),selected.load());
      }
      break;
    case BLE_GAP_EVENT_DISCONNECT:
      connection = BLE_HS_CONN_HANDLE_NONE;
      subscriber = BLE_HS_CONN_HANDLE_NONE;
      advertising=false; negotiatedMtu=23;
      diag::event("BLE_DISCONNECTED","reason=%d",event->disconnect.reason);
      advAttempts = 0;
      scheduleAdvertising();
      break;
    case BLE_GAP_EVENT_SUBSCRIBE:
      if (event->subscribe.attr_handle == txHandle) {
        subscriber = event->subscribe.cur_notify ? event->subscribe.conn_handle : BLE_HS_CONN_HANDLE_NONE;
        diag::event("BLE_SUBSCRIBE","enabled=%u conn=%u",event->subscribe.cur_notify,event->subscribe.conn_handle);
      }
      break;
    case BLE_GAP_EVENT_MTU:
      negotiatedMtu=event->mtu.value;
      diag::event("BLE_MTU","conn=%u mtu=%u payload_capacity=%u",event->mtu.conn_handle,event->mtu.value,
          event->mtu.value>=3 ? event->mtu.value-3 : 0);
      break;
    case BLE_GAP_EVENT_NOTIFY_TX:
      diag::event("BLE_NOTIFY_TX_STATUS","conn=%u handle=%u status=%d app_delivery=UNCONFIRMED",
          event->notify_tx.conn_handle,event->notify_tx.attr_handle,event->notify_tx.status);
      break;
    case BLE_GAP_EVENT_ADV_COMPLETE:
      advertising=false; diag::event("BLE_ADV_COMPLETE","reason=%d",event->adv_complete.reason);
      if(connection==BLE_HS_CONN_HANDLE_NONE) scheduleAdvertising();
      break;
  }
  return 0;
}

void onReset(int reason) {
  connection = BLE_HS_CONN_HANDLE_NONE;
  subscriber = BLE_HS_CONN_HANDLE_NONE;
  ble_npl_callout_stop(&advertisingTimer);
  advertising=false;
  advertisingConfigured=false;
  diag::event("BLE_HOST_RESET","reason=%d",reason);
}

bool configureAdvertising() {
  ble_hs_adv_fields fields{};
  fields.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
  // The C API accepts mutable pointers for these input fields.
  fields.uuids128 = const_cast<ble_uuid128_t*>(&serviceId);
  fields.num_uuids128 = 1;
  fields.uuids128_is_complete = 1;
  ble_hs_adv_fields scan{};
  scan.name = reinterpret_cast<const uint8_t*>(kBleName);
  scan.name_len = strlen(kBleName);
  scan.name_is_complete = 1;
  if (ble_hs_util_ensure_addr(0) || ble_hs_id_infer_auto(0, &addressType) ||
      ble_gap_adv_set_fields(&fields) || ble_gap_adv_rsp_set_fields(&scan)) {
    diag::event("BLE_ADV_CONFIG_FAILED");
    return false;
  }
  advertisingConfigured=true;
  return true;
}

void onSync() {
  connection=BLE_HS_CONN_HANDLE_NONE;
  subscriber=BLE_HS_CONN_HANDLE_NONE;
  negotiatedMtu=23; advertisingConfigured=false;
  diag::event("BLE_HOST_SYNCED");
  advAttempts = 0;
  scheduleAdvertising();
}

void runHost(void*) {
  nimble_port_run();
  nimble_port_freertos_deinit();
}

}  // namespace

void begin(Submit submit) {
  submitMessage = submit;
  diag::event("BLE_STARTING");
  const esp_err_t rc = nimble_port_init();
  if (rc != ESP_OK) {
    diag::event("BLE_INIT_FAILED","reason=%s",esp_err_to_name(rc));
    return;
  }
  ble_svc_gap_init();
  ble_svc_gatt_init();
  ble_hs_cfg.reset_cb = onReset;
  ble_hs_cfg.sync_cb = onSync;
  if (ble_svc_gap_device_name_set(kBleName) || ble_att_set_preferred_mtu(185) ||
      ble_gatts_count_cfg(services.data()) || ble_gatts_add_svcs(services.data())) {
    diag::event("BLE_SERVICE_INIT_FAILED");
    return;
  }
  const int timerRc = ble_npl_callout_init(&advertisingTimer, nimble_port_get_dflt_eventq(),
                                           advertise, nullptr);
  if (timerRc) {
    diag::event("BLE_ADV_TIMER_INIT_ERROR","rc=%d",timerRc);
    return;
  }
  ble_store_config_init();
  initialized=true;
  nimble_port_freertos_init(runHost);
}

mw::PhoneResult notify(const mw::DataFrame& data) {
  if(connection==BLE_HS_CONN_HANDLE_NONE) return mw::PhoneResult::Disconnected;
  uint16_t conn = subscriber.load();
  if (conn == BLE_HS_CONN_HANDLE_NONE) return mw::PhoneResult::NotSubscribed;
  // D's app already decodes a full V1 frame from this notification.
  // Do not send the raw payload (for a position, that would be only 8 bytes).
  uint8_t frame[mw::kFrameMax];
  const size_t len = notifyBytes(data, frame, sizeof(frame));
  if (!len) return mw::PhoneResult::StackError;
  uint16_t mtu = ble_att_mtu(conn);
  if (mtu < 3 || len > size_t(mtu - 3)) return mw::PhoneResult::MtuTooSmall;
  os_mbuf* value = ble_hs_mbuf_from_flat(frame, len);
  // NimBLE consumes the buffer even if enqueueing the notification fails.
  if(!value) return mw::PhoneResult::NoMemory;
  return ble_gatts_notify_custom(conn,txHandle,value)==0 ? mw::PhoneResult::Queued : mw::PhoneResult::StackError;
}

void status() {
  diag::event("BLE_STATUS","enabled=%u initialized=%u advertising=%u connected=%u subscribed=%u mtu=%u dst=%u",
      config::local.bleName!=nullptr,initialized.load(),advertising.load(),connection!=BLE_HS_CONN_HANDLE_NONE,
      subscriber!=BLE_HS_CONN_HANDLE_NONE,negotiatedMtu.load(),selected.load());
}

}  // namespace phone
