# Bundle and idle cost

Measured by `npm run perf` on the built page (headless win32, software rendering, so the CPU figures are an upper bound for a machine with a GPU).

## Bundle

| Part | Size |
|---|---|
| JavaScript (gzip) | 52.2 KB |
| CSS (gzip) | 11.1 KB |
| Everything the first paint needs (JS + CSS, gzip) | 63.3 KB |
| All bundled fonts on disk (12 families, woff + woff2) | 777.0 KB |

Budget: JavaScript + CSS under 100 KB gzip. Fonts are loaded only for the theme in use (column "Fonts fetched").

Run-to-run noise on this machine is several percentage points; read the figures as orders of magnitude, not exact values.

## Idle CPU on the dashboard, one core = 100 %

| Theme | Effects 70, in use | ambient animations running | Settled (no input for 60 s) | Effects 0 | Fonts fetched | Animations running while hidden |
|---|---|---|---|---|---|---|
| crimson-ink | 0.2 % | 0 | 0.5 % | 0.3 % | 94.5 KB | 0 |
| neon-district | 2.1 % | 0 | 0.1 % | 0.6 % | 81.8 KB | 0 |
| sakura-dusk | 2.1 % | 0 | 0.2 % | 0.2 % | 85.1 KB | 0 |
| manga-panel | 0.2 % | 0 | 0.1 % | 0.3 % | 109.0 KB | 0 |
| blue-hour | 0.9 % | 0 | 0.1 % | 0.4 % | 99.8 KB | 0 |
| terminal | 0.8 % | 0 | 0.1 % | 0.3 % | 59.6 KB | 0 |

