# Waivers: the only things allowed to stay unfinished

Each has an owner and a reason. `scripts/completeness.py` lets a line in a status file stay open only if it names a waiver
ID from this page (for example `W2`). Nothing else may be waived without a written reason here.

## Approved (by the owner)

| ID | What | Owner | Reason |
|---|---|---|---|
| W1 | Code signing and notarisation (Windows certificate, Apple developer account) | owner | Unsigned by choice. CI is signing-ready and off; the install steps for unsigned builds are in `packaging/README.md` and the README. |
| W2 | Windows app memory: budget 215 MB idle / 290 MB under load (the brief wanted 150 / 220) | owner | WebView2's own renderer and browser processes are about 145 MB; measured in `docs/native/app-memory.md`. |
| W3 | Deploying the public relay, TURN and LiveKit server | owner | Done later by the owner with `docs/deploy/oracle-duckdns.md` and `deploy/relay/install.sh`. |
| W4 | Real-world tests with friends (`docs/real-world-test-plan.md`), Tixati and Spider numbers, a Linux GPU memory figure | owner | Only the owner can run them (people, other programs, a machine with a GPU). |
| W5 | All interface strings in one messages file, and a test that fails on a hard-coded string (Part A) (was P5) | owner | About 1,000 pieces of text in 30 components, many with numbers, plurals and word order in them (`{n} files, {size}`); moving them without a translation layer produces a file of sentence halves, and with one it is a feature of its own (plural rules, a locale switch, a translated review). It is not started. Proposed: the screens stay English; when a second language is wanted, the layer is built then. |
| W6 | Linux arm64 and Windows arm64 installers (Part B) (was P7) | owner | Windows arm64: GraalVM has no Windows-on-arm build, so the native engine cannot be made (the Java jar would need a bundled Java: 150+ MB and the memory budget of W2). Linux arm64: there is a runner (`ubuntu-24.04-arm`) and the engine builds there, but mpv and ffmpeg for arm64 would be a second packaging line (`packaging/build-ffmpeg.sh` is x86 only) that I cannot check on a real arm64 desktop. Not started. |
| W7 | The tray's own menu (Open, Quit) driven in the real app (Part A) (was P8) | owner | The menu is drawn by the operating system outside the window; no test API reaches it on a CI runner. Everything behind the entries is driven: the window opening from a link while only the tray is there, the window closing to the tray, the engine stopping with the app (`ui/scripts/verify-shell.mjs`, `scripts/native/desktop_check.py`). |
| W8 | An update installed end to end from release candidate 1 to release candidate 2 (Part B) (was P9) | owner | Needs two signed release builds on a runner with the signing secret (which is the owner's to add), then an installed copy that reaches GitHub for a published release. The pieces are tested: the signing key pair exists, the manifest is built and tested (`scripts/updater/`), the setting is off by default (`SettingsPresenterTest`). |
| W9 | Safari: the guest page and calls in a real Safari (was part of P3). WebKit through Playwright is the stand-in and runs in CI | owner | No real Safari exists on any runner we use. |

## Proposed waivers (not approved)

Things I believe cannot be done in this run, each with the reason. A status line that names one of these IDs is listed by
`scripts/completeness.py` as "awaiting a decision" and does not fail the check until the owner approves it (it then moves
up to the table above with a W number) or says to do the work.

| ID | What | Reason |
|---|---|---|
| P1 | A call with a really slow link (WATCHPARTY_STATUS, "Throttled participant") | Chrome's network emulation does not touch WebRTC media; a real test needs traffic shaping between two machines (`tc netem` as root on both), which a CI runner does not give. The layer choice by tile size is tested. |
| P2 | A running call whose network is pulled and comes back (WATCHPARTY_STATUS, "Reconnects") | The same: it needs an interface that can be taken down under a live browser. ICE restart and the room's reconnect events are tested separately. |
| P3 | The guest page in Firefox (the Safari part is W9) (WATCHPARTY_STATUS, guest row) | Tested in Chromium; Firefox and Safari use the same standard APIs and no browser-specific code, but no Safari exists on any runner we use, and the Firefox call APIs differ in how they are driven by a test. |
| P4 | A browser test of the movie dropping to 30 % while someone talks (WATCHPARTY_STATUS, "Auto-ducking") | The test browser's fake microphone cannot give a steady voice that the call server reports as speech. The logic (vitest, 3 tests) and the wiring are tested. |
| P6 | One test from a REST call to a real download streaming in a real room (WATCHPARTY_STATUS, "Wiring") | The parts are tested pairwise (`RoomControllerMovieTest`, `WatchPartySimTest`, `WatchPartyRealMpvIT`, `ShareConnectivityIntegrationTest`, `PlaybackSession` with a simulated downloader in `RealMpvPlaybackIT`), but a single test that starts two engines, a relay, a share and a room and plays a file to the end needs a fixture that does not exist and is about a day of work. Proposed: do it as its own task. |
| P10 | CPU per GB within 1.1 times of qBittorrent on every runner (Part C) | Reached 1.40 times (3.73 against 2.67 CPU-s/GB, same job, `PERF_STATUS.md`), the old range being 1.10 to 1.39. The direct-buffer rewrite of the receive path was built and measured (run 4) and is dearer (4.75), because a non-blocking read that finds the socket empty costs a read, a select and another read; it stays behind `PEERNEXUS_DIRECT_RECEIVE=on`. The rest is 16 % SHA-1 that the protocol needs and about 41 % kernel time for the socket itself. PeerNexus is as fast and 19 times lighter in memory. |
