# UI status

The new interface replaces the JavaFX one: Tauri v2 shell, Svelte 5 + TypeScript + Vite, the native daemon beside it.

## Part U: the interface

| Step | Status | Notes |
|---|---|---|
| U0 project: `ui/` (Vite, Svelte 5, TypeScript), `src-tauri/` (Tauri v2) | ⚠️ | `ui/` builds (76 KB of JavaScript), type-checks clean, 26 tests. `src-tauri/` is a scaffold that has never been compiled: no Rust on this machine |
| U1 design system: six themes, tokens, `/design` style guide | ✅ | `ui/src/lib/themes.ts`; contrast tested for every theme; three themes failed the first run and were fixed |
| U2 four static mockups and screenshots of every theme and screen | ✅ | `docs/ui/review/` (30 screenshots) and its `README.md`. **Waiting for your approval before anything else is built** |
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

See `docs/ui/review/README.md`: direction, default theme, layout, anything missing.
