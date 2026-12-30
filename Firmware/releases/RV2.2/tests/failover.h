static void failover() {
  CommandLine input;
  for (char ch : std::string("paths 254 2")) input.feed(ch,1);
  auto q = input.feed('\n',1);
  CHECK(q.command == Command::Paths && q.target == 254 && q.page == 2);
  TestPort ble;
  ble.start(1,1);
  CHECK(ble.logged("CONN_MTU") && ble.logged("CAPABILITY_READ") &&
        ble.logged("SUBSCRIBE") && ble.logged("SYNC_READY"));
  TestPort busy;
  busy.inject(wire(learnedPath(4,2)));
  busy.inject(wire(learnedPath(4,3)));
  CHECK(busy.submit(4,1,{'b'}) == Result::Ok);
  busy.tick();
  for(int i=0;i<2;++i){
    busy.inject(wire(response(parseData(busy.air.back()),Busy)));
    busy.tick(1000);
  }
  CHECK(busy.air.size()==3 && parseData(busy.air.back()).receiver==2);
  busy.inject(wire(response(parseData(busy.air.back()),Accepted)));
  auto report=view(busy,Command::LinksReport);
  CHECK(!busy.logged("ROUTE_SWITCH") && report.rows[0].confirmed==1 &&
        report.rows[0].samples==0 && !report.rows[0].penalty);
  TestPort lost;
  lost.inject(wire(learnedPath(4,2)));
  lost.inject(wire(learnedPath(4,3)));
  CHECK(lost.submit(4,1,{'l'}) == Result::Ok);
  lost.tick();
  for(int i=0;i<3;++i){ lost.tick(AckTimeout); lost.tick(200); }
  CHECK(lost.air.size()==3 && !lost.b.net.queued() && lost.logged("TIMEOUT_LIMIT"));
  TestPort t, second(3), first(2), dest(4);
  t.inject(wire(learnedPath(4,2)));
  t.inject(wire(learnedPath(4,3)));
  Snapshot snap;
  snap.capture(t.b,{Command::Paths,1,4},t.now,t.health);
  CHECK(snap.total==2 && snap.rows[0].waiting && !snap.rows[1].waiting);
  CHECK(t.submit(4,1,{'x'}) == Result::Ok);
  t.tick();
  auto old = parseData(t.air.back());
  CHECK(old.receiver==2);
  for (int i=0;i<2;++i) {
    t.tick(AckTimeout);
    t.tick(200);
  }
  const auto rerouted = parseData(t.air.back());
  CHECK(t.air.size()==3 && rerouted.sameContent(old) && rerouted.hops==1);
#ifdef MW_STRICT_V2
  CHECK(rerouted.receiver==2 && !t.logged("ROUTE_SWITCH"));
#else
  CHECK(rerouted.receiver==3 && t.logged("ROUTE_SWITCH"));
  CHECK(view(t,Command::Changes).total==1);
  t.inject(wire(response(old,Accepted)));
  CHECK(t.b.net.queued()==1 && t.logged("ACK_MISMATCH"));
  // Both relays can forward when the first hop's ACK was lost.
  auto direct = learnedPath(4,4);
  direct.dest = 3;
  second.inject(wire(direct));
  direct.dest = 2;
  first.inject(wire(direct));
  second.inject(t.air.back());
  first.inject(t.air.front());
  second.tick(60);
  first.tick(60);
  t.tick(100);
  t.inject(second.air.front());
  CHECK(!t.b.net.queued());
  auto links = view(t,Command::LinksReport);
  CHECK(links.rows[0].attempts==2 && links.rows[1].attempts==1);
  CHECK(links.rows[1].samples==1 && links.rows[1].rtt==100 && links.rows[1].confirmed==1);
  second.tick(500);
  first.tick(500);
  CHECK(parseData(second.air.back()).receiver==4);
  dest.inject(second.air.back());
  dest.inject(first.air.back());
  CHECK(dest.b.net.newest()==1 && dest.logged("DUPLICATE"));
  TestPort stalled;
  stalled.inject(wire(learnedPath(4,2)));
  stalled.inject(wire(learnedPath(4,3)));
  CHECK(stalled.submit(4,1,{'y'})==Result::Ok);
  stalled.tick();
  stalled.tick(AckTimeout); stalled.tick(200); stalled.tick(AckTimeout);
  stalled.blockAir=true;
  stalled.tick(200);
  stalled.inject(wire(response(parseData(stalled.air.back()),Accepted)));
  CHECK(!stalled.b.net.queued() && !stalled.logged("ROUTE_SWITCH"));
#endif
}
