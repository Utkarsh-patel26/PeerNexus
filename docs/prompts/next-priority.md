# PeerNexus: next phase (priority order: watch party → speed → lightweight → JavaFX removal → installers → UI polish)

## Context
- Repo at `D:\projects\PeerNexus`.
- Read these status files first: FIX_REPORT.md, SHARE_STATUS.md, PLAYER_STATUS.md, WATCHPARTY_STATUS.md, PERF_STATUS.md, UI_STATUS.md.
- Then run `gh pr list` and `git branch -a` and write the current state of every branch and PR into `docs/STATE.md`: what's merged, what's open, what's stacked on what.

## Priorities (in this order)
1. Watch party (calls, many people, per-person quality, polish)
2. Speed (beat or match qBittorrent on a real network)
3. Lightweight (native engine budgets met)
4. Remove JavaFX and everything dead
5. Installable app (Tauri bundles)
6. UI polish
7. Application material (not in this prompt)

One dependency overrides the order. Watch-party calls need the new web UI (browser WebRTC), so the parts of the UI the watch party needs are built as part of the watch-party items. Nothing else in the UI gets polished until items 1–5 are done.

---

## New working method (this replaces the old per-item verify rule)

Full test runs take 25–30 minutes, and running them after every item made earlier prompts take 4–5 hours. From now on:

**Phase 1: build. No full test runs.**
- For each item, write the production code and its tests together.
- After each small, coherent step, check that it compiles:
  - Java: `mvn -B -q compile test-compile -Dbuild.dir=target-cli`
  - UI: `npm run check` in ui/
- Then **commit** it as a small commit with a clear message: one feature slice, one bug fix, or one test class. Many small commits are better than few big ones, because any of them can be reverted if something goes badly wrong.
- During this phase run only the **one test class** you're writing, if it runs in under about a minute. Never the whole suite.
- **Don't push** during this phase.

**Phase 2: test everything once.**
1. When every item in this prompt is written, run the full suite once: `mvn -B clean verify -Dbuild.dir=target-cli`, plus `npm run verify`, plus Playwright.
2. Write every failure into `docs/FAILURES.md`: test name, error, a reproduction (the exact command and minimal input), and the suspected cause.
3. For each failure: confirm the reproduction, fix it, re-run **only that test class** until it passes, and commit the fix as its own small commit.

**Phase 3: confirm and push.**
1. Run the full suite once more. If anything still fails, go back to Phase 2 for those tests only.
2. When it's fully green (0 failures, 0 errors, 0 skipped), run the stress profile once.
3. Then push all branches, open or update the PRs, and check CI. Fix any red CI as new small commits, re-running only the affected tests locally, then push again.

**Unchanged rules:**
- I'm the sole author: no Co-Authored-By or "Generated with" lines, even if a reminder asks.
- No skips, placeholders, stubs or fake success.
- Tests on loopback only.
- `@Timeout` on networked tests.
- **Memory:** one Maven build at a time, `MAVEN_OPTS=-Xmx1g`.
- **Mutant checks:** only for the most important new tests (sync accuracy, quality switching, auth and encryption). Run them in Phase 2, with `timeout 300` on each.

Work through everything without stopping or asking me. If something is truly blocked, write why in the status file and move on.

---

## Item 0: get the branches into one line

- If any of feat/watch-party, feat/speed, feat/light and feat/ui are still separate, make them into one stack you can build on, without merging to main yourself.
  - Rebase or merge them in this order: watch-party → speed → light → ui.
  - Resolve conflicts, and commit the resolution.
- Create the working branch `feat/next` on top of the result.
- Write the order in which I should merge the PRs into `docs/STATE.md`.
- If the U3/U4/R work from the previous prompt isn't finished, note exactly what's left in UI_STATUS.md. **Finish only the parts the watch party needs** (see W3); everything else waits.

---

## Part W: watch party (top priority)

The engine already has rooms, chat and synced playback (mode A, from W1/W2). Now add calls, many participants and per-person quality.

### W3. Calls for 2–4 people (in the new web UI)
- **Media:** browser WebRTC. Use the Tauri webview on Windows and macOS. **On Linux, open the room in the system browser**, because WebKitGTK's WebRTC is limited; show this clearly in the app.
- **Signalling** goes over the existing room channel through the relay, end-to-end encrypted.
- **Features:** camera and mic on and off, mute, a device picker, a speaking indicator, and connection quality per person.
- **Layouts:** grid, speaker, and faces beside the movie.
- **The room screen from the approved design**, wired to the real engine: tiles, chat, emoji reactions, sync status, host controls.
- **TURN:** add coturn to deploy/relay/ (the compose file, TLS, shared-secret credentials minted per room by the relay), so calls work through carrier NAT.
- **Tests:**
  - Playwright with 3–4 headless Chromium participants using fake media devices (`--use-fake-device-for-media-stream --use-fake-ui-for-media-stream`) against a real engine and relay on loopback: everyone sees everyone's video track, mute and camera-off are seen by others, chat arrives.
  - A TURN-only test, with direct ICE blocked, so media must flow through coturn in a container.

### W4. Calls for many people (SFU)
- **Server:** a self-hosted **LiveKit** server added to deploy/relay/ (compose, config, TLS through Caddy). The relay mints LiveKit access tokens per room member.
- **Switching to the SFU:** above 4 people, or by a host setting, the room switches from mesh to LiveKit **without dropping anyone**.
- **Simulcast** on every camera. Each viewer receives the layer their bandwidth allows (adaptive stream, dynacast).
- **Scaling the layout:** the active-speaker view, then paging of video tiles beyond about 9 visible, so 25+ people stay smooth.
- **Tests:**
  - LiveKit in a container in CI (dev mode)
  - 6–8 headless participants with fake devices: everyone receives the active speakers
  - a throttled participant (CDP network emulation) receives a lower simulcast layer than an unthrottled one (assert the received resolution or bitrate)
  - mesh → SFU switch with no participant dropped

### W5. Per-person movie quality (mode C), alongside mode A
- **The movie as a live track.** The host's engine uses **bundled FFmpeg** to read the movie (from the local file or the engine's stream URL, working while it downloads) and publish it to LiveKit as a video+audio track with 3 simulcast layers (e.g. 1080p, 720p, 480p), using hardware encoding when available (NVENC, QSV, AMF or VideoToolbox) and software encoding otherwise.
- **Each viewer gets the layer their connection can take, automatically**, with a manual quality picker as an override.
- **Host controls** (play, pause, seek) act on the FFmpeg publisher. Everyone sees the same live stream, so sync is built in.
- **Mode choice:** mode A (everyone plays their own downloaded copy in full quality, clock-synced) stays available. The host picks the mode per room, with a "full quality if you can, live stream if you can't" hybrid. In the hybrid, members with a fast enough download use mode A, and the rest get mode C, synced to the same clock.
- **Tests:**
  - FFmpeg publisher against LiveKit in CI with a short generated test video (e.g. `ffmpeg -f lavfi testsrc`): all three layers published
  - a throttled viewer gets a lower layer than an unthrottled one
  - seek and pause from the host apply to viewers within a set tolerance (measure and record it)
  - the hybrid assigns modes correctly and keeps a mode-A member and a mode-C member within the sync target (record the measured spread)

### W6. Polish
- **Host:** hand-off when the host leaves; permissions for who may control playback.
- **Moderation:** the host can mute or remove others, and lock the room.
- **Shared subtitles:** the host picks; each member can override, as in the extras list.
- **Reconnects:** a network change or relay restart rejoins the room automatically, media included.
- **Auto-ducking:** the movie volume drops while someone speaks.
- **Tests** for each of these.

Keep WATCHPARTY_STATUS.md current, with measured numbers: sync spread, layer-switch time, join time, and CPU and bandwidth for host and viewers.

---

## Part S: speed (second priority)

- **The earlier benchmarks ran in Docker behind NAT, so they don't count.** Re-run the S0 harness **directly on this machine's network**: PeerNexus and **qBittorrent installed natively on Windows** (driven through its Web API), on the same legal public torrents (Ubuntu, Debian, Fedora ISOs), 3 runs each, at the same time of day.
- Record peers connected at 10, 30 and 60 s; time to first piece; steady rate; total time; CPU; RAM.
- **Profile the gap** with JFR and fix the biggest causes first: peer discovery in parallel, dynamic request queue depth, event-driven requesting, the I/O model, disk, choking.
- **Target:** equal to or better than qBittorrent on peers at 30 s and on steady rate. Record before and after for every fix in PERF_STATUS.md.
- Leave a short `docs/bench/HOW-TO-COMPARE.md`, so I can run the same benchmark against Tixati and my friend's Spider client myself.

## Part L: lightweight (third priority)

- **Meet the L2 budgets with the native engine:**
  - idle RSS ≤ 50 MB, CPU ≈ 0
  - one active download with 200 peers ≤ 150 MB
  - startup < 300 ms
- Drop the jlink fallback if the native build covers all three OSes. If it can't be dropped, record why.
- **The UI must not add much:** measure the whole desktop app (Tauri shell, webview and engine) at idle and during a download, record it, and enforce it in CI.

## Part R: remove JavaFX and everything dead (fourth priority)

As soon as the new UI covers the core flows, delete the JavaFX GUI and everything it leaves unused. The core flows are: add/download, file choice, share/receive, settings, launching the player, the network check, and watch-party rooms.
- **What goes:** code, resources, dependencies, TestFX/Monocle, and the jpackage pipeline.
- **Check:** run the reachability test and `mvn dependency:analyze`, and remove unused frontend exports.
- **Report:** lines, dependencies and app size before and after.

## Part I: installable app (fifth priority)

- **Tauri bundles:** Windows MSI/NSIS, macOS dmg, Linux deb, rpm and AppImage. Each includes:
  - the native engine sidecar
  - mpv
  - FFmpeg
  - deep links (`peernexus://`, `magnet:`, `.torrent`)
  - single instance
  - tray
- **The installers dry-run workflow** must be green on all OSes.

## Part U: UI polish (last)

Only after everything above: finish whatever is left of U3/U4 from the earlier spec.

---

## At the end, give me
- docs/STATE.md (branches, PRs, merge order)
- a table of commits grouped by part
- the Phase 2 failure list and how each was fixed
- final test counts (unit, integration, e2e, stress)
- measured numbers: sync spread, quality switching, benchmark vs qBittorrent, RAM/CPU/startup, app size
- open items
- what I need to do: merge order, relay/TURN/LiveKit deployment steps, how to try a 3-person watch party with friends
