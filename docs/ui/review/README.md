# Design review 2: the new interface (checkpoint U2, second round)

You asked for an identity, not a recolour. This round rebuilds every theme as its own design (backdrop art, hero, card shape, type, charts, motion) and adds the screens you listed. **I have stopped again: nothing past this (connecting the daemon, the Tauri window, removing JavaFX) is started until you approve.**

## What changed, point by point

| Your decision | Done |
|---|---|
| Six themes, each unmistakable | Each has its own backdrop art, hero, card shape, display and body font, chart, piece map, progress bar and motion. A unit test (`tests/identity.test.ts`) fails if two themes share a style, art, chart, motion or display font, or differ in fewer than six structural properties. |
| Default theme Crimson Ink | Yes. |
| Nav = Dashboard, Shares, Watch party, Network, Settings; sidebar collapsible to icons | Yes. Torrent detail opens from a row (`#/torrent/<id>`); `/design` is not in the nav and only opens in a dev build (or with the `peernexus.dev` flag). |
| One-line torrent names with ellipsis and tooltip, wider name column, no wrapping anywhere | Yes. `npm run verify` checks it in a real browser on every screen in every theme, Terminal included (732 checks); I proved it can fail by removing the rule: 404 failures. |
| Blue Hour light and painterly | Yes: a painted sky with parallax clouds. Its contrast is tested like the others. |
| Real QR of the sample link | Yes (`qrcode-generator`). `tests/qr.test.ts` decodes it with an independent decoder, and `npm run verify` decodes the QR *as rendered on screen* in all six themes. It is always black on white so a camera reads it in any theme. |

## The six themes

| Theme | Type (all SIL OFL, bundled, nothing fetched) | Look | Motion signature |
|---|---|---|---|
| **Crimson Ink** | Playfair Display + Source Sans 3 | Ink splatters and dry-brush strokes bleeding off the edges, red ink seeping into every card edge, paper grain, a red seal. Brush-stroke progress bars, ink-drop piece map, brush-stroke chart. | Ink wipe between pages; glitch flicker on hover. |
| **Neon District** | Orbitron + Exo 2 | City-night gradient and skyline, light rain, neon signs (original tubes: hexagon, ring and cross, bars), scanlines, glowing bracketed cards. Glowing bars, glowing square piece map, neon chart. | Glow pulse on the corner brackets; stepped neon flicker on signs and title. |
| **Sakura Dusk** | Zen Maru Gothic + Nunito | Painterly dusk sky, big soft sun, blossom branch, drifting petals (canvas, 30 at most), bloom. Floating pill sidebar, round cards, pill bars with a petal knob, petal piece map, smooth chart. | Soft fade-and-rise; a petal burst when a download finishes. |
| **Manga Panel** | Bangers + Barlow | Light. Halftone screentone, hard ink borders and offset shadows, panel gutters, speed lines behind every header, a starburst with an SFX word, black caption bars, status words stamped on like sound effects. Hatched bars with speed lines on active ones, halftone piece map, stepped chart. | Panels slide in alternately from the left and right; speed lines run through active bars; a DONE! stamp on completion. |
| **Blue Hour** | Fraunces + Figtree | Light, as specified. A painted sky from blue to peach with a low sun, soft clouds drifting at three depths with scroll parallax (canvas), frosted white cards, large light serif headings. Thin gradient bars, pebble piece map, soft chart. | Gentle drift: cards float in, clouds drift, a ripple on completion. |
| **Terminal** | VT323 + JetBrains Mono | Minimal: black, phosphor green, an optional CRT glow and scanlines that follow the slider. `> Title_` headings, `[ Panel ]` brackets, `[chip]` status, segmented bars, block-character piece map, column chart. | Typewriter: titles and rows are typed in; a blinking cursor. |

Every theme: a background art layer (SVG, CSS or canvas), a hero header with big display type and texture, themed speed chart, piece map and progress bars. All animation honours the **effects slider** (top bar and Settings > Appearance; 0 turns every animation off and leaves still art) and the system **reduced-motion** setting.

## Motion clips

Short screen recordings of each theme (page-in, hover, page change, a download finishing), recorded with full effects:

| Theme | Clip |
|---|---|
| Crimson Ink | [motion-crimson-ink.mp4](motion-crimson-ink.mp4) |
| Neon District | [motion-neon-district.mp4](motion-neon-district.mp4) |
| Sakura Dusk | [motion-sakura-dusk.mp4](motion-sakura-dusk.mp4) |
| Manga Panel | [motion-manga-panel.mp4](motion-manga-panel.mp4) |
| Blue Hour | [motion-blue-hour.mp4](motion-blue-hour.mp4) |
| Terminal | [motion-terminal.mp4](motion-terminal.mp4) |

## Screens

Dashboard, Torrent detail, Shares, Watch party (room with video tiles, chat, sync status), Network (doctor), Settings, Add torrent with the file-choice sheet, Player, First-run setup (folder, relay, theme picker), empty states (no torrents, no shares), the Dashboard at phone width (390 x 844), and the dev-only Design guide. 13 screens x 6 themes = 78 pictures (WebP).

| Theme | Dashboard | Torrent | Shares | Party | Network | Settings | Add | Player | Setup | No torrents | No shares | Phone | Design |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Crimson Ink | [img](crimson-ink-dashboard.webp) | [img](crimson-ink-torrent.webp) | [img](crimson-ink-shares.webp) | [img](crimson-ink-party.webp) | [img](crimson-ink-network.webp) | [img](crimson-ink-settings.webp) | [img](crimson-ink-add.webp) | [img](crimson-ink-player.webp) | [img](crimson-ink-setup.webp) | [img](crimson-ink-empty-torrents.webp) | [img](crimson-ink-empty-shares.webp) | [img](crimson-ink-phone.webp) | [img](crimson-ink-design.webp) |
| Neon District | [img](neon-district-dashboard.webp) | [img](neon-district-torrent.webp) | [img](neon-district-shares.webp) | [img](neon-district-party.webp) | [img](neon-district-network.webp) | [img](neon-district-settings.webp) | [img](neon-district-add.webp) | [img](neon-district-player.webp) | [img](neon-district-setup.webp) | [img](neon-district-empty-torrents.webp) | [img](neon-district-empty-shares.webp) | [img](neon-district-phone.webp) | [img](neon-district-design.webp) |
| Sakura Dusk | [img](sakura-dusk-dashboard.webp) | [img](sakura-dusk-torrent.webp) | [img](sakura-dusk-shares.webp) | [img](sakura-dusk-party.webp) | [img](sakura-dusk-network.webp) | [img](sakura-dusk-settings.webp) | [img](sakura-dusk-add.webp) | [img](sakura-dusk-player.webp) | [img](sakura-dusk-setup.webp) | [img](sakura-dusk-empty-torrents.webp) | [img](sakura-dusk-empty-shares.webp) | [img](sakura-dusk-phone.webp) | [img](sakura-dusk-design.webp) |
| Manga Panel | [img](manga-panel-dashboard.webp) | [img](manga-panel-torrent.webp) | [img](manga-panel-shares.webp) | [img](manga-panel-party.webp) | [img](manga-panel-network.webp) | [img](manga-panel-settings.webp) | [img](manga-panel-add.webp) | [img](manga-panel-player.webp) | [img](manga-panel-setup.webp) | [img](manga-panel-empty-torrents.webp) | [img](manga-panel-empty-shares.webp) | [img](manga-panel-phone.webp) | [img](manga-panel-design.webp) |
| Blue Hour | [img](blue-hour-dashboard.webp) | [img](blue-hour-torrent.webp) | [img](blue-hour-shares.webp) | [img](blue-hour-party.webp) | [img](blue-hour-network.webp) | [img](blue-hour-settings.webp) | [img](blue-hour-add.webp) | [img](blue-hour-player.webp) | [img](blue-hour-setup.webp) | [img](blue-hour-empty-torrents.webp) | [img](blue-hour-empty-shares.webp) | [img](blue-hour-phone.webp) | [img](blue-hour-design.webp) |
| Terminal | [img](terminal-dashboard.webp) | [img](terminal-torrent.webp) | [img](terminal-shares.webp) | [img](terminal-party.webp) | [img](terminal-network.webp) | [img](terminal-settings.webp) | [img](terminal-add.webp) | [img](terminal-player.webp) | [img](terminal-setup.webp) | [img](terminal-empty-torrents.webp) | [img](terminal-empty-shares.webp) | [img](terminal-phone.webp) | [img](terminal-design.webp) |

### The six dashboards

| | | |
|---|---|---|
|[![Crimson Ink](crimson-ink-dashboard.webp)](crimson-ink-dashboard.webp)<br>**Crimson Ink**|[![Neon District](neon-district-dashboard.webp)](neon-district-dashboard.webp)<br>**Neon District**|[![Sakura Dusk](sakura-dusk-dashboard.webp)](sakura-dusk-dashboard.webp)<br>**Sakura Dusk**|
|[![Manga Panel](manga-panel-dashboard.webp)](manga-panel-dashboard.webp)<br>**Manga Panel**|[![Blue Hour](blue-hour-dashboard.webp)](blue-hour-dashboard.webp)<br>**Blue Hour**|[![Terminal](terminal-dashboard.webp)](terminal-dashboard.webp)<br>**Terminal**|

## Cost: bundle size and idle CPU with full effects

### Bundle

| Part | Size |
|---|---|
| JavaScript (gzip) | 52.2 KB |
| CSS (gzip) | 11.2 KB |
| Everything the first paint needs (JS + CSS, gzip) | 63.4 KB |
| All bundled fonts on disk (12 families, woff + woff2) | 777.0 KB |

Budget: JavaScript + CSS under 100 KB gzip. Fonts are loaded only for the theme in use (column "Fonts fetched").

Run-to-run noise on this machine is several percentage points; read the figures as orders of magnitude, not exact values.

### Idle CPU

| Theme | Effects 100, in use | canvas frames/s | Settled (no input for 60 s) | Effects 0 | Fonts fetched | Frames while hidden |
|---|---|---|---|---|---|---|
| crimson-ink | 0.7 % | 0 | 1.5 % | 0.2 % | 94.5 KB | 0 |
| neon-district | 29.1 % | 21 | 0.1 % | 0.2 % | 81.8 KB | 0 |
| sakura-dusk | 16.3 % | 14 | 0.4 % | 0.4 % | 85.1 KB | 0 |
| manga-panel | 6.9 % | 0 | 0.3 % | 0.2 % | 109.0 KB | 0 |
| blue-hour | 13.0 % | 10 | 0.2 % | 0.2 % | 99.8 KB | 0 |
| terminal | 5.3 % | 0 | 0.3 % | 0.6 % | 59.6 KB | 0 |

How to read this, plainly:

* **Bundle** is small: 63 KB of JavaScript and CSS (gzip), under the 100 KB budget. Fonts are bundled but each theme fetches only its own (60 to 109 KB).
* **Effects at 100 while you are using the window cost real CPU on the three themes with a continuously redrawn backdrop**: Neon District about a quarter of a core, Sakura Dusk and Blue Hour about 15 %. Crimson, Manga and Terminal are under 10 %. I started at 174 % (Neon) and brought it down by dropping `backdrop-filter` and blend modes, stepping flickers and speed lines instead of animating them smoothly, splitting the neon signs into their own layers, drawing the canvas at 0.4 scale, and running each effect at its own frame rate (rain 20, petals 14, clouds 10). Most of what remains is the cost of repainting a full-window backdrop every frame, not the particles.
* **Nothing runs when it should not.** With no input for 60 seconds the art settles to a still frame and any movement wakes it ("Settled" column: 0.1 to 0.4 %, the same as effects off). A hidden or unfocused window stops the loops (0 frames while hidden, checked). The slider at 0 and the system reduced-motion setting stop everything.
* The figures come from a headless Edge on this Windows machine, where several percent of run-to-run noise is normal. They are an order of magnitude, not a promise. If you want Neon cheaper, the slider default can be lower for the canvas themes, or I can drop its rain to a CSS texture.

## See it yourself

```
cd ui
npm ci
npm run dev          # http://localhost:5173 ; /#/design is the style guide in a dev build
npm test             # 40 tests: contrast, theme identity, fonts and licences, effects rules, the QR
npm run build
npm run verify        # 732 checks in a real browser: one-line names, no sideways scroll, fonts loaded, QR decodes
npm run screenshots  # these pictures (needs Chrome or Edge, and ffmpeg for WebP)
npm run clips        # the motion clips
npm run perf         # docs/ui/review/perf.md
```

## Not done on purpose, until you approve

* Connecting the screens to the daemon (REST and WebSocket) and real data. Every figure here is made up.
* `src-tauri/` holds the Tauri v2 shell, but it **has not been compiled**: Rust is not installed on this machine.
* Removing JavaFX (Part R).

## Rough edges I know about

* In Neon District the sign in the dashboard hero sits partly behind the two buttons at some widths.
* The toast in Manga Panel briefly covers the hero buttons when a download finishes.
* Phone layout is designed for the dashboard only; the other screens collapse to one column but have no phone-specific design yet.
* Torrent detail tabs (Files, Peers, Trackers) are not separate views yet; the page shows them together.

## What I need from you

1. Is each theme now distinct enough, or is one still too close to another?
2. Neon District is the most expensive; keep its rain, or switch to a cheaper texture?
3. Anything missing from the added screens before I wire them to the daemon (U3)?
