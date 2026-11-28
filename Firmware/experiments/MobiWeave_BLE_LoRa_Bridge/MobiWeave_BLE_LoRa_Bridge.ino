#include <Arduino.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <atomic>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include "BridgeProtocol.h"

// Change ONLY this line to 'B' for the second board. Both run this same sketch.
#ifndef BRIDGE_NODE_ID
#define BRIDGE_NODE_ID 'A'
#endif
constexpr char NODE_ID = BRIDGE_NODE_ID;
static_assert(NODE_ID == 'A' || NODE_ID == 'B', "Choose A or B");

// Module TXD -> ESP GPIO18, module RXD -> ESP GPIO17, 3.3V logic, common GND.
// USB Serial:115200; module UART:9600/8N1. Do not connect PJ15 TX/RX.
// No AT commands, M0/M1 drive, AUX handling or radio parameter changes here.
constexpr uint32_t TX_INTERVAL_MS = 1500;  // pacing only, NOT radio busy detection
constexpr uint32_t QUEUE_TTL_MS = 10000;
constexpr uint32_t NOTIFY_INTERVAL_MS = 50;
constexpr UBaseType_t QUEUE_DEPTH = 4;
constexpr char SERVICE_UUID[] = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E";
constexpr char RX_UUID[] = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E";
constexpr char TX_UUID[] = "6E400003-B5A3-F393-E0A9-E50E24DCCA9E";

struct Pending {
  bridge::Frame frame;
  uint32_t session;
  uint32_t queuedAt;
};

HardwareSerial radio(1);
BLECharacteristic *txCharacteristic = nullptr;
BLE2902 *txCccd = nullptr;
QueueHandle_t toRadio = nullptr;
QueueHandle_t toPhone = nullptr;
bridge::Parser parser;

// One atomic snapshot: low bit=connected, bit1=subscribed; upper bits=generation.
// A subscription/connection change invalidates messages queued in older sessions.
std::atomic<uint32_t> linkState{0};
std::atomic<bool> restartAdvertising{false};
std::atomic<uint32_t> disconnectedAt{0};
std::atomic<uint32_t> badInput{0}, notReady{0}, queueFull{0};
uint32_t nextSequence = 0;
uint32_t lastRadioTx = 0;
uint32_t lastNotify = 0;
uint32_t lastReport = 0;
uint32_t reportedLink = UINT32_MAX;
uint32_t uartRxBytes = 0;

bool ready(uint32_t state) { return (state & 3u) == 3u; }

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer *) override {
#if defined(CONFIG_BLUEDROID_ENABLED)
    txCccd->setNotifications(false);
#endif
    linkState.store(((linkState.load() + 4u) & ~3u) | 1u);
    restartAdvertising.store(false);
  }
  void onDisconnect(BLEServer *) override {
    linkState.store((linkState.load() + 4u) & ~3u);
    disconnectedAt.store(millis());
    restartAdvertising.store(true);
  }
};

// One phone per board. Preserve connection generation if disconnect races us.
void updateSubscription(bool enabled) {
  uint32_t old = linkState.load();
  while (old & 1u) {
    const uint32_t flags = 1u | (enabled ? 2u : 0u);
    if ((old & 3u) == flags) return;
    const uint32_t updated = ((old + 4u) & ~3u) | flags;
    if (linkState.compare_exchange_weak(old, updated)) return;
  }
}

#if defined(CONFIG_BLUEDROID_ENABLED)
class SubscriptionCallbacks : public BLEDescriptorCallbacks {
  void onWrite(BLEDescriptor *descriptor) override {
    const bool enabled = descriptor->getLength() == 2 && txCccd->getNotifications();
    updateSubscription(enabled);
    Serial.printf("[BLE_SUBSCRIBE] backend=Bluedroid len=%u notify=%u\n",
                  static_cast<unsigned>(descriptor->getLength()), static_cast<unsigned>(enabled));
  }
};
#elif defined(CONFIG_NIMBLE_ENABLED)
class TxCallbacks : public BLECharacteristicCallbacks {
  void onSubscribe(BLECharacteristic *, ble_gap_conn_desc *, uint16_t subValue) override {
    updateSubscription((subValue & 1u) != 0);
    Serial.printf("[BLE_SUBSCRIBE] backend=NimBLE value=%u notify=%u\n",
                  static_cast<unsigned>(subValue), static_cast<unsigned>((subValue & 1u) != 0));
  }
};
#else
#error "A supported BLE backend (Bluedroid or NimBLE) is required"
#endif

class RxCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *characteristic) override {
    const String value = characteristic->getValue();
    if (!bridge::validText(value.c_str(), value.length())) {
      ++badInput;
      return;
    }
    Pending message{};
    message.session = linkState.load();
    if (!ready(message.session)) {
      ++notReady;
      return;
    }
    message.frame.source = NODE_ID;
    message.frame.length = static_cast<uint8_t>(value.length());
    memcpy(message.frame.text, value.c_str(), value.length());
    message.queuedAt = millis();
    if (xQueueSend(toRadio, &message, 0) != pdTRUE) ++queueFull;
    // Callback only validates/enqueues; no radio waits or local echo to the phone.
  }
};

bool stale(const Pending &message, uint32_t now) {
  return message.session != linkState.load() || !ready(message.session) ||
         static_cast<uint32_t>(now - message.queuedAt) >= QUEUE_TTL_MS;
}

void receiveRadio(uint32_t now) {
  if (parser.expire(now)) Serial.println("[DROP] radio partial-frame timeout");
  // Bounded work: a noisy UART cannot starve BLE delivery / transmit handling.
  for (unsigned budget = 0; budget < 256 && radio.available(); ++budget) {
    const int byte = radio.read();
    if (byte < 0) break;
    ++uartRxBytes;
    Pending message{};
    const auto result = parser.push(static_cast<uint8_t>(byte), now, message.frame);
    if (result == bridge::ParseResult::Invalid || result == bridge::ParseResult::Overflow) {
      Serial.println("[DROP] radio malformed/oversize/CRC frame");
    }
    if (result != bridge::ParseResult::Complete) continue;
    if (message.frame.source == NODE_ID) {
      Serial.println("[DROP] own node ID (check A/B configuration or UART echo)");
      continue;
    }
    Serial.printf("[LORA_RX] from=%c seq=%lu text=\"%s\" CRC_OK\n",
                  message.frame.source, static_cast<unsigned long>(message.frame.sequence), message.frame.text);
    message.session = linkState.load();
    message.queuedAt = now;
    if (!ready(message.session)) {
      Serial.println("[DROP] peer text: phone disconnected or Notify off");
    } else if (xQueueSend(toPhone, &message, 0) != pdTRUE) {
      Serial.println("[DROP] phone queue full");
    }
    // Received LoRa data is NEVER retransmitted over LoRa (no echo loop).
  }
}

void sendRadio(uint32_t now) {
  Pending message{};
  // Purge stale entries even during the pacing interval.
  while (xQueuePeek(toRadio, &message, 0) == pdTRUE) {
    // Read time AFTER peeking: the BLE task can enqueue later than loop's 'now'.
    if (stale(message, millis())) {
      xQueueReceive(toRadio, &message, 0);
      Serial.println("[DROP] outgoing text: old session or expired");
      continue;
    }
    if (static_cast<uint32_t>(now - lastRadioTx) < TX_INTERVAL_MS) return;
    xQueueReceive(toRadio, &message, 0);
    message.frame.sequence = ++nextSequence;
    char wire[bridge::kMaxWire];
    const size_t length = bridge::encode(message.frame, wire, sizeof(wire));
    if (!length) {
      Serial.println("[DROP] encode failed");
      return;
    }
    const size_t written = radio.write(reinterpret_cast<const uint8_t *>(wire), length);
    lastRadioTx = now;
    Serial.printf("[BLE_RX->UART_TX] node=%c seq=%lu text=\"%s\" bytes=%u/%u LOCAL_ONLY\n",
                  NODE_ID, static_cast<unsigned long>(message.frame.sequence), message.frame.text,
                  static_cast<unsigned>(written), static_cast<unsigned>(length));
    if (written != length) Serial.println("[DROP] partial UART write; no automatic retry");
    return;
  }
}

void sendPhone(uint32_t now) {
  Pending message{};
  while (xQueuePeek(toPhone, &message, 0) == pdTRUE) {
    if (stale(message, millis())) {
      xQueueReceive(toPhone, &message, 0);
      Serial.println("[DROP] incoming text: old session or expired");
      continue;
    }
    if (static_cast<uint32_t>(now - lastNotify) < NOTIFY_INTERVAL_MS) return;
    xQueueReceive(toPhone, &message, 0);
    // <=20 bytes fits the default ATT MTU, one complete message per notification.
    txCharacteristic->setValue(reinterpret_cast<uint8_t *>(message.frame.text), message.frame.length);
    txCharacteristic->notify();
    lastNotify = now;
    Serial.printf("[BLE_NOTIFY_ATTEMPT] from=%c seq=%lu text=\"%s\" (verify on phone)\n",
                  message.frame.source, static_cast<unsigned long>(message.frame.sequence), message.frame.text);
    return;
  }
}

void setup() {
  Serial.begin(115200);
  radio.setRxBufferSize(512);
  radio.begin(9600, SERIAL_8N1, 18, 17);
  toRadio = xQueueCreate(QUEUE_DEPTH, sizeof(Pending));
  toPhone = xQueueCreate(QUEUE_DEPTH, sizeof(Pending));
  if (!toRadio || !toPhone) {
    Serial.println("[FATAL] queue allocation failed");
    while (true) delay(1000);
  }
  const char *name = NODE_ID == 'A' ? "MobiWeave-A" : "MobiWeave-B";
  BLEDevice::init(name);
  BLEServer *server = BLEDevice::createServer();
  BLEService *service = server->createService(SERVICE_UUID);
  txCharacteristic = service->createCharacteristic(TX_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  #if defined(CONFIG_BLUEDROID_ENABLED)
  txCccd = new BLE2902();
  txCccd->setCallbacks(new SubscriptionCallbacks());
  txCharacteristic->addDescriptor(txCccd);
  #elif defined(CONFIG_NIMBLE_ENABLED)
  // NimBLE creates its own CCCD; use the characteristic subscription event.
  txCharacteristic->setCallbacks(new TxCallbacks());
  #endif
  BLECharacteristic *rx = service->createCharacteristic(RX_UUID, BLECharacteristic::PROPERTY_WRITE);
  rx->setCallbacks(new RxCallbacks());
  server->setCallbacks(new ServerCallbacks());
  service->start();
  BLEAdvertising *advertising = BLEDevice::getAdvertising();
  advertising->addServiceUUID(SERVICE_UUID);
  advertising->setScanResponse(true);  // name can live in the scan response
  advertising->start();
  Serial.printf("\n[READY] %s; experimental BLE/LoRa bridge; esp32 core 3.3.4\n", name);
#if defined(CONFIG_NIMBLE_ENABLED)
  Serial.println("[BLE_BACKEND] NimBLE; subscription-fix-v1");
#else
  Serial.println("[BLE_BACKEND] Bluedroid; subscription-fix-v1");
#endif
  Serial.println("[CONFIG] UART=9600/8N1 RX18 TX17; radio must already be in transparent DATA mode; DRSSI=0");
  Serial.println("[INPUT] Enable Notify, then Write 1..20 printable ASCII bytes; no newline; no automatic echo/ACK");
}

void loop() {
  const uint32_t now = millis();
  const uint32_t state = linkState.load();
  if (state != reportedLink) {
    reportedLink = state;
    Serial.printf("[BLE] connected=%u subscribed=%u session=%lu\n",
                  static_cast<unsigned>(state & 1u), static_cast<unsigned>((state >> 1) & 1u),
                  static_cast<unsigned long>(state >> 2));
  }
  if (restartAdvertising.load() && !(state & 1u) &&
      static_cast<uint32_t>(now - disconnectedAt.load()) >= 500) {
    restartAdvertising.store(false);
    BLEDevice::startAdvertising();
    Serial.println("[BLE] advertising restarted; reconnect and enable Notify again");
  }
  receiveRadio(now);
  sendPhone(now);
  sendRadio(now);
  if (static_cast<uint32_t>(now - lastReport) >= 1000) {
    lastReport = now;
    const uint32_t bad = badInput.exchange(0), off = notReady.exchange(0), full = queueFull.exchange(0);
    if (bad || off || full) {
      Serial.printf("[BLE_DROP] bad_input=%lu not_subscribed=%lu tx_queue_full=%lu\n",
                    static_cast<unsigned long>(bad), static_cast<unsigned long>(off), static_cast<unsigned long>(full));
    }
    if (uartRxBytes) {
      Serial.printf("[UART_RX_BYTES] %lu (bytes alone do not prove a valid message)\n", static_cast<unsigned long>(uartRxBytes));
      uartRxBytes = 0;
    }
  }
  delay(1);
}
