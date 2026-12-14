# SHARE_REPORT

Branch: `feat/share` (from `main`, which contains the merged `fix/placeholders-and-wiring`). Pushed; PR #3 to `main`.
Workflow as in FIX_REPORT.md: RED test, implementation, a full `mvn -B clean verify -Dbuild.dir=target-cli`
(0 failures / 0 errors / 0 skipped) on the item's own tree, one commit per item. Each commit's row below is filled in
by the next commit, which knows its hash. Where a new class had to exist for a test to compile, a stub that returns
nothing useful was written first, so the RED is an assertion and not a compile error.

## Commits

| Commit | Item | RED failure | Tests after (surefire / failsafe) |
|---|---|---|---|
| `73edb76` | N0a multi-file torrents under a root folder | `ConditionTimeoutException: ... was not fulfilled within 30 seconds` (the seeder, given the parent of the shared folder, never completed because files were expected loose) | 1359 / 13 |
| `c840025` | N0b `forkedProcessTimeoutInSeconds` 1800 on surefire and failsafe | `BuildTimeoutGuardTest`: `Expecting actual: ... to contain pattern: <forkedProcessTimeoutInSeconds>1800` | 1359 / 13 |
| `12f4a0d` | T0 de-flake of two integration tests, found while verifying N1 | `MultiFileTransferIntegrationTest`: `bytes received by the two leechers expected: 270008L but was: 286392L`; `StreamingRangeIntegrationTest`: `expected: 206 but was: 409` and `Failed to delete temp directory ... out\payload.bin`; `DiskManagerClosedTest`: `Expecting code to raise a throwable.` | 1359 / 13 |

| `5809930` | N1 node identity | `IdentityStoreTest`: `Expecting actual not to be null` (stub), `Base32Test` `[f] expected: "my" but was: ""`, `CliIdentityTest`: `Unknown command: id` | 1380 / 13 |
| `b5c032d` | T1 CI fix: no test binds the fixed DHT port | CI run 48818151355 on main: `DhtNodeTest.testCreateDefaultDhtNode ... java.net.BindException: Address already in use` | 1377 / 13 |
| `d43e9fe` | T2 scheduler gave up on a tick when the random piece pick was fully requested | `RequestSchedulerPriorityTest` (200 fresh rounds): piece 1 never requested; seen in a full verify as `[a full pipeline was sent] Expecting size of: [57, 58, 59] to be greater than 3 but was 3` | 1379 / 13 |
| `45d0917` | T3 workflows lower-case the image name | `WorkflowImageNameGuardTest`: `Expecting empty but was: [deploy.yml, preview.yml, release.yml]`; PR Preview run 48878884384: `invalid tag ghcr.io/Utkarsh-patel26/PeerNexus:pr-3: repository name must be lowercase` | 1379 / 13 |
| `4c421fa` | N2 create a share, seed in place | `TorrentCreatorStreamingTest`: `expected 16384 ... was 0` (piece size stub), `Expecting code to raise a throwable` (cancel), no symlink/empty-folder warnings; `ShareServiceTest`: 8 failures + 3 errors on the stub (`Share.torrentFile()` is null); `AppServicesSharesTest`: `Expecting actual not to be null` | 1399 / 13, stress 4 |
| `f325758` | N3 the share link, QR, scheme registration | `ShareLinkTest`: 73 failures on the stub (e.g. exact link string `expected ... but was ""`), `ShareServiceTest.theLinksOfAShare...`: `Expecting actual: null to start with "peernexus://s/"`; `UriSchemeRegistrationTest`: `NoSuchFileException: packaging\linux\peernexus.desktop` | 1481 / 13 |
| `deb5b66` | T4 shares never announce to public trackers | `ShareServiceTest.aSharedTorrentNeverAnnouncesToPublicTrackers`: session listed ten public udp:// trackers and got peers back from them | 1482 / 13 |
| `be644f2` | N4a receiving a link: `get`, REST, GUI, metadata serving, strict priority, empty files | `ShareReceiveIntegrationTest`: `expected hash but was null` (stub), then `ConditionTimeoutException` (sender did not serve ut_metadata: `Peer does not support ut_metadata extension`), then (pieces never completing) timeout; `RequestSchedulerStrictPriorityTest`: `Expecting actual: 14 to be less than or equal to: 4`; `DiskManagerEmptyFilesTest`: empty file missing; `CliGetTest` 5 and `TorrentControllerLinkTest` 2 failures (`Unknown command: get`) | 1505 / 16 |
| `1118177` | build: cap test JVM memory (forkCount 1, -Xmx1536m, MAVEN_OPTS -Xmx1g) | the earlier full verify was stopped by the OS for low memory; the cap run exposed a teardown race in `HeadlessServerQueueTest` (temp dir not deletable): the test now joins the server thread | 1505 / 16 |
| `a34b0c1` | perf: 50 ms scheduler tick | `ShareReceiveIntegrationTest` timed out at 4 minutes under load (250 ms tick caps a peer near 1 MB/s); both receive tests now take 57 s together | 1505 / 16 |
| `64540a4` | N4b path sanitising, disk space, file choice, resume | `PathSanitizerTest` 28 failures on the identity stub; `TorrentFilePathSafetyTest` 4; `DiskManagerOriginalNameTest` read case; `TorrentSessionDiskSpaceTest` timeout (no check); `ShareFileSelectionIntegrationTest` timeout; `FileChoiceRestTest` 5; `FileChoiceTest` 22; `FileSelectionPresenterTest` 3; `DiskManagerPreallocateTest` size 0 vs 1000; `DownloadListTest` 6; `TorrentSessionManagerRestoreTest` 2; `AppServicesRestoreTest` list missing; `CliGetFilesIntegrationTest`: `Unknown option: --files`. `ShareResumeIntegrationTest` was green on first run, so I broke restore and the initial peers on purpose: 3 of 3 errored. `RootFolderNameTest` was written after the code (a test-first slip); mutation proof: 3 failures when the body returns the name unchanged | 1598 / 25 |
| `f051cd6` | CodeQL high alerts: SHA-256 name suffix, long loop | `PathSanitizerTest.theSuffixOfARenamedFileIsTheStartOfASha256OfItsOriginalPath`: `expected a_b~51bfffbf but was a_b~4ef331a7` | 1612 / 26 |
| `f02545d` | N4c link streaming, Unicode folder, file dialog, reconnect race test | `RootFolderTest` 6 failures on the stub; `TorrentSessionRootFolderTest` ConditionTimeout when the wiring was reverted; `ShareStreamingIntegrationTest` mutant (206 forced to 200) failed it; `FileChoiceDialogTest` mutant (no SKIP) failed it; `TorrentSessionReconnectTest` mutant (remove by address) failed 2 of 4 | 1612 / 26 |
| `34fee72` | N5 relay: server, client, WebSocket+TLS, home relay, network watcher, `peernexus relay`, Docker command, `Config.relays`, README | see the N5 section below | 1700 / 26 |
| `6476b7f` | N6 BEP 44 DHT records, sender record, publisher, locator | `MutableItemTest` 5 failures and `ItemStoreTest` 7 on the stub (e.g. `expected 4a533d47... but was 0000...`); `DhtMutableItemsTest`: `nodes that took it` expected >= 2 but was 0, `NoSuchElement` on every get; `SenderRecordTest` 6 failures; `RecordPublisherTest` 3 failures and 2 `NoSuchElement`; `SenderLocatorTest`: `IOException: not implemented`; `AppServicesRelayTest`: `ConditionTimeout` (record never published) | 1740 / 26 |
| `4b10746` | CI fix: PR Preview image build | `DockerContextGuardTest`: `[copied by the Dockerfile but excluded by .dockerignore]` | 2 |
| `e7f83bb` | N5 follow-up: IPv6 address discovery | passed first time; mutants cutting the TCP or the UDP address to 4 bytes each failed it (`expected ::1 but was 0.0.0.0`-style failure at lines 70 and 72) | 1743 / 26 |
| `ca2f21f` | N7 LSD (BEP 14), candidates first, DHT announce | `LsdMessageTest`/`LocalServiceDiscoveryTest` 6 failures and 7 errors on the stubs (`NoSuchElement`, `ConditionTimeout`); the 10-second answer: `ConditionTimeout` (newcomer never heard the older node); `DialOrderTest` order mismatch; `LocalDiscoverySessionTest` `ConditionTimeout` (never completed); `ShareDhtAnnounceTest` `ConditionTimeout` (no peer in the DHT) | 1763 / 26 |
| `e1df4bf` | CI fix: relay backpressure test on Linux | CI (Ubuntu) `RelayLimitsTest.aSlowReaderStallsItsSender...`: `ConditionTimeout` (9.6 MB fit in Linux's auto-tuned socket buffers, so the sender never stalled); now 64 MB, drained without keeping it | 1763 / 0 failures except the logger bug below (verify16) |
| `78023e7` | fix: log rotation survives a file another program holds open | `RotatingFileLoggerTest.aFileThatAnotherProgramHoldsOpen...`: `[logging went on after the file was released]` (found as a failure in verify16: Windows refused the rename while another process had the log open, and the logger then failed every write with `Stream closed`) | 1764 / 26 |
| `3bc5c11`, `3832a4d` | N8 Noise IK/XX bound to the NodeId, listener demux | `NoiseKeysTest` 2 failures and `NoiseChannelTest`/`RelayNoiseTest` 7 errors on the stubs (`Point has small order`, `does not belong`, timeout); `RelayNoiseTest` control: stream stub delivered nothing; vectors passed first time, so the HKDF, nonce and DH-role mutants were the proof they can fail (`[message 0]`, `[message 4]`, `[message 1]`); `PeriodicRunnerTest`: `ConditionTimeout` (a task that threw once never ran again); `LocalServiceDiscoveryTest`: `ConditionTimeout` (no answer to a newcomer within 10 s of an announcement; an answer to its own announcement while its session was starting was dropped); `WebSocketStatsPublisherTest`: `SocketTimeoutException: Read timed out` (frame lost right after the handshake); `SelfConnectionTest`: handshake with our own peer id accepted; `DiskManagerConcurrentReadTest`: blocks read with other blocks' bytes; `ConcurrentSendTest`: `[piece 0]` corrupted; `RequestSchedulerConcurrencyTest`: duplicate block requested | 1791 + 26 IT, 0 failed, 0 skipped |
| `3660702` | N9 uTP (BEP 29) on the DHT socket, `transport` setting | no stub run: the tests were written with the code; proof they can fail is the mutants killed instead: every datagram taken for uTP, SACK ignored (survived until a resend test was added), LEDBAT delay ignored, no reorder buffer, RTO not doubled, DHT not attached, FIN ignored | 1817 + 27 IT, 0 failed, 0 skipped |
| `a1dcee1` (CI fix `2606565`) | N10 hole punching, transport race | `TransportRaceTest`: `did not wait for the failing path` (the connect waited the full 5 s for the hanging transport) and the order of the list decided the winner; the rest were written with the code and proved by mutants: initiator starts at once, `PeerConnectionManagerLimitsTest` (CI fix): `no slot, and nobody bad enough to replace` (a peer scoring 0.5 below a stranger was closed); probe nonce unchecked, rendezvous tells only the asker, TCP gives up after one refusal, wrong UDP dial port, CONNECT ignored, never asking, asking on every failure, punched socket not served, punch tags declined | 1843 + 31 IT, 0 failed, 0 skipped |
| `88a8f7a` | N11 NAT emulator, punch matrix, real-NAT nightly | no stub run; proved by mutants: port filter weakened (`symmetric and port-restricted over UDP` flipped), symmetric mapped like a cone (6 pairs flipped), households mixed up, hairpin ignored, loss ignored, crossing SYNs never matched | 1884 + 31 IT, 0 failed, 0 skipped |
| `a238b4d` | N12 connection ladder (relay-carried transfer, upgrade, fallback, via, Noise everywhere, `share`) | no stub RED: the tests were written after the code and are proved by mutants (they passed first time once the relay fixture was right): relay never dropped after the upgrade (5 s bound), no background upgrade, no fallback, never reconnecting over Noise, inbound peer reconnected too, `PathKind` range edge, relay read timeout ignored | 1895 + 41 IT, 0 failed, 0 skipped |
| `79a9004` | N13 reachability doctor | no stub RED (tests written with the code); proved by mutants: symmetric read as cone, one relay treated as enough, carrier-range router ignored (survived until the reason text was asserted), private router address ignored, differing router address ignored, unique-local counted as global | 1913 + 43 IT, 0 failed, 0 skipped |
| `034d3f9` | N14 My shares | no stub RED (written with the code); proved by mutants: root check without prefix test, expiry off by one, max-copies off by one, copy detection by cardinality, restore starting paused shares, resume allowed for changed content | 1935 unit + 43 IT, 0 failed, 0 skipped |
| 1124ee3 | N15 private shares | no stub RED (written with the code); proved by mutants: last-chunk flag dropped, nonce not per chunk, one key for every file, `..` allowed in a name, size check removed, DHT lookup before metadata, key left out of the link, receiver not private before metadata | unit 1958 + 49 integration; the one failure, ConnectionLadder "drops" (a piece announced twice, an end-game race), is fixed in 2606ba4 |

| dc143e0 | N16 performance: the first byte of a share waited up to 10 s for the unchoke round; one connection was capped at about 3 MiB/s by a 5 ms pause after every received block | `DownloadSpeedTest` (new): `[MiB/s over one loopback connection] Expecting actual: 2.4 to be greater than: 6.0` with the pause restored as a mutant; `TorrentSessionSeedingTest` (new test): `ConditionTimeout` with the immediate unchoke removed as a mutant. No stub RED for the stress test (it measures) | unit 1999 + 49 integration; stress 6 of 6 |
| 616388d | Installer pipeline, single running instance, release relays | no stub RED (written with the code); `InstanceHandoffTest` and `ReleaseConfigTest` written with it. The workflow and scripts were not run end to end (see SHARE_STATUS.md) | unit 2019 + 49 integration (whole tree, verify43) |
| 515c25f | N17 README sections and `deploy/relay/` files | docs; `ReadmeScopeTest`, `ReadmeCliExamplesTest`, `ReadmeEndpointsTest` guard the README | same run |
| c9cfc6a | N18 test plan and `doctor --report` | no stub RED; `ReportRedactorTest` (6) and `DoctorBundleTest` (3) written with the code | same run |
## N0a, N0b notes

- **N0a.** A multi-file torrent is saved in `<output>/<torrent name>/`. The name is made a safe folder name (no
  separators, no characters Windows refuses, never empty or `..`). A torrent that already has completed pieces in its
  state, or whose files are loose in the output directory with nothing under the root folder, keeps the old layout;
  the choice is recorded in the state file (`layout` = `legacy` or `rooted`) so it never flips.
  `TorrentSession.getContentDirectory()` is the folder that holds the files. The two guard tests for the old layout
  passed on their first run (they describe behaviour that already existed); they stay as regression guards.
- **N0b.** Both plugins now fail a hung forked JVM after 1800 s.
- **N0c** (verify each item on its own tree) was followed: items were committed one at a time.

## T0: what the flakes were (all four were in tests or in resource handling, none in N1)

1. `MultiFileTransferIntegrationTest` asserted bytes received equal exactly 2x the size. The counter is documented as
   "duplicates included", and an end-game duplicate of one 16 KiB piece made it 286392. The assertion is now
   `>=`; completeness is still proven by the byte comparison of every file.
2. `StreamingRangeIntegrationTest` got 409 because the 6-piece download finished in milliseconds and, with
   `seedAfterComplete(false)`, the finished session ended, and the endpoint answers 409 for a session that is not
   running. The test now keeps the session alive and waits for it to be running with metadata.
3. The same test sometimes could not delete its temp directory (`out\payload.bin` still open on Windows): a worker
   finishing a block after `stop()` closed the disk manager silently reopened the file. `DiskManager.closeForGood()`
   (used by `stop()` and after a recheck) now refuses any later access, `reopen()` is what a user-requested recheck of
   a stopped session calls first. Unit test: `DiskManagerClosedTest`.

## N1: node identity

- `identity/NodeIdentity` holds an Ed25519 pair (its public key is the NodeId, 32 bytes, shown as 52 lower-case base32
  characters) and a **separate** X25519 pair for the transport handshake (no Ed25519 to X25519 conversion).
- `identity/IdentityStore` keeps `identity.json` in the state directory. It is written to a temp file that is
  restricted to its owner **before** the keys go in, then moved into place atomically. A new install makes the keys on
  first run; the same keys come back after a restart.
- A damaged file (bad JSON, missing field, or keys that do not belong together: checked by a test signature and a test
  key agreement) raises `IdentityCorruptedException` whose message names the file and `--reset-identity`; the file is
  left untouched. `reset()` is only called on the user's say-so (CLI flag, or the Yes button of the About dialog) and
  keeps the old file as `identity.json.bak`.
- `identity/OwnerOnlyFiles` takes its POSIX and ACL attribute views by injection. POSIX: owner read/write only.
  Windows: an ACL with the owner as the only entry. A file system with neither is an error, not an open key file.
  Tests use mocks of both views so they run on every OS.
- `peernexus id [--reset-identity] [--config f]` prints the NodeId. The About dialog shows it (`IdentityPresenter`
  holds the logic: READY / NEEDS_CONFIRMATION / ERROR). `util/Base32` (RFC 4648, strict) is also what N3 will use.
- README usage text updated (a test compares it with the program's own).

## T1: the CI failure on main

The only failure of CI run 48818151355 (and of the PR run before it) was `DhtNodeTest.testCreateDefaultDhtNode`: `new DhtNode()` binds the fixed port 6881 and the test never closed the node, so any other test that had left a node on 6881 made it fail on the CI machine. The no-argument constructor was used by nothing but three tests (production takes the port from the config), so it was deleted together with its constant; the three tests that bound 6881 (two of them swallowed the bind error and printed "skipping") were removed, and `testCreateDhtNode` now closes its node. The custom-port tests that remain cover the constructor.

## T2, T3

- **T2.** While no piece is complete the strategy picks a piece at random. If that piece's blocks were all already requested, `RequestScheduler` returned nothing and the peer got no request that tick (about 5% of ticks in the priority test). It now picks again, up to 32 times, before giving up on the tick.
- **T3.** The PR Preview, deploy and release workflows built the image tag from the mixed-case repository name, which Docker refuses. Each job now lower-cases it into `IMAGE_NAME` first; a guard test checks every workflow.

## N2: creating a share (seed in place, any size)

- **`metadata/PieceSizes.forTotalLength`** is the one table: a power of two from 16 KiB to 16 MiB, about 750 to 1500
  pieces where the range allows (1 GiB gives 1 MiB, 4 GiB 4 MiB, 20 GiB and 100 GiB 16 MiB).
- **`TorrentCreator`** (extended, not duplicated) now hashes in 64 KiB chunks straight into the digest, so memory does not
  depend on the size or the piece size; it can be cancelled (nothing is written until the end), skips symbolic links
  and says so, reports empty folders, fails if a file changes while it is read, and reports progress at every piece.
  File attributes are read through an injectable reader so the symlink test runs on Windows without privileges.
- **`share/ShareService.createShare(path, options, listener)`** hashes on the given executor, writes the `.torrent` to
  `<state>/shares/<hash>.torrent`, and writes a state file with every piece complete (they were just hashed from these
  bytes), so the session starts seeding at once with no second pass. The session's save path is the parent of what the
  user picked: no copy. `ShareJob` gives progress (with an estimate), cancel and the result. A cancelled or failed job
  removes its temp file, torrent, state file and the `shares` folder if it is empty.
- **Changed content**: `ShareFingerprint` (size and modification time of every file) is compared by `checkNow()`, which
  the service schedules every 60 s through the injected `PeriodicRunner`. A changed or deleted file sets the share to
  `CONTENT_CHANGED` and stops the session; the queue does not restart it, and `DiskManager.closeForGood` (T0) means a
  stopped session cannot read again.
- `AppServices.shares()` is the application's instance, built on its session manager.
- Tests: pure piece-size table and bounds; hashes against an independent computation on a 50 MB file; folder with nested
  folders, an empty file and unicode names; no copy (state directory under 256 KiB, original untouched); cancel leaves
  nothing; modified, touched-only and deleted files stop the share; empty file or folder, missing path and a second
  share of the same content are refused. Stress: `ShareHashingStressTest` shares a 2 GiB file in about 8 s, heap
  growth under 96 MiB, 100+ monotonic progress reports; proven able to fail by lowering the limit to 1 MiB.
- **Open item**: an empty folder cannot be stored in a BitTorrent v1 torrent, so it is reported in `Share.warnings()` and
  not recreated by a receiver. The spec asked for empty folders to be preserved; that is not possible in the format.
- **Found while testing**: `TorrentSession.getContentDirectory()` is only the root folder once the session thread has
  started, so a test that reads it straight after `createShare` raced; the test now waits for it.

## N3: the share link

- **Format** (`share/ShareLink`): `peernexus://s/<base32 info hash>?n=<NodeId>&r=<relay>...&a=<addr>...&dn=<name>&xl=<bytes>[&k=<key>]`,
  with every value percent-encoded (only `A-Za-z0-9-._~` are left as they are). The same payload behind
  `https://<relay>/s/...` for places that do not make custom schemes clickable, and a plain magnet
  (`xt`, `dn`, `xl`, one `x.pe` per direct address) for other clients. A private share has no magnet form.
- **Limits** (all enforced by both the builder and the parser): link 4096 characters, no whitespace or control
  characters inside, at most 4 relays and 16 addresses, 32 parameters, name 255 UTF-8 bytes with no control characters,
  size 0 to 2^50, relay URLs http/https only with a host, no credentials, no query or fragment, at most 255
  characters. Addresses must be IP literals with a port 1 to 65535: a host name would make the recipient do a DNS
  lookup for whoever wrote the link, and unspecified, multicast and broadcast addresses are refused. Percent-decoding
  is strict (bad escape or non-UTF-8 is an error). Singleton parameters given twice are an error; unknown parameters
  are ignored so older clients read newer links. 73 tests, 52 of them one hostile link each with the expected reason.
- **QR** (`share/ShareQr`): `com.google.zxing:core:3.5.3` (the one new dependency: Apache-2.0, a single jar with no
  dependencies of its own; Reed-Solomon coding and mask selection are not worth rewriting). Tests decode the image back
  to the exact link, including a private link with its key.
- **`ShareService.linksFor`** gives the three forms from a share, this node's identity, the relays and addresses
  (https only when there is a relay); `qrPng` and `exportTorrent` (never overwrites).
- **URI scheme registration**: `packaging/` has the Windows `.reg` (current user, no admin), the Linux `.desktop`
  (`x-scheme-handler/peernexus`, `Exec=... get %u`) and the macOS `CFBundleURLTypes` fragment, and a README on how each
  is installed. A test checks each file. **Open item**: this repository has no installer pipeline, so nothing installs
  these files yet; they are what a `jpackage` build must include.
- **Moved to N4**: accepting a pasted link in the GUI, `peernexus get <link>` and `POST /api/torrents {"link": ...}`.
  They only mean something once receiving works, so they are built and tested there.
- **Found while reading for N4**: a session whose torrent has no tracker falls back to a list of ten public UDP
  trackers, so the share sessions made in N2 would have announced to public trackers (and a private share would leak
  its hash). Fixed first thing in N4 and tested.

### N4b: bugs found by the full runs

- Receiver gave up for good when the first metadata fetch failed (sender not ready, or the connection dropped). Link sessions now retry (`ShareResumeIntegrationTest.aSenderThatIsNotThere...`, RED: timeout).
- A dropped connection's cleanup removed the active-peer entry by address, so it could deregister a newer connection from the same address, and its outstanding requests were never released. `ShareResumeIntegrationTest` failed in about 2 of 3 full-class runs before the fix, 4 of 4 passed after. No separate unit test: the race needs two connections from one address, which the integration test produces.
- `TorrentSessionManager.shutdown()` did not wait for sessions that were still starting, so a late file write could race the temp-folder delete in tests.
- Pre-allocation creates sparse files (`StandardOpenOption.SPARSE`); a plain `setLength` on NTFS makes a late write zero-fill everything before it.

## N5: the relay

RED messages (each item written against a stub first):
- `RelayServerTest` (stub server): 4 assertion failures and one `connect` error.
- `RelayEndpointTest` (stub parser): 3 `UnsupportedOperation` errors and one assertion failure; later `https://` form: `A relay address starts with tcp://, ws:// or wss://, not https://relay.example.org`.
- `RelayWebSocketTest` (stub transport): `IOException: not implemented`, then `port out of range:-1` on the stub port.
- `BackoffTest` (stub returning 0): 4 assertion failures. `HomeRelayTest` (stub manager): 8 `ConditionTimeout`s.
- `ConfigRelaysTest` (stub getter): 4 assertion failures. `RelaySettingsTest` (stub builder): 6 assertion failures. `RelayMainTest` (stub `start`): `UnsupportedOperation` plus 2 assertion failures.
- `NetworkWatcherTest` and `AppServicesRelayTest` (stubs): a `NullPointerException` because nothing was scheduled, `ConditionTimeout` because nothing registered, and `NoSuchElement` for the missing advice.
- `RelayLimitsTest` and `LimitersTest`/`RelayFrameTest` were written together with their code (no RED run); they were checked afterwards by mutants instead (below).

Mutants that were killed (each run only the targeted class, under `timeout 300`, restored by a trap): no signature check, no bandwidth wait, no session byte cap, queue of one million frames instead of 64 (the backpressure test timed out), frame length check dropped, token-bucket debt dropped (2 tests), window limit off by one (2 tests), WebSocket mask check dropped, WebSocket length bound dropped, hostname verification dropped, `X-Forwarded-For` always trusted, "always switch relay", "ignore network change", backoff ceiling dropped, "no relay dispatch" in the CLI, environment variables ignored, `NetworkWatcher` never reporting, the watcher not started, the home relay not started when sharing starts. **Three mutants survived the first versions of the WebSocket tests** (mask check, length bound, hostname check) because the hostile frame was also rejected later by the relay protocol and the test certificate matched; the tests were tightened (the server must answer with a close frame carrying 1002 or 1009; a keystore for another name must be refused) and the mutants then failed. One equivalent mutant is listed in SHARE_STATUS.

Bugs found by the tests on the way:
- A refused client could miss the reason on Windows: closing a socket that still holds unread bytes resets the connection and drops the reply already sent (`aRefusedClientStillReadsTheReasonEvenWhenItAlreadySentItsHello`, RED `SocketException: An established connection was aborted by the software in your host machine`). The relay now sends, half-closes and drains up to 1 MB for at most a second.
- Closing a relay while sessions were still being set up threw `RejectedExecutionException` from the timer (`HomeRelayTest.aRelayThatDiesWithoutWarningIsReplacedByTheBackupToo`); late timers are dropped once the relay is closed.
- The byte-cap mutant run hung for ten minutes because a test looped forever on `receive`, which returns null on timeout; the loop is bounded now and every relay test class has `@Timeout` with a separate thread so a broken limit fails in seconds. The same timeout was added to the other test classes that open sockets and had none (`WebServerTest`, `SettingsPresenterTest`, `RequestSchedulerSettingsTest`, `TransferStatsTest`, `PerformanceMetricsTest`).

- The GUI waited for the file list with `while (running && !awaiting)`, but `addDownload` hands back the session before it runs, so under load the waiter ended at once and the dialog never appeared (`FileChoiceDialogTest` timed out in the first full run of N5, passed alone). `FileChoiceWait` waits for the session to start (RED: `FileChoiceWaitTest`, 3 failures on the stub).
- The README must contain `Cli.usage()` word for word and may not use the words proxy/proxies (`ReadmeCliExamplesTest`, `ReadmeScopeTest` failed the first full run); the Caddyfile moved to `deploy/relay/Caddyfile`.

Slips: `rootFolderName` in N4c was written after its test needed it (test-after for that one field); the reconnect race now has a deterministic unit test, so the earlier "no unit test" wording is out of date.

## N6: DHT records

Mutants killed: no signature check in the store (2 tests), lower sequence number accepted (4 tests), `put` token not checked, a reader that does not verify replies (**survived the first version of the tests**: nothing in them ever served a forged item; `aNodeThatAnswersWithAForgedItem...` now plants a lying node next to the target and the mutant fails it), no DHT fallback in the locator (2 tests), record not published when the relay connects, DHT switch ignored.

## N7: LSD and direct dial

Mutants killed (each in its own targeted run under `timeout 300`, file restored by a trap): LSD switch ignored, no announcement when a torrent starts, dial order reversed, no DHT announce at start, own cookie not dropped (3 tests), unserved torrent reported (2 tests), no per-source limit, banned LAN peer taken. Bug found while wiring: sessions never sent `announce_peer`, so nothing was ever announced in the DHT; magnet downloads bootstrapped from three hard-coded routers instead of the configured ones.

## N8: Noise transport

Mutants killed: the listener ignoring the Noise magic (the handshake is then misread: `A frame of 28552 bytes is longer than 1024`), the NodeId binding not checked, no rekey on receive (2 tests), HKDF counter byte, nonce byte order, DH roles (both vectors), the link's sender dialled in plaintext. Equivalent: the explicit expected-NodeId comparison after IK (the binding check already refuses any other NodeId). Bug found: `PeriodicRunner.system()` stopped a schedule for good after one failing run; one `ListenerDemuxTest` run had no choking round for 60 s after the first Noise peer (not reproduced in five later runs; the hardened runner logs any failure from now on).


## N16: performance and stress

`SharePerformanceStressTest` (run with `-Pstress`; it appends to `target/perf-report.txt`, or the file named by `-Dperf.report`). One developer laptop (Windows 11, Java 21, loopback only, two other JVMs of the editor running), `-Xmx1536m` for the test JVM. Final run, 6 tests, 0 failures, 439 s:

| Measure | Result |
|---|---|
| Hashing a 1 GiB file when sharing | 969 MiB/s (`sha1sum` on the same machine and size: 415 MiB/s, 2.5 s; the JVM's SHA-1 intrinsics win) |
| Hashing a 4 GiB sparse file | 3.6 s |
| Direct, loopback, sender capped at 16 MiB/s | 16.1 MiB/s (101% of the cap), first byte after 0.19 s |
| Through the relay (relay with no bandwidth limit of its own), same cap | 16.1 MiB/s, first byte after 0.30 s |
| 4 GiB sparse file, direct, no cap | 20 MiB/s, 210 s |
| 4 GiB sparse file, relay, no cap | 26 MiB/s, 157 s (the order of the two is not meaningful: both are limited by the single test JVM running sender, relay and receiver) |
| Heap growth during both 4 GiB transfers | 312 MiB (limit asserted: 700 MiB) |
| 1000 files (11.8 MB in total) | shared in 0.38 s, received in 4.0 s, every file byte for byte |
| 10 recipients at once, one sender | all complete in 14.1 s, 91 MiB/s aggregate |
| Allocation on the receive path | 9.9 bytes allocated per payload byte (a number to watch, not a limit; the first run measured 20) |

Two real findings, both fixed:

1. **A share's first byte waited for the next 10-second unchoke round.** A peer that said it was interested was unchoked only at the round. First byte on loopback: 10.1 s direct and 20 s through the relay. A peer that declares interest now gets a free upload slot at once; further peers still wait for the round, which stays in charge of who keeps a slot. First byte is now 0.2 to 0.3 s.
2. **One connection could not carry more than about 3 MiB/s whatever the link.** The download loop slept 5 ms after every received message, 200 blocks a second of 16 KiB. The sleep now happens only when nothing arrived. Direct throughput on loopback went from 2.4 MiB/s to the 16 MiB/s cap (the cap was the limit, so the true ceiling is higher: the 4 GiB run shows 20 to 26 MiB/s with everything on one JVM).

Not fixed, recorded: a relay running with its default per-node cap (2000 kbit/s) carries 1.7 MiB/s, which is the cap and not a defect; the upgrade from the relay to a direct connection took about 50 s in the first run (the first punch attempt fails on the loopback emulation and the next is tried 30 s later: `SenderPaths.through` uses a flat 30 s retry); the two JVMs of the editor on the test machine add noise, so the numbers are indicative, not a benchmark.

## Hardening pass

What was run for real, and what it found (details and the item table are in SHARE_STATUS.md):

- Three full verifies of 5af1475 in a row: 2021 unit and 49 integration tests each, 0 failures, 0 errors, 0 skipped.
- A real relay behind Caddy with its own CA, two PeerNexus processes: via relay, then via punched, byte-identical.
- The installers dry run on GitHub (.deb, .rpm, .msi, .dmg) found the version-bound tests, the macOS loopback gap, the
  upload pattern and the .deb post-install step in a bare container.
- Receive read: 4.20 bytes allocated per payload byte before, 1.02 after; the whole transfer (stress) stays at 10, see SHARE_STATUS.md.
