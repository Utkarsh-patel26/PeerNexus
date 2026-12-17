# Built-in player: status

Written from the code and the tests. Legend: ✅ implemented and tested. Branch `feat/player` (from `main` after PR #3); PR #7 was merged as `e4adca1`, the follow-up fixes below are on the same branch.

## Summary table

| Item | Status | What proves it |
|---|---|---|
| 0a mutant proofs for the share tests (3h, 3c, 3d, 3e, 3a) | ✅ | 15 mutants; 8 survived the first round, the tests were strengthened and all were killed (`4c1f97a`). Call sites in `AppServices` and `Cli.download` are covered through extracted helpers, not by a mutant at the call site |
| 0b repair loop of `get` tested | ✅ | `CliRepairLoopTest` (6 tests), 5 mutants killed, one of them (no limit) first hung the fork and led to a hard `@Timeout` (`ab79554`) |
| 0c `docs/manual-link-click-test.md` | ✅ written; clicking a link on a real Windows PC or Mac is W4 | `fafec58` |
| `PlayerBackend` interface | ✅ | load, play, pause, seek, `seekAndPlay` (start at an exact time), speed, volume, millisecond position and duration, buffering and errors as events; `ScriptedBackend` implements it for tests |
| `MpvBackend` over JSON IPC | ✅ | `MpvBackendTest` (16 tests) against `FakeMpv`, a scripted loopback IPC server with errors, silence, held restarts and a lost connection; `RealMpvPlaybackIT` against a real mpv 0.42 on Windows (named pipe) |
| Windows named pipe and Unix socket transports | ✅ the pipe runs against real mpv on Windows, the Unix socket against real mpv in CI (Ubuntu, `MpvBackendTest`) |
| Fallback when mpv is missing | ✅ | `PlayerFactoryTest`: decision table (mpv, JavaFX for MP4/audio, a message saying how to install mpv for MKV and the rest) |
| JavaFX media fallback | ✅ removed | the JavaFX GUI and its media fallback were removed with the new UI (`UI_STATUS.md`); mpv is the player, and the player says plainly when it is not installed (`PlayerFactory`) |
| Streaming-aware: seek moves piece priority at once | ✅ | `PlaybackSessionTest`; real-mpv IT checks the pieces at 4 s were asked for |
| MP4 with the index at the end: last pieces first | ✅ | `Mp4LayoutTest` and `PlaybackPlannerTest` with a generated MP4 (2 MB index); the order of requests is asserted |
| Buffering with the percentage of needed pieces | ✅ | `StreamProgressTest`, `PlaybackSessionTest`, `CliPlayTest` (prints "Buffering N%" once) |
| Subtitles: embedded tracks, external files of the torrent offered, local file added, audio track choice | ✅ | `SubtitleFinderTest` (episodes, `Subs` folders, languages, VobSub), `MpvBackendTest`, `PlayerServiceTest` |
| `peernexus play <link|hash|file> [--file N]` | ✅ | `CliPlayTest` (9), `ReadmeCliExamplesTest` |
| REST `/api/player/*` | ✅ | `PlayerControllerTest` (6), `ReadmeEndpointsTest` |
| Player screen of the web UI, "Watch while it downloads" on a torrent | ✅ | the screen drives `/api/player/*` (`PlayerController`); the logic (times, ranges, status line) is `PlayerViewPresenterTest` (8) and the engine endpoints are tested in `PlayerControllerTest` |
| TestFX tests of the JavaFX player window | ✅ not needed | the window no longer exists; the web UI player screen is driven by the Playwright scripts in `ui/scripts` (`e2e.mjs`) |
| Picture embedded in the PeerNexus window (`--wid`) | decided against | an experiment showed mpv attaches to a foreign window on Windows, but mpv keeps its own window with its own controls and its own hardware decoding path; embedding it would put a second window manager in the app |
| Bundled mpv in the installers | ✅ | Windows: pinned mpv 0.42.0 (7z, sha256 in `packaging/mpv-sources.txt`). macOS: pinned stolendata arm64 build 0.40.0 (tar.gz, sha256 `3170fb70…1260`, the value on the download page and the one measured here), shipped as `mpv.app` next to the application and found by `MpvLauncher` (test `theMacBundleOfMpvInsideTheApplicationIsFound`). Intel: stolendata's newest Intel build, 0.39.0 (sha256 `35ec81ad…402a`, measured 2026-12-16); there is one installer per architecture (`-arm64.dmg`, `-x86_64.dmg`, the Intel one built on `macos-13`), not a universal binary, because two `.app` bundles cannot be merged without macOS tools. Linux: `--linux-package-deps mpv`. The installer pipeline (`--app-content` with the macOS bundle) is run by the installers workflow on every runner |
| Real-mpv test in CI | ✅ | job `player-real-mpv` installs mpv with apt and runs `RealMpvPlaybackIT` (and `WatchPartyRealMpvIT`, see WATCHPARTY_STATUS.md); without mpv the test fails, it is not skipped (checked). The first Ubuntu run found a race (below), fixed |
| `docs/manual-player-test.md` | ✅ | CLI steps, the fallback, REST; the desktop window part says it is being replaced |
| CI resilience (Maven Central timeout, registry blob) | ✅ | `.mvn/maven.config` (5 download retries, longer timeouts), the preview image push has a second try. The Maven cache of the setup step avoids most downloads; a Maven Central rate limit (HTTP 429) still fails a job now and then, and `gh run rerun --failed` passes it (`docs/FAILURES.md`) |
| README "Watch while downloading" | ✅ | `ReadmeCliExamplesTest`, `ReadmeEndpointsTest` |

## Mutant proofs (player)

| Mutant | Test | Result |
|---|---|---|
| `seek` does not move the downloader | `PlaybackSessionTest` | killed |
| `seekAndPlay` does not move the downloader | `PlaybackSessionTest` | killed |
| planner never fetches the index first | `PlaybackPlannerTest` | **survived** with a 200 KB index (look-ahead of the box header read fetched it); test changed to a 2 MB index, then killed |
| planner reads the head before the index | `PlaybackPlannerTest` | killed |
| seek without `exact` | `MpvBackendTest` | killed |
| `seekAndPlay` does not wait for the restart | `MpvBackendTest` | killed (the first two forms of the mutant did not compile; the third did) |
| an offered subtitle is selected instead of only added | `MpvBackendTest` | **survived**; test added, then killed |
| a refusal is not recorded in the player's state | `PlayerServiceTest` | killed |
| a private share's file numbers are not shifted by one | `PlayerServiceTest` | killed |
| subtitles of another episode are offered | `SubtitleFinderTest` | killed |
| the index is never reported as after the media | `Mp4LayoutTest`, `PlaybackPlannerTest` | killed |

## Bugs the tests found in the new code

- `PlayerService` threw its refusals (not media, no such file, unknown download) without recording them, so the REST state and the window showed "idle" with no reason. Found by `PlayerServiceTest` (a real RED), fixed.
- `--file` was not a value option of the parser in `Cli`, so `play x --file 2` took `2` as a second thing to play and ignored the option. Found by `CliPlayTest`, fixed.
- `SubtitleFinder` offered the subtitles of every episode in a folder to each episode. Found by `SubtitleFinderTest`, fixed.

## Bugs found after the merge (main's CI on `e4adca1`, the Ubuntu real-mpv job)

- `MpvBackend.load` returned (`PAUSED` expected, `LOADING` seen) before it had set the state: the file-loaded event opened the waiting caller's latch first and set the state afterwards. Fixed by setting the state before the latch; the test holds the event listener and asserts the caller has not returned (`loadDoesNotReturnBeforeTheStateIsPausedForEveryoneWhoListens`). Mutant (latch first) killed.
- The same race in the failure path: a file mpv cannot open threw from `load` before the failure event and the `IDLE` state were set (`MpvBackendTest.aFileMpvCannotOpenFailsTheLoad…`, red on Ubuntu CI). Fixed the same way; new test `aFailedLoadDoesNotReturnBeforeTheFailureIsAnnouncedAndTheStateIsIdle`, mutant (latch first) killed.
- A seek ended at a `playback-restart` that belonged to the earlier load, so `seekAndPlay` returned early; a seek now ends at the restart that follows its own `seek` event (test with a held seek event).
- `ShareLifecycleTest.aPrivateShareKeepsItsKey…` (an existing test) failed on main's CI: after `unshare` the encrypted copy of the share was still on disk. Cause: a session stopped while it was still starting goes on with its start and made its files again after they were deleted. Fixed in two places: a session that is stopped while its state loads returns before it creates any file, and `ShareService.unshare` waits for the session's `start()` to have returned (`TorrentSession.awaitStartFinished`, test `TorrentSessionStopWaitTest`, mutant killed) before it deletes. I could not make the original flake fail locally in 8 runs under CPU load, so the proof is the new test of the primitive, not a reproduction of the CI failure.

## Limits and decisions

- The JavaFX player window and fallback are gone; the web UI's player screen drives the same engine endpoints (`PlayerController`).
- Embedding in the PeerNexus window (`--wid`) was decided against (see the table).
- macOS has two installers, one per architecture; the Intel mpv is 0.39.0, older than the Apple-silicon 0.40.0 (the site has no newer Intel build). Both installers are built by the installers workflow; playing a movie with the Intel build by a person is W4.
- The seek position estimate is linear in the file size (bytes proportional to time); a variable bitrate file may be off by some seconds, so after a seek the first data is the nearest guess and mpv's own reads (which also go through the stream server and are prioritised) correct it.
- `peernexus play` plays one file at a time and ends when the player closes.
- Mutants were run on the player core, not on the GUI.

## How to try it on a real movie-sized file

1. Install mpv (`winget install mpv`, `brew install mpv`, `apt install mpv`), or point `PEERNEXUS_MPV` at an mpv program.
2. `java -jar target/peernexus.jar play <link>` with a link whose sender has a movie (an MKV and an MP4 with the index at the end are both worth a try). A window of mpv opens after the first pieces arrive.
3. Seek far ahead with the mpv window (click on its bar): the console shows "Buffering N%" and the download jumps to that position.
4. Same from a program: `POST /api/player/play {"hash": "...", "file": 0}`, then `GET /api/player` for the state and the downloaded ranges.
5. In the desktop application: right click a file in the Files tab (or double click it), Play.
