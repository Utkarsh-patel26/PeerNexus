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
- [~] Part L: lightweight (native budgets, desktop-app measurement in CI)
- [x] Part R: dead code (reachability, dependency:analyze, frontend exports, report)
- [ ] Part I: installable app (Tauri bundles with sidecar, mpv, FFmpeg, deep links, single instance, tray)
- [ ] Part U: UI polish
- [ ] Backlog 1-6
- [ ] docs/MORNING.md
