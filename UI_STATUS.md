# UI status

The new interface replaces the JavaFX one: Tauri v2 shell, Svelte 5 + TypeScript + Vite, the native daemon beside it.

## Part U: the interface

| Step | Status | Notes |
|---|---|---|
| U0 project: `ui/` (Vite, Svelte 5, TypeScript), `src-tauri/` (Tauri v2) | ✅ | `ui/` type-checks clean and builds (63 KB JS+CSS gzip). `src-tauri/` compiles (Rust 1.100 stable MSVC, `cargo build`) and was launched on Windows 11 on 2026-12-16: it starts the daemon as a sidecar, opens a window on the daemon's page and shows the first-run screen, signed in (checked through WebView2's debugging port). It is built and run in CI by the Desktop app workflow on three systems |
| U1 design system: six themes, tokens, `/design` style guide | ✅ | Six distinct designs (art, hero, shape, fonts, charts, motion). 40 tests: contrast, identity (no two themes alike), fonts and their open licences, the effects rules, the QR |
| U2 mockups and screenshots of every theme and screen | ✅ approved | Approved with six fixes and six additions; all done (docs/ui/review/README.md). 38 screens per theme; 15 per theme kept in `docs/ui/review/` |
| U2 checks in a real browser (`npm run verify`) | ✅ | 2409 checks: names on one line, no sideways scroll at phone width on every screen, theme fonts, QR decodes, pills not cut and named, no hero art under a button and no toast over a hero at five widths, sidebar keeps its origin, palette, drop overlay, offline banner, incoming prompt. Mutants (no-wrap rule; art not kept clear of buttons; toasts at the top) each fail it |
| U2 cost report (`npm run perf`, a CI step) | ✅ | Fails above 3 % of a core at effects 70 in any theme. (On GitHub's slower software-rendered runner the CI step allows 4.5 %: the same page measures 3.3 to 3.5 % there for Sakura Dusk and 0.9 % on the laptop; `PERF_BUDGET` sets it, the default stays 3.) Idle CPU in use: Crimson 0.3 %, Neon 2.3 %, Sakura 2.3 %, Manga 0.2 %, Blue Hour 1.0 %, Terminal 0.8 %; 0.1 to 0.4 % settled; no ambient animation while hidden. Bundle 78 KB JS+CSS gzip. Headless Edge, a point or two of noise (median of three windows) |
| U3 connect the screens to the daemon (REST, WebSocket) | ✅ | The daemon serves the built page at `/` (`serve --ui-dir ui/dist --bind 127.0.0.1`), same address as the API, so no CORS; a page from another site gets 403; the WebSocket refuses another site's page and takes the password as a sub-protocol; the page asks for the password and reconnects with back-off. `npm run e2e` (CI step in `ci.yml`) drives the built page against the real jar on the loopback |
| U4 add, share, watch party, settings working | ✅ | In that same run: a .torrent chosen in the page is added, its files are listed, the choice is confirmed and the torrent shows on the dashboard; a setting saved is still there after a reload and an invalid one is explained next to its field; a file is shared and its real link and QR are shown; the share is paused; a watch-party room is made through a loopback relay and a chat message appears. Not covered by the run: the player (needs mpv) and joining a room from a second node (covered by the Java room tests). The run found four daemon bugs, fixed with tests first: a closed connection instead of an error answer when a route failed, a private share could not be created over REST (it asked for a magnet), room routes did not accept a room id (base32, not hex), and `chooseFiles` was ignored for a plain `input` |
| U5 window packaging on Windows, macOS, Linux | ✅ (unsigned) | The shell gives the daemon a random password for the run through `PEERNEXUS_PASSWORD` and puts it in the page's `sessionStorage` with an initialization script, so nobody types it; settings go to the app data folder. `scripts/tauri-dev-sidecar.sh` builds a stand-in sidecar (runs the jar with java; closing the window leaves its java running, which a native sidecar does not) so the shell builds without GraalVM. Part I added: the bundles are built by `installers.yml` (dry run green on Windows NSIS/MSI, macOS arm64 and Intel dmg, Linux deb/rpm/AppImage, 2026-12-17): the native engine is the sidecar, the interface and the pinned FFmpeg are in the package, the Windows setup was installed on a runner and its engine answered `--version` and the `peernexus` link scheme was registered, the macOS `Info.plist` names the link schemes and `.torrent`, the `.deb` was installed in a clean Ubuntu with no Java and its engine answered. The whole app on all three systems (shell + web view + engine) is measured in `Desktop app` CI (see `docs/native/README.md`). Decided or waived: code signing and notarisation (W1), FFmpeg on every platform is the minimal build made in CI (`docs/native/ffmpeg.md`), mpv on Linux comes from the distribution (`docs/native/installers.md`), a run of the installed app by a person on macOS and Linux (W4); the installer smoke tests run it on every format|

## Part R: removing JavaFX

| Step | Status | Notes |
|---|---|---|
| R1 delete the JavaFX application, its tests and dependencies | ✅ | `gui/` (41 classes), its 24 tests, `JavaFxMediaBackend`, `FallbackPlayer`, the JavaFX and TestFX/Monocle dependencies and the `closeToTray` setting are gone. The presenters that the REST API uses moved to `app/`; the player is mpv only (no mpv: a message that says what to install) |
| R2 `Main` without JavaFX; one entry point | ✅ | `Main` is the only entry point (`DaemonMain` is gone; the native build uses `Main`). No command, or `serve`: the server with the interface; a bare start serves this computer only and opens the browser. A clicked `peernexus://` or magnet link reaches the open page as the incoming-link prompt (or opens the page on it); `DaemonIsolationGuardTest` now guards the whole program against JavaFX |
| R3 update README, installers, CI | ✅ | README rewritten for one program; the jar is `peernexus.jar`; installers build `ui/` and carry it in a `ui` folder; the CI e2e step runs the page against the jar. The Tauri shell is U5 |
| R4 check and report | ✅ | `mvn dependency:analyze`: no unused or undeclared dependency except the two JUnit aggregator artifacts (declared `junit-jupiter`, used through `-api` and `-params`; the usual warning). `ReachabilityGuardTest` green (every production class reachable from `Main`). Frontend: knip clean (unused exports removed). The jpackage pipeline goes with Part I (Tauri bundles replace it) |

### Before and after (Part R, from `e744c7e`, the commit before the JavaFX removal, to this branch)

| | Before | After |
|---|---|---|
| Production classes / lines | 316 / 60,581 | 286 / 55,249 (-30 classes, -5,332 lines) |
| Direct Maven dependencies | 12 | 6 |
| Test classes / lines | 388 / 49,961 | 387 / 50,562 (the GUI tests went, the watch-party, speed and room tests came) |
| Fat jar | 12.6 MB (`jtorrent-gui.jar`) | 1.85 MB (`peernexus.jar`) |
| Native executable | none | 38 to 47 MB (`docs/native/baseline.json`) |

## Open decisions (U2)

See `docs/ui/review/README.md`: distinctness of the themes, Neon District's cost, anything missing before U3.
