# FIX_REPORT

Branch: `fix/placeholders-and-wiring` (not pushed). Work follows the test-first workflow:
RED test, fix, full `mvn -B clean verify` (0 failures / 0 errors / 0 skipped), one commit per item.

**Progress: audit + 3 of 24 numbered items done. This report is a checkpoint, not the final report.**

## 0.2 — No-skipped-tests audit (commit `6ab68fd`)

- **Tests written first:** `meta/NoSkippedTestsGuardTest` (source scan: skip annotations, assumptions,
  `Thread.sleep`, empty catches, assertion-free tests).
- **RED:** the guard flagged 11 `Thread.sleep` calls, 2 empty catches, 7 assertion-free tests
  (e.g. `UPnPManagerTest`, `NatPmpManagerTest`, `ArgsParserUnitTest`, `TorrentCreatorTest`,
  `DhtNodeComprehensiveTest`, `MessageStreamEncryptionTest#computeSecretDeterministic`).
- **Fix:** sleeps replaced by latches / Awaitility (`awaitility` 4.2.1 added as test dependency);
  vacuous tests given real assertions; `TransferStats` got an injectable clock;
  `PerformanceMetrics` got `isClosed()`, `getLogIntervalSeconds()` and a package-private
  periodic-log hook; `NatPmpManager.isRunning()` added. CI: removed `-DskipITs` and both
  `-DskipTests`; added `.github/scripts/check-test-reports.sh` and a CI step that fails on any
  skipped test or an empty run.
- **Consolidation decisions:** none yet.
- **OPEN (not done):** `-DfailIfNoTests=false` / `failIfNoSpecifiedTests=false` remain in `ci.yml`
  and `nightly.yml`. They can only be removed once real `*IntegrationTest` / `*Stress*` classes
  exist (G2). The strict "no skip flags in build config" guard test is intentionally **not yet
  committed** so the branch stays green; it must be added together with G2.
- **OPEN:** `UPnPManagerTest` still performs real LAN discovery; it is replaced under W5.
- **OPEN:** audit of `DiagnosticDumpTest` (os.name branching), `PortMappingServiceTest`,
  `BencodeExceptionTest` is not finished (guard does not detect those patterns yet).

## 0.2 audit, part 2 — DiagnosticDumpTest, PortMappingServiceTest, BencodeExceptionTest

- **Tests first:** `DiagnosticDumpTest$OperatingSystemReportingTests` (Windows + Linux names injected),
  `...ErrorHandlingTests` (output dir whose parent is a regular file), `PortMappingServiceTest$PortMappingTests`
  (injected gateway discovery), `BencodeExceptionTest` (4 parser-behaviour tests replacing 2 tautologies).
- **RED:** Linux case reported the host OS: `OS: Windows 11 10.0` instead of `OS: Linux`
  (the Windows case only passed because the host is Windows, i.e. it would fail on Linux CI);
  `PortMappingServiceTest` `TimeoutException` (injection ignored, real network discovery ran).
  `BencodeExceptionTest` exercises existing behaviour, so it was proven sensitive by mutation:
  changing the parser message made `parserReportsUnterminatedIntegerWithPosition` fail with
  `Integer never ends near 1 ==> expected: <true> but was: <false>`; the mutation was reverted.
- **Fix:** `DiagnosticDump.generateDump(..., Function<String,String> systemProperty)` overload
  (old signature delegates with `System::getProperty`). The OS-dependent "impossible path" in the test
  is gone; the test now uses a path under a regular file, which fails on every OS. `PortMappingService`
  got a constructor taking a gateway-discovery `Supplier`; the old tests that swallowed exceptions or only
  asserted `assertNotNull(new X())` now assert real state.
- **Test correction (my test, not the code):** my first Bencode assertion expected position 0; the parser reports
  the position where the digits start (1). Test fixed; parser unchanged.
- **Open:** `PortMappingService` still ends with a stub ("UPnP fallback not in this class"); replaced under W5.
  The fake-gateway test of a *successful* mapping needs a configurable NAT-PMP port (W5).

## P1 — Upload speed/total were random numbers (commit `ca44c47`)

- **Tests first:** `TransferStatsUploadRateTest` (4), `UploadHandlerAccountingTest`,
  `TorrentSessionUploadFiguresTest`, `TransferSummaryPresenterTest` (4).
- **RED:** `expected: 0L but was: -1L` (rate/total stubs), `expected: 6753L but was: -1L`
  (UploadHandler total), presenter tests `UnsupportedOperationException`.
- **Fix:** `TransferStats` keeps timestamped upload samples and exposes
  `getUploadRateBytesPerSec()` over a 5 s sliding window using an injected clock.
  `TorrentSession` implements new `core/TransferView` and delegates to `TransferStats`;
  all simulated fields/methods deleted. TUI, status bar and statistics panel read real values;
  display logic moved to JavaFX-free `gui/presenter/TransferSummaryPresenter`.
- **Open:** the persisted `DownloadState.uploadedBytes` is added to the total under P6.

## P2 — Connected-peer count inflated (commit `e833366`)

- **Tests first:** `TorrentSessionPeerCountTest` (4).
- **RED:** `expected: 3 but was: 0`, `expected: 1 but was: 0`.
- **Fix:** removed `Math.max(1, workers)` and `connectedPeersEstimate`. A concurrent set of
  handshaken peers is updated through `onPeerHandshakeComplete` / `onPeerDisconnected`, called
  after the handshake on both outbound and inbound paths and on disconnect.
- **Open:** the test drives the two hooks directly; the loopback "3 real peers" version arrives
  with the G2 integration tests.

## B1 — Peer ID never randomised (commit `4f5a04f`)

- **Tests first:** `TorrentSessionPeerIdTest` (4), including a loopback test with a fake HTTP
  tracker and fake peer that compares the announced `peer_id` with the handshake peer ID.
- **RED:** `expected "-PN0100-" but was "-JT0100-"`, identical IDs across sessions, all-zero
  12-byte random part.
- **Fix:** one ID per session (`FormatUtils.generatePeerId()`, 12 random digits, prefix
  `-PN0100-`), used for every announce, handshake and metadata fetch. `FormatUtilsTest` prefix
  assertion updated for the new client prefix (test change is intentional).
- **Note:** the audit text said the ID "changes on every announce"; in fact it was constant
  (`copyOfRange` filled a throwaway copy), so the real defect was the zero-filled random part.
- **Open:** the "same ID across start/re-announce/stop" assertion covers announces seen so far;
  `stopped`/`completed` announces arrive with P4.

## P3 — Per-peer upload rate always "0 B/s" (commit `be5927c`)

- **Tests first:** `gui/presenter/PeerRowPresenterTest` (4): bytes sent through the real `UploadHandler` to one fake
  peer show the right rate (`"2.0 KB/s"` for 10 240 B in the 5 s window) and every other peer shows `"0 B/s"`;
  rate falls back to 0 after the window; rates are independent per peer.
- **RED:** `expected: "2.0 KB/s" but was: "0 B/s"` and `expected: "1.0 KB/s" but was: "0 B/s"`.
- **Fix:** extracted the P1 window logic into `core/SlidingRate` (injectable clock); `TransferStats` and
  `PeerStats` both use it (no second implementation). `PeerStats` got a clock-taking constructor; its upload
  rate is now the window rate (the old `updateRates` upload delta is gone, download handling unchanged).
  `PeerListPanel` renders the cell through the JavaFX-free `PeerRowPresenter`.
- **Decision:** `PeerStats.getUploadRateBytesPerSec()` changed from "rate since last `updateRates`" to the sliding
  window; existing Choker tests still pass.
- **Closed in Batch 3 item 2:** inbound peers are now in the peer table (see below).

## P4 — Tracker announces (commit `9450d2e`)

- **Problem:** every announce sent `uploaded=0` and event `started`, even re-announces; `min interval` was ignored;
  `completed` and `stopped` were never sent; `start()` ran peer discovery twice (once with the result discarded).
- **Tests:** `TrackerAnnouncerTest` (12, pure, injected clock/transport), `TrackerAnnounceProtocolTest` (real HTTP and
  UDP clients against `FakeHttpTracker` / `FakeUdpTracker` on loopback; full sequence `started, "", completed, stopped`;
  uploaded equals bytes served through `UploadHandler`), `HttpTrackerMinIntervalTest`, `TorrentSessionTrackerEventsTest`
  (whole session against fake tracker + `FakeSeeder`: `started, completed, stopped`, left=0 on completion).
  The B1 test was moved onto the same `support/` harness (no second harness).
- **RED:** `Expecting actual: ["started","started"] to contain exactly ["started","completed","stopped"]`;
  `expected: 120 but was: 0` (min interval); announcer stub: 12/12 failures on assertions.
- **Fix:** new `core/TrackerAnnouncer` (per-tracker state, started/none/completed once/stopped once, interval,
  min interval, 30 s floor, forced re-announce); `AnnounceResponse.minInterval()`; `HttpTrackerClient` parses
  `min interval`; `TorrentSession` uses it, sends real totals, announces `completed` once and `stopped` on stop
  (bounded to 5 s), and no longer double-discovers in `start()`.
- **Closed in Batch 3 item 1:** `TorrentSessionSeedingTest` checks the `uploaded` value the fake tracker receives with
  `stopped` equals the bytes the session served to a fake leecher.

## P5 — /api/stats returned hard-coded zeros (commit `e5162ff`)

- **Problem:** `totalUploaded`, `downloadRate`, `uploadRate` were literal 0, so `shareRatio` was always 0.
- **Tests:** `StatsControllerContractTest` (parses the real JSON envelope; asserts the exact key set and every value
  across three sessions: running, seeding, stopped) and `TransferStatsDownloadRateTest` (new download window).
- **RED:** `expected: 2000L but was: 0L` (totalUploaded); `expected: 800L but was: 0L`.
- **Fix:** `StatsController` sums `TransferView` figures; `TransferStats` gained a download `SlidingRate`;
  `TransferView`/`TorrentSession` expose `getDownloadRateBytesPerSec()`.

## P6 — /api/torrents rates were 0 and uploaded was never persisted (commit `a4a78e9`)

- **Problem:** `downloadRate`/`uploadRate` were literal 0; `uploaded` read `DownloadState.uploadedBytes`, which nothing
  ever updated, so it was 0 and restarts lost the total.
- **Tests:** `TorrentControllerContractTest` (every field), `UploadedBytesPersistenceTest` (stats -> state -> file ->
  reload -> stats round trip: 20 480 bytes in, 20 480 out, further uploads accumulate and restored bytes do not
  count as rate; and a real session resuming from a saved state keeps the earlier total).
- **RED:** `expected: 700L but was: 0L`; `expected: 20480L but was: 0L`; `expected: 7777L but was: 0L`.
- **Fix:** `TransferStats.persistInto/restoreFrom`; `TorrentSession` restores on start, syncs into `DownloadState`
  every second and before every save (periodic saver, stop, recheck); `getTotalUploadedBytes()` falls back to the
  persisted value when not started; `TorrentController` reports live rates and total.
- **Closed in Batch 3 item 1:** the live round trip (leecher downloads N bytes from a seeding session, stop, reload,
  `uploadedBytes == N`) is in `TorrentSessionSeedingTest`.

## P7 — TransferStatsEvent was never published (commit `0742756`)

- **Problem:** `WebSocketStatsPublisher` listened for `TransferStatsEvent`, but nothing in the codebase ever published
  one, so WebSocket clients never received stats; the frame also had no torrent hash, peer count or progress.
- **Tests:** `TransferStatsPublishingTest`: `tick()` publishes exactly one event per *running* torrent with real
  rate/bytes/peers/progress; `start()` schedules at a fixed 1 s period; end to end, a `WebServer` on ports 0 with a
  raw RFC 6455 client (`support/RawWebSocketClient`) receives `{"type":"stats",...}` frames carrying the real values.
- **RED:** `Expected size: 1 but was: 0` (no event published); `Wanted but not invoked: scheduleAtFixedRate`;
  `SocketTimeoutException: Read timed out` (no frame arrives).
- **Fix:** new `web/TransferStatsTicker` (1 s, injected scheduler); `WebServer` takes a sessions supplier
  (`HeadlessServer` passes the session manager), exposes the bound WebSocket port; the stats frame now includes
  `hash`, `peers`, `progress`; the publisher unsubscribes from the `EventBus` on stop (it leaked listeners before).

## Batch 3.1 — Seeding after completion (commit `2edd246`)

- **Decision (yours):** `Config.seedAfterComplete`, default true; false keeps the old stop-on-completion behaviour.
  The settings-dialog checkbox comes with P18.
- **Problem:** `start()` returned and `stop()` ran as soon as the last piece arrived, so a finished torrent could never
  upload; the unchoke round was a real 10 s `Thread.sleep` that tests could not drive.
- **Tests:** `TorrentSessionSeedingTest` (session downloads from `FakeSeeder`, announces `completed`, keeps running;
  `FakeLeecher` connects, is unchoked by a hand-fired round, downloads all 3 pieces; the tracker's `stopped` announce
  carries `uploaded == 49152`, and so does the persisted `.state`; and `seedAfterComplete=false` stops on completion),
  `ConfigSeedAfterCompleteTest`.
- **RED:** `Expecting value to be true but was false` (session stopped right after completion, `runner.isAlive()`).
- **Fix:** `TorrentSession` seeds on a stop latch after completion (state `SEEDING`); the unchoke round is a method run
  by an injected `PeriodicRunner` (real daemon timer in production, `ManualPeriodic` in tests, period 10 000 ms
  asserted); once complete the round ranks interested peers by *upload* rate instead of download rate;
  `isCompleted()` is now only true when the pieces are all there (it was also true after giving up with no peers).
- **Test changes for the old behaviour:** `TorrentSessionTrackerEventsTest` and the session test in
  `UploadedBytesPersistenceTest` now set `seedAfterComplete=false`, because they assert the stop-on-completion flow.
- **Note:** the CLI (`DownloadSessionHandler`) now keeps seeding after completion until Ctrl-C unless the config sets
  `seedAfterComplete: false`.

## Batch 3.2 — Peer table showed only outbound peers (commit `26d2a9c`)

- **Problem:** the table (and `/api/peers`) read `activePeers`, which only holds peers we dialled; the peers that dial in
  and that we upload to were invisible.
- **Test:** `TorrentSessionPeerTableTest`: a session holding piece 0 downloads from a stalling fake seeder (outbound) while
  a `FakeLeecher` dials in (inbound) and is served that piece; the snapshot must hold both, rows come from
  `PeerRowPresenter.row`, the inbound row shows the per-peer upload rate of the served bytes and the outbound row `0 B/s`.
- **RED:** `Expected size: 2 but was: 1` (one outbound and one inbound peer).
- **Fix:** `TorrentSession` keeps `inboundPeers` (registered after the handshake with the choker's `PeerStats`, removed in
  `finally`) and `getActivePeersSnapshot()` returns both. They are kept apart from `activePeers` so the request
  scheduler never picks an inbound peer as a block source. The row building moved out of the JavaFX `PeerInfo` into
  `PeerRowPresenter.row(ActivePeer)` (a `PeerRow` record), so inbound and outbound rows share one code path.
- **Test I had to correct:** my first expectation of the client column (`FL 0001`) was wrong; the existing format is
  `FL 0.0.0.1`. The format itself is unchanged.

## Batch 3.3 / P10 — DHT ping (commit `c3d2b58`)

- **Problem:** `ping` sent the datagram, slept a fixed second, then returned `pendingRequests.containsKey(txn)`, a map
  nothing ever wrote to, so it was always false; `bootstrap` therefore never succeeded, and it pinged the public routers
  even when the caller's own node had answered. Transaction ids were `"t" + currentTimeMillis`, so two requests in
  the same millisecond collided. Output went to `System.out/err`.
- **Tests:** `DhtPingBootstrapTest` (loopback only): ping to a live node is true in under 300 ms, ping to an unbound port
  is false within the timeout, bootstrap with one live node is true and the node lands in the routing table, bootstrap
  with nobody answering is false.
- **RED:** `Expecting value to be true but was false` (ping and bootstrap).
- **Fix:** `DhtSettings` (injected clock, `RandomGenerator`, socket opener, request timeout, fallback list, back-off);
  one future-based `query()` registers the `CompletableFuture` under the transaction id *before* sending, `handleResponse`
  completes it, `orTimeout` bounds the wait, `close()` fails the rest; ids come from a counter; `bootstrap` tries the
  caller's nodes first and the public routers only if none answered, and waits between attempts on a latch that
  `close()` releases (no `Thread.sleep`); `System.out/err` replaced by the project `Logger`.
- **Existing test changed:** `DhtNodeUnitTest.bootstrapWithInvalidAddressDoesNotThrow` bootstrapped with default
  settings, i.e. it contacted the public routers and waited out their back-off. It now uses loopback settings and asserts
  `false`. Nothing else in the DHT tests asserted the old behaviour.

## Batch 3.4 / P12 — KRPC errors were dropped (commit `f9d9d41`)

- **Problem:** `handleError` was an empty method, so a node answering `y:"e"` left the caller waiting until its
  timeout and the error code was lost.
- **Tests:** `DhtKrpcErrorTest`: a fake node replies `e: [201, "Generic Error"]`; the query future fails with a
  `KrpcException` carrying code 201 and the message, well before the (10 s) timeout; `ping` treats an error reply (204)
  as "not answered" and returns promptly.
- **RED:** `Expecting a throwable with cause being an instance of KrpcException but was java.util.concurrent.TimeoutException`.
- **Fix:** `handleError` parses the `e` list (code, message) and completes the matching pending future exceptionally
  with the new `KrpcException`.

## Batch 3.5 / P8 — announce_peer tokens were the literal "dummy" (commit `f411c38`)

- **Problem:** every `get_peers` reply carried the 5-byte token `"dummy"`, `announce_peer` never checked it (anybody could
  plant peers), `implied_port` was ignored, the same peer could be stored twice, and our own `sendAnnouncePeer` sent
  `"dummy"` instead of the token the remote node had issued.
- **Tests:** `DhtTokenTest` (loopback, injected clock and seeded random, raw `KrpcTestClient`): a valid token is stored;
  the token is 20 bytes; a wrong token gets KRPC 203 and is not stored; a token from 6 minutes ago is accepted; one from
  11 minutes ago is rejected; `implied_port=1` stores the sender's UDP port; announcing twice stores once; and a real
  `DhtNode` announces to another node using the token that node returned from `get_peers`.
- **RED:** `expected: "e" but was: "r"` (bad/expired token accepted), `Expected size: 20 but was: 5` (token length),
  `Expecting actual: ... but some elements were not expected` (implied port, duplicate).
- **Fix:** token = SHA-1(requester IP bytes + secret); secrets rotate every 5 minutes on the injected clock (lazily, on
  use), the current and previous secret are accepted, a gap of 10 minutes or more discards both; bad or missing token ->
  error 203 "Bad Token"; `implied_port`; de-duplicated storage; `announcePeer` asks each node for a token with `get_peers`
  and announces with it.
- **Open (until P11):** the nodes `announcePeer` talks to still come from the flat routing table; P11 replaces that with
  an iterative lookup that collects tokens along the way.

## Batch 3.6 / P9 — get_peers returned no nodes, find_node did not exist (commit `0129c45`)

- **Problem:** with no peers stored, `get_peers` answered `nodes: ""` ("simplified - just return empty for now"), so no
  requester could ever walk towards a target; `find_node` was missing from `handleQuery` (silently dropped, like every
  unknown query).
- **Tests:** `DhtClosestNodesTest`: 20 nodes seeded into the routing table (each in its own bucket, so the test stays valid
  when P11 adds real buckets); both `get_peers` and `find_node` return exactly the 8 XOR-closest ids, nearest first,
  208 bytes of 26-byte compact node info with the right IPs and ports; `find_node` without a target gets KRPC 203;
  an unknown query gets 204 Method Unknown.
- **RED:** `Expected size: 208 but was: 0` (get_peers); `SocketTimeoutException: Receive timed out` (find_node and unknown
  query were never answered).
- **Fix:** `encodeCompactNodes` (IPv4 only; IPv6 nodes are skipped until `nodes6` is added), `find_node` handler, 204 for
  unknown methods, `addNode` seam for tests.

## Batch 3.7 / P11 — Real Kademlia (commit `afeeeab`)

- **Problem:** the "routing table" was a `Map` capped at 100 entries with no buckets and no eviction; `getPeers` asked the
  3 closest known nodes once and never followed the nodes they returned (responses were not even parsed for `nodes`);
  `announcePeer` only told nodes already in the flat map; nothing refreshed stale parts of the table; a node joining
  the network learned nothing beyond the node it pinged.
- **Tests (all loopback, injected clock / seeded random, no sleeps, no public host):**
  - `RoutingTableTest` (17): bucket index = highest differing bit, XOR distance ordering (measured to the target, not
    to zero), `closest` sorted and complete, own id never stored, `randomIdInBucket`, K=8 capacity, the oldest contact is
    pinged before any replacement, an answering oldest is kept and the newcomer dropped, a dead or timed-out oldest is
    replaced, re-seeing a contact makes it most recent, one pending candidate per bucket, buckets are independent,
    stale buckets after 15 minutes / fresh after `touchBucket` / empty buckets never stale.
  - `CompactNodesTest` (4): 26-byte IPv4 and 38-byte IPv6 entries, round trip, partial trailing entry, null.
  - `IterativeLookupTest` (7): converges on the 8 truly closest nodes from one seed in a 60-node simulated network, stops
    without asking everyone, collects peers and per-node tokens, skips unresponsive nodes, exactly ALPHA=3 queries in
    flight, no seeds, never queries or returns our own id.
  - `DhtNetworkTest` (3): 30 real `DhtNode`s, each joined through only the previous one. A hash is chosen so neither the
    announcing end nor the finding end is among its 8 closest; the far end finds the peer through the lookup. Mutation
    check: with the lookup removed from `getPeers` this test fails (it did *not* before I added that precondition, so
    the first version of the test was too weak). Plus: every node knows at least 3 others, and the peer ends up on 2 to
    8 of the closest nodes including the single closest.
  - `DhtRefreshTest` (1): a bucket is refreshed only after 15 minutes, with a find_node for a random id inside that
    bucket, and only once; `DhtEvictionTest` (1): a full bucket pings its oldest over UDP and replaces it when it does
    not answer.
- **RED:** unit tests against stubs (18 failures, 3 errors); node level: `Expecting ArrayList: ... to contain peer`
  (far end found nothing), `routing table of a node ... >= 3`, `stored on several of the closest nodes`,
  `refreshStaleBuckets: expected: 1 but was: 0`.
- **Fix:** `RoutingTable` (160 buckets, K=8, ping-oldest eviction, 15-minute staleness on the injected clock), `Contact`,
  `CompactNodes` (`nodes` and `nodes6`, parsed from every response and emitted in replies), `IterativeLookup`
  (ALPHA=3 rounds, ends when the K closest live candidates were all asked, collects peers and tokens, no
  wait/notify). `DhtNode`: nodes that answer or query us enter the table; `bootstrap` ends with a lookup of our own id (the
  join); `getPeers` = stored peers + lookup; `announcePeer` = lookup, then announce to each closest node with its token;
  a daemon task refreshes stale buckets every minute.
- **Open:** the routing table is not persisted across restarts; there is no IPv6 end-to-end test (only the codec is
  tested; the socket opener decides whether the node listens on IPv6); the refresh timer period (1 minute) is real time,
  only the staleness decision uses the injected clock.

## Batch 4.0 — Build hygiene: who wrote ECJ classes into target/ (commit `48e4deb`)

- **Finding:** the Red Hat Java extension (`redhat.java` 1.59, the Eclipse JDT language server, i.e. ECJ) is running with this
  folder as a workspace (`workspaceStorage/60556d9a.../redhat.java/jdt_ws`, project `com.example-jtorrent-cli`). Its
  auto-build writes ECJ-compiled classes, which tolerate compile errors and throw "Unresolved compilation problem" at
  runtime, into `target/classes`. The pom itself uses plain javac (`maven-compiler-plugin` 3.12.1, no ECJ).
- **Choice:** a Maven property `build.dir` (default `target`, used as `<build><directory>`), so CLI builds run with
  `-Dbuild.dir=target-cli` and share nothing with the IDE; `target-cli/` is git-ignored. I did not touch `.vscode`
  (it would change your IDE for everyone who clones the repo). Default builds are unchanged.
- **Result:** clean `mvn -B clean verify -Dbuild.dir=target-cli` on HEAD (javac only): 1216 run, 0 failures, 0 errors,
  0 skipped. All RED/GREEN runs from here on use `-Dbuild.dir=target-cli`.
- **Observed flake (not reproduced):** the first javac run failed two timing-sensitive tests
  (`TorrentSessionPeerIdTest` 30 s handshake wait, `PieceVerifierTest$PerformanceTests` 10 s limit) at the moment the
  language server was re-importing the project after my pom edit (CPU starvation); both pass alone and the full rerun
  was green.

## Batch 4.1 — P11 follow-up: DHT timer on the injected runner, persisted routing table (commit `9db6ea2`)

- **Problem:** the bucket refresh ran on its own real-time `ScheduledExecutorService`, the routing table and node id were
  lost on every restart (full bootstrap each time).
- **Tests:** `DhtRefreshTest` (refresh is scheduled on the injected runner every 60 s, nothing happens at minute 0, after
  16 simulated minutes firing the runner by hand sends find_node for a random id in the stale bucket),
  `DhtPersistenceTest` (node id + 6 contacts incl. an IPv6 one survive close/start; corrupt file ignored; missing file
  created on close; no state file configured means nothing is written).
- **RED (javac classes):** `Expecting path ... to exist` (nothing written on stop); `refresh is scheduled on the injected
  runner` (nothing scheduled there).
- **Fix:** `DhtSettings.timer(PeriodicRunner)` (loopback default never fires) and `stateFile(Path)`; `DhtNode` loads id and
  contacts on start, saves atomically on close, and schedules the refresh on the runner; `TorrentSession` passes its own
  `PeriodicRunner` and `<stateDir>/dht.state`, so tests that drive the session's runner also drive the DHT.
- **Test adjusted:** the seeding test asserted the *last* scheduled period was 10 000 ms; it now asserts the list of periods
  contains it (the DHT may share the runner).

## Batch 4.2 — P14 + W6: bandwidth and connection limits (commit `dd1225e`)

- **Problem:** `TorrentSession` built a `BandwidthLimiter` from the config but never attached it to a `PeerConnection`, so
  `maxUpload`/`maxDownload` (and `--max-upload/--max-download`) did nothing. Three limiter classes existed
  (`BandwidthLimiter`, `RateLimiter`, `PerTorrentBandwidthLimiter`) plus an unused `ConnectionLimiter`; none ran on an
  injectable clock. `PeerConnectionManager` limits were fixed constants (150 / 80), per session, and peers turned
  away at the limit were never retried. Inbound peers bypassed all limits.
- **Real bug found on the way:** `TorrentSessionManager.addTorrent` of a `.torrent` file always threw "Cannot determine info
  hash" (the session parses the file only in `start()`), so the REST add path worked for magnets only. Failing tests:
  the three `TorrentSessionManagerLimitsTest` tests errored with exactly that message. Fixed by reading the hash from the file.
- **Tests (all on simulated time):**
  - `BandwidthLimiterTest` (12): 100 KB/s download and upload caps grant 1000 KB +/-5% over 10 s; independent directions;
    0 = uncapped (also after a cap was removed); a runtime change is in force after one 100 ms refill interval
    (lowered and raised); per-torrent plus global caps; bytes taken from a torrent bucket are given back when the global cap
    grants less; `acquire*` waits on the injected sleeper (500 KB at 100 KB/s = ~5 simulated s); concurrent callers never
    exceed the bucket.
  - `PeerConnectionBandwidthTest` (3): over a real loopback socket pair, 992 KB read under a 100 KB/s download cap
    advances the simulated clock by 9-10.5 s, the same for writes under an upload cap, none without a limiter.
  - `PeerConnectionManagerLimitsTest` (5): per-torrent, global (across torrents) and half-open limits, connections still
    being established count against the limits, a freed slot can be taken again.
  - `TorrentSessionMaxPeersTest` (1): maxPeers=5, 10 stalling loopback seeders offered: never more than 5 connected over a
    4 s window, and after one connected seeder is closed the count returns to 5 with a peer that had been turned away.
  - `TorrentSessionManagerLimitsTest` (4), `SpeedLimitFlagsTest` (3): the flags -> Config (KB -> bytes) -> limiter of a
    running session; one shared limiter for all sessions; runtime `setSpeedLimits`/`setTorrentSpeedLimits`; the shared
    connection budget uses `Config.maxGlobalPeers`.
- **RED:** limiter tests against a grant-everything stub: 7 of 10 failed on assertions (e.g. `Expecting actual: 1024000+ to
  be between 972800 and 1075200`); `PeerConnectionManagerLimitsTest`: 5 of 5 `Expecting value to be false but was true`;
  `TorrentSessionMaxPeersTest`: `expected: 5` (all 10 peers connected, the limit was a fixed 80);
  `TorrentSessionManagerLimitsTest`: `IllegalStateException: Cannot determine info hash` and `Expecting value to be false
  but was true`.
- **Fix:** one `scheduler.BandwidthLimiter` (token buckets, 100 ms refill, injected clock + sleeper, global and per-torrent,
  0 = unlimited, runtime-changeable, refund on partial grant); `PeerConnection` writes/reads in the chunks it allows;
  `PeerConnectionManager` has configurable global/per-torrent/half-open limits with a `beginConnect/endConnect` reservation
  that counts connections in progress; `TorrentSession` reserves a slot for outbound **and inbound** peers, registers
  inbound peers with the manager, defers peers turned away and retries them every second when a slot frees up;
  `TorrentSessionManager` owns the shared limiter and manager. `Config.maxGlobalPeers` (default 200) added.
- **Deleted:** `core/RateLimiter` + `RateLimiterTest` (its limit/zero/concurrency tests are covered by the new
  `BandwidthLimiterTest`), `scheduler/PerTorrentBandwidthLimiter`, `core/ConnectionLimiter` + `ConnectionLimiterTest`
  (`PeerConnectionManager` already did the job; its half-open/global/per-torrent cases are now in
  `PeerConnectionManagerLimitsTest`), and the old `BandwidthLimiterTest` cases (its per-socket limit is gone with the feature).
  Test count goes from 1221 to 1172 because of these deletions.
- **Open:** the GUI (`DownloadManagerPanel`) still creates sessions with its own `new Config()` and no shared limiter, so GUI
  torrents are not capped by the application's limits; `DownloadCoordinator` (uses the limiter but is not used by any
  production code) is left as is; the Config getters are in bytes per second while its JSON keys
  (`maxUploadKBps`/`maxDownloadKBps`) and the CLI flags are in KB/s; no REST endpoint for changing limits at runtime yet (W-items).

## Batch 4.3 — P15 + W9: disconnect and ban (commit `7557263`)

- **Problem:** the peer table's Disconnect and Ban menu items only logged (`// TODO: Implement ... in TorrentSession`);
  `IPBanlistManager` was used by nothing in production code, handled IPv4 only (an `InetAddress` was matched by its host
  string, so IPv6 never matched), had no eMule `.dat` support and no persistence.
- **Tests:**
  - `IPBanlistFormatsTest` (7, files in `src/test/resources/blocklists/`): P2P plaintext incl. names containing colons and
    range edges; eMule `.dat` (zero-padded octets, access level < 128 is filtered, 128 and above is not); IPv6 CIDR, IPv6
    range, IPv4 CIDR in a mixed list, IPv4-mapped addresses both ways; matching by bytes with no name lookup; manual
    bans/ranges/unbans survive a reload; a corrupt or missing file; `clear()` is saved.
  - `TorrentSessionBanTest` (6): `disconnectPeer` closes the fake seeder's socket and `BlockRequestTracker` shows the
    block that was pending is no longer requested (so another peer can be asked); unknown peer returns false; after
    `banPeer("127.0.0.2")` the connected leecher is closed, a new inbound connection from 127.0.0.2 is refused while
    127.0.0.1 is still welcome; a tracker result on 127.0.0.2 is never dialled while the allowed peer is; discovery
    results (tracker/DHT/PEX style lists) lose banned single IPs and ranges; the list is saved to disk.
  - `IPBanlistSharingTest` (6): one list per state directory shared by all sessions, the blocklist from the settings is
    loaded once, `blocklistPath` survives the config JSON round trip with Windows backslashes, PEX results drop banned
    addresses, the session manager bans across torrents and imports a list.
  - `PeerActionsPresenterTest` (6), `BlocklistPresenterTest` (5): the table/settings actions without JavaFX.
- **RED:** `IPBanlistFormatsTest`: `Expecting value to be true but was false` (IPv6, persistence), `expected: 2` (eMule),
  `expected: 4` (IPv6 list); `TorrentSessionBanTest`: disconnect returned false (`Expecting value to be true but was
  false`), `Expecting empty but was: [[45, 80, 78, ...]]` (the banned seeder had been dialled), withoutBanned `but the
  following elements were unexpected`; sharing + presenters: 17 of 17 assertion failures against stubs.
- **Fix:** `IPBanlistManager` rewritten on 128-bit numbers (IPv4 as mapped), P2P / eMule / CIDR / range / single parsing, atomic
  save of manual bans, `forConfig(config)` shared per state directory; `TorrentSession.disconnectPeer`/`banPeer`
  (`PeerControl`), banned peers refused inbound, never dialled, and dropped from tracker/DHT results (also in the magnet
  path); `PexManager.setBanlist`; `TorrentSessionManager.banPeer/importBlocklist/getBanlist`; `PeerActionsPresenter` and
  `BlocklistPresenter` wired to `PeerListPanel` and a new "Import blocklist..." button in the settings dialog.
- **Also fixed:** `Config` wrote string fields unescaped and parsed JSON by splitting on every comma, so a Windows path
  (backslashes) produced invalid JSON and a comma in any string broke the parse. Strings are now escaped on write, and the
  parser splits outside quotes and un-escapes `\` and `\"` only (other backslash sequences in legacy files are kept as written).
  Limitation: a legacy config whose path ends in a lone backslash followed by the closing quote cannot be told from an
  escaped quote.
- **Open:** `PexManager` is still not connected to any session (peer exchange itself is a later item), so the PEX filter is
  covered at `PexManager` level only; the GUI's Ban closes connections of the selected torrent only (GUI sessions are not
  in a shared registry), the ban itself is shared by all sessions in the process and refuses the others at their next
  connection; imported blocklist entries are re-read from the file at start rather than saved in `banlist.txt`.

## Batch 4.4 — P13 + W1: streaming reads real bytes (commit `ffa8bd8`)

- **Was:** `StreamingManager.readData` returned placeholder data, the piece selector worked on names, the HTTP server had no real
  Range handling, and nothing started it.
- **Tests (new):** `StreamingReadTest` (two-file+ torrent, reads across piece and file boundaries byte-identical, blocks on an
  incomplete piece until it completes, waits only for needed pieces, timeout, priority recorded), `StreamingPieceSelectorTest`
  (file offset to pieces), `PieceManagerStreamingTest`, `RequestSchedulerPriorityTest`, `HttpStreamServerTest` (200/206/416,
  suffix, open-ended, clamped, ignored multi-range, HEAD, 404/400/405, mime types), `StreamingEndToEndTest` (gated loopback
  seeder + real session + authenticated REST Range request; the needed piece is requested ahead of the normal order),
  `StreamActionPresenterTest`, `StreamingManagerLifecycleTest`.
- **Replaced:** the old `StreamingManagerTest` and `StreamingPieceSelectorTest` only asserted not-null and used file-name keys.
- **RED:** reads returned zeros (`expected: [74, -128, ...]`), blocking/timeout tests failed (`Expecting code to raise a
  throwable`, `Expecting value to be true but was false`), scheduler priority `expected: 3`, HTTP Range 9 of 13 failing
  against the old server, presenter 5 of 5.
- **Fix:** `StreamSource` seam (`TorrentSession.asStreamSource()`), `PieceManager.whenComplete/setPriorityPieces/
  getPriorityCandidates`, priority pieces first in `RequestScheduler`, `RangeResponder`, `MimeTypes`, loopback
  `HttpStreamServer` (`/stream/{hash}/{index}`), REST `GET|HEAD /api/torrents/{hash}/files/{index}/stream` (`StreamEndpoint`,
  authenticated), `Config.streamPort` + `--stream-port`, started by `HeadlessServer` and the GUI, GUI "Stream" context-menu
  action (`StreamActionPresenter`, URL to clipboard). The unused "reserved" fields are gone.
- **Open:** multi-range requests are answered with the whole file (allowed by RFC 7233); the GUI action copies the URL rather than
  launching a player; the GUI stream server and the GUI's own sessions are not yet shared with a headless instance.

# Batch 5

## Batch 5.1 — One shared Config and session manager in the GUI (commit `27c1c83`)

- **Was:** `DownloadManagerPanel.addDownload` built `new Config()` and an unshared `TorrentSession` per download, so settings
  saved in the dialog never reached a session, each session had no global limiter, and the Ban action only closed the selected
  torrent's connections. The dialog also saved to a hard-coded `config.json` of its own.
- **Tests:** `GuiServicesTest` (3): a value saved in the config file is the one a GUI-created session uses (same instance,
  same limiter value); two GUI sessions share one global limiter; banning from torrent A's peer list closes the same IP in
  torrent B (two loopback seeders). `TorrentSessionStopEarlyTest`.
- **RED:** `expected: 7 but was: 50`, `Expecting actual not to be null` (no shared limiter), `Expecting value to be true but was
  false` (the second torrent's peer was not disconnected).
- **Fix:** `gui/GuiServices` (no JavaFX types): loads the config once through `config/ConfigStore` (the same file the dialog
  saves to, atomic write), owns the one `TorrentSessionManager`; `addDownload`/`removeDownload`; `peerControl(session)` makes Ban act
  on every torrent. `MainWindowController`, `DownloadManagerPanel`, `SettingsDialog`, `PeerListPanel`, `MenuBarController` use it.
  A config file that exists but cannot be read stops the app with a message naming the file (the parser itself still falls back
  to defaults on malformed JSON until P19, item 5.3).
- **Real bug found and fixed:** `TorrentSession.stop()` threw `NullPointerException` when a magnet session was stopped before its
  metadata arrived (shared limits path used `torrentFile.infoHash()`); test `TorrentSessionStopEarlyTest`.
- **Open:** every session still opens its own listening `ServerSocket` on `config.getPort()`, so with several torrents only the
  first can accept inbound peers (the others log "Failed to start incoming peer listener"). Needs one shared listener that routes
  by info hash; not done here.
- **Note:** `Config` stores speed limits in whole KB/s (see 5.3).

## Batch 5.2 — DownloadCoordinator deleted (commit `0b3ce49`)

- **Was:** `core/DownloadCoordinator` (246 lines) was never constructed by production code; `TorrentSession` has its own
  receive/verify/upload path.
- **Behaviour it had that `TorrentSession` lacked, now moved:**
  - a hash-verification failure counter (`TorrentSession.getVerificationFailures()`),
  - `PieceCompletedEvent` publishing for every verified and every failed piece.
  Tests: `TorrentSessionPieceEventsTest` (valid pieces announced with hash/length/index and zero failures; a corrupted piece is
  counted, announced as invalid and requested again). RED: `ConditionTimeoutException` (nothing was counted or published).
- **Behaviour it already shared:** write/verify/reset (covered by session download tests), bandwidth limiting (now in
  `BandwidthLimiter` + `PeerConnection`, `BandwidthLimiterTest`, `PeerConnectionBandwidthTest`), upload counters and rate
  (`TorrentSessionSeedingTest`).
- **Recheck:** the coordinator's recheck test had no `TorrentSession` equivalent (`forceRecheck` had no test at all), so
  `TorrentSessionRecheckTest` was added. It found two real bugs, fixed: `forceRecheck` left a damaged piece recorded complete in the saved
  state (new `DownloadState.markPieceMissing`; RED `Expecting value to be false but was true`), and it left the files open after
  reading them (temp dir could not be deleted on Windows).
- **Tests dropped:** all 14 tests of `DownloadCoordinatorTest` were deleted with the class: write/complete/hash-failure/failure
  counting → `TorrentSessionPieceEventsTest`; limiter tests → the limiter tests above; upload counting → seeding test; recheck →
  `TorrentSessionRecheckTest`; "works without a limiter" and "null for an incomplete piece" had no production counterpart left.

## Batch 5.3 — P19: one JSON implementation (commit `d0785c7`)

- **Was:** three hand-written readers/writers: `Config` (a comma/colon splitter that fell back to defaults on anything it did not
  understand), `JsonResponse` (a second parser that returned nested values as raw strings and malformed input as an empty map) and
  string-formatted JSON in `WebSocketStatsPublisher` and `WebServer`'s health endpoint.
- **Now:** `util/Json` (+ `JsonException`), RFC 8259, no dependency: `parse` (maps, lists, strings, `Long`/`Double`, booleans,
  null; unknown keys kept), `write`, `writePretty`. Errors give line, column and the key/index path, e.g.
  `Invalid JSON at line 1, column 14 (at $.maxPeers): expected a value but found end of input`. Nesting beyond 256 and duplicate keys
  are errors. `Config.fromJson/toJson`, `JsonResponse`, the WebSocket publisher and `/health` all use it.
- **Config is strict:** a type error names the key (`"maxPeers" must be a whole number but is "many"`), out-of-range ints are errors,
  an empty or truncated file is an error. Unknown keys are ignored. `ConfigStore.load` therefore never silently replaces a broken
  file by defaults.
- **Fixed open item:** a path ending in a backslash before the closing quote is now unambiguous (`"C:\data\\"`); a legacy file with an
  unescaped single backslash (`"C:\data"`) is rejected at the bad escape instead of guessed at. This is a behaviour change for
  hand-edited legacy files; the error says where.
- **Tests:** `JsonTest` (16: nesting, every escape incl. `\"`, `\`, `A`, surrogate pairs, longs/negatives/decimals/exponents,
  booleans/null/unknown keys, 20 malformed inputs with exact messages, depth limit, writer escapes/pretty/NaN, round trip),
  `ConfigJsonTest` (8: exact errors, type errors, trailing backslash, unicode escapes, every file in `src/test/resources/configs/`
  and `config.example.json` round-trips), `JsonResponseTest` updated.
- **RED:** `JsonTest` 13 failures + 3 errors against the stub (`expected: ... but was: null`, `Expecting code to raise a throwable`);
  `ConfigJsonTest` 4 failures (`Expecting code to raise a throwable`), `JsonResponseTest` 1.
- **Tests changed (not weakened):** `JsonResponseTest` used to assert that malformed input parses to an empty map and that nested
  values are raw strings; both now assert the strict behaviour. `StatsControllerContractTest`/`TorrentControllerContractTest`
  read nested data as real maps/lists instead of re-parsing strings.
- **Not JSON:** `DownloadState` (state files) is bencoded, the DHT state and `banlist.txt` are plain formats, so there was nothing to
  convert there; the only config-like files in test resources are the new `configs/*.json`.
- **Environment-dependent test fixed on the way:** `UPnPManagerTest` sent a real SSDP search to the LAN. When this machine's router
  (192.168.0.1) started answering, its description fetch timed out after 5 s and the test (5 s join) failed on HEAD as well as on
  this change. `UPnPManager` now takes the search address/port and the timeouts (`new UPnPManager(addr, port, discoveryMs,
  httpMs)`, default unchanged) and the tests send the search to loopback, so they no longer depend on or touch the network.
  They still only cover the "no gateway" paths; a fake gateway for the happy path comes with W5.
- **Open:** speed limits are stored in whole KB/s (`maxUploadKBps`), so a limit that is not a multiple of 1024 is rounded down on save.

## Batch 5.4 — P18: the settings dialog (commit `4a93d89`)

- **Was:** the dialog filled connection timeout, UPnP, auto-start, seed-after-complete, DHT port, bootstrap nodes, log level/file, piece
  timeout and queue size from hard-coded strings ("TODO: Add to Config"), validated only five fields and saved four of them;
  `Config.copy()/copyFrom()` dropped the web/stream ports (saving the dialog reset `webPort` to its default).
- **Config:** new `connectionTimeoutMs`, `upnpEnabled`, `autoStart`; JSON, copy/copyFrom, defaults and `config.example.json` for every setting
  (`dhtPort`, `dhtBootstrapNodes`, `pieceTimeoutMs`, `requestQueueSize`, `streamPort`, `webPort`, `webSocketPort` included). Defaults
  equal the values the code used before (connect 5 s, request timeout 15 s, queue 15), so nothing changes for existing users.
  `ConfigSettingsTest` also checks by reflection that `copy()` and `copyFrom()` carry every field.
- **Presenter:** `SettingsPresenter` (load / validate every field with its own message / save / apply). Nothing is changed when any field is
  invalid or the file cannot be written; the stream server moves to the new port first and the old one keeps running if the new port is
  taken. `SettingsDialog` is now a thin view over it; it gained a stream-port field, and "auto-start" now says what it does.
- **Each setting takes effect** (test in parentheses):
  - connection timeout → `PeerConnection.connect` (`SessionSettingsTest`, through a new `TorrentSession.setPeerConnectionFactory` seam);
  - request queue size and piece timeout → `RequestScheduler`/`BlockRequestTracker`, live (`RequestSchedulerSettingsTest`, `SessionSettingsTest`
    against a seeder that never answers);
  - DHT port and bootstrap nodes → `DhtNode` (`SessionSettingsTest`: the fake bootstrap node receives a query from the configured port;
    this wiring existed already, so it is a characterisation test and was never RED);
  - log level/file → the logger (`LoggingSettings`, `LoggingSettingsTest`; applied at GUI start, headless start and by the CLI);
  - speed limits, max peers → shared limiter and connection manager of running torrents (`SettingsPresenterTest`);
  - auto-start → `GuiServices.addDownload` (`GuiServicesTest`);
  - stream port → the stream server restarts on the new port (`SettingsPresenterTest`);
  - UPnP → stored only, as agreed (W5 wires it); the dialog says so.
- **REST:** `GET|PUT /api/settings/limits` (`SettingsController`): reads/changes the live limiter, saves the config, authenticated, exact
  errors for bad input (`HeadlessServerSettingsTest`, 7 tests over HTTP). `HeadlessServer` now loads `--config <file>` (default
  `config.json`) and applies the log settings at start.
- **RED:** `ConfigSettingsTest` 4 of 5 failed (`expected ... but was` defaults, missing JSON keys); `RequestSchedulerSettingsTest`
  `expected: 3 but was: 15` and a stale timeout that never elapsed; `LoggingSettingsTest` 3 failures + `NoSuchFile` against a no-op stub;
  `HeadlessServerSettingsTest` 4 failures against a stub controller. **Not RED:** `SettingsPresenterTest`, `SessionSettingsTest` and the new
  `GuiServicesTest` cases were written together with their implementation; I checked them afterwards by mutation (presenter without
  `save` and without `applyRuntimeSettings` fails 5 tests; hard-coding auto-start, queue size, piece timeout or connection timeout each
  fails the matching test). That check found one weak test (the piece-timeout session test also passed with the 15 s default), now
  tightened to 10 s.
- **Open:** a change of the DHT port or bootstrap nodes only applies to torrents started afterwards (the DHT node is created per
  session); the dialog's max-peers is per torrent (global max is still config-only); UPnP is not active (W5).

## Batch 5.5 — P16 + W12: properties dialog and per-file priorities (commit `058a34e`)

- **Was:** `showPropertiesForSelected` was a `TODO`; `TorrentInfoPanel` existed but nothing opened it, its file tab had checkboxes
  that did nothing and its tracker tab showed made-up "Unknown / 0 / 0" status columns. `DownloadState` stored `filePriorities`
  but nothing read them.
- **Piece selection:** `FilePieceMap.pieceLevels` turns one `FilePriority` per file into one level per piece (the highest priority
  among the files that have bytes in the piece, so a piece shared by a skipped and a wanted file is still fetched; empty files own
  nothing). `PieceManager.setPieceLevels` makes every strategy (random-first, rarest, sequential, endgame) and the priority-piece
  list ignore level-0 pieces, request higher levels first and low ones last, and `isComplete()` means "every wanted piece is
  complete" so the session finishes without the skipped files.
- **Session:** `TorrentSession.setFilePriority/getFilePriority` apply at once, are saved in the `.state` file and restored after a
  restart; a priority chosen before the torrent is loaded is applied at start. Unknown file index is refused with
  `The torrent has no file N`.
- **Dialog:** `PropertiesPresenter` (name, info hash, size, piece count/length, save path, files with size and priority, trackers,
  created by / comment / date, private flag, share ratio) feeds `TorrentInfoPanel`: General, a Files table with a priority
  drop-down per file, and a Trackers list without the invented status columns. Double-click/menu "Properties" opens it.
- **RED:** `FilePieceMapTest` 4 of 6 and `PieceManagerLevelsTest` 5 of 6 failed on assertions against no-op stubs;
  `SessionFilePriorityTest` 3 of 3 failed; `PropertiesPresenterTest` 5 of 5 failed (empty values returned by the stub).
- **Open:** raising a priority of a skipped file after the torrent already finished (state "seeding") does not restart the download
  until the torrent is resumed; the properties dialog is not covered by a scene test (its logic is in the presenter, as agreed);
  the Peers and Piece Map tabs of `TorrentInfoPanel` were not touched.

## Batch 5.6 — P17: system tray (commit `7bc70c0`)

- **Was:** `SystemTrayManager` was never instantiated; its pause/resume/add handlers were `TODO`s, its status fields were
  "reserved", and "Open Downloads Folder" opened `~/Downloads` regardless of the settings.
- **Now:** `java.awt.SystemTray` sits behind `TrayPort` (`AwtTrayPort` is the only class that touches AWT).
  `SystemTrayManager` is AWT/JavaFX-free: Pause All / Resume All call the new `TorrentSessionManager.pauseAll()/resumeAll()`
  (stop every running torrent / start every stopped one, returning the count), Add Torrent runs the add dialog, Open Downloads
  Folder opens the configured download directory (a failure is shown as a balloon instead of swallowed), Show and double-click
  show the window, Exit removes the icon and quits. The tooltip is recomputed every 2 s from the live sessions: downloading and
  seeding counts, peers, real download and upload rates; the icon follows. `JTorrentApplication` starts it only when
  `AwtTrayPort.isAvailable()`.
- **RED:** `SystemTrayManagerTest` 11 of 12 failed on assertions (the stub installed the tray but did nothing; the twelfth, "tray
  cannot be used", passed against the stub because `false` was its answer); `TorrentSessionManagerPauseResumeTest` failed with
  `expected 1 but was 0`.
- **Open:** `AwtTrayPort` itself is not unit-tested (it needs a desktop with a tray; the logic above it is); closing the window
  still quits the application, it does not minimise to the tray.

# Batch 6 (networking)

## Batch 6.1 — one shared inbound listener (commit `929b1b0`)

- **Was:** every `TorrentSession` opened its own `ServerSocket` on `config.getPort()`, so with several torrents only the first
  one could accept inbound peers; the others logged a bind failure.
- **Now:** `InboundListener` owns the socket. `TorrentSessionManager` opens it on the first `startTorrent` (port from the config,
  moved by `applyConfigLimits()` when the settings change, closed in `shutdown()`). For each connection it (1) refuses a banned
  address before reading anything, (2) reads the 68-byte handshake, closing anything that is not the BitTorrent protocol,
  (3) finds the running session of that info hash, closing unknown ones, (4) reserves a slot with `beginConnect` (global,
  per-torrent and half-open limits), (5) hands the socket to `TorrentSession.acceptInboundPeer`, which answers the handshake with
  `PeerConnection.handshake(byte[])`. A session that is not part of a manager (CLI, tests) starts its own `InboundListener`
  for just its torrent, so there is still one implementation.
- **RED:** `SharedInboundListenerTest` (8 tests): 6 of 7 failed against the old code (`IOException: Info hash mismatch` for the
  second and third torrent, `Expecting value to be false/true` for the unknown-hash, banned and limit cases); the eighth, port
  rebinding, was written with the listener and has no RED run.
- **Open:** IPv6 listening is item 6.4; encryption detection on the same socket is item 6.2.

## Batch 6.2 — W4: Message Stream Encryption (commit `bd856d6`)

- **Was:** `MessageStreamEncryption` (Javadoc "BEP 7"; MSE has no BEP) had the right group and RC4 discard but its "handshake" methods
  (`createInitialPayload`, `verifyHandshake`) were not the protocol (no pads, no req2/req3, no VC, no crypto_provide/select) and
  nothing used the class. Peer public keys of 0 or >= P were accepted.
- **Now:** `MseHandshake.initiate/respond` implement the full exchange (Ya/PadA, Yb/PadB, HASH('req1',S), HASH('req2',SKEY) xor
  HASH('req3',S), ENCRYPT(VC, crypto_provide, PadC, IA), ENCRYPT(VC, crypto_select, PadD), RC4 keyA/keyB with 1024 bytes discarded,
  synchronisation on req1 and on the encrypted VC, 512-byte pad limits, IA accepted). `MessageStreamEncryption` keeps the
  primitives (group, private/public key, secret, hashes, `Rc4`) and now rejects public keys that are not group elements.
  Config `encryption`: `disabled` (default, as before) | `enabled` | `forced`; the old `encryptionEnabled` key is still read
  (true = enabled); the settings dialog has an Encryption drop-down (presenter validates it).
  - Outbound (`PeerConnection.connect`): `enabled` tries MSE and on failure redials in plaintext; `forced` fails. Also used by the
    metadata fetcher.
  - Inbound (`InboundListener`): the first 20 bytes tell a plaintext handshake from MSE; `forced` closes plaintext, `disabled`
    closes MSE, otherwise the SKEY of req2 is looked up among the running torrents of the manager (a wrong hash is closed).
- **Tests** (all written after the implementation, so there is **no RED run**; instead the checks below):
  - `MseSpecVectorsTest` (6): RFC 6229 RC4 vectors at offset 0 and 1024, and DH public keys, secret, req1, req2^req3, keyA/keyB and
    both keystreams computed by an independent implementation (Python hashlib/pow/ARC4).
  - `MseHandshakeTest` (10): our initiator's exact bytes, and our responder's answer, against transcripts built by that independent
    implementation (including an IA payload and the RC4 stream continuing after the handshake); wrong req2; invalid DH value;
    noise; missing sync marker; real sockets with FORCED on both sides and a check that "BitTorrent protocol" never appears on the wire.
  - `EncryptionNetworkTest` (9): encrypted outbound to the manager's listener exchanges BitTorrent messages; `enabled` falls back
    to a plaintext-only seeder (and uses encryption with a capable one); `forced` never uses a plaintext seeder and refuses plaintext
    leechers; `disabled` refuses MSE; unknown info hash closed; two torrents, the encrypted peer reaches the right one.
  - Mutation checks (listener's forced refusal, the plaintext fallback, the req2 comparison each disabled) failed 7 of those tests.
  - Presenter/Config: `SettingsPresenterTest` was updated first and failed (3 assertion failures) before the field was wired;
    `ConfigSettingsTest` +3.
- **Migrated/dropped tests:** `MessageStreamEncryptionTest` lost `InitialPayloadTests` (2) and `HandshakeVerificationTests` (3),
  which tested the two non-spec methods that were deleted; its zero and all-0xFF peer key tests now expect the
  `IllegalArgumentException` instead of "no exception". `full.json` uses `"encryption": "enabled"`.
- **Flaky test fixed on the way:** the first verify of this item failed `StreamingEndToEndTest` (from item 4 of batch 4):
  it assumed random-first selection had not already asked for piece 54 among its 15 pipelined requests, which is wrong in about
  one run in five. It now waits for the gated pipeline to stop growing and picks a file offset whose piece was not requested.
- **Open:** the initiator's "responder selected plaintext" branch is only reachable against a third-party client (our responder
  always prefers RC4), so it has no test; we send no IA (the BitTorrent handshake follows the negotiation, one more round trip);
  `disabled` remains the default.

## Batch 6.3 — W3: peer exchange, ut_pex (commit `f41c523`)

- `peer/UtPex` codec (BEP 11): added/added.f/dropped, IPv4 and IPv6 keys, partial entries refused, port 0 skipped.
- `TorrentSession`: ut_pex advertised in the extended handshake together with our listen port; one round per 60 s on the
  injected `PeriodicRunner` sends added/dropped per peer, only when something changed; received peers pass the ban list,
  an own-listener check, and de-duplication before `deferPeer` (connection limits apply there). Private torrents and
  `pexEnabled=false` advertise nothing, schedule no round and ignore incoming ut_pex.
- Real bug found by the three-session test: the worker pool was sized to the first batch of peers, so any peer found
  later (PEX, deferred) queued behind a blocked worker and never connected. The pool now has `MAX_CONCURRENT_WORKERS` threads.
- Tests: `UtPexTest` (7, RED against a stub: 5 assertion failures, 2 "Unexpected end of data"), `PexSessionTest` (7: handshake
  advert, off switch, private torrent, round contents and drops, banned address never dialled, own listener not dialled,
  A reaches C through B on three loopback sessions). Support: `FakePexPeer`.
- Disclosure: the first RED run of `PexSessionTest` failed with timeouts because `FakePexPeer` used a 19-byte peer id (a test
  bug, fixed). A clean RED against the old session code was run afterwards: all 7 failed (timeouts/assertions).
  `FakePexPeer` is test code, `UtPex` was written to its tests.
- Open: PEX flags 0x01 (encryption) are not set; `dropped` is not sent for peers we never announced.

## Batch 6.4 — W5: port mapping and IPv6 (commit `ff13d1c`)

- `network/PortMappingService` rewritten: UPnP IGD first, then NAT-PMP, then PCP; the stub "UPnP fallback not in this class"
  is gone. `UPnPManager` moved from `core` to `network` and is used by the service. Gateway addresses and ports are
  injectable (`Endpoints`), `NatPmpManager`/`PcpManager` take a port and a request timeout. Renewal at half the lease on the
  injected `PeriodicRunner`; every mapping is deleted on `close()`.
- `TorrentSessionManager`: when `upnpEnabled`, the shared listen port (TCP) and, with DHT on, the DHT port (UDP) are mapped on a
  background thread; a port change or turning UPnP off in the settings moves/removes the mappings; `shutdown()` deletes them.
  The settings dialog note no longer says "not active yet".
- `HttpTrackerClient`: `peers6` (18 bytes per peer) is parsed next to `peers`.
- Real bugs found by the fakes (each fixed):
  - `PcpManager.parseMapResponse` skipped 4 of the 16 bytes before the ports and read them from the nonce.
  - `NatPmpManager.close()`/`PcpManager.close()` shut the executor down before deleting mappings (RejectedExecutionException).
  - UPnP sent `InetAddress.getLocalHost()` as the internal client; it now uses the local address that routes to the gateway.
  - `TorrentSession.handlePieceData` verified and announced a piece again when a duplicate block of an already complete piece
    arrived (flaky `TorrentSessionPieceEventsTest`). RED: new test with `FakeSeeder.duplicatingBlocks()` (extra events), then fixed.
- Tests: `PortMappingServiceTest` (8, RED: 7 assertion failures against a stub, e.g. `[not implemented]`; replaces the old
  tests, which only checked empty initial state), `PortMappingWiringTest` (4, RED: 3 condition timeouts, the mapping never
  happened), `HttpTrackerPeers6Test` (3, RED: 2 assertion failures), `SharedInboundListenerTest` +1 (IPv6 on `::1`),
  `TorrentSessionPieceEventsTest` +1. Support: `FakeIgdGateway` (SSDP + description + SOAP), `FakePortMapServer` (NAT-PMP/PCP).
- Disclosure: the `::1` inbound test passed without a code change (no RED run): the JDK wildcard `ServerSocket` is already
  dual-stack, so `IPv6Support` is not needed for the listener and stays unused. `nodes6` decoding was already implemented and
  covered by `CompactNodesTest`; no new DHT test was added.
- Open: UDP trackers have no IPv6 peers (the protocol has none); `IPv6Support` remains unused; no real-router test.

## Batch 6.5 — close to tray, DHT restart at runtime (commit `5b84f5a`)

- Config `closeToTray` (default true, JSON key `closeToTray`, in `config.example.json`, a checkbox in the settings dialog and a
  field of `SettingsPresenter.Form`). `gui/presenter/CloseRequestPresenter.onCloseRequested(trayInstalled)` returns
  `HIDE_TO_TRAY` only when the tray icon is installed and the option is on; otherwise `QUIT`. `JTorrentApplication` consumes the
  close event and hides the stage for `HIDE_TO_TRAY` and sets `Platform.setImplicitExit(false)` once the tray is up;
  `SystemTrayManager.isInstalled()` is new.
- `TorrentSession.applyDhtSettings()`: closes the node when DHT is switched off, starts one when switched on, restarts it
  when the DHT port or the bootstrap nodes changed, does nothing when unchanged. `TorrentSessionManager.applyConfigLimits()`
  calls it for every session on a background thread (bootstrapping can be slow). Accessors `getDhtPort()`,
  `getDhtWorkingNodes()`, `getDhtGeneration()`.
- Tests: `CloseRequestPresenterTest` (4, RED: 2 assertion failures against a stub that always quit), `ConfigSettingsTest` and
  `SettingsPresenterTest` extended (RED: 2 assertion failures, from a stub setter), `DhtRestartTest` (5; RED: 3 condition
  timeouts, the node never moved), `SystemTrayManagerTest` +1 (written with the code, no RED run).
- Open: the stage hide/show on close is JavaFX code and is exercised only through the presenter; there is no TestFX run of the
  real window. Each session still owns its own DHT node, so several sessions on one DHT port fight over it (pre-existing).

# Final batch (parts A–E)

Part A (A1 PEX, A2 port mapping and IPv6, A3 close to tray and DHT restart) is batch 6.3–6.5 above. Differences from the
A2 text: `IPv6Support` is not used, see 6.4.

## B1 — W7: one choker, BEP 3 (commit `e402b9c`)

- `ChokingManager` (unused) deleted; `scheduler/Choker` is the single choker and `TorrentSession.runChokeRound` now only
  sends the CHOKE/UNCHOKE messages for what `Choker.runChokingAlgorithm(seeding)` decides (it used to carry its own copy of
  the algorithm with hard-coded 6+1 slots and ignored `uploadSlots`).
- Rules: `uploadSlots` regular slots ranked by download rate while leeching and by upload rate while seeding; one optimistic
  slot rotated every 30 s that never repeats the previous peer when another exists and prefers peers connected in the last
  30 s; a peer that unchoked us and sent nothing for 60 s is snubbed and loses its regular slot. Rounds every 10 s on the
  injected `PeriodicRunner`. Clock and `RandomGenerator` are injected; `PeerStats` now uses its injected clock everywhere
  (it still read `System.currentTimeMillis()` in four places).
- Slot clamp (6..10) removed: the settings allow 1..100. `ChokerTest`/`ChokerAlgorithmTest` clamp tests changed accordingly.
- Tests: `ChokerBep3Test` (6; RED: 5 assertion failures against a stub), `TorrentSessionSeedingTest` +1 (`uploadSlots=1` with
  three interested leechers unchokes exactly two; RED against the old session: the condition never held, all three were
  unchoked).

## B2 — W7: one peer scorer, eviction, corrupt-piece blame and auto-ban (commit `193a712`)

- Consolidation: three scoring classes existed (`PeerScorer`, `core/PeerScore`, `PeerScoring`) next to the quality score of
  `PeerStats`. `PeerScorer` and `PeerScore` (unused) are deleted; `PeerScoring` is the one scorer and was rewritten: scores per
  IP (a reconnect from another port is the same peer), no private timed ban list (it duplicated the ban list), and a ban handler
  called once when an IP reaches `maxCorruptPieces` (new config key, default 3, in `config.example.json`).
- It was never created in production; `TorrentSessionManager` and standalone sessions now create it and the handler bans the IP
  through the shared ban list for every torrent and closes its connections (`banPeer`).
- Blame: `TorrentSession` remembers which peers sent blocks of each unverified piece; on a failed hash they all get
  `recordHashFailure`, on a good piece `rewardGoodPiece`. When several peers contributed blocks to one failed piece all of
  them are blamed (the blocks cannot be told apart after the hash fails).
- Eviction: `PeerConnectionManager.registerPeer` already had it but `beginConnect` refused at the limit before it could run.
  `beginConnect` now closes the worst peer of the torrent when at the per-torrent or global limit, only if it scores below an
  unknown peer and is not sending us at least 16 KiB/s.
- Tests: `PeerScoringTest` (3; RED: 2 assertion failures against a stub that never banned), `PeerConnectionManagerEvictionTest`
  (4; RED: 2 assertion failures, the two guards that nothing is evicted passed), `TorrentSessionCorruptPeerTest` (RED: the
  peer was never banned, 90 s condition timeout; with `FakeSeeder.corrupting()`), `ConfigSettingsTest` extended.

## B3 — W7: endgame (commit `1bd6937`)

- `EndgameManager` (unused, with its own copy of the request bookkeeping and a "10 pieces left" rule) rewritten as a thin policy
  over `BlockRequestTracker`: endgame starts the moment every missing block of every wanted piece has been requested, evaluated
  after each request is issued; a block may be asked of at most three peers and never twice of the same peer. `RequestScheduler`
  owns it and asks it for a duplicate when it has no unrequested block left for a peer. `forceRecheck()` resets it.
- `BlockRequestTracker.requestersOf` and `fulfillBlock` (removes every request for an arrived block and returns the other
  peers). `TorrentSession` sends CANCEL to those peers and discards a block that is already present or whose piece is complete
  (`getDuplicateBlocksDiscarded`), instead of writing it again (before, a repeated block was written and counted again).
- Tests: `EndgameSchedulerTest` (5; RED: 5 assertion failures against a stub), `EndgameSessionTest` (2, two gated
  `FakeSeeder`s: every block requested from both, CANCEL for all four blocks reaches the loser, result byte-identical; and
  `duplicatingBlocks()`). The session tests were written after the code; mutation checks (CANCEL not sent; duplicate guard
  reduced to the complete-piece case) made them fail, and the duplicate test was tightened (>= 3 discarded) after the first
  mutation did not flip it. `FakeSeeder` gained `requestedBlocks()` and `cancelledBlocks()`.

## B5: queue manager (commit `90d721b`)

- Two queue classes existed and neither was reachable. Decision: `AdvancedQueueManager` deleted; `TorrentQueueManager`
  rewritten as the single queue, owned by `TorrentSessionManager`. It takes the three limits as suppliers and a clock, keeps
  the priority order, and starts, stops and queues `Queueable`s (the sessions). `startTorrent` now means "request": the
  torrent starts or waits (state Queued); `stopTorrent`, `pauseAll` and `removeTorrent` release it. Reordering never preempts a
  running torrent; lowering a limit stops the lowest-priority active ones, which then wait.
- Config `maxActiveDownloads` (3), `maxActiveSeeds` (5), `maxActiveTorrents` (0 = no limit), in `config.example.json`, the
  settings dialog (`SettingsPresenter.Form` has three more fields, validated 0..1000) and REST `GET|PUT /api/settings/queue`.
  `POST /api/torrents/{hash}/queue {"move": top|up|down|bottom}`; the list shows `state: QUEUED` and `queuePosition`.
  GUI: `QueuePresenter` (status text, pause/resume/move) and a move context menu on the download table.
- Bugs found on the way: `GET /api/torrents` threw for any torrent that had not started (metadata not loaded), which
  is exactly a queued torrent; a start task already submitted could run after a pause or shutdown and leave the session running.
- Tests: `TorrentQueueManagerTest` (10; RED: 10 assertion failures against a stub), `HeadlessServerQueueTest` (2, over REST),
  `QueuePresenterTest` (3), `SettingsPresenterTest` and `TorrentControllerContractTest` extended. Mutation check: ignoring the
  limits fails the REST test. `TorrentFixture.create` gained a seeded overload.
- Open: a start task that passed the "still wanted" check can still run just after a stop (the window is a few instructions).

## B8: keep-alive and silent peers (commit `0b43b54`)

- `KeepAliveManager` ran its own threads on the wall clock and nothing used it. Rewritten as a policy over an injected clock:
  `tick(links)` sends a keep-alive when nothing was sent for two minutes (`KEEP_ALIVE_AFTER_MS`) and drops a peer that has
  sent nothing for longer than `peerTimeoutSeconds` (new Config key, default 180, minimum 10) or that cannot be written to.
  `PeerConnection` now records `lastSentAt`/`lastReceivedAt` (injectable clock). `TorrentSession.useClock` plus a round every
  30 s on the session's `PeriodicRunner`; dropping goes through `disconnectPeer`, which returns the peer's outstanding block
  requests to the pool so other peers are asked for them.
- Tests: `KeepAliveManagerTest` (6; RED: 5 assertion failures against a stub), `KeepAliveSessionTest` (2, `FakeSeeder`s on an
  injected clock: keep-alive arrives at two minutes and not before; the silent peer is dropped at the timeout; the config
  timeout is honoured). The second session test first passed against the stub because the 15 s piece timeout drops a
  stalled peer anyway; it was tightened to require the drop within 5 s of the clock moving. `ConfigSettingsTest` extended.
  `FakeSeeder` records keep-alives and now records requests even when stalling.
- Open: the "blocks asked of another peer" clause is covered by `disconnectPeer`'s existing returned-requests test and by the
  session test completing from the second peer; endgame also duplicates those blocks, so the session test alone cannot
  prove the re-request path.

## C1: command line (commit `d9b28cc`)

- `Main` only ever launched the GUI. The old `ArgsParser`/`CliArgs`/`CommandHandler` and the handlers were not referenced
  by anything. Replaced by `cli/Cli` (one class: dispatch, per-command checking, the commands) and `cli/LaunchOptions`
  (`--config`, `-o`, `--max-upload`, `--max-download`, `--stream-port`, `--port`, `--ws-port`, `--password`, `-v`, applied to
  the config for one run; used by the GUI via `GuiServices.open(file, overrides)` and by `HeadlessServer.main`).
- Dispatch: no arguments or `--gui`/`gui` start the GUI; `serve`/`headless` start `HeadlessServer`; `download`, `magnet`,
  `create`, `validate-torrent` (`validate`), `debug announce`; `--help`/`-h`/`help` print usage on stdout (exit 0); an unknown
  command or option, a missing value or a wrong number of arguments prints the problem and the usage on stderr and exits 2;
  a command that fails exits 1.
- Consolidation/deletion decisions: `PeerTestHandler`, `StorageTestHandler` ("Simulating download...") and
  `SchedulerTestHandler` deleted (they simulated work, they tested nothing a user could use); `MagnetResolverHandler` (DHT query
  that only printed peers) replaced by `magnet`, which downloads through the session (BEP 9 metadata, then content);
  `AnnounceTestHandler` kept as `debug announce` (it makes a real announce). `SpeedLimitFlagsTest` and `ArgsParserUnitTest`
  deleted with the classes they tested (flag values are now covered by `CliDispatchTest`, `LaunchOptions` is exercised by the
  README examples and `CliCommandsTest`).
- Bug found by the magnet test: `MetadataFetcher` required the extended handshake to be the very next message, so any peer
  that sent its bitfield or unchoke first (BEP 10 allows it) made metadata exchange fail; it now skips up to 20 other messages.
- `BuildInfo.version()` (Maven-filtered `build.properties`) for `--version`.
- Tests: `CliDispatchTest` (9), `CliCommandsTest` (6: create then validate round trip, overwrite refusal and garbage,
  `download` against `FakeHttpTracker` + `FakeSeeder` byte-identical, `-o`, missing file, `magnet` via BEP 9 with
  `FakeSeeder.withMetadata`), `ReadmeCliExamplesTest` (every `java -jar ...` command in the README is checked and the
  long-running ones are dispatched; usage text in the README equals `--help`). RED: 23 failures and 3 errors against a stub.
  Decision: README commands that need the network are validated (parsed, dispatched, flags checked), not executed; the same
  commands are executed against the fakes in `CliCommandsTest`.
- README changes: usage block replaced by the real one; headless mode is `serve` (not `-Djava.awt.headless=true` with
  no command); `--port` is the REST port (it was documented as the BitTorrent port); `--input`, `announce-test`,
  `peer-test`, `storage-test`, `run-scheduler-test` removed; `debug announce` and `--stream-port` documented; exit codes.
- Dockerfile unchanged: it starts `HeadlessServer` directly (`--port 8080 --ws-port 8081` are still accepted); `serve` is the
  same code path. Verified for real in D1/E6.

## C2: delete the low-value modules (commit `fa6c087`)

- Deleted, none of it reachable from `Main`, the GUI or `HeadlessServer`: `automation/` (RuleEngine, rules, RuleAction,
  ScheduleManager, BandwidthSchedule, its own `Label`/`LabelManager`), `core/LabelManager` (nothing reachable uses labels, so
  no label manager is kept), `core/BatchOperationManager`, `core/StalledDownloadDetector`, `scheduler/SuperSeedingManager`,
  the `rss/`, `search/`, `plugin/` and `proxy/` packages, and their tests (`RSSFeedTest`, `RuleEngineUnitTest`,
  `ProxyManagerUnitTest`). No config key, settings field, REST route or CLI flag referred to any of them (checked by grep over
  `Config`, `web/`, the presenters, `config.example.json`, the Docker files); the README did, see below.
- Also deleted because the reachability test listed them and they were unused duplicates or unwired features: `dht/PexManager`
  (the session uses `peer/UtPex`; its ban-filter test was replaced by `PexSessionTest.peersLearnedThroughPexAreDialledUnlessBanned`),
  `network/IPv6Support` (the open item from the networking batch), `storage/EnhancedDiskManager` + `FileAllocator` +
  `FileMover` + `AllocationStrategy` + `AsyncPieceVerifier` (a second disk manager that nothing used, with
  `@SuppressWarnings("unused")` fields). Consequence: no file preallocation and no "move completed files" feature; both are
  differences from a production client (see the final summary).
- New guards: `ReachabilityGuardTest` (E2; reads the compiled class graph from the three entry points; RED listed 50-odd
  classes) and `ReadmeScopeTest` (the README must not mention RSS, search, plugins, proxy, automation rules, schedules, super
  seeding, labels, batch operations; RED listed 21 lines).
- Deviation from the plan, recorded: the reachability test cannot be empty yet because C8, C9 and C10 wire the remaining
  classes (events, speed graph, log viewer, logging classes). It carries an explicit list `WIRED_BY_LATER_ITEM` (12 classes,
  each with the item that wires it); a listed class that has become reachable fails the test, and the list must be empty
  after C10.
- README changes: removed batch operations, the automation/proxy/rss/search/plugin rows and tree entries, the architecture
  diagram labels, "Bandwidth scheduling" (now "Bandwidth limiter, choker, peer statistics"); added the download queue line.
- Verification note: the full run before the last edit showed 1 failure (the reachability test missing `DhtStatsEvent` in its
  pending list, which only looked reachable earlier through the deleted `PexManager`); after adding it, the guard tests
  were run on their own and pass; nothing else changed.

## C8: GUI panels show live data (commit `3ae66c1`)

- **Speed tab**: `SpeedGraph` is now built from two rate suppliers and a new `gui/presenter/SpeedHistory` (samples in KB/s, window, current/average/peak). The main window feeds it the summed `TransferView` rates of every session. Tests `SpeedHistoryTest` (5). RED: 4 assertion failures against a stub.
- **Log tab**: `LogViewerPanel` follows the logger's file through `gui/presenter/LogTailer` (appends, partial lines, truncation/rotation, stack-trace continuation lines, level and text filter). Tests `LogTailerTest` (7). RED: 7 assertion failures against a stub. Consolidation: `LogStore` and `LogEntry` (an in-memory copy nothing fed) deleted with their tests; the file is the single source.
- **Trackers tab**: `TrackerStatus` and `TrackerAnnouncer.statuses`, `TrackerRowPresenter`, `TorrentSession.getTrackerStatuses`. Tests `TrackerStatusTest`, `TrackerRowPresenterTest`, `TorrentSessionTrackerStatusTest` (mutation-proven: an empty status list errors both session tests).
- **Files tab**: every row showed 0 % and "Normal". `FileProgressPresenter` computes per-file progress from completed pieces (pieces shared by files, short last piece); priorities come from the session; the table refreshes every 2 s. Tests `FileProgressPresenterTest` (4); RED: 1 failure and 2 errors against a stub.
- **Pieces / Info tabs**: already read the live bitfield and session; unchanged.
- **Create torrent**: logic moved to `TorrentCreationPresenter` (validation, tracker parsing, piece sizes, info hash). Tests `TorrentCreationPresenterTest` (4) include running the produced file through `validate-torrent`. RED: 2 failures and 2 errors against a stub.
- **About** shows `BuildInfo.version()`, not the hard-coded 1.0.0.
- **TestFX + Monocle** (`testfx-junit5` 4.0.18, `openjfx-monocle` 21.0.2, test scope): `MainWindowSmokeTest` builds the real main window headless with a temp config, asserts the Speed, Log, Trackers, Files and Pieces tabs exist and that About shows the build version. Pure wiring, so proven by breaking it: renaming the Speed tab made it fail. This closes the earlier "no TestFX run" open item.
- Reachability: `SpeedGraph`, `LogViewerPanel`, `LogStore`, `LogEntry` removed from the pending list.
- Open: the `AboutDialog` GitHub URL still reads `yourusername`; E1 will force a decision.

## C9: logging, metrics and diagnostics (commit `b52e364`)

- **Rotating file logger**: `RotatingFileLogger` is now the only file sink of `Logger`; the old append-only `Files.writeString` path is gone (consolidation: two writers did one job, the rotating one kept). It writes synchronously (the old 10 000-entry queue dropped lines when full and made tests racy), counts bytes not characters, and rotates `app.log` to `.1`..`.N`. Level, file, `logMaxFileKB` (10240) and `logBackupCount` (5) come from `Config`, applied by `LoggingSettings.apply`. Tests `RotatingFileLoggerTest` (4). RED: size rotation and byte counting failed on assertions (no `.1` file); the other two were already true.
- **Restored tests**: my C8 `git rm -r` of the logging test folder also deleted `LoggerTest`, `LoggingSettingsTest`, `PerformanceMetricsTest` and `DiagnosticDumpTest`, which test live classes. They are back unchanged.
- **Metrics fed from real paths** into `PerformanceMetrics.shared()`: bytes, peers connected/disconnected and pieces from `TransferStats` and `TorrentSession`; verified/failed pieces at verification; disk reads/writes in `DiskManager`; tracker announces and response time in `TrackerAnnouncer`; DHT queries in `DhtNode`; gauges (torrents, peers, pending requests, rates) refreshed at scrape time. Unfed constants `PIECE_DOWNLOAD_TIME_MS` and `DISK_CACHE_SIZE` deleted. Tests `MetricsFeedTest` (2, loopback download with a corrupt peer, and seeding to a leecher). RED: awaits on the counters timed out. The upload test's first run failed on setup, so it was mutation-checked (removing the `BYTES_UPLOADED` feed makes it time out).
- **Exports**: `PerformanceMetrics.toMap()` and `toPrometheus()`; `MetricsExportTest` (3), RED against stubs.
- **`GET /api/metrics`** (JSON, Prometheus text with `Accept: text/plain`) and **`GET /api/diagnostics`** (text) through `ObservabilityController`; `HeadlessServerObservabilityTest` (4) including 401 without the password. RED: all 4 (404 JSON). `WebServer` no longer overwrites a handler's Content-Type.
- **Diagnostics**: `core/DiagnosticReport` builds one report (system, version, config, torrents, metrics, last 200 log lines) for the GUI (Help, Save diagnostics...), CLI `debug dump [--output dir]` and the REST endpoint; the web password is replaced by `***` and removed from the whole text, also where a log line repeats it. `DiagnosticDump.render` split from the file writing. Tests `DiagnosticReportTest` (4), `CliDebugDumpTest` (2), and two cases in `MainWindowSmokeTest`.
- Reachability: `DiagnosticDump`, `PerformanceMetrics`, `RotatingFileLogger` removed from the pending list.
- README: feature bullets, `logMaxFileKB`/`logBackupCount` in the config sample, `debug dump` in usage; `config.example.json` updated.
- `DiagnosticDump.installCrashHandler` was dead code: now installed by `Main` for the GUI and server commands (writes `diagnostics/diagnostic-dump_crash_*.txt`), its pointless re-throw replaced by a printed stack trace. `CrashHandlerTest` (1). The handler install itself is wiring in `Main`, covered only by the handler test, not by a launch test.

## C10: events published from where they happen (commit `969c6a7`)

- **Bug found**: `EventBus.publish` looked subscribers up by the exact class of the event, so the WebSocket publisher's `subscribe(TorrentEvent.class, ...)` never fired. `publish` now walks up to `TorrentEvent`. Tests `EventBusDispatchTest` (2). RED: 2 assertion failures (the base-class subscriber got nothing). `subscribe` takes `Consumer<? super T>`.
- **State**: `TorrentSession.changeStatus` is the one place that sets the download status (4 call sites went through `downloadState.setStatus` directly) and publishes `TorrentStateChangedEvent` when the status really changes.
- **Peers**: `PeerConnectedEvent` after the handshake in both directions (with the remote peer id), `PeerDisconnectedEvent` from `onPeerDisconnected`, now only for peers that had completed the handshake (the metrics counter has the same condition, so connected and disconnected counts agree).
- **Tracker**: `TrackerAnnouncer.announce` publishes `TrackerResponseEvent` for success, tracker-reported failure and transport failure.
- **Pieces**: `PieceCompletedEvent` was already published; the new test now pins it.
- **DHT**: `DhtNode.stats()` (routing-table contacts, stored peers; `DhtNodeStatsTest` (2) RED against a zero stub) and `TorrentSession.getDhtStats()`; `TransferStatsTicker` publishes one `DhtStatsEvent` per tick with the totals and the number of DHT queries since the last tick (the metrics counter from C9).
- **WebSocket**: forwards `state` and `dht` frames (and `torrent` frames for added/removed, which never worked before the dispatch fix) next to the existing `stats` frames. `DhtStatsAndStateForwardingTest` (3). RED: the ticker published nothing and the client read timed out.
- **Recording subscriber during a loopback download**: `EventsDuringTransferTest` (1): COMPLETED then SEEDING states, a successful tracker response with 1 peer, one connected and one disconnected event for the seeder's address, pieces 0..3 with valid hashes. RED: the wait for a SEEDING state event timed out.
- Reachability: the pending list is empty, so the mechanism (`WIRED_BY_LATER_ITEM`) is deleted from `ReachabilityGuardTest`; every production class is reachable from an entry point.
- README: the WebSocket frame types.
- Open: each session still owns its own DHT node, so the DHT totals are sums over sessions (known, recorded earlier).

## D1: headless parity (commit `ffa7f0f`)

- **Consolidation**: `HeadlessServer` built its own session manager, streaming manager and settings plumbing next to the identical assembly in `GuiServices`. `GuiServices` moved to `core.AppServices` (plain Java, no JavaFX) and `HeadlessServer` now uses it, so settings validation and saving, blocklist import, peer control, runtime settings and the stream server are one implementation for both. `GuiServicesTest` moved with it.
- **Subsystems**: `HeadlessServer.subsystems()` reports REST, WebSocket, stats ticker, stream server, peer listener and queue. The server now opens the peer listener at start (the window opens it with the first torrent). `GET /health` returns the map: 200 `ok`, or 503 `degraded` when any is down, which is what the Docker `HEALTHCHECK` (`curl -sf`) needs.
- **REST now covers what the window does** (`ManagementController`, each action through the window's own presenter or service): torrent details (files with progress and priority, trackers, piece map), file priority, ban peer, disconnect peer, all settings GET/PUT (same `SettingsPresenter` validation, field names read from its record), blocklist import (`BlocklistPresenter`), torrent creation (`TorrentCreationPresenter`), pause-all, resume-all. A torrent added from a file is now known before it starts (`TorrentSessionManager.torrentFileOf`), so its details work before the first start.
- **Router**: routes are written with `{hash}` and `{index}` placeholders; `RestRouter.endpoints()` lists them.
- **Tests**: `HeadlessServerParityTest` (9): subsystems all true after start and all false after stop, `/health` body, 503 when a subsystem is down, details, file priority (bad value and bad index refused), ban and disconnect, settings read/change/refuse (file written, unchanged on error), blocklist, creation (valid torrent, private flag, hash), pause-all/resume-all. RED: 8 failures (`Not found`, a 404 page) and 1 error before the routes existed. `ReadmeEndpointsTest` (2): every route of the router is in the README table and the table lists nothing that is not served; mutation-proven (removing the `pause-all` row fails it).
- **README**: new REST API table with every endpoint.
- **Docker**: not verified here. The Docker daemon is not running on this machine (named pipe missing). The build and health check are done in E6 or recorded as open.
- Open: no REST endpoint for pause/ban history or per-torrent speed limits, because the window has neither. The torrent list is not restored after a restart in either the window or the server (downloads resume from their saved state when the torrent is added again).

## D2: integration scenarios and the existing-files fix (commit `215b252`)

**A real bug found by the first scenario.** A torrent started over files that were already on disk (content that was just made into a torrent, or downloaded by another program), with no saved state, was treated as a fresh download: it announced `left` = the full size, never became a seed and could not serve what it already had.
- RED (`ExistingFilesTest`, 2 tests): `completeFilesAreRecognisedAtStartAndServedToALeecher...` failed with `ConditionTimeoutException: Condition with Lambda expression in ExistingFilesTest was not fulfilled within 30 seconds` (`isComplete` never true); `aDamagedPieceIsDownloadedAgainAndTheGoodPiecesAreKept` failed with `Expecting all elements of: [...] to match 'only the damaged piece was requested'` (every piece was requested again).
- Fix: when there is no state file and a payload file exists, `TorrentSession` checks every piece after `initializeComponents` (`adoptExistingPayload`) and keeps the ones that verify, so the torrent starts as a seed or fetches only what is missing. Both tests are green.

**Build partition.** Surefire excludes `**/*IntegrationTest.java` and `**/*StressTest.java`; Failsafe runs `${it.includes}` (default `**/*IntegrationTest.java`; profile `-Pstress` switches it to `**/*StressTest.java`). Each class runs in exactly one plugin. These two excludes are the only excludes, and `BuildConfigurationGuardTest` (D4) pins them.

**Test support added:** `RunningSession` (a session on its own thread that is stopped and awaited on close), `FakeSeeder.servingOnlyFirst(n)`, `TorrentSession.getTotalDownloadedBytes()`, `TorrentSessionManager(Config, BandwidthLimiter)` (so a limiter with an injected clock and sleeper can be used).

**The ten scenarios** (`src/test/java/.../integration/`, all loopback, all green under failsafe: 10 run, 0 failed, 0 skipped):

| # | Scenario | Class |
|---|----------|-------|
| 1 | Seeder + 2 leechers, 3 files with boundaries inside pieces: byte-identical, received = 2 x payload exactly, uploaded >= received | `MultiFileTransferIntegrationTest` |
| 2 | Forced encryption: only encrypted connections | `ForcedEncryptionIntegrationTest` |
| 3 | DHT only (tracker knows nobody) | `DhtOnlyIntegrationTest` |
| 4 | PEX only (tracker names one peer that introduces the seeder) | `PexIntegrationTest` |
| 5 | Magnet link, metadata through BEP 9 | `MagnetMetadataIntegrationTest` |
| 6 | Corrupt peer blamed, banned, disconnected, ban survives reload | `CorruptPeerIntegrationTest` |
| 7 | 200 KB/s upload limit measured on an injected clock | `UploadLimitIntegrationTest` |
| 8 | HTTP Range request to the stream endpoint: 206 and exact bytes | `StreamingRangeIntegrationTest` |
| 9 | `Main.main("download", ...)` | `CliDownloadThroughMainIntegrationTest` |
| 10 | Stop at 3 of 8 pieces, resume: second seeder is asked only for pieces >= 3 | `RestartResumeIntegrationTest` |

**RED / proof that they can fail.** Scenarios 2-10 test behaviour that already existed, so no RED was possible except for what they found. I proved four of them by breaking the thing on purpose and watching them fail, then restoring: forced encryption set to disabled (`[encrypted connections]` assertion), upload limit set to unlimited (`[clock time for 1048576 bytes]`), PEX off (`ConditionTimeout` after 1 minute), corrupt seeder made honest (`ConditionTimeout` after 1 minute). **Not proven by mutation:** scenarios 1, 3, 5, 8, 9, 10 (they assert content equality and request/serve counts that cannot hold without the feature, but I did not break the code to show it).

**Deviations from the prompt, and why**
- Scenario 1 asked for "upload total equals bytes received". That is not an invariant: the first run failed with `expected: 270008L but was: 290324L` because in the end game a block can be sent to a peer that already has it, and the receiver does not count a duplicate. The test asserts received = 2 x payload exactly (270008) and uploaded >= received.
- Scenario 9 runs `Main.main`, which calls `System.exit` on a non-zero code. If the download failed, the exit would kill the Failsafe JVM (reported as a crashed fork, which still fails the build).
- `TorrentSession.java` also carries the E1 edits (placeholder comments, the unused `selectNextPieceForPeer`, the stale `@SuppressWarnings`), because both items touch that one file; they are listed under E1.
- Found while writing scenario 1: a multi-file torrent is written directly into the output directory (`out/a.bin`), not under a folder named after the torrent (`out/album/a.bin`) as other clients do. Open item (changing it would move users' existing files).

## D3: stress tests (commit `51f2cf3`)

Three `*StressTest` classes, run by Failsafe with `-Pstress` (the nightly workflow runs them; they are not part of the default build):

| Test | What it does | What it asserts |
|------|--------------|-----------------|
| `stress/FiftyPeersStressTest` | One session, 200 pieces, tracker returns 50 `FakeSeeder`s, `maxPeers` 50 | file byte-identical, no verification failure, total served >= file size, more than one seeder contributed |
| `stress/TwentyTorrentsOneListenerStressTest` | 20 torrents seeded by one `TorrentSessionManager` through its single listen port, 20 `FakeLeecher`s each asking for its own torrent | each leecher receives exactly its piece, and each torrent uploaded exactly one piece (nothing crossed over) |
| `dht/DhtHundredNodesStressTest` | 100 real `DhtNode`s joined in a chain, 5 hashes announced at one end | every announced peer is found by a lookup from the other end |

Result: `mvn clean test-compile failsafe:integration-test failsafe:verify -Pstress`: 3 run, 0 failed, 0 skipped.
RED: none observed. These tests exercise behaviour that already existed and passed on their first run (the only fix was a call to a method that does not exist, found at compile time). Not proven by mutation, which is an open item for D3.

## D4: CI runs what the tests are (commit `50de45b`)

- RED (`BuildConfigurationGuardTest`, 5 tests; 3 failed): `noBuildFileSkipsTestsOrToleratesAnEmptyRun`: `Expecting empty but was: [".github\workflows\ci.yml:148 -> failIfNoTests=false", "ci.yml:146 -> failIfNoSpecifiedTests=false", "ci.yml:147 -> failIfNoSpecifiedTests=false", "ci.yml:144 -> -Dtest.integration", "nightly.yml:63 -> failIfNoTests=false", "nightly.yml:97 -> failIfNoTests=false", "nightly.yml:63 -> -Dtest.integration"]`; `everyMavenStepThatRunsTestsIsFollowedByTheReportCheck`: `["ci.yml: Run integration tests", "ci.yml: Build fat JAR", "nightly.yml: Run full verify (unit + integration)", "nightly.yml: Run stress test profile", "release.yml: Build and test"]`; and the pom-excludes test while my first version also saw the shade filters.
- **Workflows**: all three flags are gone from `ci.yml` and `nightly.yml`, as is the meaningless `-Dtest.integration`. `ci.yml`: Build & Test runs `mvn clean test` (unit tests, then the JaCoCo gate); the Integration job runs `mvn clean test-compile failsafe:integration-test failsafe:verify` (the ten D2 scenarios) with no Transmission service; the artifact job and `release.yml` get the report check too. `nightly.yml`: the full suite is `mvn clean verify`, the stress job is the same failsafe command with `-Pstress`, and its benchmark steps read `failsafe-reports`. Every Maven step that runs tests is followed by `check-test-reports.sh`, which reads surefire and failsafe reports (it now honours `BUILD_DIR`).
- **Guard**: `BuildConfigurationGuardTest` bans skip flags in `pom.xml`, `.github/workflows` and `.github/scripts`, pins the only two excludes (the surefire ones that hand integration/stress classes to Failsafe), checks that every class in `integration/` and `stress/` has the name Failsafe picks up, and checks that every test step is followed by the report check.
- **`test-integration/` deleted** (docker-compose Transmission seeder, runner scripts, test data). Decision: D2 covers the same round trips on loopback with no external service, so the Docker folder was a second, slower, untested implementation of the same job; the README no longer describes it.
- **README**: Testing section rewritten (ten scenarios, stress, how it is tested), CI diagram line, project-structure listing.
- Open: `docker/Dockerfile` builds the jar with `-DskipTests` inside the image build (the tests have run in the CI job before the image is built). The guard does not scan the Dockerfile.

## E1: no placeholders in production code (commit `77cad99`)

- RED (`NoPlaceholdersGuardTest.noProductionSourceContainsPlaceholderOrUnfinishedWording`, written first): `Expecting empty but was:` 18 hits in 9 files: TorrentSession:75 and :77 (`TODO`), :250 (`simplif`, `in production`), :2816 (`Reserved for future`, `@SuppressWarnings("unused")`); AboutDialog:28 (`yourusername`); DownloadManagerPanel:261 (`placeholder`); TorrentInfoPanel:283 (`Reserved for future`, `@SuppressWarnings("unused")`); PcpManager:19 (same); BandwidthLimiter:10 (`simulat`); UdpTrackerClient:40 (`@SuppressWarnings("unused")`); RestRouter:93, :102, :118 (my own `PLACEHOLDER` constant and a comment). The guard bans TODO, FIXME, XXX, HACK, simplif, "for now", placeholder (except JavaFX `setPlaceholder`/`getPlaceholder`), dummy, "in production", "would normally/be", "reserved for future", "actual implementation", "not implemented", simulat, `yourusername` and `@SuppressWarnings("unused")`; a second test proves the patterns match what they should and that `setPlaceholder` stays allowed.
- Fixes, each a decision rather than a reword:
  - `UdpTrackerClient`: the `@SuppressWarnings("unused")` hid a real defect: `setConnectTimeout` stored a value nothing read. RED (`UdpTrackerTimeoutsTest`): `TimeoutException: ... timed out after 20 seconds` in `announce` against a tracker that never answers, with connect timeout 100 ms and read timeout 10 minutes (the connect exchange waited the read timeout). Fix: the connect request uses `connectTimeout`, announce uses `readTimeout`.
  - Dead code deleted instead of annotated: `TorrentSession.selectNextPieceForPeer` (unused private method), `TorrentInfoPanel.bytesToHex`, `PcpManager.OP_PEER`.
  - `TorrentSession`: removed the stale `TODO` comments (the verifier and the limiter are used) and the "simplified, in production would" comment. These edits are in the D2 commit (same file).
  - `AboutDialog`: the GitHub URL is now the repository's real address (`https://github.com/Utkarsh-patel26/PeerNexus`).
  - Wording only: `DownloadManagerPanel` doc comment, `BandwidthLimiter` ("a clock they control"), `RestRouter` (`PATH_PARAMETER`).
- Consolidation: none needed.

## E3: coverage gates raised to what is measured (commit `ee4f91c`)

| | Line | Branch |
|---|---|---|
| Gate before | 0.18 | 0.16 |
| Measured, unit tests alone (what the CI gate sees after `mvn clean test`) | 74.95% (10144 of 13535 lines) | 65.94% (3500 of 5308 branches) |
| Measured, unit + integration (`mvn clean verify`) | 75.34% | 66.65% |
| **Gate now** (measured - 2 points, rounded down) | **0.72** | **0.63** |

The gate is set from the unit-only figure because that is the data CI has when `jacoco:check` runs in the Build & Test job. README coverage sentence updated.

## E4: README says what the program does (commit `350fef2`)

- RED: `FormatUtilsTest` and `TorrentSessionPeerIdTest` expected the prefix `-PN1000-` and got `expected: <-PN1000-> but was: <-PN0100->`; `ReadmeIdentityTest` (3 tests) failed on the missing id/version/port in the README.
- **Client id**: `-PN0100-` read as version 0.1.0.0 in the Azureus scheme, while the project is 1.0.0. `FormatUtils.peerIdPrefix(version)` now builds the prefix from the build version (1.0.0-SNAPSHOT gives `-PN1000-`; a part above 9 is capped at 9; an unknown version gives `-PN0000-`) and the peer id uses `BuildInfo.version()`. The README states it, and the test compares it with what the build produces.
- **Version**: the README states `1.0.0-SNAPSHOT` and that `--version` prints it; the test compares it with `BuildInfo.version()`.
- **Stream port**: the README says the media stream server defaults to **8082** (the `Config` default; the test reads it from `Config`) and lists it in the port table. Honest caveat added there: it listens on 127.0.0.1 only, so `docker run -p` does not reach it (seen in the container log while verifying the image). The Dockerfile `EXPOSE` is unchanged for that reason.

**Every README change in this branch since the audit** (commit of each in brackets):
1. Overview: removed "production-grade" and "pluggable schedulers ... connection managers"; now names the real components, the version and the peer id prefix [E4].
2. REST API: a table of every endpoint with `GET /health` semantics, and a note on the media stream server [D1; guarded by `ReadmeEndpointsTest`].
3. Headless mode: the stream port default [E4].
4. Port table: row for 8082 [E4].
5. Testing: Transmission/Docker seeder instructions and `mvn package -DskipTests` removed; ten integration scenarios, stress tests and "How it's tested" added [D4].
6. Coverage gate sentence 18/16 to 72/63 with the measured figures [E3].
7. CI diagram: integration line, project structure: `test-integration/` removed, test directory line [D4].
8. Earlier in the branch (C1, C2, C9): CLI usage block equal to the printed help (`ReadmeCliExamplesTest`), removal of RSS, proxy, plugins, search, automation, scheduling, labels, super-seeding and batch (`ReadmeScopeTest`), `debug dump`, metrics, logging settings.

# Final report (E5)

All commits are by one author; `git log c3fdde1..HEAD --format=%B | grep -ci "co-authored\|generated with"` prints 0. Nothing was pushed.

## Every commit on the branch since `c3fdde1`

"Test methods after" is a static count of `@Test`, `@ParameterizedTest` and `@RepeatedTest` annotations in `src/test` at that commit (`git grep`), because the earlier commits did not record a run count; the real run counts are in the next section. Items marked "see section" have no single failure message in their section (they were characterisation, refactor or deletion commits); the section says what was proven.

| Commit | Item | RED failure message | Test methods after |
|---|---|---|---|
| `6ab68fd` | 0.2 audit | the guard flagged 11 Thread.sleep calls, 2 empty catches, 7 assertion-free tests | 1032 |
| `ca44c47` | P1 | expected: 0L but was: -1L (rate/total stubs), expected: 6753L but was: -1L | 1043 |
| `e833366` | P2 | expected: 3 but was: 0, expected: 1 but was: 0. | 1047 |
| `4f5a04f` | B1 | expected "-PN0100-" but was "-JT0100-", identical IDs across sessions, all-zero | 1051 |
| `2c3e087` | audit, P1, P2, B1 | n/a (documentation or test-only commit) | 1051 |
| `c64e119` | 0.2 audit, part 2 | Linux case reported the host OS: `OS: Windows 11 10.0` instead of `OS: Linux` | 1056 |
| `be5927c` | P3 | expected: "2.0 KB/s" but was: "0 B/s" and expected: "1.0 KB/s" but was: "0 B/s". | 1060 |
| `9450d2e` | P4 | Expecting actual: ["started","started"] to contain exactly ["started","completed","stopped"]; | 1078 |
| `fd8fe0f` | docs: record P4 commit hash in FIX_REPORT | n/a (documentation or test-only commit) | 1078 |
| `e5162ff` | P5 | expected: 2000L but was: 0L (totalUploaded); expected: 800L but was: 0L. | 1082 |
| `feb181a` | docs: record P5 commit hash in FIX_REPORT | n/a (documentation or test-only commit) | 1082 |
| `a4a78e9` | P6 | expected: 700L but was: 0L; expected: 20480L but was: 0L; expected: 7777L but was: 0L. | 1085 |
| `92819f6` | docs: record P6 commit hash in FIX_REPORT | n/a (documentation or test-only commit) | 1085 |
| `0742756` | P7 | Expected size: 1 but was: 0 (no event published); Wanted but not invoked: scheduleAtFixedRate; | 1088 |
| `ec33994` | docs: record P7 commit hash in FIX_REPORT | n/a (documentation or test-only commit) | 1088 |
| `2edd246` | feat(core): keep seeding after completion with inj | Expecting value to be true but was false (session stopped right after completion, runner.isAlive()). | 1093 |
| `26d2a9c` | fix(core): list inbound peers in the peer table wi | Expected size: 2 but was: 1 (one outbound and one inbound peer). | 1094 |
| `c3d2b58` | P10 | Expecting value to be true but was false (ping and bootstrap). | 1098 |
| `f9d9d41` | P12 | Expecting a throwable with cause being an instance of KrpcException but was java.util.concurrent.TimeoutException. | 1100 |
| `f411c38` | P8 | expected: "e" but was: "r" (bad/expired token accepted), Expected size: 20 but was: 5 (token length), | 1108 |
| `0129c45` | P9 | Expected size: 208 but was: 0 (get_peers); SocketTimeoutException: Receive timed out (find_node and unknown | 1112 |
| `afeeeab` | P11 | unit tests against stubs (18 failures, 3 errors); node level: Expecting ArrayList: ... to contain peer | 1145 |
| `48e4deb` | build: add build.dir property so CLI builds use a  | 0 skipped. All RED/GREEN runs from here on use -Dbuild.dir=target-cli. | 1145 |
| `9db6ea2` | feat(dht): run bucket refresh on the injected runn | Expecting path ... to exist (nothing written on stop); refresh is scheduled on the injected | 1150 |
| `dd1225e` | P14, W6 | limiter tests against a grant-everything stub: 7 of 10 failed on assertions (e.g. Expecting actual: 1024000+ to | 1124 |
| `7557263` | P15, W9 | IPBanlistFormatsTest: Expecting value to be true but was false (IPv6, persistence), expected: 2 (eMule), | 1154 |
| `ffa8bd8` | P13, W1 | reads returned zeros (expected: [74, -128, ...]), blocking/timeout tests failed (Expecting code to raise a | 1191 |
| `27c1c83` | feat(gui): one shared Config, session manager, lim | expected: 7 but was: 50, Expecting actual not to be null (no shared limiter), Expecting value to be true but was | 1195 |
| `0b3ce49` | refactor(core): delete DownloadCoordinator, move p | counted, announced as invalid and requested again). RED: ConditionTimeoutException (nothing was counted or published). | 1185 |
| `d0785c7` | P19 | JsonTest 13 failures + 3 errors against the stub (expected: ... but was: null, Expecting code to raise a throwable); | 1209 |
| `4a93d89` | P18 | this wiring existed already, so it is a characterisation test and was never RED); | 1244 |
| `058a34e` | P16, W12 | FilePieceMapTest 4 of 6 and PieceManagerLevelsTest 5 of 6 failed on assertions against no-op stubs; | 1264 |
| `7bc70c0` | P17 | SystemTrayManagerTest 11 of 12 failed on assertions (the stub installed the tray but did nothing; the twelfth, "tray | 1277 |
| `929b1b0` | feat(net): one shared inbound listener owned by th | SharedInboundListenerTest (8 tests): 6 of 7 failed against the old code (IOException: Info hash mismatch for the | 1285 |
| `bd856d6` | W4 | Tests (all written after the implementation, so there is no RED run; instead the checks below): | 1308 |
| `f41c523` | W3 | Tests: UtPexTest (7, RED against a stub: 5 assertion failures, 2 "Unexpected end of data"), PexSessionTest (7: handshake | 1322 |
| `ff13d1c` | W5 | arrived (flaky TorrentSessionPieceEventsTest). RED: new test with FakeSeeder.duplicatingBlocks() (extra events), then fixed. | 1328 |
| `5b84f5a` | feat(gui): close to tray with a config option, DHT | Tests: CloseRequestPresenterTest (4, RED: 2 assertion failures against a stub that always quit), ConfigSettingsTest and | 1338 |
| `e402b9c` | B1 | Tests: ChokerBep3Test (6; RED: 5 assertion failures against a stub), TorrentSessionSeedingTest +1 (uploadSlots=1 with | 1345 |
| `193a712` | B2 | Tests: PeerScoringTest (3; RED: 2 assertion failures against a stub that never banned), PeerConnectionManagerEvictionTest | 1353 |
| `1bd6937` | B3 | Tests: EndgameSchedulerTest (5; RED: 5 assertion failures against a stub), EndgameSessionTest (2, two gated | 1360 |
| `90d721b` | B5 | Tests: TorrentQueueManagerTest (10; RED: 10 assertion failures against a stub), HeadlessServerQueueTest (2, over REST), | 1375 |
| `0b43b54` | B8 | Tests: KeepAliveManagerTest (6; RED: 5 assertion failures against a stub), KeepAliveSessionTest (2, FakeSeeders on an | 1374 |
| `d9b28cc` | C1 | long-running ones are dispatched; usage text in the README equals --help). RED: 23 failures and 3 errors against a stub. | 1330 |
| `fa6c087` | C2 | New guards: ReachabilityGuardTest (E2; reads the compiled class graph from the three entry points; RED listed 50-odd | 1256 |
| `3ae66c1` | C8 | Speed tab: SpeedGraph is now built from two rate suppliers and a new gui/presenter/SpeedHistory (samples in KB/s, window, current/average/pe | 1161 |
| `b52e364` | C9 | Rotating file logger: RotatingFileLogger is now the only file sink of Logger; the old append-only Files.writeString path is gone (consolidat | 1259 |
| `969c6a7` | C10 | Bug found: EventBus.publish looked subscribers up by the exact class of the event, so the WebSocket publisher's subscribe(TorrentEvent.class | 1267 |
| `ffa7f0f` | D1 | Tests: HeadlessServerParityTest (9): subsystems all true after start and all false after stop, /health body, 503 when a subsystem is down, d | 1278 |
| `215b252` | D2 | completeFilesAreRecognisedAtStartAndServedToALeecher... failed with ConditionTimeoutException: Condition with Lambda expression in ExistingF | 1290 |
| `51f2cf3` | D3 | none observed. These tests exercise behaviour that already existed and passed on their first run (the only fix was a call to a method that d | 1293 |
| `50de45b` | D4 | noBuildFileSkipsTestsOrToleratesAnEmptyRun: Expecting empty but was: [".github\workflows\ci.yml:148 -> failIfNoTests=false", "ci.yml:146 ->  | 1298 |
| `77cad99` | E1 | Expecting empty but was: 18 hits in 9 files: TorrentSession:75 and :77 (TODO), :250 (simplif, in production), :2816 (Reserved for future, @S | 1301 |
| `ee4f91c` | E3 | see section (no single failure message recorded) | 1301 |
| `350fef2` | E4 | FormatUtilsTest and TorrentSessionPeerIdTest expected the prefix -PN1000- and got expected: <-PN1000-> but was: <-PN0100->; ReadmeIdentityTe | 1304 |

## Final test counts

| Suite | Run | Failed | Errors | Skipped |
|---|---|---|---|---|
| Unit (surefire, `mvn clean verify`) | 1356 | 0 | 0 | 0 |
| Integration (failsafe, the ten D2 scenarios) | 10 | 0 | 0 | 0 |
| Stress (failsafe, `-Pstress`, the three D3 tests) | 3 | 0 | 0 | 0 |

`check-test-reports.sh` run on both report sets: `Tests run: 1366, skipped: 0` (unit + integration) and `Tests run: 3, skipped: 0` (stress), exit 0. Javac-only build (`-Dbuild.dir=target-cli`). The commit baseline `c3fdde1` had 1030 test annotations; HEAD has 1304.

## Coverage (JaCoCo)

| | Line | Branch |
|---|---|---|
| Gate before | 0.18 | 0.16 |
| Measured, unit tests alone | 74.95% | 65.94% |
| Measured, unit + integration | 75.34% | 66.65% |
| Gate now | 0.72 | 0.63 |

## E6: last verification

- `mvn -B clean verify -Dbuild.dir=target-cli` on HEAD (including failsafe and the new JaCoCo gates): 1356 + 10 run, 0 failed, 0 errors, 0 skipped, "All coverage checks have been met", BUILD SUCCESS.
- Nightly stress command (`mvn clean test-compile failsafe:integration-test failsafe:verify -Pstress`): 3 run, 0 failed, 0 skipped.
- `check-test-reports.sh` on both report sets: exit 0 (see above).
- Trailer check: 0 matches; every one of the 55 commits is by the same author.
- **Docker**: `docker build -f docker/Dockerfile` succeeded from a tree whose `src/main` and `docker/` equal the final commit; a container started from it became `healthy` through its own `HEALTHCHECK`, and `curl /health` answered `{"status":"ok","subsystems":{"rest":true,"websocket":true,"statsTicker":true,"streaming":true,"peerListener":true,"queue":true}}` with HTTP 200. (The Docker daemon was not running at first; I started Docker Desktop to do this.)

## Open items

Each is something that is not done or not proven, with the reason.

1. **Multi-file torrents are written without the torrent-name root folder** (`out/a.bin`, not `out/album/a.bin`). Found in D2; changing it moves users' existing files, so it needs a decision.
2. **Each session owns its own DHT node** instead of one shared node per application; correct but wasteful with many torrents.
3. **Port mapping is only tested against fakes** (UPnP gateway, NAT-PMP and PCP servers); no test talks to a real router.
4. **PEX does not set the encryption flag** of the peers it advertises.
5. **MSE: the branch where the initiator's offer is answered with plaintext selection is untested.**
6. **A failed piece blames every peer that contributed a block**, not the one that sent the bad block (the corrupt-peer scenario passes because the honest peer sends its blocks without corruption; with two honest contributors to one bad piece both are blamed).
7. **Start-task race**: a small window between the "is this torrent wanted" check and the start task in the queue.
8. **B8 re-request clause** (requests of a dropped silent peer are re-issued) is proven only indirectly, through the completed download.
9. **No file preallocation and no move-on-complete** feature.
10. **README commands that need the network are validated, not executed** (`ReadmeCliExamplesTest` compares usage text; the examples that fetch from a tracker are covered by loopback tests of the same commands).
11. **`Main`'s crash handler install is covered by `CrashHandlerTest`, not by a launch test.**
12. **Neither the GUI nor the server restores the torrent list across restarts**; only the per-torrent download state is resumed when the torrent is added again.
13. **`PeerController.getAllPeers` appears unused**; the class-level reachability guard cannot see an unused method.
14. **The stream server listens on 127.0.0.1 only**, so it is not reachable from outside a Docker container (README says so).
15. **`docker/Dockerfile` builds the jar with `-DskipTests`**, after CI has run the tests; `BuildConfigurationGuardTest` does not scan the Dockerfile.
16. **Mutation proofs are missing** for D2 scenarios 1, 3, 5, 8, 9, 10 and for all three D3 tests (only scenarios 2, 4, 6, 7 were broken on purpose).
17. **Commit hygiene deviations**: from D2 on, the full `mvn clean verify` was run once on the combined tree (and again on the final commit), not on each commit's own tree; the edits to `TorrentSession.java` for E1 are in the D2 commit because both items touched that file.
18. **`CliDownloadThroughMainIntegrationTest` calls `Main.main`**, which exits the JVM on failure; a failing download would show as a crashed Failsafe fork rather than an assertion message.
19. **The "tests after" column is a static annotation count**, not a run count, for every commit; the run counts are only the three in the final-counts table.

## What still differs from a production BitTorrent client

PeerNexus implements BEPs 3, 5, 9, 10, 11, 12, 15 and 23, message stream encryption, UPnP/NAT-PMP/PCP port mapping, queueing, speed limits, bans and blocklists, streaming with HTTP Range, a JavaFX GUI, a CLI and a REST/WebSocket server, and every one of those is exercised by tests on loopback. What it does not have: uTP (BEP 29) and so no transfers that survive carrier-grade NAT the way uTP does, the Fast Extension (BEP 6), local service discovery (BEP 14), web seeds (BEP 19), v2 torrents and hybrid hashes (BEP 52), IPv6 in the DHT, a share-ratio or seeding-time policy, bandwidth schedules, per-file preallocation and a restored torrent list after a restart. More importantly it has never run against the public internet: all testing is against fakes on 127.0.0.x, so behaviour under real-world loss, NAT, misbehaving peers, trackers that rate-limit, large swarms and long uptimes (memory, file-handle and thread growth) is unmeasured, and the DHT has only been exercised with up to 100 cooperative loopback nodes.
