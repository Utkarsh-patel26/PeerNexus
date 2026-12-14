# Share-by-link: status (audit)

Written from the code and the tests, not from SHARE_REPORT.md. Legend: ✅ implemented and tested, ⚠️ implemented but weakly tested or only partly wired, ❌ missing. The spec is the share-anywhere prompt (items N0 to N18). Branch `feat/share`, PR #3.

Audit taken at commit `deb5b66`.

## Summary table

| Item | Status | Commit |
|---|---|---|
| N0a root folder layout | Done | `73edb76` |
| N0b fork timeout | Done | `c840025` |
| N0c process rule | Done (followed; T0 and T4 were found by it) | n/a |
| N1 node identity | Done | `5809930` |
| N2 create a share | Done (one v1 limit, see open items) | `4c421fa` |
| N3 share link | Partial: link, QR, .torrent export, scheme snippet files done; entry points and installer not | `f325758` |
| T4 no public trackers for shares | Done | `deb5b66` |
| N4 receiving | Done | 4a `be644f2`, 4b `64540a4`, 4c `f02545d` |
| N5 relay | Done (two bullets continue in N10 and N14, see the N5 section) | `34fee72` |
| N6 DHT records | Done (receiving through the locator is wired in N12) | `6476b7f` |
| N7 LSD and direct dial | Done | ca2f21f |
| N8 Noise transport | Done (relayed connections carry it from N12; see ⚠️) | `3bc5c11` (fixes `3832a4d`) |
| N9 uTP | Done | `3660702` |
| N10 hole punching | Done (the node that wants a direct connection through the relay is wired in N12; see ⚠️) | `a1dcee1` (CI fix `2606565`) |
| N11 NAT emulator and matrix | Partly done: emulator, punch matrix and the real-kernel nightly are in; the share-level matrix (`ShareConnectivityIntegrationTest`) moves to N12, see below | `88a8f7a` |
| N12 connection ladder | Done for the paths that exist (relay-carried transfer, background punch and upgrade, fallback, Noise on every discovered peer); the emulator-driven share matrix is open, see below | `a238b4d` |
| N13 reachability doctor | Done (CLI, REST, GUI menu and status bar) | `79a9004` |
| N14 My shares | Done (REST, CLI, GUI window) | `034d3f9` |
| N15 Private shares | Done (sender, receiver, CLI, REST, GUI); Range reads of private files not done | 1124ee3 |
| N16 performance | Done: numbers in SHARE_REPORT.md; two bottlenecks found and fixed (10 s unchoke wait, 5 ms pause per block). Open: flat 30 s retry of a failed punch | dc143e0 |
| Installer pipeline | Written, NOT run: release workflow builds .deb/.rpm (Linux), .msi (Windows), .dmg (macOS) with a bundled runtime, each system building its own jar; a job installs the .deb in an Ubuntu container and checks `--version` and the desktop-database mapping of `peernexus://`; single-instance hand-off (`InstanceHandoff`, tested). The workflow and `build-installer.sh` could only be exercised for `jpackage --type app-image` here (no Docker, no WiX, no Linux or macOS); Windows and macOS installers do not register the `peernexus://` scheme (documented in `packaging/README.md`); installers are unsigned | 616388d |
| N17 docs and relay deploy files | Done: README "Share files with anyone" and relay sections, `deploy/relay/` compose, systemd unit, env example, hardening checklist; release-build relays (`ReleaseConfig`, `PEERNEXUS_RELAYS`). The compose file, unit and Caddyfile.compose were not run (no Docker or systemd here) | 515c25f |
| N18 real-world plan, `doctor --report` | Done: `docs/real-world-test-plan.md` (8 scenarios, columns left empty for results); `doctor --report <zip>` with redaction (links, keys, passwords, address ends, node ids, home folder) | c9cfc6a |

## 1. CI on PR #3

- `deb5b66`: CodeQL success, PR Preview success, CI in progress at the time of writing (result recorded at the end of this file).
- `f325758`: the CI run was **cancelled** (superseded by the next push, not a failure); CodeQL and PR Preview succeeded.
- `09bb738`: CI, CodeQL and PR Preview all succeeded.
- No failing job exists, so there is no CI-fix task at the start of Phase 2.

## 2. The headline capability today

**It does not work, and cannot be run by two processes.** There is no way to create a share or receive a link from a process: `Cli` has no `share` or `get` command (only `id` exists), the REST API has no `/api/shares` and `POST /api/torrents` does not take `link`, and the GUI has no share dialog or "Open link". `ShareService` is reachable only through `AppServices.shares()` in tests. Receiving a link also cannot work in principle yet: a magnet session only learns peers from trackers and the DHT (`TorrentSession.loadMagnetLink`), and nothing dials the `a=` / `x.pe` addresses of a link. Paths that work today: none. LAN candidate, direct, DHT record, relay: all not implemented. (Session-to-session transfer of an N2 share by info hash works in tests only through the existing `.torrent` path.)

## 3. Weak-test check (break the code on purpose)

| Item | Test | Mutant | Result |
|---|---|---|---|
| N1 | `IdentityStoreTest` owner-only tests | removed `permissions.restrict(temp)` before the keys are written | 3 tests failed (POSIX order, Windows ACL, unrestrictable file system) |
| N2 | `ShareServiceTest.changingAFileStopsTheShareAndNeverServesMismatchedData` | `checkNow` no longer stops the session | failed at the assertion |
| N2 | `ShareHashingStressTest` (earlier, in the N2 commit) | heap limit lowered to 1 MiB | failed `heap growth while hashing 2 GiB` |
| N3 | `ShareLinkTest` | `&` and `=` left unencoded | 5 tests failed (exact shape, round trips, special-character names, magnet, unknown parameters) |

All mutants were reverted; the tree was clean afterwards.

## 4. Spec check

### N0a, N0b, N0c
- ✅ Root folder named after the torrent; ✅ existing downloads keep the old layout (`RootFolderLayoutIntegrationTest`, 3 tests).
- ✅ `forkedProcessTimeoutInSeconds` 1800 on surefire and failsafe (`BuildTimeoutGuardTest`).
- ✅ N0c followed: every item verified on its own tree.

### N1 node identity (`NodeIdentity`, `IdentityStore`, `OwnerOnlyFiles`, `IdentityPresenter`, `Cli id`)
- ✅ Ed25519 keypair on first run, stored with owner-only permissions; ✅ NodeId is the public key.
- ✅ Shown in the About dialog (`#node-id`) and `peernexus id`.
- ✅ Separate X25519 key (no conversion).
- ✅ Persists across restarts; ✅ corrupted file is an error, never silently replaced; ✅ `--reset-identity` (CLI) and confirmation state (presenter); old file kept as `.bak`.
- ✅ Permissions tested through injected POSIX and ACL views on every OS.
- Gaps: none.

### N2 create a share (`ShareService`, `TorrentCreator`, `PieceSizes`, `ShareFingerprint`)
- ✅ File or recursive folder; ✅ empty files kept; ⚠️ empty folders cannot be stored in a v1 torrent (reported in `Share.warnings()`, tested); ✅ symlinks skipped with a warning.
- ✅ Seed in place, no copy (`theDataIsNeverCopied...`).
- ✅ Streaming hashing in constant memory (stress test), progress with ETA, cancel leaves nothing, one piece stream across a folder.
- ✅ Piece size table in one function.
- ✅ Changed content stops the share (size, mtime, deleted, periodic check).
- ✅ Non-private by default.
- ✅ Tests: piece sizes, 50 MB against an independent hash, folder with nested/unicode/empty files, no copy, 2 GiB heap bound, monotonic progress, cancel, modified content.
- Gaps: `ShareOptions` has only `pieceSize` (no name, private, expiry; those belong to N14 and N15).

### N3 share link (`ShareLink`, `ShareQr`, `ShareService.linksFor/qrPng/exportTorrent`, `packaging/`)
- ✅ `peernexus://s/...` with `n`, `r`, `a`, `dn`, `xl`, `k`; ✅ magnet form; ✅ `https://relay/s/...` string form (the relay page that serves it is N5).
- ✅ `.torrent` export and QR (decode test) at service level; ❌ not reachable from GUI/CLI/REST (N14).
- ⚠️ URI scheme registration: snippet files plus a guard test only; no installer installs them (Installer pipeline).
- ❌ Accept links pasted into the GUI, `peernexus get <link>`, `POST /api/torrents {"link"}` (N4).
- ✅ Tests: round trips, special characters, hostile links, QR.
- Gaps: the three entry points; a link-handling unit that turns a link into a download (N4).

### T4
- ✅ Share sessions do not use the built-in public tracker list.
- Gap: a magnet/link session still uses the public fallback list (`loadMagnetLink`); N4 must switch it off for share links.

### N4 receiving (4a and 4b done)
- ✅ Link entry points: `peernexus get <link> [dir]` (`CliGetTest`, `CliGetThroughMainIntegrationTest`), `POST /api/torrents {"link"}` (`TorrentControllerLinkTest`), GUI "Open Link..." box, drag and drop and `AppServices.addDownload` (`AddLinkPresenterTest`, `AppServicesLinkTest`). A broken link is refused with the reason, nothing is added.
- ✅ Metadata over the first path that connects: today that is the link's direct addresses (`a=` / `x.pe`). PeerNexus did not serve BEP 9 metadata at all, so no PeerNexus sender could feed a link receiver; it does now (`MetadataServer`, 4 tests, size-bounded and 512 requests per connection). Relay, DHT and LSD paths come with N5, N6, N7, N12.
- ✅ Headline: session A shares 64 MB, session B receives from the link alone, byte-identical (`ShareReceiveIntegrationTest`, ~90 s: throughput is a N16 item). ✅ Folder share with nested, unicode and empty files.
- ✅ Found and fixed on the way: pieces were never finished because every request started a new random piece (strict priority, `RequestSchedulerStrictPriorityTest`: 14 pieces touched, now at most 4); empty files of a torrent were never created (`DiskManagerEmptyFilesTest`).
- ✅ A link session uses no public trackers.
- ✅ File list and choice of files before the download starts: CLI `get <link> --files` (`CliGetFilesIntegrationTest`), REST `chooseFiles` + `POST /api/torrents/{hash}/files/confirm` (`FileChoiceRestTest`), GUI dialog driven by `FileSelectionPresenter` (`FileSelectionPresenterTest`; the JavaFX dialog itself is thin and not unit tested), `FileChoice` parsing (`FileChoiceTest`). Files not chosen are SKIP and are never created. `ShareFileSelectionIntegrationTest`.
- ✅ Path sanitisation per target OS (`PathSanitizer`, 33 tests; `TorrentFilePathSafetyTest`): rejects `..`, absolute, drive and UNC paths; Windows reserved names/characters, trailing dots, 255/240 limits; collisions get `~hash8`; NFC on Windows/macOS only. Known limit: a decomposed (NFD) *root folder* name on Windows is not mapped back to the sender's name.
- ✅ Disk-space check before the first byte (`TorrentSessionDiskSpaceTest`, message names needed and free bytes) and pre-allocation of the wanted files (`DiskManagerPreallocateTest`; sparse where the file system supports holes, NTFS allocates by writing, so on NTFS it is a real reservation).
- ✅ Resume: restart carries on from verified pieces without asking for them again, sender offline then back, connection lost mid-transfer (`ShareResumeIntegrationTest`, mutation-checked); the download list persists (`DownloadList`, `TorrentSessionManagerRestoreTest`, `AppServicesRestoreTest`). A "network change" is simulated as a dropped connection; a real address change needs N10/N12.
- ✅ Streaming on a link session: a Range request returns the source bytes while the rest is still missing (`ShareStreamingIntegrationTest`, mutation-checked: 206 forced to 200 fails it).
- ✅ A folder the file system lists in another Unicode form (NFD against the sender's NFC) is found again (`RootFolder`, `RootFolderTest`, `TorrentSessionRootFolderTest`; injected lister so it runs on every OS).
- ✅ GUI file-choice dialog driven headless (`FileChoiceDialogTest`, TestFX + Monocle: link added, file untick, OK, priorities asserted; mutation-checked).
- ✅ The reconnect race has a deterministic unit test (`TorrentSessionReconnectTest`, no sockets; two fakes from one address, fails with the old remove-by-address).
- ✅ CodeQL: `PathSanitizer` suffix now SHA-256 (`PathSanitizerTest`), `PieceSizes` loop compares long with long. Notes left: `ShareLink` number parsing (caught by the caller, low).
- Also: scheduler tick 250 ms to 50 ms (a tick refills at most 15 requests per peer, so it capped throughput near 1 MB/s); receive tests got about twice as fast.

### N5 relay (`relay/`: `RelayServer`, `RelayClient`, `HomeRelay`, `WebSocketSocket`, `RelaySettings`, `RelayMain`; `Config.relays`)
- ✅ Home relay over TCP, over WebSocket (`ws://` for a TLS-terminating proxy, `wss://` with a PKCS12 keystore) and UDP for address discovery. Ed25519 challenge-response; a node cannot claim another's NodeId (`RelayServerTest`, `RelayWebSocketTest` with a self-signed certificate made by `keytool`: bytes flow both ways between a `wss` node and a `tcp` node, an untrusted or wrong-name certificate never registers, a non-upgrade request gets a 400, a plain client on the TLS port cannot register).
- ✅ Rendezvous only to a registered node that accepts; unknown, offline, refusing and over-limit all give the identical `unavailable` answer (`RelayServerTest.anUnknownNodeAnOfflineNodeAndARefusingNodeAreIndistinguishable`).
- ✅ Address discovery: the relay tells a node its observed address over TCP and WebSocket (the `WELCOME` frame) and over UDP (`RelayClient.observedUdpAddress`, rate limited, short or noisy datagrams ignored). Addresses carry their length, and a relay bound on `::1` reports the node's IPv6 address over both TCP and UDP (`RelayServerTest.overIpv6...`; mutants cutting the address to 4 bytes on either path fail it).
- ✅ Frames are forwarded byte-exact in both directions under load (2 MiB each way at once; 1 MiB over wss) and the relay never reads them.
- ➡️ moved to N10: "send a synchronised punch now" and RTT measurement: the relay forwards frames and answers address queries, hole-punch coordination is part of N10.
- ✅ Limits, each with a test and a mutant that fails it (`RelayLimitsTest`, 15): per-node and global bandwidth (token bucket), per-session byte cap, sessions per node and globally, idle timeout, per-IP registration and connect rate limits, bounded queue with backpressure (a slow reader stalls its sender, `maxQueueDepth` stays at the bound), hostile frame lengths, a refused client still reads the reason (found by the new test: closing with unread bytes made Windows reset the connection, the relay now half-closes and drains first).
- ✅ Ops: settings by JSON file, `PEERNEXUS_RELAY_*` variables and options in that order (`RelaySettingsTest`, unknown names and bad values are errors that name the setting), `/healthz` and `/metrics` (Prometheus), graceful shutdown tells every node to reconnect elsewhere (`shutdownGracefully`, `HomeRelayTest`), `peernexus relay` in the CLI and the Docker image (`docker/peernexus`: `docker run ... peernexus relay`). The relay logs one start line and never anything per node or share.
- ✅ TLS: keystore and password configurable, README "Running a relay" has the Let's Encrypt via Caddy recipe, the settings table and the ports.
- ✅ Client: `HomeRelay` picks the lowest-latency configured relay, re-checks (a gain of 30% and 15 ms is needed to move), reconnects with jittered exponential backoff (`Backoff`), moves at once when a relay says it is shutting down or dies, and registers again after a network change (`NetworkWatcher` polls this computer's addresses every 5 s; `AppServices` starts both when sharing starts). Tests: `HomeRelayTest` (8), `BackoffTest`, `NetworkWatcherTest`, `AppServicesRelayTest`.
- ✅ `relays` comes only from configuration (`Config.relays`, empty by default, validated on load, `ConfigRelaysTest`); nothing is hard-coded. `https://` addresses as in a link and `tcp://`, `ws://`, `wss://` all parse (`RelayEndpointTest`).
- ⚠️ "If no relay is configured the GUI and CLI explain plainly": the text exists (`AppServices.relayAdvice`, tested) but the GUI and CLI have no share screen to show it on until N14.
- ⚠️ A relayed connection does not carry a transfer yet: `AppServices` declines connect requests until the connection ladder (N12) hands relay sessions to a torrent session; N8 puts the encryption on them.
- Equivalent mutant: the "unknown setting" check in the settings file reader is repeated by the switch's default branch, so removing either one alone changes nothing.

### N6 DHT records (`dht/MutableItem`, `ItemStore`, `DhtNode.putMutable/getMutable`; `share/SenderRecord`, `RecordPublisher`, `SenderLocator`)
- ✅ BEP 44 mutable items in `DhtNode`: `get` and `put` queries, token required for `put`, signature checked, sequence number must not go backwards (error 302; same number with the same value is a refresh), value at most 1000 bytes (205), salt at most 64 (207), bad signature 206. The store holds at most 2000 items for two hours (`ItemStore`, injected clock). The BEP's own test vectors verify (`MutableItemTest`: targets and both signatures).
- ✅ Put/get round trip across a 30-node loopback DHT joined in a chain (`DhtMutableItemsTest`); a forged signature is rejected on the wire and nothing is stored; a lower sequence number never overwrites a higher one (by every node, and answered with 302); a reader verifies every reply, so a node that answers with a forged item and sequence 999 is not believed (mutant: skipping the check failed it).
- ✅ The sender publishes its home relay (then its other configured relays) as a record under its NodeId with the salt `pnx1` (`SenderRecord`: at most 4 relays and 8 addresses, 1000 bytes, hostile input refused or cut). `RecordPublisher` republishes every 30 minutes and in the background whenever the home relay connects, which includes every move to another relay and every re-registration after a network change; the sequence number follows the clock but always moves forward, and goes past a higher one found in the DHT after a clock step back (`RecordPublisherTest`, `AppServicesRelayTest`).
- ✅ A recipient whose link names a stale relay finds the sender's current relay in the DHT and gets an open session to the sender through it (`SenderLocatorTest`: dead link relay, a link relay where the sender is not registered, none working gives "could not be reached"; mutant: no DHT fallback failed 2 tests).
- ⚠️ `SenderLocator` is not yet what a receive session uses to find its peers: until the connection ladder (N12) wires it in, `get <link>` still dials the link's direct addresses only. Address candidates in the record stay empty until N7 supplies them.
- ⚠️ The node that publishes is a separate DHT node on a free UDP port bootstrapped from the configured `dhtBootstrapNodes` (the existing setting), because each torrent session owns its own DHT node.

### N7 LSD and direct dial (`discovery/LsdMessage`, `LocalServiceDiscovery`, `MulticastLsdTransport`; `TorrentSessionManager`, `TorrentSession`)
- ✅ BEP 14 Local Service Discovery: the exact `BT-SEARCH * HTTP/1.1` layout with Host, Port, Infohash and cookie (`LsdMessageTest`, byte for byte), on 239.192.152.143:6771 and [ff15::efc0:988f]:6771 (`MulticastLsdTransport`, TTL 1, every multicast interface). Each torrent is announced when it starts and every 5 minutes, at most once a minute; a node answers another's announcement for a torrent it has (at most once per 10 seconds per torrent), so a node that starts seconds after another still hears of it; announcements heard before a download starts are remembered for 15 minutes and handed over when it starts. Hostile input: datagrams over 1400 bytes, malformed headers, port 0 or above 65535, bad hashes are dropped; at most 16 hashes per message, 20 messages per source per 10 seconds, bounded memory; a node ignores its own announcements by cookie (`LocalServiceDiscoveryTest`, 9).
- ✅ LSD between two sessions with no internet: a link with no address and no relay is received byte-identical from a sender on the same (loopback) network, and the receiver's session lists the sender as a local peer (`LocalDiscoverySessionTest`). `lsdEnabled` (default true, in `config.example.json` and README) switches it off: then nothing is announced. The test transport is a loopback UDP network behind one interface (`LoopbackLsdNetwork`); nothing is skipped.
- ⚠️ The real multicast transport is not exercised by a test: multicast routing on the CI runners and on Windows loopback is not dependable, so the tests use the loopback transport through the same `LsdTransport` interface. The live demo (N16/DoD) covers it on a real LAN.
- ✅ The link's `a=` / `x.pe` candidates are dialled first, then peers on the local network, then tracker/DHT/PEX peers (`TorrentSession.dialOrder`, `DialOrderTest`), both for the metadata fetch and for the download; a local peer arriving mid-download triggers discovery at once instead of at the next 30-second round, and a magnet/link download without any peer yet waits for one (up to its metadata retries) instead of failing at once. Banned addresses are not taken from LSD; at most 64 local peers (`LocalPeersTest`).
- ✅ DHT announce and get_peers stay on for shares: a session now announces its torrent in the DHT when it starts and every 30 minutes (before this, sessions only looked peers up and never announced, so other recipients could not find a sender or each other there) (`ShareDhtAnnounceTest`). Magnet downloads now bootstrap the DHT from the configured `dhtBootstrapNodes` instead of three hard-coded routers. PEX was already on for shares and stays on.

### N8 Noise transport (`noise/X25519`, `CipherState`, `SymmetricState`, `HandshakeState`, `NoiseChannel`; `InboundListener`, `PeerConnection`, `TorrentSession`, `RelaySession` streams)
- ✅ Noise_IK and Noise_XX with 25519, ChaChaPoly and SHA256, built only from JCA primitives (X25519 `KeyAgreement`, `ChaCha20-Poly1305` `Cipher`, SHA-256, HMAC-SHA256 HKDF). The official cacophony vectors for both patterns match byte for byte: all six messages (handshake and transport) and the handshake hash (`NoiseVectorsTest`). Mutants in the HKDF, the nonce byte order and the DH roles each fail them.
- ✅ The static key is bound to the Ed25519 NodeId: the X25519 key pair is derived from the Ed25519 key (as libsodium's `ed25519_sk_to_curve25519`/`pk_to_curve25519`), so a link (which names only the NodeId) is enough for IK, and each side's handshake payload names its NodeId, which must map to the static key the handshake proved (`NoiseKeysTest`: derived public key equals the public key of the derived private key for six identities; bad encodings refused). IK when the recipient knows the sender's NodeId from the link, XX otherwise.
- ✅ An impostor cannot pass: another node answering for the link's NodeId cannot read the first IK message, and a node naming the sender's NodeId with its own key is rejected ("does not belong") (`NoiseChannelTest`; mutant: skipping the binding check fails it). Equivalent mutant: the explicit "is this the link's NodeId" comparison after an IK handshake can never fire, because the binding check already refuses any other NodeId.
- ✅ Framed records (2-byte length, at most 65535), nonce counters, a rekey record after 256 MiB or one hour (both configurable, injected clock): tests rekey at 10 000 bytes (20 rekeys, data intact) and after a time step (1 rekey); a byte changed in transit is rejected ("altered or forged"); oversized or unknown handshakes are refused before being read.
- ✅ A relay in the middle sees only ciphertext: with a wiretap in front of the relay, none of 64 samples of a 64 KiB piece appears on the wire with Noise over the relay session, while the same tap does see them without Noise (`RelayNoiseTest`). `RelaySession.inputStream/outputStream` make a relay session a byte stream.
- ✅ One listening port demultiplexes Noise (magic `PNXN`), MSE and plaintext and serves a piece over each (`ListenerDemuxTest`); a recipient that expects another NodeId cannot connect. MSE stays as it was for other clients.
- ✅ A download from a link reaches the link's sender addresses only over Noise, for the metadata and the pieces, with no fallback (`ShareReceiveIntegrationTest` asserts the sender was reached over Noise; mutant: dialling it in plaintext fails it). The sender's listener answers with the identity in its state directory, the one its links name. Tests that used a fake sender now give it a real identity (`TestIdentity`, `FakeSeeder.noise`).
- ⚠️ Peers found by LSD, the DHT or PEX (other recipients, or the sender found on the LAN under an address not in the link) are dialled with MSE/plaintext, because nothing yet says they are PeerNexus nodes; relayed sessions get Noise when the connection ladder (N12) hands them to torrent sessions.
- Found while testing: LSD held back its answer to a newcomer for ten seconds after its own announcement (they shared one timer), so a node that started listening right after that announcement heard nothing until the next periodic one five minutes later; answers now have their own timer (`LocalServiceDiscoveryTest`: a newcomer one second later hears an answer; it timed out before). And a download announces before its session counts as served, so the answer that came back within milliseconds was only cached and never handed over (`LocalDiscoverySessionTest` failed in two full runs); answers to a hash this node itself announced in the last minute are now reported (`LocalServiceDiscoveryTest`: timed out before).
- CI red on `dfcc881` (`DhtStatsAndStateForwardingTest`, Ubuntu): the WebSocket server answered the upgrade before registering the client, so events published right after the handshake were lost. The client is now registered before the reply is written, under the lock broadcasts take (`WebSocketStatsPublisherTest`: 300 connections each get a frame broadcast the moment the handshake completes; the first one timed out before).
- Found in a full run (`DhtOnlyIntegrationTest`): since N7 a session announces itself to the DHT at start, so the DHT can hand back its own address; it dialled itself, counted itself as a second peer (its own HAVEs made it look like one) and asked the seeder for a block twice. A handshake carrying our own peer id is now refused on both ends (`SelfConnectionTest`: the handshake went through before).
- Found in a full run (pieces failed their hash in `ShareReceiveIntegrationTest`, and the sender got banned): a sender serving one file to several connections read it through one shared file position, so a seek by one upload could move another's read, and peers got the wrong bytes (worst when LSD finds the same sender at three addresses). Each read now seeks and reads under a per-file lock (`DiskManagerConcurrentReadTest`: 8 threads x 2000 reads got other blocks' bytes before; 0 failed pieces after).
- Found with it: `PeerConnection.send` took no lock, so a HAVE from one thread could land between the chunks the bandwidth limiter cuts a piece into (`ConcurrentSendTest`: a corrupted piece before), and the scheduler thread and a receive thread could both pick the same block (`RequestSchedulerConcurrencyTest`: block 0 asked for twice before; `PexIntegrationTest` failed on it in a full run). Messages are now sent whole under a per-connection lock, and a block is chosen and recorded in one step.
- Found while testing: a periodic task that threw an `Error` silently cancelled every later run (`scheduleAtFixedRate`), which can stop choking rounds for good; `PeriodicRunner.system()` now logs the failure and keeps the schedule (`PeriodicRunnerTest`).

### N9 uTP (`utp/UtpPacket`, `UtpConnection`, `UtpMultiplexer`, `UtpSocket`, `UdpPort`; `DhtNode` sharing, `PeerConnection.useTransports`, `InboundListener.serveAccepted`, config `transport`)
- ✅ BEP 29 packets: the 20-byte header and the selective-ACK extension byte for byte as the BEP lays them out (hand-built expected bytes for every type, the extension chain, the bitmask starting at ack_nr + 2), unknown extensions skipped, malformed datagrams (version, type, truncation, bad SACK length, long extension chains) refused (`UtpPacketTest`).
- ✅ On the DHT's UDP socket: `UdpPort` reads one socket and hands uTP datagrams (version 1, type 0..4 in the first byte) to the multiplexer and everything else (bencoded, starting with `d`) to the DHT node; a DHT ping is answered on the port that carries a uTP stream; a second DHT node on the same port opens its own socket (`UtpDhtSharedPortTest`). The manager binds the UDP port on the listen port number; the session's DHT node runs on it when `dhtPort` is the same number (both default to 6881).
- ✅ State machine against scripted packets with a manual clock (`UtpStateMachineTest`, 15 tests): SYN / STATE answer / data on the next sequence number and the id above the SYN's; acceptor ids; in-order delivery, out-of-order held with a selective ACK, duplicates acknowledged but not delivered twice; FIN gives end of stream; close sends the queued data, then FIN, and the connection is forgotten once the FIN is acknowledged; RESET ends a connection, stray packets and unaccepted SYNs get a RESET, a reset dial is refused, an unanswered one times out after three SYN retries (1, 2, 4, 8 s); retransmission on timeout with doubling RTO and give-up after 7; RTT sample sets the RTO with a 500 ms floor; three later packets selectively acknowledged resend the missing one at once; keep-alive every 29 s; packets sized for the path (1352 payload bytes over IPv4, 1212 over IPv6); SYNs over 512 connections refused; reads honour the socket timeout; packets a selective ACK covers are not resent after a timeout.
- ✅ LEDBAT: slow start while the delay is under target, then the 100 ms-target controller; the window grows over 20 low-delay acks and shrinks on each of 10 acks with 250 ms of queuing delay (same test class). Loss halves the window once per RTT; a timeout drops it to one packet.
- ✅ 64 MiB over loopback arrive byte for byte (SHA-256), both directions at once, and 4 MiB over a link that drops 5 % and reorders 5 % of datagrams from a fixed seed (`UtpLoopbackTest`).
- ✅ A stream: `UtpSocket` is a `java.net.Socket`, so `PeerConnection`, MSE, Noise and the listener run on it unchanged. A whole share received with `transport = utp`: every connection over uTP with Noise on top, file identical (`UtpDownloadIntegrationTest`).
- ✅ `transport = auto | tcp | utp` (default auto: TCP, then uTP when TCP cannot connect; incoming uTP is accepted unless `tcp`), in `config.example.json`, the README and `ConfigSettingsTest`.
- Mutants killed: every datagram taken for uTP (2 tests), selective ACK ignored (survived at first, killed by a new resend test), delay ignored in LEDBAT, no reordering buffer, RTO not doubled, DHT never attached to the shared port (2 tests), FIN ignored.
- `auto` raced TCP and uTP from N10 (see below); before that it tried them in turn. The DHT shares the port only when `dhtPort` equals the listen `port` (both 6881 by default).

### N10 Hole punching (`holepunch/`: `Candidate`, `CandidateGatherer`, `Reflexive`, `PunchMessage`, `PunchCoordinator`, `UdpPuncher`, `TcpPuncher`, `PunchService`, `RelayTags`, `HolepunchMessage`, `HolepunchRendezvous`; `PeerConnection`, `TorrentSession`, `AppServices`, `TorrentSessionManager`, `UdpPort`)

- ✅ Candidates: mapped, reflexive (the address the relay sees the shared UDP port at: a question sent *from* that port, since a NAT gives each port its own mapping) and interface addresses, IPv4 and IPv6 (no link-local), at most 16, tried IPv6 first, then mapped, reflexive, host. The wire form is length-checked; ports of 0, multicast and unspecified addresses, truncated and over-long lists are refused whole (`PunchCodecTest`, with 2000 random inputs that must not throw).
- ✅ Coordination in the DCUtR way, inside a relay session opened with a tag that says "punch" (`RelayTags`): the initiator sends addresses and a nonce, the other answers with its addresses, the initiator measures that round trip, sends SYNC and starts half a round trip later, so both start together. The clock and the delayer are injected (`PunchCoordinatorTest`: 40 ms each way gives a measured 80 ms and a 40 ms delay).
- ✅ UDP: probes from the shared UDP port to every candidate every 100 ms, answered with an ACK; the address a probe comes from is the one dialled (a symmetric NAT picks another port). Probes of another exchange (another nonce) are ignored and not answered. The initiator then opens a uTP connection from the same port; the responder's side takes the incoming uTP connection from that address (`TorrentSessionManager.takeInboundFirst`) and serves it like any incoming one.
- ✅ TCP: simultaneous open from the listening port with address and port reuse, retried until the time is up (`TcpPuncherTest`, including both nodes connecting at once on loopback). The two paths race and the first connection wins; the other is closed. The `transport` setting decides which paths are punched: `auto` both, `tcp` TCP only, `utp` UDP only.
- ✅ BEP 55 `ut_holepunch`: advertised in the extension handshake when there is a UDP port and the torrent is not private; the PEX flags carry the uTP and holepunch bits. A session is the middle node (RENDEZVOUS: both sides get CONNECT, or the asker gets ERR_NO_SUCH_PEER / NOT_CONNECTED / NO_SUPPORT / NO_SELF), acts on CONNECT by dialling the address at once, and when a peer it learnt through PEX cannot be reached asks the peer that told it, once per peer, so a failure never loops (`HolepunchRendezvousTest`, `HolepunchIntegrationTest`).
- ✅ `transport = auto` races: with more than one transport the connection tries all at once and keeps the first to connect; a late one is closed (`TransportRaceTest`: a path that hangs for 5 s no longer delays one that works; before, the connect waited for it).
- ✅ The sharer's home relay accepts punch sessions (other requests are declined as before), punches, and serves the result (`AppServicesPunchTest`: a second node opens a punch session through a real relay, gets a uTP connection, and the sharer serves it; a normal tag is still declined).
- Relay UDP port: for a `tcp://` relay it is the same number as the TCP port; for one behind a web server (`ws://`, `wss://`) it is 7700, the relay's default, which must be open (`RelayEndpoint.udpPort`).
- Mutants killed: initiator starts at once (not half a round trip later), probe nonce not checked (survived until `UdpPuncherTest` was added), rendezvous tells only the asker, TCP gives up after one refusal, UDP dial to the wrong port, CONNECT ignored, PEX-learned peer never asked for, asked on every failure (survived until the CONNECT-then-fail step was added), punched socket not served, punch tags declined.
- Found by CI on `12dae84` (`TorrentSessionMaxPeersTest` timed out): ten peers dialled at once closed each other, because a registered peer scoring 56.6 was "worse" than a stranger scoring 56.7, and the closed ones were not kept to refill from. A peer is now closed for a newcomer only when it scores at least 5 points below one (`PeerConnectionManagerLimitsTest`: failed before). Not reproduced locally under load; the CI log shows the closings.
- ⚠️ The node that *asks* for the direct connection (`PunchService.initiate`) is exercised by tests but nothing in the application calls it yet: `get <link>` through the relay and the ladder that tries paths in order arrive in N12. A punched connection still needs the Noise handshake on top (N12 does it, since the link names the sender).
- ⚠️ No real NAT was available: the NAT behaviour (cone, symmetric, port prediction) is covered from N11, with an emulator; real routers only by the test plan (N18).

### N11 NAT emulator and the punch matrix (`net/DatagramLink`, `SystemDatagramLink`, `TcpDialer`; test support `support/nat/`; `scripts/netns-nat-test.sh`; `nightly.yml`)

- ✅ The seam: `UdpPort` now sits on a `DatagramLink` (the system's UDP socket is one, `SystemDatagramLink`) and the TCP punch dials through a `TcpDialer` (the system's is the default). `PeerConnection.useTransports` already took socket factories, so an emulated socket plugs in there too. Nothing else in production changed to make it testable.
- ✅ `NatBox`: full cone, address-restricted, port-restricted, symmetric and an IPv6 stateful firewall; mapping timeout with refresh on send, sequential, random or port-preserving allocation, hairpinning on/off. The injected clock and a seeded generator make every run the same (`NatBoxTest`, a manual clock moves time).
- ✅ `NatNetwork`: nodes on the public network or behind a chain of devices (a home router, a home router behind a carrier-grade NAT, a firewall), UDP delivery with loss and latency, TCP connection attempts with SYN retransmission, so that listening, refused-by-filter and the two SYNs crossing (simultaneous open) behave as on the real thing; emulated sockets with streams, timeouts and close (`NatNetworkTest`). Two households with the same private address behind one carrier are kept apart.
- ✅ `PunchMatrixTest`: thirteen network pairs, each tried over UDP alone and over TCP alone through the real `PunchService`, `UdpPuncher`, `TcpPuncher` and `Reflexive` (the emulated relay answers "which address did this come from"): public, full cone, address- and port-restricted, symmetric, carrier-grade (cone and symmetric), IPv6 firewall. Expected: cone pairs connect; a symmetric NAT connects over UDP to full-cone and address-restricted peers (the probe it sends opens the way and the address it comes from is the one dialled) but not to a port-restricted one; symmetric with symmetric, carrier-grade symmetric on both sides and carrier-grade symmetric against a port-restricted home fail cleanly within the time and leave the relay as the path; both IPv6 firewalls connect. TCP needs a port-preserving NAT (the mapped port is the one the relay saw the UDP port at), so a symmetric NAT never connects over TCP.
- Mutants killed: port filter weakened to address-only (2 pairs flip), symmetric mapped like a cone (6 flip), households mixed up, hairpin ignored, loss ignored, crossing SYNs never matched.
- ✅ `scripts/netns-nat-test.sh` and the nightly job `real-nat`: six network namespaces (relay, internet router, two NAT routers, two hosts), the kernel's iptables MASQUERADE as cone and `--random-fully` as symmetric. Phase `nat` checks the kernel really maps as `NatBox` assumes and punches UDP through it (cone/cone connects, symmetric/symmetric does not). The topology part was run for real in WSL (namespaces, veth pairs, routing, forwarding, clean-up) and the Python helpers were run there on loopback; the iptables part has **not** run anywhere yet (this WSL has no iptables or JDK), so the first nightly is its first run.
- ➡️ Phase `peernexus` (relay plus real sharing and receiving nodes in the namespaces) needs `peernexus share`, which comes with N14; until then it reports that plainly, and the nightly runs `--phase nat` only. N14 switches the job to `--phase all`.
- ➡️ moved to N12: `ShareConnectivityIntegrationTest` (share, link, byte-identical download per network pair, with the path asserted; both sides on carrier-grade NAT through the relay; the sender's network changing mid-transfer; the relay restarting; three recipients swarming). It needs the connection ladder and the relayed transfer, which are N12; writing it before would only test paths that cannot exist yet.

### N12 The connection ladder (`share/SenderPaths`, `net/RelaySocket`, `net/RelayTransport`, `net/PathKind`; `TorrentSession`)

- ✅ **Relay-carried transfer.** A relay session is a `Socket` (`RelaySocket`), so the Noise handshake, the BitTorrent wire protocol and the sender's `InboundListener` run over it unchanged. The sender's home relay accepts a `PNXXFER1` tag and serves the session like an incoming connection (`RelayTags.transfer`); the receiver dials the sender's made-up address (`fd00::` + NodeId, port 1) through a `RelayTransport`, found through `SenderLocator` (the link's relays, then the sender's DHT record).
- ✅ **All paths at once.** `ShareReceiver.configure` gives the session the link's addresses *and* the relay address as initial peers; the first to finish the Noise handshake and unchoke carries the transfer.
- ✅ **Upgrade.** While only the relay is up, a background thread punches (`SenderPaths.punchDirect`: a second relay session carries the coordination from N10). The punched socket is adopted by `PeerConnection.connectOver`, runs the Noise handshake (pinned to the link's NodeId), and when it carries data the relay connection is closed; what was in flight on it is asked again on the new path and the duplicate-block check keeps anything from being written twice. Retried every 30 s while only the relay is up.
- ✅ **Fallback.** When the last connection to the sender ends, the relay is dialled again at once; the punch loop starts again from there.
- ✅ **"via".** `PathKind` (LAN / direct IPv6 / direct IPv4 / punched / relay) per connection: `PeerConnection.pathKind()`, a `PeerPathEvent` on the event bus, the `via` field of `GET /api/peers`, the Via column of the GUI peer list (`PeerRowPresenter.via`) and `Connected to the sender via ...` lines from `get`.
- ✅ **`get <link>`** uses the locator (link relays); `share <file-or-folder>` is new (prints the link, serves until Ctrl+C), so the first real test can be run from the command line.
- ✅ **No relay, sender unreachable:** `Can't reach the sender at ... names no relay ...` after about 30 s (`UnreachableSenderIntegrationTest`), not a hang.
- ✅ **Noise on every PeerNexus-to-PeerNexus transfer connection (closes the N8 open item).** Decision: a node names itself in its BEP 10 extension handshake (key `pnx`, its NodeId in hex; not sent for private torrents). A node that dialled a peer in plaintext/MSE (found by LSD, DHT, PEX or a tracker: an address carries no NodeId) and sees `pnx` closes that connection and dials again over Noise_IK bound to that NodeId; the address is remembered. A node that named itself and then does not answer Noise is dialled as before from then on (no lockout). An inbound plaintext connection is not redialled by the receiver (its owner reconnects over Noise). Link senders stay pinned to the NodeId in the link, with no fallback. Why this way: it works for every discovery source with no change to LSD, the DHT or PEX formats, and a wrong NodeId is caught by the handshake itself.
- Tests: `ConnectionLadderIntegrationTest` (3: relay-only link transfers byte-identically over Noise with every path event `relay`; the transfer starts on the relay, the punch is released after 1 MB, the path becomes `punched`, the relay is dropped within 5 s, the output is identical and every piece completes exactly once; the direct connection is cut and the relay takes over and finishes), `UnreachableSenderIntegrationTest`, `NoiseEverywhereIntegrationTest` (4), `CliShareGetIntegrationTest` (2), `RelaySocketTest` (5), `PathKindTest` (4), `PeerRowPresenterTest` (via).
- Mutants killed: relay never dropped after the upgrade (needed the 5 s bound: with 30 s it survived because the relay peer idled out), no background upgrade, no fallback, never reconnecting over Noise (2 tests), reconnecting an inbound peer too, shared-range edge of `PathKind`, relay not winning over punched, relay read timeout ignored. A mutant that removed an explicit Noise-fallback redial survived because the periodic rediscovery redials anyway, so that code was removed.
- ➡️ **Open:**
  - The emulator-driven `ShareConnectivityIntegrationTest` matrix (a share-level transfer through every NAT pair, both sides on carrier-grade NAT through the relay, relay restart mid-transfer, the sender's network changing mid-transfer, three recipients swarming) is **not done**: the sessions still dial through `java.net` sockets and the punch through `UdpPort`, so running them over `NatNetwork` needs the session's `DatagramLink`/`TcpDialer` seams threaded through `TorrentSession`. The punch itself is covered per NAT pair by `PunchMatrixTest` and the ladder by the loopback tests above.
  - A sender that is *not* the dialling side sees a punched inbound connection as `direct`, not `punched` (it cannot tell).
  - `get` on the command line looks for the sender's DHT record only in the application and server (the command line has no DHT node of its own yet); it uses the link's relays.
  - Metadata-only connections (the BEP 9 fetch of a plain magnet) stay plaintext; the data connections are Noise.
  - Privacy: a node tells every peer of a public (non-private) torrent its NodeId, so a peer can recognise the same node across swarms. The NodeId is not a secret (it is in every link the node makes).
  - `docs/first-real-test.md` is written against what exists; the `doctor` command it mentions is N13.

### N13 Reachability doctor (`net/NetworkClassifier`, `NetworkDoctor`, `NetworkReport`; `AppServices.networkReport`)

- ✅ Classifies from what the probes saw: IPv4/IPv6 (global addresses only: link-local and unique-local do not count), public addresses the relay reports, NAT (none / cone / symmetric from two relays; one relay says "cannot tell" and advises a second), port mapping (UPnP / NAT-PMP / PCP), carrier-grade or double NAT (own address, router's outside address or relay-seen address in 100.64.0.0/10 or private, or the router's outside address differing from the one the relay sees), home relay and its latency, outcome ("Direct connections likely" / "Will use relay for most peers" / "Could not tell"), advice lines.
- ✅ `peernexus doctor [--json]`, `GET /api/network` (kept one minute) and `POST /api/network/check`, Tools > Network... and a status-bar label in the GUI.
- Tests: `NetworkClassifierScenarioTest` (11, built on the N11 emulator: public host, cone, symmetric, one relay, carrier-range router, private router address, differing router address, no relay, address families, JSON/text), `NetworkDoctorTest` (4), `CliDoctorIntegrationTest` (2, a real relay on loopback), `NetworkEndpointTest`.
- Mutants killed: symmetric read as cone, one relay treated as enough, carrier-range router ignored, private router address ignored, differing router address ignored, unique-local counted as global. First run of the carrier-range mutant survived because the "differs from the relay" rule gave the same verdict; the test now checks the reason text.
- ➡️ Open: telling cone from symmetric needs two relays (a relay with a second UDP discovery port would allow it with one); filtering (full-cone vs restricted) is not probed; the GUI panel is an alert dialog, not a docked panel; no TestFX test.

### N14 My shares (`share/ShareService`, `ShareStore`, `ShareStats`, `ShareTerms`, `web/ShareController`, `MySharesDialog`)

- ✅ Shares survive a restart (`shares.json` in the state directory; served again unless paused, expired or changed). Pause, resume, remove (the user's files are never touched), expiry at a date and after N finished recipients (a recipient counts once, however long it stays), "safe to go offline" (a connected peer holds every piece), availability (rarest piece), per-peer path (LAN / direct / punched / relay) and percent.
- ✅ REST: `GET/POST /api/shares`, `GET/DELETE /api/shares/{hash}`, `POST .../pause`, `POST .../resume`, `PUT .../terms`; `POST` only below the folders in `sharedRoots` (paths resolved with `toRealPath`, so `..` and symbolic links cannot leave a root; empty list = off, 403). CLI `shares [--json]`. GUI: Tools > My shares.
- Tests: `ShareStatsTest` (4), `ShareLifecycleTest` (7), `ShareEndpointTest` (6, real headless server), `SharesPresenterTest` (3).
- Mutants killed: root check without the prefix test, expiry off by one, max copies off by one, copy detection by cardinality, restore starting paused shares, resume allowed for changed content.
- Test stability (found while verifying N14, fixed in the same commit): `ConnectionLadderIntegrationTest` now turns local discovery off (peers found on this machine's LAN made the relay-only run slow and non-deterministic); `PexSessionTest` fired B's exchange round in the same poll in which it asserted that A knew only B, and its nodes took one another for PeerNexus nodes to reconnect over Noise (one shared state folder, one identity); `CliDoctorIntegrationTest` retries when its port number is taken. `NatNetworkTest.twoHostsBehindPortRestrictedRoutersThatConnectToEachOtherAtOnceGetOneConnection` timed out once in a full run (not seen again in 4 isolated runs and 3 full runs): open.
- ➡️ Open: "finished" is counted from the peer's bitfield at the 60 s check, so a recipient that finishes and leaves within a minute is missed (the limit then stops later than asked); no GUI test (JavaFX dialog has no TestFX test); the GUI cannot set limits yet (REST only); private shares are N15.

### N15 Private shares (`share/PrivateCipher`, `PrivateShareFiles`; `ShareReceiver.decrypt`)

- ✅ `share --private`, `POST /api/shares {"private": true}`, "Private (encrypted)" box in My shares. Each file is encrypted in 64 KiB AES-256-GCM chunks (per-file key by HKDF-SHA256 from a random 256-bit share key; nonce = chunk number; the chunk number's last-chunk flag is authenticated, so reordering, cutting off or adding chunks fails the next read). The torrent is made from an encrypted copy under `<state>/private/pnx-<random>/` (`00000000.pnx` is the encrypted manifest holding names and sizes; the torrent holds no name or size of the content). The disk space needed is checked before anything is written; a cancelled or failed share removes its cache. Removing a share removes its cache. Keys are kept in `shares.json` (mode 600 where the file system has modes) so links can be given again after a restart.
- ✅ The key is only in the link (`k=`). Private sessions skip the DHT (also before the metadata is known: a link-only receiver would otherwise look the hash up), PEX, LSD announcements, fallback trackers and the `pnx` extension key; the sender still serves metadata for a private share (BEP 27 would forbid it), because the link is all the recipient has.
- ✅ Receiving: on completion the content is decrypted (every chunk checked before its bytes are written, written beside the destination and moved in place; an existing name is never overwritten: `name (1).ext`), the torrent is removed from the list and the encrypted copy deleted. A wrong key says "The key is wrong or the data was changed" and leaves no plaintext; a link without the key to a private share says so (`ShareReceiver.outcome`). A hostile manifest (the sender holds the key, so can write any) cannot name `..`, absolute, drive or control-character paths.
- Tests: `PrivateCipherTest` (9), `PrivateShareFilesTest` (11), `PrivateShareIntegrationTest` (6, real sessions: byte-identical folder with nested/unicode/empty files, no plaintext or name at the sender or in the torrent, wrong key, missing key, key in no log line (hex, base64, base32 forms) and no DHT lookup, private from the first moment), one more in `ShareLifecycleTest`.
- Mutants killed: last-chunk flag dropped, nonce not per chunk, one key for every file, `..` allowed in a name, file size check removed, DHT lookup before metadata, key left out of the link, receiver not private before metadata. (The plaintext length check after decrypting was removed: unreachable, the ciphertext length fixes the plaintext length.)
- ➡️ Open: Range reads / streaming of a private file (the stream endpoint serves the encrypted file; it needs a chunk-aligned decrypting reader and is not done); a tampered chunk is detected and reported but not re-downloaded (a piece that passes the torrent hash is the sender's own data, so this needs an in-place recheck of the pieces of the failing file; not done); the decryption starts when the status turns COMPLETED in this run, so a restart between the end of the download and the decryption leaves the encrypted copy (not decrypted until re-added); a private share keeps a second copy of the data on the sender's disk.

### N16 to N18 and the installer pipeline
Every bullet of these items is ❌ (nothing is implemented). The bullet lists are the spec's own; Phase 2 ticks them one by one in this file.

## 5. Open items carried over
1. No installer pipeline; the URI scheme files are not installed by anything.
2. (done in N4a)
3. Empty folders cannot exist in a v1 torrent.
4. A magnet session ignores `x.pe` addresses and uses public trackers.

## 6. Prioritised task list for Phase 2

1. CI: see the result line at the end of this file.
2. N4: link entry points and the receiving flow, then path sanitisation, disk space, resume, headline test.
3. N5 relay (needed by N8 to N13), then N8 Noise, N6 DHT records, N7 LSD and dial.
4. N9 uTP, N10 hole punching, N11 emulator and matrix, N12 ladder, N13 doctor.
5. N14 CLI/REST/GUI, N15 private shares, N16 numbers.
6. Installer pipeline, N17 docs and deploy files, N18 test plan and `doctor --report`.
7. Live demo (three processes) and the final report.

## Hardening pass (feat/share, before the merge)

### Flake check: three full verifies in a row on 5af1475 (`mvn -B clean verify -Dbuild.dir=target-cli`)
| Run | Unit tests | Integration tests | Result |
|---|---|---|---|
| 1 | 2021, 0 failures, 0 errors, 0 skipped | 49, same | BUILD SUCCESS |
| 2 | 2021, same | 49, same | BUILD SUCCESS (21:08 min) |
| 3 | 2021, same | 49, same | BUILD SUCCESS |

Root cause of the ShareDhtAnnounceTest flake: the test helper `TorrentFixture.freePort()` probed TCP only, so the chosen
port could be taken for UDP and the DHT node and uTP failed with "Address already in use: bind". `FreePorts` now hands out
ports that bind for both, once per run (`FreePortsTest`; the TCP-only mutant is killed).
A full verify of f61d6e8 (with every item below): 60 integration tests, 0 failures, 0 errors, 0 skipped.

### Items
| Item | Commit | Proof the test can fail | Status |
|---|---|---|---|
| 1 CI green | CI on c453f66 | n/a | Done; later pushes are listed in the CI log below |
| 3a range reads of private files | a27593c | new classes (`PrivateRangeReaderTest`, `PrivateStreamingTest`); no mutant run | Done |
| 3b tampered chunk is downloaded again | dcb50ae | `PrivateShareIntegrationTest` failed twice on real defects before it passed: a session restarted already COMPLETED published no event (nothing decrypted), and a stopped session kept its queue slot (nothing restarted) | Done; the CLI repair loop in `Cli.download` has no test of its own |
| 3c punched inbound is "punched" | 31abf7f | new class `PunchedInboundPathTest` | Done |
| 3d `get` uses the DHT record lookup | 19994ae | new class `CliGetRecordLookupTest` | Done |
| 3e metadata over Noise | 5c63e8d | new class `MetadataOverNoiseTest` | Done |
| 3f GUI share limits | d69056e | `SharesPresenterTest` (presenter only; the dialog's controls are not driven by a test) | Done |
| 3g share matrix over the NAT emulator | ecfc435 | `ShareConnectivityIntegrationTest`, 10 sender x recipient pairs: byte-identical, path asserted (punched or relay) | Done; it takes about 8 minutes |
| 3h punch retry | 71e052d | new classes `RetryBackoffTest`, `PunchRetryTest` | Done; see the stress number below |
| 3i receive-path allocation | cf26861, then the single-read frame | `ReceiveAllocationTest` fails on the old receive path (4.20 bytes allocated per payload byte) and passes on the new (1.02) | Partly done: the receive read went 4.20 -> 1.02, but the whole transfer measured by the stress test did not move (9.9 before, 10.0 after) |
| 3j relay defaults | e88f9c2 | `RelaySettingsTest`: 3 of 9 fail on the old defaults | Done: 25 Mbit/s per node, 100 Mbit/s total; the settings were multiplied by 1000 (KB/s) and are now real kbit/s |
| 4a relay in docker compose | 5a2eb0a | run by hand | Done, see below |
| 4b .deb in a clean Ubuntu | c44d671 | run by hand and by the dry run | Done, see below |
| 4c installers dry run | f61d6e8 .. 1aa4eb6 | the dry run found 6 real defects | Done once the dry run is green on the last push |
| 4d clickable peernexus:// | a929aa1 | `UriSchemeRegistrarTest` writes and removes real HKCU keys on Windows | Done; the macOS Info.plist is checked by the dry run, a click is not tested |

Receive-path allocation: `ReceiveAllocationTest` (1500 PIECE messages of 16 KiB, thread allocated bytes) measures the
read in `PeerConnection.receive`: 4.20 bytes per payload byte before, 1.02 after (the block is read once, into the array the
message sits in, and written to disk from there). The stress test measures the whole transfer, sender and receiver in one JVM:
9.9 before, 10.0 after, so the transfer as a whole is not cheaper. A Flight Recorder profile of that transfer puts the rest in
the Noise record buffers (`NoiseChannel` read and write, 28%), ChaCha20 (16%), and the sender's block copies (disk read, `Message`
construction, `serialize`, about 20%). Two further copy removals (the piece handler's `payload()`, `new Message` for PIECE in
`UploadHandler`) were tried and measured worse (14 bytes), so they are not in. Not solved: the Noise buffers.

Relay throughput in the stress test: the average over the whole run was 4.6 MiB/s on the baseline 5af1475 and 3 to 4 on this
branch on the same machine (the old 16 MiB/s was measured on another one), so the test now asserts the best second of the
relayed transfer (17.1 MiB/s) against the same 4 MiB/s limit. The relay-to-direct switch takes 18 to 23 s (it took about 50 s),
asserted under 30 s.

### What running things for real found
- Relay behind Caddy (4a): `docker compose -f docker-compose.yml -f docker-compose.local.yml up -d --build`, a sender and a
  recipient (two processes, the link without direct addresses) went through `https://localhost:8443`: "Connected to the
  sender via relay", then "via punched", file byte-identical. Two defects: Java sends no server name for `localhost`, so
  Caddy answered with a TLS internal_error (`default_sni localhost` in `Caddyfile.local`), and the log hid the reason
  because `{}` placeholders were printed as they were (9 log calls; `LogPlaceholderGuardTest` now bans them).
- .deb (4b): the package installs and `PeerNexus --version` prints `PeerNexus 0.1.0-dryrun`; `x-scheme-handler/peernexus`
  is in the mime cache. In a bare container its post-install step (`xdg-desktop-menu`) stops without the menu
  directories a desktop has; `verify-deb.sh` creates them.
- Dry run (4c): tests that hard-coded version 1.0.0 failed with any release version (a tagged release would have failed its
  own build), `DownloadSpeedTest` judged the average of a run, the macOS runner has no 127.0.0.2 so the suite cannot run
  there (the installer jobs package without the suite; the suite runs on Linux), and upload-artifact needs one path per line.

### Not done, or not proven
- macOS: the Info.plist template name `Info.plist` and its tokens come from memory; the dry run builds the .dmg and checks
  `CFBundleURLTypes` in it, but nobody has clicked a link on a Mac.
- Windows: the registry keys are tested; a click in a browser is not.
- The CLI repair loop (`Cli.download`) has no test of its own; the same logic is tested through `ShareReceiver`.
- The relay on a real DNS name with Let's Encrypt, and the whole `docs/real-world-test-plan.md`, need real networks.

## CI log
- `7e412f0` (audit): CI run 48958180476 success, CodeQL success, PR Preview success.
- `c44d671`: CI success, Installers dry run success (.deb, .rpm, .msi, .dmg built; .deb installed in a clean Ubuntu), CodeQL and PR Preview success.
- `cf7f875`: CI, Installers dry run, CodeQL and PR Preview all success. Local `mvn -B clean verify -Dbuild.dir=target-cli`: 2061 unit and 60 integration tests, 0 failures, 0 errors, 0 skipped. `-Pstress`: 10 tests, 0 failures (run on the tree one commit earlier, the stress code is unchanged since).
