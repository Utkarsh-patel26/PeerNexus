# Queue (long run 3, prompt `docs/prompts/to-100.md`, branch `feat/final`)
[ ] not started, [~] in progress, [x] done, [!] blocked. Earlier queues: `QUEUE-run1.md`, `QUEUE-run2.md`.

- [~] Part 0a `docs/WAIVERS.md` (written: W1-W4)
- [~] Part 0b `scripts/completeness.py` (written). **First run: 73 open items** (FIX_REPORT 20, SHARE_STATUS 18, PLAYER_STATUS 8, WATCHPARTY_STATUS 14, PERF_STATUS 5, UI_STATUS 2, docs/native 1, plus the legend lines). Each one is closed by doing the work, by rewriting a stale line to what is true, or by naming a waiver. `python scripts/completeness.py` prints the list.
  - [x] CI job for it (`completeness.yml`)
- [x] Part 0c coverage tests: REST endpoints used by the UI or allow-listed; Config keys editable in Settings or allow-listed; no mock data in UI screens
- [~] Open items of the status files: 73 -> 8 so far (`python scripts/completeness.py`). Left, all need a test: WATCHPARTY_STATUS 24 (REST-to-streaming wiring test), 77 (4 people over TURN: CI on Linux), 79 (Linux web view message test), 96 (slow link), 130 (ducking with a real tone as the fake microphone), 131 (reconnect of a running call), 142 (two audio tracks in a real mpv), 146 (Firefox and WebKit for the guest page)
- [~] Part A (done: axe-core 0 violations on every screen x theme, keyboard-only check, in `ui.yml`; left: states with tests, messages file, install help link, overlap check, Tauri e2e, visual regression): UI states (loading, empty, error, disconnected) with Playwright; phone layouts; axe 0 violations; keyboard-only e2e; messages file + hard-coded string test; first-run install help link; overlap check; Tauri shell e2e on Windows; visual regression
- [~] Part B (done: release workflow with draft, CHANGELOG, VERSION 1.0.0 + test, smoke tests per format in `installers.yml` (Windows NSIS upgrade + uninstall and MSI, Linux deb/rpm/AppImage, macOS app); left: draft proof run, updater, portable zips, arm64): release workflow (draft release), CHANGELOG + version 1.0.0 single source, installer smoke tests per format, upgrade test, Tauri updater (key, toggle, local test), portable builds, arm64 Linux/Windows
- [~] Part C (PunchServiceTest: not reproduced in 300 runs under 8 CPU burners; test now bounded with diagnostics; left: CPU gap): CPU gap to 1.1x, 3 benchmark runs, PunchServiceTest root cause
- [ ] Part D: share/player/watch-party open items, automated player tests with mpv in CI, budgets enforced in CI, docs link check and README examples run in CI
- [ ] Part E: completeness passes, full suite 3 times, CI green, PR `feat/final` -> `main`
- [ ] docs/MORNING.md
- [ ] e2e.mjs: a player screen step (PLAYER_STATUS says so)
