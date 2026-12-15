# Speed and weight: status

Written from the measurements, in the style of SHARE_STATUS.md. Legend: ✅ done and measured, ⚠️ partly, ❌ not done. Branch `feat/speed`.

## Summary table

| Item | Status | Evidence |
|---|---|---|
| S0 benchmark harness (`scripts/bench`, Docker, qBittorrent-nox) | ✅ | `docs/bench/runs/baseline`, 3 runs each |
| S0 `peernexus bench` with a timeline | ✅ | `TimelineTest`, `CliBenchTest`; used for the baseline |
| S0 JFR baseline and `docs/bench/baseline.md` | ✅ | `docs/bench/baseline.md` |
| S1 finding peers fast | ❌ | |
| S2 download pipeline | ❌ | the main bottleneck is in piece selection, see baseline.md |
| S3 network I/O | ❌ | |
| S4 disk | ❌ | |
| S5 uploading and choking | ❌ | |
| S6 transport mix | ❌ | |
| S7 defaults | ❌ | |
| S8 result | ❌ | |
| L lightweight (native image, budgets) | ❌ | |

## Baseline (3 runs of 120 s, same torrent and link; the link's ceiling is about 9 to 10 MB/s)

| Metric | PeerNexus | qBittorrent-nox |
|---|---|---|
| Time to first peer (s) | 29.0 | 3.1 |
| Peers at 30 s | 10 | 40 |
| Peers at 60 s | 17 | 62 |
| Rate at 60 s (MB/s) | 0.10 | 9.48 |
| Downloaded in 120 s (MB) | 8 | 1053 |
| CPU (%) / memory peak (MB) | 69 / 284 | 19 / 40 |

## Open items

- Tixati and Spider numbers: not measured; to be added if the owner provides them.
