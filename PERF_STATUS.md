# Speed and weight: status

Written from the measurements, in the style of SHARE_STATUS.md. Legend: ✅ done and measured, ⚠️ partly, ❌ not done. Branch `feat/speed`.

## Summary table

| Item | Status | Evidence |
|---|---|---|
| S0 benchmark harness (`scripts/bench`, Docker, qBittorrent-nox) | ✅ | `docs/bench/runs/baseline`, 3 runs each |
| S0 `peernexus bench` with a timeline | ✅ | `TimelineTest`, `CliBenchTest`; used for the baseline |
| S0 JFR baseline and `docs/bench/baseline.md` | ✅ | `docs/bench/baseline.md` |
| S1 finding peers fast | ❌ | |
| S2a piece selection, request tracker | ✅ | `PieceManagerSelectionTest`, `RequestSchedulerSelectionCostTest`; delta below |
| S2b dynamic per-peer queue, event-driven requests, adaptive timeout | ❌ | |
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

## Deltas (each row is the same torrent and link; "1 run" rows are one 60 s run, not the median of 3)

| Step | First peer (s) | Peers at 60 s | Rate at 60 s (MB/s) | Downloaded (MB) | CPU % | Memory peak (MB) |
|---|---|---|---|---|---|---|
| Baseline (median of 3 x 120 s) | 29.0 | 17 | 0.10 | 8 in 120 s | 69 | 284 |
| S2a, 1 run x 60 s | 29.0 | 21 | 6.66 | 164 in 60 s | 33 | 333 |

What S2a changed: choosing a piece costs a few word-wide bit operations instead of a scan of all 15,566 pieces (99% of CPU
samples in the baseline), pieces of a started download are left out of the choice instead of being picked and rejected, the
request tracker is indexed (it copied its whole list on every add), a request the tracker refused is no longer sent anyway
(a fast peer was sent the same block again and again once 25 were outstanding), and the tracker limits are raised so the
queue of each peer decides. The first peer is still at 29 s: that is S1.

## Open items

- Tixati and Spider numbers: not measured; to be added if the owner provides them.
