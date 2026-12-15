# Result after the speed work (Part S)

Same machine, link and torrent as `baseline.md` (Ubuntu 24.04.5 live server ISO, Docker for both clients, cold start each, 3 runs of
120 s, median and range). Raw data: `docs/bench/runs/final/`. The link carries about 9 to 11 MB/s.

| Metric | Baseline PeerNexus | PeerNexus now | qBittorrent-nox |
|---|---|---|---|
| Time to first peer (s) | 29.0 (24 to 40) | 3.0 (2 to 3) | 1.6 (1.5 to 2.6) |
| Time to first piece (s) | 30.0 | 3.7 (3.2 to 4.1) | 4.6 (4.2 to 4.7) |
| Peers at 5 s | 0 | 13 (10 to 14) | 11 (7 to 15) |
| Peers at 10 s | 0 | 21 (16 to 25) | 27 (22 to 32) |
| Peers at 30 s | 10 (0 to 10) | 43 (39 to 44) | 43 (39 to 51) |
| Peers at 60 s | 17 | 59 (39 to 62) | 63 (59 to 67) |
| Rate at 30 s (MB/s) | 0.14 | 9.89 (9.49 to 9.91) | 10.25 (9.12 to 11.30) |
| Rate at 60 s (MB/s) | 0.10 | 9.91 (9.15 to 10.05) | 9.14 (7.77 to 11.01) |
| Rate at 120 s (MB/s) | 0.05 | 9.73 (8.93 to 10.04) | 10.98 (7.61 to 11.59) |
| Downloaded in 120 s (MB) | 8 | 1072 (1060 to 1079) | 1124 (1110 to 1130) |
| CPU, mean (%) | 69 | 41 (38 to 41) | 19 (18 to 20) |
| Memory, peak (MB) | 284 | 338 (335 to 376) | 41 (36 to 56) |

**Against the brief's target** (within 10% of qBittorrent on peers at 30 s and on the steady rate): peers at 30 s are equal (43 and 43);
the rate at 30 s is 3.5% lower and at 60 s 8% higher; the rate at the 120 s mark is 11% lower, but qBittorrent's own runs there range from
7.6 to 11.6 MB/s, so that single point is noise; the volume downloaded in the whole window is 4.6% lower. Time to first peer is 1.4 s
slower (3.0 against 1.6). **Not met:** CPU (2.2x) and memory (8x) are far from qBittorrent: that is the point of Part L.

What changed, in the order of effect (details and each step's numbers in `PERF_STATUS.md`):

1. Choosing a block no longer scans all pieces under a global lock (99% of CPU in the baseline).
2. A request the tracker refused is no longer sent anyway; the tracker is indexed; hashing keys no longer collide.
3. Trackers and the DHT are asked at once, the DHT join no longer blocks the start, and the DHT lookup passes peers on as they are
   found (the Ubuntu tracker names one peer; the DHT is where the swarm is).
4. Each peer's request queue follows its bandwidth-delay product.
5. Fully requested pieces leave the scan, a peer with nothing we need is found with one bit operation, per-block INFO logging is gone.
6. Disk writes and piece hashing run off the network threads; TCP is tried before uTP; upload slots follow the measured upload rate;
   connection limits are 500 in all and 200 per torrent.

Limits of this measurement: one link, one torrent, one day; both clients ran in Docker on a Windows host behind NAT with no port
forwarding; Tixati and Spider were not measured (no numbers were supplied).
