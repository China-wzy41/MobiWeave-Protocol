#include "Board.h"

namespace mw {
namespace {
constexpr uint8_t Submit = 1, SubmitResult = 2, Sync = 4, Item = 5, Receipt = 6, Status = 7;
}
Att Board::fragment(Link& c, const uint8_t* p, size_t n, Time now) {
  auto& f = c.rx;
  if (n < 7 || n > size_t(c.mtu - 3) || n > RecordMax + 6) {
    f = {};
    return Att::Length;
  }
  uint16_t id = get16(p), total = get16(p + 2), off = get16(p + 4);
  if (f.used && now - f.last >= FragmentMs)
    f = {};
  if (!off) {
    f = {};
    f.id = id;
    f.size = total;
  }
  if (!total || total > RecordMax || f.id != id || f.size != total || f.used != off ||
      off + n - 6 > total) {
    f = {};
    return Att::Value;
  }
  memcpy(f.record + off, p + 6, n - 6);
  f.used = uint16_t(off + n - 6);
  f.last = now;
  if (f.used != total)
    return Att::Ok;
  Att rc = record(c, f, now);
  f = {};
  return rc;
}
Att Board::record(Link& c, const Fragment& f, Time now) {
  const uint8_t* r = f.record;
  auto& s = c.push;
  if (r[0] == Submit) {
    if (f.size < 4 || f.size > 112)
      return Att::Length;
    // Reserve the result slot before assigning a key. No second unreported submit.
    if (c.resultLen || (c.tx.size && c.tx.record[0] == SubmitResult))
      return Att::Capacity;
    Key key;
    Result result;
    if (configMode)
      result = Result::Config;
    else if (!state.group())
      result = Result::NoGroup;
    else if (c.phone.empty() || !s.synced)
      result = Result::Unbound;
    else
      result = net.submit(c.phone, get16(r + 1), r[3], r + 4, f.size - 4, key, now);
    auto dst = c.result;
    dst[0] = SubmitResult;
    put16(dst + 1, f.id);
    dst[3] = uint8_t(result);
    if (result == Result::Ok)
      encodeKey(dst + 4, key);
    c.resultLen = result == Result::Ok ? 22 : 4;
    io.event("SUBMIT_RESULT", key, c.conn, unsigned(result));
    return Att::Ok;
  }
  if (r[0] != Sync && r[0] != Receipt)
    return Att::Value;
  if (f.size != 9)
    return Att::Length;
  if (!net.active() || c.phone.empty())
    return Att::Denied;
  uint32_t boot = get32(r + 1), number = get32(r + 5);
  if (r[0] == Sync) {
    if (c.tx.size && c.tx.record[0] != SubmitResult)
      c.tx = {};
    s = {};
    if (boot == net.bootId() && number <= net.newest())
      s.cursor = number;
    s.sendStatus = true;
    return Att::Ok;
  }
  if (!s.synced || !s.pending || !s.attempts || boot != net.bootId() || number != s.pending)
    return Att::Value;
  const auto* mail = net.nextMail(s.cursor, c.phone, now);
  if (!mail || mail->number != s.pending)
    return Att::Value;
  if (c.tx.size && c.tx.record[0] == Item)
    c.tx = {}; // late ACK during a retry
  s.cursor = number;
  s.pending = 0;
  s.deadline = 0;
  s.attempts = 0;
  io.event("PHONE_SAVED", mail->data.key, c.conn, number);
  return Att::Ok;
}
void Board::startItem(Link& c, const Mail& mail) {
  Fragment& f = c.tx;
  Frame wire;
  encode(mail.data, wire);
  f.record[0] = Item;
  put32(f.record + 1, net.bootId());
  put32(f.record + 5, mail.number);
  memcpy(f.record + 9, wire.bytes, wire.size);
  f.size = uint16_t(9 + wire.size);
  c.push.pending = mail.number;
}
void Board::send(Link& c, Time now) {
  // One fragment per pass and connection. The result slot has priority over
  // any new inbox item, including the local echo from the same submission.
  auto& f = c.tx;
  auto& s = c.push;
  const Mail* mail = s.synced && !s.paused ? net.nextMail(s.cursor, c.phone, now) : nullptr;
  if (s.pending && (!mail || mail->number != s.pending)) {
    if (f.size && f.record[0] == Item)
      f = {};
    s.pending = 0;
    s.deadline = 0;
    s.attempts = 0;
  }
  if (!f.size) {
    if (s.sendStatus) {
      f.size = 9;
      f.record[0] = Status;
      put32(f.record + 1, net.bootId());
      put32(f.record + 5, net.discarded());
      s.sendStatus = false;
    } else if (c.resultLen) {
      f.size = c.resultLen;
      memcpy(f.record, c.result, f.size);
      c.resultLen = 0;
    } else if (mail && (!s.pending || now >= s.deadline)) {
      if (s.attempts >= 3) {
        s.paused = true;
        io.event("PHONE_PAUSED", mail->data.key, c.conn, s.pending);
        return;
      }
      startItem(c, *mail);
    } else
      return;
    f.id = ++c.serial;
  }
  if (f.used && now - f.last >= FragmentMs) {
    f.used = 0;
    f.id = ++c.serial;
  }
  uint8_t chunk[6 + RecordMax];
  const uint16_t maxPart = c.mtu - 9;
  uint16_t take = uint16_t(f.size - f.used);
  if (take > maxPart)
    take = maxPart;
  put16(chunk, f.id);
  put16(chunk + 2, f.size);
  put16(chunk + 4, f.used);
  memcpy(chunk + 6, f.record + f.used, take);
  if (!io.notify(c.conn, chunk, take + 6u))
    return;
  f.last = now;
  f.used += take;
  if (f.used == f.size) {
    if (f.record[0] == Item) {
      s.deadline = now + MailAckMs;
      ++s.attempts;
      io.event("PHONE_ITEM", mail->data.key, c.conn, s.pending);
    } else if (f.record[0] == Status) {
      s.synced = true;
      io.event("SYNC_READY", {}, c.conn, s.cursor);
    }
    f = {};
  }
}
} // namespace mw
