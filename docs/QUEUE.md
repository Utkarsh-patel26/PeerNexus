# Queue (overnight run, 2026-12-16 from 14:46 IST until about 09:00 IST)
[ ] not started, [~] in progress, [x] done, [!] blocked

- [x] Item 0: branches in one line (done: nothing to merge, see STATE.md)
  - [x] STATE.md, QUEUE.md, NIGHT_LOG.md, prompts committed
  - [x] password check at construction/start, not only in main
  - [x] `peernexus password reset`
- [x] Part W: watch party
  - [x] W3 calls 2-4 (WebRTC in the web UI, signalling over the room channel, coturn)
  - [x] W4 calls many (LiveKit SFU, simulcast, paging)
  - [x] W5 per-person movie quality (browser captureStream to LiveKit with simulcast; FFmpeg only for files the browser cannot play; hybrid mode; design differs from the brief, see WATCHPARTY_STATUS)
  - [x] W6 polish (moderation, subtitles, ducking, reconnect restart; hand-off was already there; per-person playback permission NOT done, see WATCHPARTY_STATUS)
  - [x] cycle: full suite (2338 tests green on the second run), FAILURES.md, fixes, pushed as feat/next-w, PR #16
- [x] Part S: speed (native qBittorrent comparison, profile, fixes, HOW-TO-COMPARE)
- [x] Part L: lightweight (native budgets, desktop-app measurement in CI on all three systems, Windows baseline recorded)
- [x] Part R: dead code (reachability, dependency:analyze, frontend exports, report)
- [x] Part I: installable app (Tauri bundles with sidecar, mpv, FFmpeg, deep links, single instance, tray); dry run green on 4 runners + deb container check
  - [!] signing/notarisation: needs the owner's Windows code-signing certificate and an Apple developer account (question: do you want to buy them, and which)
  - [!] FFmpeg for macOS Apple silicon has no pinned download source; mpv for Linux packages is the system's
- [~] Part U: UI polish (perf budget on the CI runner set to 4.5 %, e2e and layout checks green locally: 2409 layout checks, e2e all passed)
- [~] Backlog 1-6: (1) failed-peer backoff measured and dropped; (3) per-person playback permission done; (5) test speed: ShareConnectivity 316 s -> 70 s, 2-JVM option documented
- [ ] docs/MORNING.md
