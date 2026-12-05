// MobiWeave V1 wire format shared by the firmware and host tests.
#ifndef MW_WIRE_H
#define MW_WIRE_H

#include <cstddef>
#include <cstdint>
#include "TimingConfig.h"

namespace mw {

// ---------------------------------------------------------------- 常量
constexpr uint8_t kVersion = 1;
constexpr uint8_t kTypeData = 1;
constexpr uint8_t kTypeAck = 2;

constexpr size_t kFrameOverhead = 8;   // 帧头 2 + ver 1 + type 1 + len 2 + crc 2
constexpr size_t kDataFixed = 28;      // DATA 正文固定部分
constexpr size_t kDataBodyMax = 160;   // M1 目标值，允许仅下调
constexpr size_t kAckBodyLen = 15;
constexpr size_t kFrameMax = kFrameOverhead + kDataBodyMax;   // 168
constexpr size_t kPayloadMax = kDataBodyMax - kDataFixed;     // 132

// ACK 状态（冻结取值）
enum class AckStatus : uint8_t {
  Accepted = 0,     // 首次收到，已放内存缓存
  AlreadyHave = 1,  // 已持有，不重复交付
  Busy = 2,         // 无可用缓存，本次未接收
  Expired = 3,      // 已过期，拒绝
};

// 非冻结参数（第 0.2 节），代码里做成常量

// ---------------------------------------------------------------- 消息编号
struct MessageId {
  uint16_t source = 0;
  uint32_t boot = 0;
  uint32_t seq = 0;

  bool operator==(const MessageId& other) const {
    return source == other.source && boot == other.boot && seq == other.seq;
  }
  bool valid() const { return source != 0 && source != UINT16_MAX && boot != 0 && seq != 0; }
};

// ---------------------------------------------------------------- 帧
struct DataFrame {
  uint16_t sender = 0;
  uint16_t receiver = 0;
  MessageId id;
  uint16_t destination = 0;
  uint8_t priority = 0;
  uint32_t ageMs = 0;
  uint32_t lifetimeMs = 0;
  uint8_t hopCount = 0;
  uint8_t hopLimit = 0;
  uint8_t payloadType = 1;
  uint8_t payload[kPayloadMax] = {};
  size_t payloadLen = 0;
};

struct AckFrame {
  uint16_t sender = 0;
  uint16_t receiver = 0;
  MessageId id;
  AckStatus status = AckStatus::Accepted;
};

struct Frame {
  uint8_t type = 0;
  DataFrame data;
  AckFrame ack;
};

// ---------------------------------------------------------------- 编解码
uint16_t crc16(const uint8_t* data, size_t length);

size_t encodeData(const DataFrame& frame, uint8_t* out, size_t capacity);
size_t encodeAck(const AckFrame& frame, uint8_t* out, size_t capacity);

enum class ParseResult {
  Ok,
  NeedMore,       // 缓冲区里还没有完整帧
  BadMagic,
  BadVersion,
  BadType,
  BadLength,
  BadCrc,
};

const char* parseResultName(ParseResult result);

// 解析一条完整帧；要求长度与声明一致。consumed 返回该帧占用的字节数。
ParseResult decodeFrame(const uint8_t* buf, size_t length, Frame& out,
                        size_t& consumed);

// Phone BLE writes use this predicate only: the first two bytes.
inline bool startsWithV1Magic(const uint8_t* bytes, size_t length) {
  return bytes != nullptr && length >= 2 && bytes[0] == 0xA5 && bytes[1] == 0x5A;
}

// One complete phone submit write (A5 5A, version, DATA, body_length, CRC).
// Identity, boot, sequence and hop fields are not checked: the phone fills them
// with 0 and the node replaces them. Do not pass the result to receive()/receiveData().
enum class SubmitParse {
  Ok,
  BadMagic,
  BadVersion,
  BadType,
  BadLength,
  BadCrc,
};
const char* submitParseName(SubmitParse result);
SubmitParse parseSubmitFrame(const uint8_t* buf, size_t length, uint16_t& destination,
                             uint8_t& payloadType, uint8_t* payloadOut, size_t payloadCap,
                             size_t& payloadLen);

// ---------------------------------------------------------------- 流式分帧
// 处理半帧、粘包、正文里出现 A5 5A 的情况。
class StreamParser {
 public:
  struct Stats {
    uint64_t frames = 0, discarded = 0, badVersion = 0, badType = 0;
    uint64_t badLength = 0, badCrc = 0, truncated = 0, overflow = 0;
  };
  // 喂入字节，返回 0 表示还没凑成一帧；>0 表示 out 里有一帧，
  // 返回值是帧长。出错时返回 0 并通过 lastResult() 说明原因。
  // consumed is INPUT bytes consumed. Caller must loop over any remaining
  // input after a frame is returned. A chunk can contain multiple frames.
  size_t feed(const uint8_t* bytes, size_t length, Frame& out, size_t& consumed);
  size_t push(uint8_t byte, Frame& out);

  // Drain buffered frames after resync. On idle, also discard truncated candidates.
  size_t next(Frame& out, bool idle = false);
  ParseResult lastResult() const { return lastResult_; }
  bool hasPartial() const { return used_ > 0; }
  size_t pendingBytes() const { return used_; }
  const Stats& stats() const { return stats_; }
  void resetStats() { stats_ = Stats{}; }
  void reset() { used_ = 0; lastResult_ = ParseResult::NeedMore; }

 private:
  uint8_t buffer_[kFrameMax];
  size_t used_ = 0;
  ParseResult lastResult_ = ParseResult::NeedMore;
  Stats stats_;
  void discard(size_t count) {
    stats_.discarded += count;
    for (size_t i = count; i < used_; ++i) buffer_[i-count] = buffer_[i];
    used_ -= count;
  }
};

}  // namespace mw

#endif  // MW_WIRE_H
