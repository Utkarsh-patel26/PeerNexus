# Queue (long run 3, prompt `docs/prompts/to-100.md`, branch `feat/final`)
[ ] not started, [~] in progress, [x] done, [!] blocked. Earlier queues: `QUEUE-run1.md`, `QUEUE-run2.md`.

- [~] Part 0a `docs/WAIVERS.md` (written: W1-W4)
- [~] Part 0b `scripts/completeness.py` (written). **First run: 73 open items** (FIX_REPORT 20, SHARE_STATUS 18, PLAYER_STATUS 8, WATCHPARTY_STATUS 14, PERF_STATUS 5, UI_STATUS 2, docs/native 1, plus the legend lines). Each one is closed by doing the work, by rewriting a stale line to what is true, or by naming a waiver. `python scripts/completeness.py` prints the list.
  - [x] CI job for it (`completeness.yml`)
- [x] Part 0c coverage tests: REST endpoints used by the UI or allow-listed; Config keys editable in Settings or allow-listed; no mock data in UI screens
- [~] Open items of the status files: 73 -> 8 so far (`python scripts/completeness.py`). Left, all need a test: WATCHPARTY_STATUS 24 (REST-to-streaming wiring test), 77 (4 people over TURN: CI on Linux), 79 (Linux web view message test), 96 (slow link), 130 (ducking with a real tone as the fake microphone), 131 (reconnect of a running call), 142 (two audio tracks in a real mpv), 146 (Firefox and WebKit for the guest page)
- [x] Part A (axe 0 violations, keyboard only, states (5 states x 10 screens), responsive (360/768/1280 x 6 themes x 15 screens), visual regression (198 baselines from CI), install help; shell e2e in the real app on Windows is in `desktop.yml` and awaits its first green; proposed waivers P5 (messages file), P8 (tray menu clicks))
- [~] Part B (release workflow + draft, CHANGELOG, VERSION, smoke tests per format all green in dry run 50057101048 (found: rpm hard dependency on mpv/ffmpeg, fixed), portable zip/tar.gz, updater (key, setting, manifest, signed packages when the secret exists); left: dispatch release.yml on the final commit for the draft proof; proposed P7 arm64, P9 update end to end)
- [x] Part C (3 benchmark runs: CPU ratio 1.10 / 1.39 / 1.34, proposed P10; PunchServiceTest diagnosable, not reproduced; tray memory after a download: IdleHeap)
- [ ] Part D: share/player/watch-party open items, automated player tests with mpv in CI, budgets enforced in CI, docs link check and README examples run in CI
- [ ] Part E: completeness passes, full suite 3 times, CI green, PR `feat/final` -> `main`
- [ ] docs/MORNING.md
- [ ] e2e.mjs: a player screen step (PLAYER_STATUS says so)
