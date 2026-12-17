# Morning report: overnight run of 2026-12-16 14:46 IST to 2026-12-17 about 08:00 IST

## 1. What state is everything in

| Part | Status | Where |
|---|---|---|
| W watch party (calls, call server, movie stream with quality per person, subtitles, ducking, moderation) | done, PR #16 | `WATCHPARTY_STATUS.md` |
| S speed (native comparison with qBittorrent, profile, fixes) | done, in PR #17 | `PERF_STATUS.md`, `docs/bench/HOW-TO-COMPARE.md` |
| L lightweight (native engine budgets, whole-app measurement on 3 systems in CI) | done, in PR #17 | `docs/native/README.md` |
| R dead code (JavaFX gone, 316 -> 286 classes, 12 -> 6 dependencies) | done, in PR #17 | `UI_STATUS.md` |
| I installable app (Tauri bundles for 4 runners, mpv and FFmpeg inside, links, single instance, tray) | done, dry run green, **unsigned**, in PR #17 | `packaging/README.md`, `.github/workflows/installers.yml` |
| U UI | the screens and checks were done before the night; this night only the CI limit of the idle-CPU check was settled | `UI_STATUS.md` |
| Backlog 1 speed items | one measured and dropped (failed-peer backoff), the rest not started | `PERF_STATUS.md` |
| Backlog 3 watch-party extras | per-person playback permission done (engine and REST, no button yet) | `WATCHPARTY_STATUS.md` |
| Backlog 5 test-suite speed | 19:10 -> 15:03 min | `docs/TEST_SPEED.md` |

Not started: Backlog 1 (buffer pooling, Noise allocation, virtual threads vs NIO, LRU of open files, BEP 40, IPv6 happy eyeballs, whole-piece affinity), Backlog 3 (per-viewer subtitle/audio track, shared queue with voting, timestamped reactions, screen share, browser guest join), Backlog 4 (sharing gaps), Backlog 6.

## 2. Pull requests and merge order

1. **#16** `feat/next-w` -> `main` (Part W). Merge first. Its CI shows two red checks that #17 fixes: "Native (linux)" (size baseline) and the UI "Performance budget" (3.3-3.5 % on the CI runner against a 3 % limit; also red on `main` since the last merge).
2. **#17** `feat/next-s` -> `feat/next-w` (35 commits: Parts S, L, R, I and the extras). Merge second; GitHub moves its base to `main` after #16.

## 3. Things that need you (`[!]`)

* **Code signing**: the Windows setup and the macOS app are unsigned (Windows shows SmartScreen, macOS needs right-click Open). A Windows code-signing certificate and an Apple developer account (about 99 USD a year, for notarisation) are needed. Question: do you want to buy them, and should the CI use secrets for them?
* **FFmpeg on macOS Apple silicon**: no pinned download I can verify; that dmg has no FFmpeg (the watch party then plays movies the browser can play, but not the ones FFmpeg converts). Question: which build do you trust (a Homebrew bottle, your own build)? The Intel dmg has it.
* **mpv on Linux**: the `.deb`/`.rpm` depend on the system's mpv; the AppImage uses the system's mpv. A pinned mpv for Linux is not done.
* **A public relay, TURN and LiveKit server**: PeerNexus ships no relay address; rooms (and shares between people behind routers) meet through a relay you run. For a party with friends you need a small VM with the relay, and for calls through strict firewalls a TURN server (coturn) and, for more than 4 people, a LiveKit server. The files are in `deploy/relay/` (Docker Compose for the relay, coturn and LiveKit, Caddy, `HARDENING.md`); README "Running a relay". Question: which provider and domain do you want me to write the exact deployment steps for?
* **Tixati and Spider numbers**: only you can run them; put the figures in `PERF_STATUS.md` ("Open items").
* **Idle CPU budget on CI**: the UI check allows 4.5 % on GitHub's runner, 3 % is kept for a laptop (`npm run perf`). Tell me if you want the 3 % enforced on the runner too (it would need a lighter Sakura Dusk effect).

## 4. Numbers measured

**Download speed against qBittorrent 5.3.1** (same torrent, same link, 120 s; the link's ceiling is about 9-10 MB/s):

| | first peer | peers at 30 s | rate at 120 s | CPU | memory |
|---|---|---|---|---|---|
| PeerNexus before the night's fixes | 3.0 s | 35 | 9.8 MB/s at 30 s | 32 % | 365 MB (JVM) |
| PeerNexus after (lean JVM flags) | 1.6-2.0 s | 42-48 | 9.2-9.75 MB/s | 23 % | 169 MB |
| qBittorrent | 2.7 s | 44 | 9.29 MB/s | 11 % | 82 MB |

What it was: stale-request scan and rarest-first were ~45 % of the Java CPU samples; DHT routers were pinged one by one. Fixed with tests. The native engine (no JIT) uses far less: idle 19-30 MB, 200 seeders 80-91 MB, start 8-66 ms (`docs/native/baseline.json`).

**Whole desktop app** (shell + web view + engine), idle / during a 100-seeder download, CI: Windows 418 / 489 MB, macOS 324 / 418 MB, Linux 895 / 972 MB (under Xvfb with software rendering; the web view is most of it). Idle CPU 0.4 % on Windows.

**Installer sizes** (zipped artifacts of the dry run): Windows (NSIS + MSI, with mpv and FFmpeg) 225 MB, macOS Apple silicon 39 MB (no FFmpeg), macOS Intel 67 MB, Linux (deb + rpm + AppImage, FFmpeg in each) 367 MB.

**Watch-party sync** (target 150 ms): worst 79-113 ms in the simulated and loopback tests, 0-40 ms with a real mpv (`WATCHPARTY_STATUS.md`, "Measured sync spread"). Per-person quality: two people on 640x360 and 1280x720 at the same moment, from the receiver statistics (`e2e-sfu`).

**Tests**: 2350 unit tests and 63 integration tests, 0 failures, 0 skipped (full `mvn clean verify`, 15:03 min); UI layout 2409 checks, 0 failed; Playwright e2e all passed.

## 5. Failures found by the full runs (`docs/FAILURES.md`)

Part W: a stub that slept (guard test) and a free-port flake: both fixed. Two integration JVMs: two timing-based tests failed once in a full build, so the default stayed at one JVM (`-Dit.forks=2` opt-in). CI: `MacOpenUri` crashed the native Linux engine (AWT call on Linux) fixed with a test; Windows desktop app failed to start the engine because of Tauri's `\\?\` paths: fixed; Windows installer, `.deb` and Linux/macOS bundler configuration problems found by the dry run: fixed.

## 6. How to try a 3-person party

1. Run a relay (README "Running a relay": one `docker run` on any VM) and put its address in `relays` in each person's `config.json`. Install the app on the other two computers and open it.
2. On the first: the Party screen -> create a room, copy the invite (`peernexus://room/...`). On the others: Party -> "Join with an invite".
3. The host picks a movie and presses play; everyone's mpv starts within about 100 ms of each other. The host can allow one person to pause and seek (`POST /api/rooms/{id}/moderate`, `allow-control`; no button in the page yet).
4. Calls: camera and microphone buttons in the room; for more than 3-4 people run a LiveKit server (see the watch-party status).

## 7. Next three things

1. Merge #16, then #17; delete the stacked branches.
2. Decide the signing and Apple-silicon FFmpeg questions above, then run `Installers` with a tag for real installers.
3. A button in the room for "let them control playback", then the shared queue with voting.
