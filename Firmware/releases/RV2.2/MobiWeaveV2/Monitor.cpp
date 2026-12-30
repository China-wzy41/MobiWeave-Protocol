#include "Monitor.h"
#include <cstdio>
#include <cstdarg>

namespace mw {
namespace {
struct Word {
  const char* text;
  Command command;
  bool paged;
};
constexpr Word words[] = {
  {"status", Command::Status, false}, {"neighbors", Command::Neighbors, true},
  {"routes", Command::Routes, true}, {"queue", Command::Queue, true},
  {"stats", Command::Stats, false}, {"diag", Command::Diag, false},
  {"studio", Command::Studio, false}, {"links", Command::LinksReport, true},
  {"changes", Command::Changes, false}, {"paths", Command::Paths, true},
  {"help", Command::Help, false}
};
bool blank(char c) { return c == ' ' || c == '\t'; }
}

Query CommandLine::feed(char ch, Time now) {
  if (ch == '\r' || ch == '\n')
    return finish();
  last = now;
  if (overflow)
    return {};
  if (ch == '\b' || ch == 127) {
    if (used) --used;
    return {};
  }
  if (!used && blank(ch))
    return {};
  if (!used && ch == '?')
    return {Command::Legacy};
  if (used >= sizeof line - 1 || !ch) {
    overflow = true;
    return {};
  }
  line[used++] = ch >= 'A' && ch <= 'Z' ? char(ch - 'A' + 'a') : ch;
  return {};
}
Query CommandLine::idle(Time now) {
  // Also support Arduino Serial Monitor with "No line ending".
  return (used || overflow) && now - last >= 500 ? finish() : Query{};
}
Query CommandLine::finish() {
  if (overflow) {
    overflow = false;
    used = 0;
    return {Command::TooLong};
  }
  while (used && blank(line[used - 1])) --used;
  if (!used) return {};
  line[used] = 0;
  used = 0;
  char* arg = line;
  while (*arg && !blank(*arg)) ++arg;
  while (blank(*arg)) *arg++ = 0;
  for (const auto& w : words) {
    if (strcmp(line, w.text)) continue;
    uint16_t target = 0;
    if (w.command == Command::Paths) {
      while (*arg >= '0' && *arg <= '9') {
        target = uint16_t(target * 10 + *arg++ - '0');
        if (!nodeId(target)) return {Command::Unknown};
      }
      if (!target || (*arg && !blank(*arg))) return {Command::Unknown};
      while (blank(*arg)) ++arg;
    }
    if (!*arg) return {w.command, 1, target};
    if (!w.paged) return {Command::Unknown};
    unsigned page = 0;
    for (; *arg; ++arg) {
      if (*arg < '0' || *arg > '9') return {Command::BadPage};
      page = page * 10 + unsigned(*arg - '0');
      if (page > 32) return {Command::BadPage};
    }
    return page ? Query{w.command, page, target} : Query{Command::BadPage};
  }
  return {Command::Unknown};
}

// Observe events before logging so a full USB log queue cannot lose statistics.
void Counters::event(const char* name, const Key& key, uint32_t a, uint32_t b, uint16_t node) {
  if (!strcmp(name, "UART_DATA_TX")) {
    ++sent;
    if (b > 1) ++retry;
    else if (key.source != node) ++forwarded;
  } else if (!strcmp(name, "DATA_RX")) ++received;
  else if (!strcmp(name, "DUPLICATE")) ++duplicate;
  else if (!strcmp(name, "UART_ACK_TX")) ++ackSent;
  else if (!strcmp(name, "HOP_CONFIRMED")) ++confirmed;
  else if (!strcmp(name, "TIMEOUT_LIMIT")) ++timeout;
  else if (!strcmp(name, "BUSY_LIMIT")) ++busyLimit;
  else if (!strcmp(name, "TX_EXPIRED")) ++expired;
  else if (!strcmp(name, "RX_BUSY")) ++busy;
  else if (!strcmp(name, "FORWARD_FULL")) ++forwardFull;
  else if (!strcmp(name, "ACK_QUEUE_FULL") || !strcmp(name, "ACK_STALE")) ++ackLost;
  else if (!strcmp(name, "PHONE_ITEM")) ++phoneItems;
  else if (!strcmp(name, "PHONE_SAVED")) ++saved;
  else if (!strcmp(name, "PHONE_PAUSED")) ++paused;
  else if (!strcmp(name, "BOND_FAILED")) ++bondFailed;
  else if (!strcmp(name, "UART_SHORT")) ++shortWrite;
  else if (!strcmp(name, "STREAM_REJECT") || !strcmp(name, "BAD_FRAME")) {
    ++rejected;
    if (a == unsigned(Error::Crc)) ++crc;
  }
}

Snapshot::Row* Snapshot::nextRow() {
  const auto index = total++;
  if (index < (query.page - 1) * PageRows || shown == PageRows) return nullptr;
  return &rows[shown++];
}

void Snapshot::capture(const Board& board, Query request, Time time, const Health& health) {
  *this = Snapshot{};
  query = request;
  hw = health;
  now = time;
  const auto& net = board.net;
  node = net.node();
  boot = net.bootId();
  configuring = board.configuring();
  active = net.active() && !hw.stopped;
  prompt = board.prompt();
  for (const auto& link : board.links) {
    if (link.conn == NoLink) continue;
    ++connected;
    bound += !link.phone.empty();
    synced += link.push.synced && !link.push.paused;
    paused += link.push.paused;
  }
  queued = unsigned(net.queued());
  mail = unsigned(net.count);
  for (const auto& ack : net.replies)
    replies += ack.deadline > now;
  decoded = net.decoded;
  foreign = net.foreign;
  otherHop = net.otherHop;
  if (query.command == Command::Changes) {
    for (unsigned i = 0; i < 8; ++i) {
      const auto& change = net.changes[(net.changeHead + 7 - i) % 8];
      if (!change.dest) break;
      auto* r = nextRow();
      r->id = change.dest;
      r->source = change.from;
      r->via = change.to;
      r->ageSec = unsigned((now - change.at) / 1000);
    }
    return;
  }
  const auto target = query.target;
  const auto best = query.command == Command::Paths ?
      net.routes.best(target, 0, 0, 8, now) : All;
  for (uint16_t i = 1; i <= 254; ++i) {
    const auto& p = net.routes.peers[i];
    if (p.known && now - p.heard < PathLifetime) {
      ++neighbors;
      if (query.command == Command::Paths && target != node) {
        auto candidate = [&](uint8_t hops, Time at) {
          if (now - at >= PathLifetime) return;
          if (auto* r = nextRow()) {
            r->via = i;
            r->hops = hops;
            r->cost = Routes::score(hops, p.penalty, now - at);
            r->waiting = best == i;
            if (p.blockedUntil > now) r->blockedSec = unsigned((p.blockedUntil - now + 999) / 1000);
          }
        };
        if (i == target) candidate(1, p.heard);
        for (const auto& path : net.routes.paths)
          if (path.dest == target && path.via == i) candidate(path.hops, path.heard);
      }
      if (query.command == Command::Neighbors || query.command == Command::LinksReport) {
        if (auto* r = nextRow()) {
          r->id = i;
          r->ageSec = unsigned((now - p.heard) / 1000);
          r->penalty = p.penalty;
          r->attempts = p.attempts;
          r->confirmed = p.confirmed;
          r->samples = p.samples;
          if (p.samples) r->rtt = uint32_t(p.rttSum / p.samples);
          if (p.blockedUntil > now) r->blockedSec = unsigned((p.blockedUntil - now + 999) / 1000);
        }
      }
    }
    if (query.command == Command::Routes && i != node) {
      uint8_t hops = 0;
      const uint16_t via = net.routes.best(i, 0, 0, 8, now, &hops);
      if (via == All) continue;
      if (auto* r = nextRow()) {
        r->id = i;
        r->via = via;
        r->hops = hops;
      }
    }
  }
  if (query.command != Command::Queue) return;
  for (const auto& t : net.out) {
    if (!t.live()) continue;
    auto* row = nextRow();
    if (!row) continue;
    const auto& d = t.data;
    row->source = d.key.source;
    row->boot = d.key.boot;
    row->seq = d.key.seq;
    row->type = d.type;
    row->id = d.dest;
    row->via = d.receiver;
    row->tries = t.tries;
    row->waiting = t.waiting;
    const Time age = d.age + (now - t.since);
    if (age < d.life) row->ttl = uint32_t((d.life - age + 999) / 1000);
  }
}

namespace {
struct Writer {
  PrintLine print;
  void operator()(const char* format, ...) const {
    char line[224];
    va_list args;
    va_start(args, format);
    int n = vsnprintf(line, sizeof line, format, args);
    va_end(args);
    print(n >= 0 && size_t(n) < sizeof line ? line : "输出长度异常");
  }
};
const char* mode(const Snapshot& s) {
  if (s.hw.stopped) return "启动中止";
  if (s.configuring) return "配置中 · 组内通信暂停";
  return s.active ? "运行中" : "未配组";
}
const char* stage(const char* code) {
  static constexpr struct { const char *key, *name; } stages[] = {
    {"OPEN", "打开存储"}, {"READ_OLD", "读取记录"}, {"OLD_LENGTH", "记录长度"},
    {"OLD_MAGIC", "记录格式"}, {"OLD_CRC16", "记录校验"}, {"OLD_BOOT_ZERO", "启动计数"},
    {"OLD_SETTINGS", "配置校验"}, {"BOOT_LIMIT", "启动计数耗尽"},
    {"SAVE_BOOT_ZERO", "启动计数无效"}, {"SAVE_SETTINGS", "配置无效"},
    {"SET_BLOB", "写入记录"}, {"COMMIT", "提交写入"}, {"READBACK", "回读记录"},
    {"READBACK_LENGTH", "回读长度"}, {"COMPARE", "读写比对"},
    {"STATE_MISMATCH", "存储与运行状态比对"}
  };
  for (auto& v : stages)
    if (!strcmp(code, v.key)) return v.name;
  return "检查";
}
void showFault(Writer out, const char* label, const Fault& fault) {
  out("%s  %s失败 [%s]", label, stage(fault.step), fault.step);
  if (fault.error)
    out("错误码    %s (0x%08X)", fault.error, unsigned(fault.code));
}
void status(Writer out, const Snapshot& s) {
  out("---- RV2.2  节点状态 ----");
  if (s.node) out("本机    %u 号 · %s · %s", unsigned(s.node), s.node == 1 ? "队长" : "队员", mode(s));
  else out("本机    %s", mode(s));
  if (s.hw.stopped) out("原因    %s · 输入 diag 查看", s.hw.stopped);
  const auto secs = s.now / 1000;
  out("运行    %02llu:%02u:%02u  启动计数 %lu", (unsigned long long)(secs / 3600),
      unsigned(secs / 60 % 60), unsigned(secs % 60), (unsigned long)s.boot);
  out("蓝牙    连接 %u/%u  已绑定 %u  已同步 %u  暂停 %u",
      s.connected, Links, s.bound, s.synced, s.paused);
  if (s.prompt != Action::None)
    out("待确认  %s", s.prompt == Action::Pair ? "蓝牙配对" :
        s.prompt == Action::Register ? "手机登记" : "管理授权");
  out("通信    邻居 %u  待发 %u/%u  收件箱 %u/%u", s.neighbors,
      s.queued, unsigned(OutSlots), s.mail, unsigned(MailSlots));
  out("设备    NVS %s  LoRa 串口%s  空闲堆 %lu KiB",
      !s.hw.nvsChecked ? "未检查" : s.hw.nvs.step ? "异常" : "通过",
      s.hw.uart ? "已启用" : "异常", (unsigned long)(s.hw.heap / 1024));
}
void studio(Writer out, const Snapshot& s) {
  // Line-delimited JSON, versioned separately from BLE and radio frames.
  out(R"({"mw":1,"fw":"RV2.2","n":%u,"boot":%u,"up":%llu,"state":%u,"ble":%u,"bound":%u,"sync":%u,"peers":%u,"q":%u,"mail":%u,"heap":%u,"lost":%u})",
      unsigned(s.node), unsigned(s.boot), (unsigned long long)(s.now/1000),
      s.hw.stopped ? 3u : s.configuring ? 2u : s.active ? 1u : 0u,
      s.connected,s.bound,s.synced,s.neighbors,s.queued,s.mail,
      unsigned(s.hw.heap/1024), unsigned(s.hw.totals.logLost));
}
void networkTable(Writer out, const Snapshot& s) {
  const bool links = s.query.command == Command::LinksReport;
  const bool paths = s.query.command == Command::Paths;
  if (paths) out("---- RV2.2  通往 %u 号的候选路径 · %u 条 ----", unsigned(s.query.target), s.total);
  else out("---- RV2.2  %s · %u 条 ----", links ? "单播链路" : "重试换路记录", s.total);
  if (!s.active) out("组内通信暂停，当前为缓存状态。");
  if (!s.shown) { out("本页暂无记录。"); return; }
  for (unsigned i = 0; i < s.shown; ++i) {
    const auto& r = s.rows[i];
    if (links) {
      out("节点 %u  确认 %u / 尝试 %u  罚分 %u", unsigned(r.id), unsigned(r.confirmed), unsigned(r.attempts), r.penalty);
      if (r.samples) out("  平均 RTT %u 毫秒  样本 %u", unsigned(r.rtt), unsigned(r.samples));
      else out("  RTT 暂无无歧义样本");
    } else if (paths) {
      out("经 %u 号  %u 跳  代价 %u  %s", unsigned(r.via),r.hops,unsigned(r.cost),
          r.blockedSec ? "暂避" : r.hops > 8 ? "超跳数" : r.waiting ? "首选" : "备选");
    } else {
      out("%u 秒前  目标 %u  下一跳 %u → %u  两次超时",r.ageSec,unsigned(r.id),unsigned(r.source),unsigned(r.via));
    }
  }
  if (s.total > s.query.page * PageRows) {
    if (paths) out("下一页：paths %u %u",unsigned(s.query.target),s.query.page+1);
    else out("下一页：links %u",s.query.page+1);
  }
}
void stats(Writer out, const Snapshot& s) {
  const auto& c = s.hw.totals;
  out("---- RV2.2  本次启动统计 ----");
  out("数据    串口发出 %u  其中重发 %u  中继首发 %u", unsigned(c.sent), unsigned(c.retry), unsigned(c.forwarded));
  out("接收    接纳新包 %u  重复 %u  拒绝坏帧 %u", unsigned(c.received), unsigned(c.duplicate), unsigned(c.rejected));
  out("确认    发出 ACK %u  本跳确认 %u  未发 ACK %u", unsigned(c.ackSent), unsigned(c.confirmed), unsigned(c.ackLost));
  out("已停止  确认超时 %u  对端忙 %u  过期 %u", unsigned(c.timeout), unsigned(c.busyLimit), unsigned(c.expired));
  out("队列    接收忙 %u  转发满 %u", unsigned(c.busy), unsigned(c.forwardFull));
  out("手机    推送 %u  保存回执 %u  暂停次数 %u", unsigned(c.phoneItems), unsigned(c.saved), unsigned(c.paused));
  out("注：串口发出仅表示已写入 UART，回执来自本板手机。");
}
const char* kind(unsigned type) {
  static constexpr const char* types[] = {"未知","文字","位置","集合点","名称","组名","私聊"};
  return type <= 6 ? types[type] : types[0];
}
void table(Writer out, const Snapshot& s) {
  const bool peers = s.query.command == Command::Neighbors;
  const bool routes = s.query.command == Command::Routes;
  const char* cmd = peers ? "neighbors" : routes ? "routes" : "queue";
  const unsigned pages = (s.total + PageRows - 1) / PageRows;
  out("---- RV2.2  %s · %u 条 ----", peers ? "直连邻居" : routes ? "路由表" : "待发数据", s.total);
  if (s.hw.stopped) { out("启动已中止，请输入 diag。"); return; }
  if (!s.active) out("组内通信暂停，当前为缓存状态。");
  if (!peers && !routes)
    out("待发 %u/%u  待回 ACK %u  收件箱 %u/%u", s.queued, unsigned(OutSlots), s.replies, s.mail, unsigned(MailSlots));
  if (!s.total) {
    out("%s", peers ? "最近 6 分钟未听到邻居。" : routes ? "暂无可用单播路径。" : "没有待发数据。");
    return;
  }
  if (s.query.page > pages) { out("共有 %u 页，请输入 %s 1。", pages, cmd); return; }
  if (peers) out("节点    上次听到    罚分    单播状态");
  if (routes) out("目标    下一跳    估计跳数    方式");
  for (unsigned i = 0; i < s.shown; ++i) {
    const auto& r = s.rows[i];
    if (peers) {
      if (r.blockedSec)
        out("%4u    %4u 秒前    %4u    暂避 %u 秒", unsigned(r.id), r.ageSec, r.penalty, r.blockedSec);
      else
        out("%4u    %4u 秒前    %4u    可选", unsigned(r.id), r.ageSec, r.penalty);
    } else if (routes) {
      out("%4u    %6u    %8u    %s", unsigned(r.id), unsigned(r.via), r.hops,
          r.id == r.via ? "直达" : "中继");
    } else {
      char dest[12], via[12];
      if (r.id == All) strcpy(dest, "全组");
      else snprintf(dest, sizeof dest, "%u", unsigned(r.id));
      if (r.via == All) strcpy(via, "广播");
      else snprintf(via, sizeof via, "%u", unsigned(r.via));
      const char* state = !r.ttl ? "已过期" : !s.active ? "暂停" :
                          r.waiting ? "等确认" : r.tries ? "待重试" : "待首发";
      out("%02u  %s %u/%lu/%lu  目标 %s  下一跳 %s", (s.query.page-1)*PageRows+i+1,
          kind(r.type), unsigned(r.source), (unsigned long)r.boot, (unsigned long)r.seq, dest, via);
      out("    %s  已发 %u 次  还剩 %lu 秒", state, r.tries, (unsigned long)r.ttl);
    }
  }
  if (routes) out("下一跳是本板先交给谁，路径会随通信变化。");
  if (pages > 1) {
    if (s.query.page < pages) out("第 %u/%u 页  下一页：%s %u", s.query.page, pages, cmd, s.query.page+1);
    else out("第 %u/%u 页", s.query.page, pages);
  }
}
void diag(Writer out, const Snapshot& s) {
  const auto& hw = s.hw;
  const auto& c = hw.totals;
  out("---- RV2.2  只读诊断 ----");
  out("启动      %s  复位原因：%s", hw.stopped ? hw.stopped : "完成", hw.reset ? hw.reset : "未知");
  out("容量      Flash %u MB  PSRAM %u MB", hw.flashMB, hw.psramMB);
  if (hw.flashMB != 16 || hw.psramMB != 8)
    out("请核对 N16R8 模组、16 MB Flash 和 OPI PSRAM 设置。");
  if (hw.nvs.step) showFault(out, "NVS     ", hw.nvs);
  else out("NVS       %s", hw.nvsChecked ? "配置和启动计数校验通过" : "未检查");
  if (hw.lastNvsFailure.step && !hw.nvs.step) showFault(out, "上次异常", hw.lastNvsFailure);
  if (c.nvsFailures) out("存储异常  %u 次，保留现场，勿直接擦除。", unsigned(c.nvsFailures));
  out("蓝牙      %s  配对失败 %u  暂停推送 %u", hw.ble ? "已就绪" : "未就绪", unsigned(c.bondFailed), s.paused);
  out("LoRa 串口 %s  收到 %lu 字节  短写 %u", hw.uart ? "已启用" : "初始化失败",
      (unsigned long)c.rxBytes, unsigned(c.shortWrite));
  if (c.rxBytes) out("上次接收  %llu 秒前", (unsigned long long)((s.now - c.lastByte) / 1000));
  out("解码      有效帧 %u  异组 %u  发往别处 %u  CRC 错 %u",
      unsigned(s.decoded), unsigned(s.foreign), unsigned(s.otherHop), unsigned(c.crc));
  out("空闲堆    当前 %u KiB  最低 %u KiB", unsigned(hw.heap / 1024), unsigned(hw.minHeap / 1024));
  if (hw.stackFree) out("协议任务  栈最小余量 %u 字节", unsigned(hw.stackFree));
  out("日志丢失  %u 条", unsigned(c.logLost));
  if (s.paused) out("建议：手机重新同步收件箱，检查保存回执。");
  if (!s.active) out("组内通信未启用。");
  else if (!c.rxBytes) out("还没收到串口数据。让队友发一条，再查接线和共地。");
  else if (!s.decoded) out("有字节但无有效帧。检查串口参数、无线配置和协议版本。");
  else if (s.decoded == s.foreign) out("只收到其他组的帧，请核对组号。");
  else if (!s.neighbors) out("最近未发现邻居。请让同组节点发一条消息。");
}
} // namespace

void help(PrintLine print) {
  print("---- RV2.2  串口命令 ----");
  print("status     节点状态     stats    收发统计");
  print("neighbors  直连邻居     routes   路由表");
  print("queue      待发队列     diag     故障诊断");
  print("studio     电脑快照     links    单播链路");
  print("changes    重试换路     paths 4  到 4 号的候选路径");
  print("help       命令列表     ?        原版快照");
  print("列表每页 8 条，翻页示例：routes 2");
}
void render(const Snapshot& s, PrintLine print) {
  Writer out{print};
  switch (s.query.command) {
    case Command::Studio: studio(out,s); break;
    case Command::LinksReport:
    case Command::Changes:
    case Command::Paths: networkTable(out,s); break;
    case Command::Status: status(out, s); break;
    case Command::Neighbors:
    case Command::Routes:
    case Command::Queue: table(out, s); break;
    case Command::Stats: stats(out, s); break;
    case Command::Diag: diag(out, s); break;
    case Command::Help: help(print); break;
    case Command::Unknown: print("命令无法识别，请输入 help。"); break;
    case Command::TooLong: print("命令过长，请重新输入。"); break;
    case Command::BadPage: print("页码应为 1 至 32 的整数，例如 routes 2。"); break;
    default: break;
  }
}
} // namespace mw
