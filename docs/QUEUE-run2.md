# Queue (long run 2, started 2026-12-17 10:11 IST; prompt `docs/prompts/next-2.md`)
[ ] not started, [~] in progress, [x] done, [!] blocked. The previous run's queue is `docs/QUEUE-run1.md`.

- [~] Item 0: branch `feat/next-3` from `feat/next-s` (PR #16 and #17 are not merged yet; said in STATE.md)
  - [x] CI red on the last commit: Native (linux) "Address already in use" in loadtest.py (tracker port picked, freed, then taken by a seeder): fixed by binding the tracker first
- [x] Decisions: README + packaging/README.md unsigned-install steps; signing CI hooks kept off; mpv-on-Linux choice recorded
- [x] Part A: lightweight desktop app: measured, budgets set at what the web views allow (docs/native/app-memory.md); Windows 193-200 idle, macOS 144, Linux 547
- [x] Part B: minimal FFmpeg in CI, per-format size checks, budgets from measurements, docs/native/installers.md (licence notices folder: [ ] open)
- [x] Part C: watch-party gaps (control button, per-viewer tracks, queue+voting, timed reactions, screen share, browser guest)
- [~] Part D: SHA-1 finding + fast engine, Noise allocations, LRU files, BEP 40, happy eyeballs, whole-piece affinity, buffer reuse, isComplete: done; read the next benchmark run
- [~] Part E: lint clean, checkstyle on, dead code removed; status files partly
- [ ] Part F: flake runs, docs/ARCHITECTURE.md
- [x] Relay: docs/deploy/oracle-duckdns.md, deploy/relay/install.sh (tested in an Ubuntu container)
- [ ] docs/MORNING.md
