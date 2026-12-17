# PeerNexus: next long run (unattended; work until the queue is empty or it's 09:00 IST the next morning)

Same mechanics as `docs/prompts/overnight.md`:
- never stop to ask me, never wait for a reply
- keep `docs/QUEUE.md` and `docs/NIGHT_LOG.md` (IST timestamps) current
- resume from the queue after a usage-limit reset or a compaction
- build → test → fix → push **once per Part**
- small commits after compile checks; one test class at a time while building; full runs only at the end of a Part
- failures go into `docs/FAILURES.md` with reproductions

The same rules still apply:
- sole author, no attribution lines
- no skips or placeholders
- loopback tests with `@Timeout`
- one Maven build at a time, `MAVEN_OPTS=-Xmx1g`
- Docker only when needed, stopped afterwards
- never merge to `main` or force-push it
- blocked items marked `[!]` with the exact question

Finish with `docs/MORNING.md`, as last time.

## Item 0: branches
- If PR #16 and #17 are merged into `main`, branch `feat/next-3` from `main`. If not, branch from `feat/next-s` and say so in `docs/STATE.md`.
- Check CI on `main` (or the PR heads). Fix any red first.

## Decisions I've made (these close the `[!]` questions)
1. **Code signing: no**, for now. This is a personal project. Document in README and packaging/README.md exactly how to install the unsigned builds:
   - Windows SmartScreen: "More info → Run anyway"
   - macOS: right-click → Open, or `xattr -dr com.apple.quarantine`

   Keep the CI ready for signing secrets later, but off.
2. **FFmpeg:** don't download someone else's binary. **Build a minimal FFmpeg from source in CI** for every target (Windows x64, Linux x64, macOS arm64 and x86_64), cached by version, with checksums recorded:
   - Include only what the watch party actually uses: the demuxers, decoders and filters needed to read common movie files, plus hardware encoders (NVENC, QSV, AMF, VideoToolbox) and a permissively licensed software H.264 encoder (OpenH264) as the fallback.
   - It must stay LGPL-compatible: no GPL components and no non-free flags.
   - This also solves the Apple-silicon gap, and should shrink the installers a lot.
3. **mpv on Linux:** keep depending on the system mpv for `.deb` and `.rpm`. For the AppImage, bundle a pinned mpv, or say clearly in the app when mpv is missing and how to install it. Pick whichever is cleaner and record why.
4. **Relay hosting:** Oracle Cloud **Always Free** (an Ampere ARM VM), with a free **DuckDNS** subdomain, and Caddy getting Let's Encrypt certificates for it.
   - Write `docs/deploy/oracle-duckdns.md` with exact click-by-click and command-by-command steps for me: create the VM, open the firewall ports in both the Oracle security list and the VM's iptables, install Docker, set up DuckDNS with an auto-update cron, run `deploy/relay/` with relay, coturn and LiveKit, check health, then put the relay address in my config.
   - Add `deploy/relay/install.sh`, a one-command setup on a fresh Ubuntu VM that asks for the domain and email and does the rest. It must be idempotent. Test it in a Docker Ubuntu container as far as that's possible (everything except real DNS and TLS).
5. **Idle CPU on CI:** keep 4.5% on GitHub runners and 3% locally.

## Part A: make the desktop app actually lightweight (top priority)
The engine is light (19–30 MB idle, native), but the whole app measured 418 MB idle on Windows, 324 MB on macOS and 895 MB on Linux. That's far from "super lightweight". The web view is most of it.
- **Profile where the memory goes:** web view processes (browser, renderer, GPU, utility), JS heap, canvas and layer memory from the theme effects, fonts, images. Use WebView2 and WebKit memory tools and `performance.measureUserAgentSpecificMemory` where available. Write `docs/native/app-memory.md` with the breakdown.
- **Cut it.** Approaches to evaluate and measure:
  - lazy-load screens
  - smaller effect layers: tile and reuse instead of full-window canvases, lower resolution, and free them when an effect is off
  - fewer DOM nodes in big tables (virtualise the torrent, peer and file lists)
  - load only the active theme's assets
  - WebView2 environment options that reduce memory (e.g. memory usage target level "low" when the window is hidden or minimised; disable features that aren't needed)
  - suspend rendering when hidden or minimised
  - make sure only one web view process tree exists
- **Targets, measured in CI like now, and failing CI above them:**
  - Windows and macOS: idle ≤ 150 MB total, ≤ 220 MB during a 100-seeder download
  - Linux: measure on a runner with real GPU-less but non-Xvfb settings if possible, and set a realistic budget with the reasoning recorded
  - minimised to tray: ≤ 80 MB
- If a target truly can't be reached with a system web view, record the best achieved, the reason, and what the alternative would cost.

## Part B: smaller installers
- With the minimal FFmpeg from decision 2, plus a check of what mpv really needs, shrink the installers.
- Report sizes **per format**, not as zipped groups: NSIS, MSI, dmg (each architecture), deb, rpm, AppImage.
- **Targets:** each Windows installer ≤ 80 MB, each macOS dmg ≤ 70 MB, the Linux deb/rpm ≤ 30 MB (they use the system mpv), the AppImage ≤ 90 MB.
- Add a CI size check per format.

## Part C: watch-party UI gaps and extras (Backlog 3)
- **A button for "let them control playback"** in the room, plus revoking it, wired to `/api/rooms/{id}/moderate`.
- **Own subtitles and audio track per viewer, still in sync.**
- **A shared watch queue with voting** (add a torrent, share or file; vote; the host or the top vote plays next).
- **Timestamped reactions** that replay at that moment for anyone who watches the same file later in that room.
- **Screen-share mode:** share any window or screen into the room through LiveKit, with system audio where the OS allows.
- **Browser guest join:** someone without the app opens the `https://<relay>/r/...` invite and joins in Chrome or Firefox as a guest. They get video (mode C), chat, reactions and calls, with no downloads to disk.

Each gets Playwright e2e tests with fake media devices, and LiveKit in Docker where needed.

## Part D: speed backlog (Backlog 1) and CPU parity
- **The CPU gap:** PeerNexus used 23% CPU against qBittorrent's 11% at the same rate (JVM). Measure the **native engine** in the same benchmark first. Then profile and close the gap, aiming for ≤ qBittorrent's CPU at the same rate.
- **The rest of Backlog 1**, each measured before and after:
  - buffer pooling
  - the Noise/ChaCha20 allocation (< 2 bytes per payload byte over a whole transfer)
  - virtual threads vs NIO (keep one)
  - an LRU of open files
  - BEP 40
  - IPv6 happy eyeballs
  - whole-piece affinity
- **The link ceiling:** our link tops out at about 10 MB/s, so it can't show anything faster. Add a **local high-speed benchmark**: several seeders on loopback or a local Docker network at 100+ MB/s, PeerNexus (native) vs qBittorrent-nox as the downloader. That measures the client's own ceiling. Record the results in PERF_STATUS.md.

## Part E: sharing gaps (Backlog 4) and code health (Backlog 6)
- Close the open items in SHARE_STATUS.md, PLAYER_STATUS.md and WATCHPARTY_STATUS.md, starting with correctness and security.
- Fix every compiler, linter and type-check warning.
- Remove anything dead: run the reachability test, `mvn dependency:analyze`, and check for unused frontend exports.
- Make sure every status file matches the code.

## Part F: if time remains
- Run the full suite twice more on HEAD to catch flakes. Root-cause any, and never loosen thresholds to hide timing problems.
- Write `docs/ARCHITECTURE.md`: one page describing the engine, the relay, the web UI and Tauri, the watch-party media path, and the threading model. Include diagrams as Mermaid.

## Morning summary (`docs/MORNING.md`)
- Part-by-part status, with commits and CI state.
- **Before and after numbers:** app RAM idle, download and tray per OS; installer size per format; CPU at the same download rate vs qBittorrent; the local high-speed benchmark.
- The PRs and the order to merge them.
- The `[!]` items, each with its question.
- The next 3 things.
