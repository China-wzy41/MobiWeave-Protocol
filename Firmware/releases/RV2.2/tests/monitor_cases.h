// Host-only. Uses the same Board, Network, parser and Chinese renderer as the board.
static std::string rendered;
static void collect(const char* line) {
  CHECK(!strstr(line, "输出长度异常"));
  rendered += line;
  rendered += '\n';
}
static Snapshot view(TestPort& t, Command c, unsigned page = 1) {
  Snapshot s;
  s.capture(t.b, {c, page}, t.now, t.health);
  rendered.clear();
  render(s, collect);
  return s;
}
static bool contains(const char* text) { return rendered.find(text) != std::string::npos; }
static void consoleInput() {
  CommandLine input;
  Time now = 0;
  std::vector<Query> got;
  auto feed = [&](const std::string& text) {
    for (char c : text) {
      auto q = input.feed(c, ++now);
      if (q.command != Command::None) got.push_back(q);
    }
  };
  feed(" \tStAtUs  \r\nneighbors\nroutes\t2\rqueue  3 \r\nstats\ndiag\n?\nHELP\r");
  CHECK(got.size() == 8 && got[0].command == Command::Status);
  CHECK(got[1].command == Command::Neighbors && got[2].command == Command::Routes && got[2].page == 2);
  CHECK(got[3].command == Command::Queue && got[3].page == 3 && got[4].command == Command::Stats);
  CHECK(got[5].command == Command::Diag && got[6].command == Command::Legacy && got[7].command == Command::Help);
  got.clear();
  feed("routes 0\rqueue -1\nroutes 33\nneighbors 1x\rstatus 2\nwhat\n");
  feed(std::string(80, 'a') + "diag\nstats\n");
  CHECK(got.size() == 8);
  for (int i = 0; i < 4; ++i) CHECK(got[i].command == Command::BadPage);
  CHECK(got[4].command == Command::Unknown && got[5].command == Command::Unknown);
  CHECK(got[6].command == Command::TooLong && got[7].command == Command::Stats);
  feed("diaq\bg");
  CHECK(input.idle(now + 499).command == Command::None);
  CHECK(input.idle(now + 500).command == Command::Diag);
  CHECK(input.idle(now + 501).command == Command::None);
}
static Data learnedPath(uint16_t target, uint16_t via) {
  auto d = parseData(vPosition);
  d.key.source = target;
  d.dest = 1;
  d.receiver = All;
  d.sender = via;
  d.hops = target == via ? 1 : 2;
  return d;
}
static void consoleTables() {
  TestPort t;
  CHECK(view(t, Command::Routes).total == 0 && contains("暂无"));
  t.inject(wire(learnedPath(4, 2)));
  auto a = view(t, Command::Neighbors);
  CHECK(a.total == 1 && a.rows[0].id == 2 && contains("可选"));
  auto b = view(t, Command::Routes);
  CHECK(b.total == 2 && b.rows[0].id == 2 && b.rows[0].via == 2 && b.rows[0].hops == 1);
  CHECK(b.rows[1].id == 4 && b.rows[1].via == 2 && b.rows[1].hops == 2 && contains("中继"));
  CHECK(t.submit(4,1,{'x'}) == Result::Ok);
  t.tick();
  CHECK(parseData(t.air.back()).receiver == b.rows[1].via);
  t.tick(PathLifetime);
  CHECK(view(t, Command::Neighbors).total == 0 && view(t, Command::Routes).total == 0);
  TestPort many;
  for (unsigned i = 2; i <= 254; ++i) many.inject(wire(learnedPath(i, i)));
  auto page = view(many, Command::Neighbors, 32);
  CHECK(page.total == 253 && page.shown == 5 && page.rows[4].id == 254);
  CHECK(view(many, Command::Routes, 1).shown == PageRows && contains("routes 2"));
  CHECK(view(many, Command::Routes, 32).rows[4].via == 254);
}
static void consoleQueue() {
  TestPort t;
  learn(t);
  CHECK(t.submit(2, 1, {'S','E','C','R','E','T'}) == Result::Ok);
  auto x = view(t, Command::Queue);
  CHECK(x.total == 1 && x.rows[0].id == 2 && x.rows[0].ttl == 60);
  CHECK(contains("待首发") && !contains("SECRET") && t.air.empty());
  t.tick();
  CHECK(view(t, Command::Queue).rows[0].waiting && contains("等确认"));
  t.tick(2500);
  CHECK(!view(t, Command::Queue).rows[0].waiting && contains("待重试"));
  t.tick(200);
  CHECK(view(t, Command::Queue).rows[0].tries == 2);
  t.tick(2500); t.tick(200); t.tick(2500);
  CHECK(view(t, Command::Queue).total == 0 && contains("没有待发"));
  CHECK(view(t, Command::Neighbors).rows[0].blockedSec == 30 && contains("暂避"));
  CHECK(view(t, Command::Routes).total == 0);
  CHECK(t.health.totals.sent == 3 && t.health.totals.retry == 2 && t.health.totals.timeout == 1);
  t.tick(30000);
  CHECK(view(t, Command::Routes).rows[0].via == 2);
  for (size_t i = 0; i < OutSlots; ++i) CHECK(t.submit(All,1,{'y'}) == Result::Ok);
  CHECK(view(t, Command::Queue, 4).shown == 8 && contains("全组") && contains("广播"));
  CHECK(view(t, Command::Queue, 5).shown == 0 && contains("共有 4 页"));
  CHECK(t.b.net.queued() == OutSlots && t.air.size() == 3);
}
static void consoleStats() {
  TestPort t(2);
  t.start(1,1);
  t.inject(vForeignPosition);
  t.inject(vPosition);
  t.inject(vPosition);
  Bytes bad = vPosition;
  bad.back() ^= 1;
  t.inject(bad);
  t.tick(100);
  auto st = view(t, Command::Stats);
  CHECK(st.foreign == 1 && st.decoded == 3 && st.hw.totals.crc == 1);
  CHECK(st.hw.totals.received == 1 && st.hw.totals.duplicate == 1 && st.hw.totals.ackSent == 1);
  CHECK(st.connected == 1 && st.bound == 1 && st.synced == 1);
  CHECK(t.rx(1,cursor(6,7,1)) == Att::Ok);
  CHECK(view(t,Command::Stats).hw.totals.saved == 1 && contains("保存回执 1"));
  t.inject(wire(learnedPath(4,3)));
  CHECK(view(t, Command::Diag).otherHop == 0);
  t.tick(1000);
  // The pinned two-hop vector already reached its limit. Only a fresh
  // message with a remaining hop can actually be forwarded.
  CHECK(t.health.totals.forwarded == 0 && t.logged("HOP_LIMIT"));
  auto next = learnedPath(4,3);
  ++next.key.seq;
  next.limit = 3;
  t.inject(wire(next));
  t.tick(1000);
  CHECK(t.health.totals.forwarded == 1);
  TestPort f;
  f.inject(vPosition);
  CHECK(view(f,Command::Diag).otherHop == 1);
}
static void consoleFault() {
  TestPort t(0);
  t.health.stopped = "存储异常";
  t.health.heap = 196*1024;
  t.health.minHeap = 188*1024;
  t.health.flashMB = 16;
  t.health.psramMB = 8;
  t.health.reset = "上电";
  t.health.uart = true;
  t.health.nvsChecked = true;
  t.health.totals.nvsFailures = 1;
  t.health.nvs = {"READBACK","ESP_FAIL",-1};
  view(t, Command::Diag);
  CHECK(contains("回读") && contains("READBACK") && contains("ESP_FAIL") && contains("0xFFFFFFFF"));
  CHECK(!contains("校验通过") && !contains("已就绪"));
  std::printf("\n[模拟回读故障]\n%s\n",rendered.c_str());
  view(t, Command::Status);
  CHECK(contains("启动中止"));
  t.health.nvs = {"OLD_CRC16", nullptr, 0};
  t.health.psramMB = 0;
  view(t, Command::Diag);
  CHECK(contains("记录校验") && !contains("ESP_OK") && contains("OPI PSRAM"));
}
static void consolePreview() {
  TestPort t;
  t.start(1,1);
  t.health.uart = t.health.ble = t.health.nvsChecked = true;
  t.health.flashMB = 16;
  t.health.psramMB = 8;
  t.health.heap = 182*1024;
  t.health.minHeap = 153*1024;
  t.health.stackFree = 5952;
  t.health.reset = "上电";
  learn(t);
  t.inject(wire(learnedPath(4,2)));
  t.tick(1500);
  CHECK(t.submit(4,1,{'h','i'}) == Result::Ok);
  t.tick();
  CHECK(t.submit(All,2,tail(vCoord0,10)) == Result::Ok);
  auto before = t.air.size();
  std::printf("\n[模拟数据 · 串口预览]\n");
  for (auto c : {Command::Studio, Command::Help, Command::Status, Command::Neighbors, Command::Routes,
                 Command::Queue, Command::Stats, Command::Diag}) {
    view(t,c);
    std::printf("%s\n",rendered.c_str());
  }
  CHECK(t.air.size() == before && t.b.net.queued() == 2);
}
