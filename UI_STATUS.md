# UI status

The new interface replaces the JavaFX one: Tauri v2 shell, Svelte 5 + TypeScript + Vite, the native daemon beside it.

## Part U: the interface

| Step | Status | Notes |
|---|---|---|
| U0 project: `ui/` (Vite, Svelte 5, TypeScript), `src-tauri/` (Tauri v2) | ⚠️ | `ui/` type-checks clean and builds (63 KB JS+CSS gzip). `src-tauri/` is a scaffold that has never been compiled: no Rust on this machine |
| U1 design system: six themes, tokens, `/design` style guide | ✅ | Six distinct designs (art, hero, shape, fonts, charts, motion). 40 tests: contrast, identity (no two themes alike), fonts and their open licences, the effects rules, the QR |
| U2 mockups and screenshots of every theme and screen | ✅ round 2 | 13 screens x 6 themes (WebP) and a motion clip per theme in `docs/ui/review/`. **Waiting for your approval before anything else is built** |
| U2 checks in a real browser (`npm run verify`) | ✅ | 732 checks: names on one line with ellipsis, no sideways scroll, theme fonts loaded, the on-screen QR decodes. A mutant (no-wrap rule removed) fails 404 of them |
| U2 cost report (`npm run perf`) | ⚠️ | Bundle 63 KB. Idle CPU with full effects: Neon 29 %, Sakura 16 %, Blue Hour 13 %, Manga 7 %, Terminal 5 %, Crimson 1 % of a core while in use; 0.1 to 0.4 % settled or with effects off; 0 frames while hidden. Headless Edge, several points of noise |
| U3 connect the screens to the daemon (REST, WebSocket) | ⏸ | not started: waits for U2 |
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
