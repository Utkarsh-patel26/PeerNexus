# Design review: the new interface (checkpoint U2)

This is where I stop and wait for your decision. Nothing after this (connecting the interface to the engine, the Tauri window, removing JavaFX) is started until you approve a direction.

## What you are looking at

* Four **static mockups** (Dashboard, Torrent detail, Share, Settings) and the **style guide** (`#/design`), in **six themes**: 30 screenshots below, 1440 x 900.
* The figures are made up (`ui/src/lib/mock.ts`); no engine is connected. Only legal public torrents are named.
* Everything is original: the palettes, shapes and names are mine, drawn from the mood of anime and manga (ink, neon, petals, panels, dusk, a terminal) and not from any show, character or logo.
* No fonts or images are downloaded; the type is what the system has.

## See it yourself

```
cd ui
npm ci
npm run dev          # http://localhost:5173, switch themes from the top bar or Settings > Appearance
npm test             # the contrast of every theme (26 tests)
npm run screenshots  # rebuilds these pictures (needs npm run build first, and Chrome or Edge installed)
```

## The six themes

| Theme | Mood | What is special |
|---|---|---|
| **Crimson Ink** | Black ink, one red seal, heavy brush strokes. | Serif display type, a brush-stroke underline under each page title, a red bar on every panel, a seal for the logo. The default. |
| **Neon District** | Rain on glass, signs in cyan and magenta. | Glow on panels, progress bars and the figures; a magenta and cyan wash behind the page. The loudest theme. |
| **Sakura Dusk** | Plum evening, petals, rounded corners. | Large radius, pill buttons and chips, soft shadows, faint petal circles in the background. The gentlest. |
| **Manga Panel** | Paper, black ink, halftone, a single red spot. | The one light theme: hard 2 px black borders, offset ink shadows, halftone dots, upper-case condensed headings, skewed title plate, hatched progress bars. |
| **Blue Hour** | The last blue light before the streetlamps. | A dusk gradient behind translucent panels; progress bars run from blue to lavender. The calmest. |
| **Terminal** | Phosphor green on black, monospace all the way. | Monospace everywhere, `> Title_` headings, `[ Panel ]` brackets, segmented progress bars, faint scanlines. |

All six pass the same checks (`ui/tests/themes.test.ts`): body and secondary text 4.5:1 or better on every surface, accent and status colours readable as text (4.5:1), button text on the accent 4.5:1, input borders 3:1, dividers 1.5:1. Three of the six first failed the divider rule and were corrected, not excused.

## The six dashboards

| | | |
|---|---|---|
|[![Crimson Ink](crimson-ink-dashboard.png)](crimson-ink-dashboard.png)<br>**Crimson Ink**|[![Neon District](neon-district-dashboard.png)](neon-district-dashboard.png)<br>**Neon District**|[![Sakura Dusk](sakura-dusk-dashboard.png)](sakura-dusk-dashboard.png)<br>**Sakura Dusk**|
|[![Manga Panel](manga-panel-dashboard.png)](manga-panel-dashboard.png)<br>**Manga Panel**|[![Blue Hour](blue-hour-dashboard.png)](blue-hour-dashboard.png)<br>**Blue Hour**|[![Terminal](terminal-dashboard.png)](terminal-dashboard.png)<br>**Terminal**|

## Every theme on every screen

| Theme | Dashboard | Torrent detail | Share | Settings | Design (/design) |
|---|---|---|---|---|---|
| Crimson Ink | [png](crimson-ink-dashboard.png) | [png](crimson-ink-torrent.png) | [png](crimson-ink-share.png) | [png](crimson-ink-settings.png) | [png](crimson-ink-design.png) |
| Neon District | [png](neon-district-dashboard.png) | [png](neon-district-torrent.png) | [png](neon-district-share.png) | [png](neon-district-settings.png) | [png](neon-district-design.png) |
| Sakura Dusk | [png](sakura-dusk-dashboard.png) | [png](sakura-dusk-torrent.png) | [png](sakura-dusk-share.png) | [png](sakura-dusk-settings.png) | [png](sakura-dusk-design.png) |
| Manga Panel | [png](manga-panel-dashboard.png) | [png](manga-panel-torrent.png) | [png](manga-panel-share.png) | [png](manga-panel-settings.png) | [png](manga-panel-design.png) |
| Blue Hour | [png](blue-hour-dashboard.png) | [png](blue-hour-torrent.png) | [png](blue-hour-share.png) | [png](blue-hour-settings.png) | [png](blue-hour-design.png) |
| Terminal | [png](terminal-dashboard.png) | [png](terminal-torrent.png) | [png](terminal-share.png) | [png](terminal-settings.png) | [png](terminal-design.png) |

## What I need from you

1. **Direction.** Keep all six, drop some, or change one? (My view: all six are distinct and pass; Manga Panel is the only light theme and the most different from the others.)
2. **Default theme** for a first run. I would use Crimson Ink.
3. **Layout.** Sidebar plus top bar as drawn, or something denser (a table-first view) or lighter (cards)?
4. **Anything missing** from the four screens that you expect to see in version one (for example a log view, a speed-limit schedule, a relay manager).

## Not done on purpose, until you approve

* Connecting the screens to the daemon (REST and WebSocket) and real data.
* The window: `src-tauri/` holds the Tauri v2 shell (it starts the native daemon as a sidecar) but **has not been built**: Rust is not installed on the machine I work on. Its first build will happen in CI.
* Removing JavaFX (Part R).

## Known rough edges

* The QR code on the Share screen is a placeholder pattern, not a real code.
* Screenshots are made with Edge or Chrome at 1440 x 900; a narrower window collapses the grids to one column but I have not designed that view yet.
* The theme chooser in the top bar and the cards in Settings > Appearance both work; the choice is remembered in the browser.
