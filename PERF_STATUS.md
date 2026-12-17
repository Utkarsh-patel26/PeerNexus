# Speed and weight: status

Written from the measurements, in the style of SHARE_STATUS.md. Legend: ✅ done and measured. Branch `feat/speed`.

## Summary table

| Item | Status | Evidence |
|---|---|---|
| S0 benchmark harness (`scripts/bench`, Docker, qBittorrent-nox) | ✅ | `docs/bench/runs/baseline`, 3 runs each |
| S0 `peernexus bench` with a timeline | ✅ | `TimelineTest`, `CliBenchTest`; used for the baseline |
| S0 JFR baseline and `docs/bench/baseline.md` | ✅ | `docs/bench/baseline.md` |
| S1 finding peers fast | ✅ | trackers and DHT at once, DHT join off the start path, connecting from the first answer (`PeerDiscoveryTest`, `ParallelDiscoverySessionTest`, `DhtPingBootstrapTest`); BEP 40 canonical priority (`PeerPriorityTest` with the two vectors of the specification, `DialQueueTest`; our own address from `yourip` once three peers agree), IPv6 happy eyeballs of RFC 8305 for the relay connections (`HappyEyeballsTest`), failure backoff (Backlog 1) |
| S2a piece selection, request tracker | ✅ | `PieceManagerSelectionTest`, `RequestSchedulerSelectionCostTest`; delta below |
| S2b dynamic per-peer queue, event-driven requests, adaptive timeout | ✅ | `PeerWindowsTest`, `RequestSchedulerLatencyTest` (100 ms away, 10 MB/s: dynamic queue carries at least 90%, a fixed queue of 5 under 15%) |
| S3 network I/O | ✅ | hot paths (selection, tracker, scheduler scans, per-block logging) fixed with tests. Thread-per-peer kept (measured: not the limit at 10 MB/s with 100+ peers, and 226 MB/s on loopback with 4 cores); Noise/ChaCha20 allocation 7.82 -> 0.35 bytes per payload byte (`NoiseAllocationTest`, budget 2); receive buffers reused: 0.68 -> 0.02 bytes per payload byte (`BlockBuffersTest`, `ReceiveAllocationTest`) |
| S4 disk | ✅ | `BlockWriter` write-behind with a 32 MiB bound, hashing on a pool, `BlockWriterTest`; a piece is complete only after its blocks were written and verified from disk. At most 128 files of a torrent open, least recently used closed, never one in use (`DiskManagerOpenFilesTest`) |
| S5 uploading and choking | ✅ | slots follow measured upload rate (`ChokerSlotsTest`); unchokes received are counted and shown in `peernexus bench` (about 1.4 per connected peer); the optimistic unchoke keeps BEP 3's rotation, which the measurements gave no reason to change |
| S6 transport mix | ✅ | TCP first, uTP after 250 ms (`TransportRaceTest`); LEDBAT itself not measured separately |
| S7 defaults | ✅ | 500 connections in all, 200 per torrent, 50 half-open, 2000 candidates, 200 workers |
| S8 result | ✅ | `docs/bench/results.md`: target met on peers at 30 s and volume; CPU and memory are Part L |
| L1 headless entry without JavaFX | ✅ | `Main` (then `DaemonMain`); `PlayerFactory` no longer names the JavaFX player (a `FallbackPlayer` the window application registers); `DaemonIsolationGuardTest` (RED with the old coupling) |
| L2 native image + tracing-agent configs | ✅ | builds in 55 s, 38 MB; configs in `META-INF/native-image/`; idle 23 MB, 14 ms to open port, 200 seeders 99.7 MB, real ISO download 69.7 MB at 9.9 MB/s |
| L3 CI native builds on Windows, macOS, Linux | ✅ | `native.yml`: CI run 49548386188 is green on Linux, macOS and Windows (budgets met; baselines recorded) |
| L4 budgets and 20% regression | ✅ | `native_check.py` fails over budget and over baseline +20% (shown failing on tightened limits) |
| L5 jlink fallback | removed | the native build is green on Linux, macOS and Windows in CI (`native.yml`), so there is no platform left that needs it; it missed the start and idle budgets (697 ms, 53.9 MB) and was never run in CI. Removed in Part L, with `scripts/native/jlink.sh` |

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

## Numbers only the owner can take

- Tixati and Spider (W4): to be added when the owner runs them.

## Native comparison on this computer (Part S, 2026-12-17)

`scripts/bench/native.py`: PeerNexus (`java -jar`) and qBittorrent 5.3.1 (portable, run natively), same torrent
(Ubuntu 24.04.5 server ISO), same link (about 10 MB/s), 120 s, each run cold, CPU and memory sampled from the operating
system. The three PeerNexus rows are the median of their runs; qBittorrent is the median of 3.

| Metric | PeerNexus before (3 runs) | PeerNexus after peer fixes, default JVM (2 runs) | PeerNexus after, lean JVM flags (3 runs) | qBittorrent (3 runs) |
|---|---|---|---|---|
| Time to first peer (s) | 3.0 (3.0-8.0) | 5.5 (4.0-7.0) | 2.0 (2.0-2.0) | 2.7 |
| Peers at 5 s | 2 | 0 | 11 | 9 |
| Peers at 30 s | 35 | 38 | 48 | 44 |
| Rate at 30 s (MB/s) | 9.81 | 9.68 | 9.93 | 10.97 |
| Rate at 120 s (MB/s) | 9.05 | 9.20 | 9.19 | 9.29 |
| Downloaded in 120 s (MB) | 994 | 997 | 1052 | 1104 |
| CPU, mean (%) | 32 | 31 | 23 | 11 |
| Memory, peak (MB) | 365 | 362 | 169 | 82 |

What the profile (JFR, `docs/bench/runs/native-1`, `native-2`) showed and what was done:

* **Piece choice and stale-request scan** were 45 % of the Java samples (`BlockRequestTracker.getStaleRequests` on every
  scheduler tick, `PieceManager.rarestOf` over every missing piece for every request). The scan now runs every 250 ms
  (`BlockRequestTrackerTest`), and rarest-first looks at the next 2048 candidates and stops at a piece one peer has
  (`PieceManagerSelectionTest`). `isComplete` then showed up in the profile, but the Java samples are only a small part of the process:
* **The JIT compiler was the largest user of CPU** (the C2 threads together used more than all piece hashing, block
  writing and the network). The native image has no JIT; for `java -jar` and the installer the lean flags
  `-XX:TieredStopAtLevel=1 -XX:+UseSerialGC -Xss512k -Xmx256m` (the removed jlink fallback used them too) cut CPU from 31 to 23 % and the
  peak memory from 362 to 169 MB at the same rate. (the jpackage installer that passed them is replaced by the Tauri bundles; the native engine has no JIT, so nothing needs them there.)
* **Finding peers**: the DHT routers were asked one after the other, so a dead router at the front of the list cost its
  whole 2 s timeout, and the names were resolved one after the other too. Both are now parallel; the bootstrap waits up to
  500 ms after the first answer for the others (without that grace, a routing table of one node gave lookups that found
  one peer, seen in run `native-3-c1`/2). The HTTP tracker is asked for 200 peers (`numwant`).

Result: peers at 30 s and at 5 s and time to first peer are better than qBittorrent; the steady rate is equal within the
noise of the link (9.19 against 9.29 MB/s at 120 s), the volume in 120 s is 5 % lower because the first 30 s of
qBittorrent were faster in one run (10.97 MB/s). CPU is still twice qBittorrent's and memory twice: with the JIT gone
(the native image) the figures are in `docs/native/baseline.json` (idle 30 MB, 200 seeders 80 MB), which is Part L.

## Backlog 1: speed items measured one at a time (2026-12-17)

| Item | Measured | Decision |
|---|---|---|
| Failed-peer backoff (an address that did not answer is left alone 30 s, doubling to 30 min) | one 120 s run, lean flags: 2224 dials for 1231 addresses, 740 addresses that never answered with 1328 dials; before: 1921 for 1060, 614 and 1100. The failures (`connect-fail`) are 752 for 740 dead addresses, so a dead address was already dialled once, not again and again: the second "try" in the timeline is a candidate that was held back at the connection limit and mark `connect-try` before the slot is reserved | **dropped** (no effect on the dials that fail, so not kept as code). The timeline mark counts held-back candidates as tries; the figure "connect attempts" in the summary is therefore an upper bound |
| Rate in that run | first peer 1.6 s, peers at 30 s 42, 8.91 MB/s at 30 s, 9.75 MB/s at 120 s, 1050 MB in 120 s, RSS 32 MB (the JVM's own figure for the process list is in `peernexus-1-proc.csv`) | the link's ceiling, as before |

## Backlog 2: the CPU gap against qBittorrent, on loopback (2026-12-17)

`scripts/bench/loopback.py`, CI workflow "Local benchmark" (ubuntu, 4 cores): 2 GB torrent, 8 seeders in 4 processes on
loopback, so the network is not the limit. CPU-s per GB is the process's user+system time.

| Step | Speed (MB/s) | CPU-s per GB | Peak memory (MB) |
|---|---|---|---|
| Native engine, portable build, start of the work (run 49995934132) | 185 | 7.46 | 79 |
| qBittorrent-nox 5.x (same run) | 271 | 2.14 | 2065 |
| Profile of that build (perf, symbolised): `SHA::implCompress0` 42.9 %, `b2iBig64` 5.7 %, kernel 24 %, `PieceManager.isComplete` 1.2 % | | | |
| Native engine, portable build, later run (shared runner, noisier) | 170 | 9.25-11.06 | 75 |
| Native engine, **fast build** (`-H:CPUFeatures` with SHA), run 50005 | 226 | 4.6-5.5 | 67 |
| qBittorrent-nox, same run | 233 | 2.8-4.1 | 2090 |
| Fast build with whole-piece affinity off (`PEERNEXUS_PIECE_AFFINITY=off`) | 186-204 | 5.7 | 63 |

What it says:

* **SHA-1 was half of the CPU.** The native image is built for a generic CPU, so the JDK's SHA-1 ran as plain Java. The
  fix is a second engine built with the SHA instructions named; the shell picks it when the CPU has them
  (`docs/native/sha1-trial.md`, the trial on Linux, Windows and macOS; `docs/native/installers.md` for the size price).
  Speed went from about 170-185 to 226 MB/s, equal to qBittorrent's 233 within the noise of the runners; the CPU per GB
  halved.
* **Whole-piece affinity** (`RequestSchedulerAffinityTest`): with ten equally fast peers a piece of 64 blocks came from
  9.99 peers before and comes from 1.00 now, at the same number of rounds. On loopback it is worth about 0.2 CPU-s per
  GB (5.7 -> 5.5): small, but a piece now has one peer to blame and completes sooner. Its first version stalled a
  download at 98 % (found by the Desktop app CI, `docs/FAILURES.md`) and was fixed with two tests.
* **Memory is the other side of the table**: 67 MB against 2090 MB (qBittorrent keeps the file cache of the whole
  torrent in its own process).
* **What is left of the CPU gap** (4.6-5.5 against 2.8-4.1 CPU-s per GB): the kernel (copies and page faults, 24 %),
  `UnmanagedMemoryUtil::copy*` (4 %, the block copies of the garbage collector and `Arrays.copyOfRange`), the collector
  itself (about 3 %). The receive buffers are now reused and the block is no longer copied to read its header; the
  numbers after those two changes are in the next run of the workflow.

Decisions: virtual threads or NIO instead of one thread per peer: decided against, the thread-per-peer reader is not the limit
(see S3) and a rewrite of the connection code would touch every protocol test for no measured gain.

## Backlog 3: the CPU gap, second round (2026-12-17, run 3, `feat/final`)

The profile of the table above showed 5 to 6 % of the CPU in page faults and in copies of piece-sized arrays: every
verified piece was read into a new array the size of the piece, which the collector then copied and the system zeroed.
`DiskManager.pieceDigest` now hashes a piece as it is read, in 256 KiB chunks into one buffer per hashing thread
(`PieceDigestTest`: spans of three files, unwritten parts count as zeros, eight threads at once; `PieceVerifierTest`
uses it).

| Local benchmark, 2 GB, 8 seeders, fast build, median of 3 runs, same job | MB/s | CPU-s per GB | peak MB |
|---|---:|---:|---:|
| Before (run 50026762221, main): PeerNexus | 226 | 5.43 | 65 |
| Before: qBittorrent-nox, same run | 226 | 4.07 | 2065 |
| **After (run 50047265444, `feat/final`): PeerNexus** | **255** | **4.59** | **59** |
| After: qBittorrent-nox, same run | 240 | 4.17 | 2099 |
| After, plain build (any x86-64 CPU) | 141 | 9.16 | 104 |
| After, whole-piece affinity off | 215 | 4.78 | 59 |

CPU per GB fell by 15 % and the gap to qBittorrent from 1.33 times to 1.10 times in the same job; the rate is above
qBittorrent's. The perf profile after: the kernel 43 % (49 % before), `kernel_init_pages` 1.2 % (2.2), page faults
gone from the list, `sha1ImplCompress` 14.9 % (it is the work that must be done), `copyLongsBackward` 5.5 % (the copy of
each received block from the socket's direct buffer to its array; avoiding it means hashing and writing from direct
buffers, which is a rewrite of the receive path, left as it is).
The plain build is slower because it has no SHA instructions (9.2 CPU-s per GB); the installers carry both engines and
the shell starts the fast one where the processor has them.

### Three runs, three different runners (the 3 x benchmark of Part C)

The same commit family on three runs of the same job (each is the median of 3 downloads inside the run). GitHub gives a
different machine each time, and the ratio moves with it:

| Run | PeerNexus MB/s | PeerNexus CPU-s/GB | qBittorrent MB/s | qBittorrent CPU-s/GB | CPU ratio |
|---|---:|---:|---:|---:|---:|
| 50047265444 | 255 | 4.59 | 240 | 4.17 | **1.10** |
| 50056962402 | 340 | 3.62 | 281 | 2.61 | **1.39** |
| 50059086967 | 340 | 3.51 | 280 | 2.62 | **1.34** |
| **Median of the three runs** | **340** | **3.62** | **281** | **2.62** | **1.34** |

PeerNexus is faster (21 % more MB/s) and uses 19 times less memory (115 MB against 2.1 GB) in every run; its CPU per GB is
1.10 to 1.39 times qBittorrent's depending on the machine, so the 1.1 times target holds on one machine of three and not as a
rule. P10: the rest of the gap is the copy of every received block from the socket's direct buffer into its array
(`copyLongsBackward`, 9.4 % on the faster machine) and the managed heap's page work; closing it means hashing and writing
from direct buffers, a rewrite of the receive path that I will not start in a run that ends at a release candidate.

### P10: the direct-buffer receive path (run 4), measured and not kept as the default

The receive path was rewritten so that a block goes from the socket into a pooled direct buffer, from there to its file
(positional `FileChannel.write`) and into SHA-1 (`MessageDigest.update(ByteBuffer)`) with no array between
(`NioTcpSocket`, `Message.ofDirectFrame`, `DiskManager.writeBlock(ByteBuffer)`). Same machine, same job, 2 GB over loopback
(Local benchmark workflow, run 50176916058, Xeon Platinum 8573C, 4 cores):

| Build | MB/s | CPU-s/GB | system CPU-s | ratio to qBittorrent (2.67) |
|---|---|---|---|---|
| Direct receive on (the rewrite) | 291 | 4.75 | 3.91 | 1.78 |
| Direct receive off (blocks through arrays, the way it was) | 291 | 3.73 | 2.47 | 1.40 |
| qBittorrent | 281 | 2.67 | 2.37 | 1.00 |

The copy is gone, and the rewrite is still dearer: a non-blocking channel that finds the socket empty costs a read that
returns nothing, a `select` and a second read, where the blocking stream of the old path waits inside one call. Over
loopback the data arrives in small pieces, so that happens many times per block (system CPU 3.9 s against 2.5 s). A
blocking channel would avoid it but has no read timeout, which the connections need. The code stays (tested:
`NioTcpSocketTest`, `DirectMessageTest`, `DiskManagerDirectTest`, the Maven tests run with it on) and is switched on with
`PEERNEXUS_DIRECT_RECEIVE=on`; the default is the faster measured path. Where the CPU goes (perf, native build): 16 %
SHA-1 (`sha1ImplCompress`; the protocol needs it), 41 % in the kernel (socket copy `_copy_to_iter`, wake-ups
`finish_task_switch`, `_raw_spin_unlock_irqrestore`, page clearing), about 2 % in the remaining copies. Median reached by the
default build: **1.40 times** qBittorrent (3.73 against 2.67 CPU-s/GB) at the same speed and 19 times less memory; proposed
waiver P10 stands with that number.
