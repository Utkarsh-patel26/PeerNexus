# Speed and weight: status

Written from the measurements, in the style of SHARE_STATUS.md. Legend: ✅ done and measured, ⚠️ partly, ❌ not done. Branch `feat/speed`.

## Summary table

| Item | Status | Evidence |
|---|---|---|
| S0 benchmark harness (`scripts/bench`, Docker, qBittorrent-nox) | ✅ | `docs/bench/runs/baseline`, 3 runs each |
| S0 `peernexus bench` with a timeline | ✅ | `TimelineTest`, `CliBenchTest`; used for the baseline |
| S0 JFR baseline and `docs/bench/baseline.md` | ✅ | `docs/bench/baseline.md` |
| S1 finding peers fast | ⚠️ | trackers and DHT at once, DHT join off the start path, connecting from the first answer (`PeerDiscoveryTest`, `ParallelDiscoverySessionTest`, `DhtPingBootstrapTest`); BEP 40 order, IPv6 happy eyeballs and failure backoff not done |
| S2a piece selection, request tracker | ✅ | `PieceManagerSelectionTest`, `RequestSchedulerSelectionCostTest`; delta below |
| S2b dynamic per-peer queue, event-driven requests, adaptive timeout | ✅ | `PeerWindowsTest`, `RequestSchedulerLatencyTest` (100 ms away, 10 MB/s: dynamic queue carries at least 90%, a fixed queue of 5 under 15%) |
| S3 network I/O | ⚠️ | hot paths (selection, tracker, scheduler scans, per-block logging) fixed with tests; profiled CPU is now spread thin. Thread-per-peer kept (measured: not the limit at 10 MB/s with 100+ peers); buffer pooling and the Noise/ChaCha20 allocation target (under 2 bytes per payload byte) not done |
| S4 disk | ✅ | `BlockWriter` write-behind with a 32 MiB bound, hashing on a pool, `BlockWriterTest`; a piece is complete only after its blocks were written and verified from disk. LRU of open files not done |
| S5 uploading and choking | ⚠️ | slots follow measured upload rate (`ChokerSlotsTest`); unchokes received are counted and shown in `peernexus bench` (about 1.4 per connected peer); the optimistic unchoke is unchanged |
| S6 transport mix | ✅ | TCP first, uTP after 250 ms (`TransportRaceTest`); LEDBAT itself not measured separately |
| S7 defaults | ✅ | 500 connections in all, 200 per torrent, 50 half-open, 2000 candidates, 200 workers |
| S8 result | ✅ | `docs/bench/results.md`: target met on peers at 30 s and volume; CPU and memory are Part L |
| L1 headless entry without JavaFX | ✅ | `DaemonMain`; `PlayerFactory` no longer names the JavaFX player (a `FallbackPlayer` the window application registers); `DaemonIsolationGuardTest` (RED with the old coupling) |
| L2 native image + tracing-agent configs | ✅ | builds in 55 s, 38 MB; configs in `META-INF/native-image/`; idle 23 MB, 14 ms to open port, 200 seeders 99.7 MB, real ISO download 69.7 MB at 9.9 MB/s |
| L3 CI native builds on Windows, macOS, Linux | ⚠️ | `native.yml` written and checked here on Linux (Docker) only; the macOS and Windows jobs have not run yet, and `baseline.json` is empty until a green CI run fills it |
| L4 budgets and 20% regression | ✅ | `native_check.py` fails over budget and over baseline +20% (shown failing on tightened limits) |
| L5 jlink fallback | ✅ | `jlink.sh`: 697 ms, 53.9 MB idle, 149.9 MB with 200 seeders: documented, not on budget |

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
| S1 + S2b, 1 run x 60 s | 6.0 | 25 | 9.46 | 474 in 60 s | 58 | 408 |

What S2a changed: choosing a piece costs a few word-wide bit operations instead of a scan of all 15,566 pieces (99% of CPU
samples in the baseline), pieces of a started download are left out of the choice instead of being picked and rejected, the
request tracker is indexed (it copied its whole list on every add), a request the tracker refused is no longer sent anyway
(a fast peer was sent the same block again and again once 25 were outstanding), and the tracker limits are raised so the
queue of each peer decides. The first peer is still at 29 s: that is S1.

What S1 and S2b changed: the DHT join (16 s of pings and a lookup of our own id) no longer blocks the start; every tracker
and the DHT are asked at once and each answer goes to a connection worker as it arrives; candidates that cannot be dialled
yet wait in a list of up to 2000 and are dialled every 200 ms as room frees (up to 50 connections in progress, was 30);
discovery repeats every 10 s while fewer than 30 peers are connected. Each peer's queue starts at the configured
"request queue size" and doubles every round trip while the peer keeps up, then follows rate times the round trip
without queueing (twice, plus 2), capped by the peer's own `reqq` (default 250, ceiling 500); a timeout halves it.
A request now times out after about four round trips (3 s at least) instead of a flat 15 s. A block refills only its own
peer's queue (it used to walk every peer on every block).
At 10 MB/s this link is now the limit, so what is left to gain is the first 6 s, CPU (58%, qBittorrent 19%) and memory.

## Final comparison (3 x 120 s, both clients)

See `docs/bench/results.md`: first peer 3.0 s (qBittorrent 1.6 s), peers at 30 s 43 (43), 1072 MB in 120 s (1124 MB), CPU 41% (19%),
memory peak 338 MB (41 MB).

Further steps after S2b, one run of 60 s unless noted: S4 to S7 together 47 peers at 30 s, 503 MB, CPU 70%; hot-path fixes
(3 runs): CPU 32%, 344 MB (slow DHT); streaming DHT lookup (3 runs): first peer 3.0 s, peers at 30 s 50, 529 MB, CPU 47%.

## Open items

- Tixati and Spider numbers: not measured; to be added if the owner provides them.
