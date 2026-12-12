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
| N4 receiving | Done | 4a `be644f2`, 4b `64540a4` |
| N5 relay | Not started | |
| N6 DHT records | Not started | |
| N7 LSD and direct dial | Not started | |
| N8 Noise transport | Not started | |
| N9 uTP | Not started | |
| N10 hole punching | Not started | |
| N11 NAT emulator and matrix | Not started | |
| N12 connection ladder | Not started | |
| N13 doctor | Not started | |
| N14 using it (CLI, REST, GUI) | Not started (only `ShareService` and `AppServices.shares()` exist) | |
| N15 private shares | Not started (the link carries `k=`, nothing uses it) | |
| N16 performance | Not started (one 2 GiB hashing stress test from N2) | |
| Installer pipeline | Not started | |
| N17 docs and relay deploy files | Not started (only `packaging/README.md`) | |
| N18 real-world plan, `doctor --report` | Not started | |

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

### N5 to N18 and the installer pipeline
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

## CI log
- `7e412f0` (audit): CI run 48958180476 success, CodeQL success, PR Preview success.
