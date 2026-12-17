# Queue (long run 2, started 2026-12-17 10:11 IST; prompt `docs/prompts/next-2.md`)
[ ] not started, [~] in progress, [x] done, [!] blocked. The previous run's queue is `docs/QUEUE-run1.md`.

- [~] Item 0: branch `feat/next-3` from `feat/next-s` (PR #16 and #17 are not merged yet; said in STATE.md)
  - [x] CI red on the last commit: Native (linux) "Address already in use" in loadtest.py (tracker port picked, freed, then taken by a seeder): fixed by binding the tracker first
- [ ] Decisions: README + packaging/README.md unsigned-install steps; signing CI hooks kept off; mpv-on-Linux choice recorded
- [ ] Part A: lightweight desktop app (profile, cut, CI budgets: win/mac idle <=150, load <=220, tray <=80)
- [ ] Part B: smaller installers via minimal FFmpeg built from source in CI (LGPL), per-format size checks
- [ ] Part C: watch-party gaps (control button, per-viewer tracks, queue+voting, timed reactions, screen share, browser guest)
- [ ] Part D: CPU parity (native), rest of Backlog 1, local high-speed benchmark
- [ ] Part E: status-file gaps, warnings, dead code
- [ ] Part F: flake runs, docs/ARCHITECTURE.md
- [ ] Relay: docs/deploy/oracle-duckdns.md, deploy/relay/install.sh (tested in an Ubuntu container)
- [ ] docs/MORNING.md
