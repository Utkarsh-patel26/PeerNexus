# Baseline: PeerNexus vs qBittorrent-nox (before any speed work)

Taken on 2026-12-15 at commit `5e9816b` plus the measuring code of this branch (no behaviour changed). Both clients ran in Docker one after the other,
cold each time (fresh state, fresh download folder, no DHT table), on the same torrent
(`ubuntu-24.04.5-live-server-amd64.iso`, 3.8 GB, an official Ubuntu torrent), 3 runs of 120 s each, with
`scripts/bench/bench.py`. Raw files: `docs/bench/runs/baseline/` (CSV per second, the timeline of events, JFR recordings).

Machine and network: Windows 11, 16 logical CPUs, 16 GB RAM, Docker Desktop VM with 16 CPUs and 10 GB; a home connection
behind NAT with no port forwarding for either client. A plain HTTPS download of the same ISO from `releases.ubuntu.com` with
one connection got 7.1 MB/s; qBittorrent reached 9 to 10 MB/s, so **about 9 to 10 MB/s is this link's ceiling**.

## Result

| Metric (median, range of 3 runs) | PeerNexus | qBittorrent-nox |
|---|---|---|
| Time to first peer (s) | 29.0 (24.0 to 40.0) | 3.1 (3.0 to 3.1) |
| Time to first piece (s) | 30.0 (24.8 to 41.1) | 7.2 (4.7 to 7.4) |
| Peers connected at 5 s | 0 | 7 (7 to 12) |
| Peers connected at 10 s | 0 | 27 (27 to 29) |
| Peers connected at 30 s | 10 (0 to 10) | 40 (40 to 43) |
| Peers connected at 60 s | 17 (16 to 19) | 62 (54 to 64) |
| Rate at 30 s (MB/s, 10 s average) | 0.14 | 8.41 |
| Rate at 60 s (MB/s) | 0.10 | 9.48 |
| Rate at 120 s (MB/s) | 0.05 | 8.80 |
| Downloaded in 120 s (MB) | 8 (7 to 11) | 1053 (876 to 1075) |
| CPU, mean of the container (%) | 69 (43 to 80) | 19 |
| Memory, peak (MB) | 284 | 40 |

PeerNexus downloaded about **1/130th** of what qBittorrent did. The ratio the brief mentions (about 20x) is smaller than
what this baseline shows; the difference is in the first 30 to 60 seconds, which here dominate a 120 s window.

How the figures are taken: peers and bytes come from `peernexus bench` inside the process (PeerNexus) and from qBittorrent's
Web API polled every 0.5 s; CPU and memory from `docker stats` for both. The CLI path of PeerNexus (`bench`, like `download`)
draws a full-screen text display; part of its CPU may come from that, so it is looked at below, but the profile shows the
CPU is spent elsewhere.

## Bottlenecks, with the evidence

Each was found in the JFR recordings (`peernexus-N.jfr`, 8300 CPU samples, 1100 lock waits) and the timelines
(`peernexus-N-timeline.csv`); run 2 is quoted, the other two agree.

### 1. Piece selection costs O(pieces) per block and is run under one lock (the main cause of the low rate and the CPU)

- **99% of all CPU samples** are under `RequestScheduler.nextRegularBlock` and `PieceManager.selectPiece`;
  **86%** are inside `PieceManager.restrictToWantedLevel`, a scan of a `BitSet` over all 15,566 pieces for every block that
  is requested. 67% of samples are that method's own frames, 18% `BitSet.nextSetBit`, 12% `BitSet.get`.
- **102 seconds of monitor waiting** in 120 s, all of it on the lock in `RequestScheduler.issueRequestToPeer` (1116 of 1125
  waits): the expensive scan runs while holding the lock that every peer thread and the scheduler thread need.
- 53% of the allocation (2 GB sampled in 120 s) is `long[]`: a `BitSet` copy per selection.
- CPU: 58 s of CPU in 120 s of wall clock for 8 MB of data (qBittorrent: 19% for 1050 MB).
- The request thread ("Request-Scheduler", a 250 ms tick) and the peer threads share this cost: 48% and 52% of samples.

### 2. Discovery is sequential and blocks every connection (time to first peer 24 to 40 s)

Timeline of run 2 (seconds from the start of the process):

| t (s) | what |
|---|---|
| 0.0 to 16.7 | `DhtNode.bootstrap()` blocks the start of the session: 3 router pings take under 1 s, then a lookup of our own id runs for about 16 s before `start()` goes on (it is called synchronously, before any tracker is asked) |
| 16.75 | first tracker asked (the IPv4 tracker, then the IPv6 one, one after the other: 0.9 s and 0.6 s) |
| 18.2 | DHT `get_peers` asked, **only after both trackers**; it answers with 268 peers at 23.5 s (5 s) |
| 23.5 | the **first connection attempt**: connecting waits for the whole discovery (trackers, then DHT) to end |

So the first connect is made at 17 to 28 s although peers were known from the first tracker answer at about 17 s, and from
the DHT in the first seconds if it had been queried at once. qBittorrent has its first peer at 3 s.
Later rounds repeat the sequence every 30 s, each one blocking until the DHT lookup (3 to 7 s) ends.

### 3. Connection attempts are wasteful: the same peers are tried again and again

Run 2: **1650 connect attempts for 362 distinct peers** (4.6 tries each), 166 connected, 186 failed; every failure takes
5.0 s (the connect timeout); the others are attempts turned away by a limit and put back into a queue that is retried every
second (`deferPeer` / `startDeferredPeers`). Max connections 150 global and 80 per torrent; a worker pool of 80 threads,
one thread per peer.

### 4. Connected peers deliver almost nothing

At 60 s PeerNexus holds 17 peers and the rate is 0.1 MB/s. The log shows peers that unchoke us and are left within
seconds: `Finished with peer ... (downloaded 0 blocks in 0ms)`. The request queue per peer averages 5.9 (max 16) with the
global cap at 200 and 15 per peer in the code. Only 25 to 40 pieces were completed in 120 s. This is mostly a consequence of
1 (requests are issued too slowly to keep any peer busy) and is re-measured after fixing 1.

### 5. Disk: not the bottleneck at this speed, but the shape is wrong

401 block writes in run 1: mean 4.1 ms, **max 558 ms**, 0.84 s waiting for the single file lock (`DiskManager.writeBlock` takes
a global write lock per 16 KiB block, on the receiving thread). Not significant at 0.06 MB/s; it will be once rates are 100x
higher, which is S4.

### Suspects from the brief, ruled in or out

| Suspect | Verdict |
|---|---|
| fixed shallow request pipeline | partly: 15 per peer and 200 total are low for a fast peer at 100 ms (S2), but not the first limit hit |
| requests issued from a tick instead of on arrival | in: 250 ms tick (S2) |
| trackers and DHT one after another | **in**, and worse: DHT bootstrap blocks even the first tracker (S1) |
| too few connection attempts in flight, long timeouts | timeouts 5 s (OK), but attempts serialize behind discovery and are retried blindly (S1) |
| thread-per-peer blocking model, lock contention | **in**: 102 s of lock waiting in `issueRequestToPeer` |
| per-block allocations, disk or hashing on network threads | in: `BitSet` copies; disk write under a global lock on the receive thread (S3, S4) |
| choking rules | not measured yet (S5) |
| uTP LEDBAT backing off | not measured yet (S6); most connections here are TCP |

## Order of work

1. S2 (first): piece selection that does not scan all pieces and does not hold the global lock while selecting; this is
   where 99% of the CPU goes, so every other number is hidden behind it.
2. S1: parallel discovery, DHT bootstrap off the start path, a connection manager that starts connecting at the first
   address, no blind retries.
3. S3 to S7 as measured after the first two.
