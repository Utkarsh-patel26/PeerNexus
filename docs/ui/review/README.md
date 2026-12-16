# Design review 3: the approved design, with your fixes

You approved the design with six fixes and six additions. They are all done, in all six themes. Screenshots of the changed screens are in this folder (`<theme>-<screen>.webp`, 15 screens x 6 themes); `npm run screenshots` makes every screen (38 per theme) and CI uploads that set.

## The fixes

| # | You asked | Done |
|---|---|---|
| 1 | Idle CPU at effects 70 at most 3 % of a core in every theme; keep the rain, petals and clouds; pre-drawn, compositor-only; at most 30 fps; pause after 60 s without input and when hidden; a CI check | Rain, petals and clouds are drawn **once** into tiles (`src/lib/tiles.ts`) and moved with `transform` by one timer at **2 updates a second** (`src/lib/ambient.ts`), nothing else loops. The timer stops when the slider is 0, with reduced motion, when the window is hidden or unfocused, and after 60 s without input. `npm run perf` is a step in `ui.yml`: it fails above 3 % for any theme (in use or settled) or if an ambient animation runs while hidden. Latest run: Crimson 0.3 %, Neon 2.3 %, Sakura 2.3 %, Manga 0.2 %, Blue Hour 1.0 %, Terminal 0.8 % (`perf.md`). |
| 2 | Sakura bars: no round knobs | Removed. |
| 3 | Phone: status pills must not truncate; a phone layout for every screen | `Status` pills show an icon and a short word on a phone (Down, Done, Paused, Wait, Files) with the full word as the accessible name. Every screen has a phone screenshot case (`phone-*`), and `npm run verify` fails on a cut-off pill, on sideways scroll, and on a pill without an accessible name. Wide tables drop their least important columns on a phone (peers, shares, trackers). |
| 4 | Sidebar shows where you came from on the player and the torrent page | Yes (verified for Shares, Watch party and Network as the origin). |
| 5 | Crimson Ink: replace the circle-and-cross seal | An original hanko: a hand-cut red square with a brushed capital P. |
| 6 | Neon sign overlapping the buttons; Manga toast covering the hero | Hero copy and buttons now keep to the left and the art to the right (the neon signs hide below 1100 px). Toasts moved to the bottom right (above the tab bar on a phone). `npm run verify` checks, at 1440, 1100, 900, 720 and 390 px in every theme, that no button is drawn over hero art and no toast covers a hero. I proved both checks fail when the rules are removed. |

## The additions (all six themes)

- **Command palette**, Ctrl/Cmd+K: go to any screen, add a torrent, pause or resume all, open the link on the clipboard, switch theme, effects off. Arrow keys, Enter, Esc; focus is kept inside and returned.
- **Toasts and notifications** (done, info, error), dismissable, each theme in its own style; the terminal types them out.
- **Engine disconnected / reconnecting** banner with a countdown and "Try now", plus a status line in the sidebar; and a password prompt when the engine asks for one.
- **Drag-and-drop overlay** for .torrent files, magnets and links.
- **Incoming-link prompt**: what it is (magnet, share, .torrent address), its name, its size when the link says it, the fingerprint; then the file-choice sheet.
- **Torrent detail tabs** Overview, Files, Peers, Trackers, each a real view with its own address (`#/torrent/<id>/files`).

Clips (`motion-<theme>.mp4`) are re-recorded with the new effects.
