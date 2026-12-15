# UI status

The new interface replaces the JavaFX one: Tauri v2 shell, Svelte 5 + TypeScript + Vite, the native daemon beside it.

## Part U: the interface

| Step | Status | Notes |
|---|---|---|
| U0 project: `ui/` (Vite, Svelte 5, TypeScript), `src-tauri/` (Tauri v2) | ⚠️ | `ui/` type-checks clean and builds (63 KB JS+CSS gzip). `src-tauri/` is a scaffold that has never been compiled: no Rust on this machine |
| U1 design system: six themes, tokens, `/design` style guide | ✅ | Six distinct designs (art, hero, shape, fonts, charts, motion). 40 tests: contrast, identity (no two themes alike), fonts and their open licences, the effects rules, the QR |
| U2 mockups and screenshots of every theme and screen | ✅ approved | Approved with six fixes and six additions; all done (docs/ui/review/README.md). 38 screens per theme; 15 per theme kept in `docs/ui/review/` |
| U2 checks in a real browser (`npm run verify`) | ✅ | 2409 checks: names on one line, no sideways scroll at phone width on every screen, theme fonts, QR decodes, pills not cut and named, no hero art under a button and no toast over a hero at five widths, sidebar keeps its origin, palette, drop overlay, offline banner, incoming prompt. Mutants (no-wrap rule; art not kept clear of buttons; toasts at the top) each fail it |
| U2 cost report (`npm run perf`, a CI step) | ✅ | Fails above 3 % of a core at effects 70 in any theme. Idle CPU in use: Crimson 0.3 %, Neon 2.3 %, Sakura 2.3 %, Manga 0.2 %, Blue Hour 1.0 %, Terminal 0.8 %; 0.1 to 0.4 % settled; no ambient animation while hidden. Bundle 78 KB JS+CSS gzip. Headless Edge, a point or two of noise (median of three windows) |
| U3 connect the screens to the daemon (REST, WebSocket) | ⏳ | client, store and every screen written against the real API (demo engine only for screenshots and tests); daemon serving the UI and the real-daemon run still to do |
| U4 add, share, watch party, settings working | ⏸ | |
| U5 window packaging on Windows, macOS, Linux | ⏸ | |

## Part R: removing JavaFX

| Step | Status | Notes |
|---|---|---|
| R1 delete the JavaFX application, its tests and dependencies | ⏸ | after the new interface runs |
| R2 `Main` without JavaFX; one entry point | ⏸ | `DaemonMain` already exists (Part L) |
| R3 update README, installers, CI | ⏸ | |

## Open decisions (U2)

See `docs/ui/review/README.md`: distinctness of the themes, Neon District's cost, anything missing before U3.
