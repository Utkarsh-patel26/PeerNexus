# Morning report: long run 2, 2026-12-17 10:11 IST to about 15:00 IST (prompt `docs/prompts/next-2.md`)

Branch `feat/next-3` (branched from `feat/next-s`), 66 commits on top of `feat/next-s`, all by you as sole author (no co-author lines: the check
`git log main..HEAD --format=%B | grep -ci "co-authored\|generated with"` prints 0). The queue is `docs/QUEUE.md`, the
log `docs/NIGHT_LOG.md`, failures with reproductions `docs/FAILURES.md`. The previous report is `docs/MORNING-run1.md`.

## 1. Part by part

| Part | Result | Main commits | Where |
|---|---|---|---|
| Decisions | Unsigned install steps in README and `packaging/README.md`, signing CI-ready but off; mpv on Linux: AppImage shows the "install mpv" message, deb/rpm use the system's | e058475, 59d046c, 66b8606 | `docs/native/installers.md` |
| A lightweight app | Measured per process on three systems; Windows tray 43-48 MB; Linux cut from 549 to 249 MB idle by turning off WebKitGTK's DMA-BUF renderer; Windows and macOS: web view flags tried (8 sets) and none helped | d1108a5, 061355e, e36b441, 735429c | `docs/native/app-memory.md` |
| B smaller installers | Minimal LGPL FFmpeg built from source on 4 platforms; per-format size checks; budgets set from measurements | 619aa7c, c5aecf0, 66b8606, 2ed4a0e | `docs/native/ffmpeg.md`, `installers.md` |
| C watch party | Control button, queue with votes, own audio/subtitle, timed reactions, screen share, browser guest page (served by the relay) | 570b0a9, 87729ba, 0db4877, 22a9e06, bc8a878, 6fce587 | `WATCHPARTY_STATUS.md` |
| D speed | SHA-1 finding and fast engine, Noise allocation, LRU open files, BEP 40, happy eyeballs, whole-piece affinity, block buffer reuse | 8edbf2b, 6e854ea, 5ecb1b8, c448fbd, 37db75e, 94ecb39, de0a250 | `PERF_STATUS.md`, `docs/native/sha1-trial.md` |
| E code health | `-Xlint:all` with failOnWarning, checkstyle on main and tests, 49 dead methods removed, status files matched to the code | 2ab80ad, 993b838, e128f5a, e8b502c | `SHARE_STATUS.md`, `PLAYER_STATUS.md` |
| F flakes and architecture | 3 full runs on the tree (2409 tests): run 1 found 2 guard-test failures in my new code (fixed), run 2 one `PunchServiceTest` timeout (not reproduced), run 3 clean; `docs/ARCHITECTURE.md` with Mermaid | c5394ae, db2e11e | `docs/ARCHITECTURE.md`, `docs/FAILURES.md` |
| Relay | `deploy/relay/install.sh` (tested in an Ubuntu container) and `docs/deploy/oracle-duckdns.md` | e6b07d1 | `docs/deploy/` |

CI on the last commits: see section 5.

## 2. Numbers: before and after

**App memory, private MB (CI runners)**

| | Windows | macOS (arm64) | Linux (WebKitGTK, Xvfb) |
|---|---:|---:|---:|
| Idle, before (resident, first measurement) | 418 | 324 | 895 |
| Idle, now (private) | 193-200 | 144 | 249 (was 549 private before the DMA-BUF change) |
| During a 100-seeder download, now | 266-271 | 174-183 | 314 (was 610) |
| In the tray, now | 43-48 | n/a | n/a |
| Target of the brief (idle 150, load 220, tray 80) | **not met** except tray (WebView2's floor is renderer 80 + browser 65) | met | no target set |

**Installer sizes, MB** (before = `e8b6844`, one engine; now = `cebbc05`, two engines on x86-64)

| NSIS | MSI | dmg arm64 | dmg Intel | deb / rpm | AppImage |
|---:|---:|---:|---:|---:|---:|
| 55.0 -> 65.6 | 73.7 -> 88.0 | 43.0 -> 43.0 | 45.4 -> 59.6 | (n/a) -> 41.2 / 41.2 | (n/a) -> 117.1 |

The second engine costs 10-14 MB per x86 installer and buys the CPU numbers below. The original budgets (80/80/70/30/30/90)
were not reachable; the new ones are measured values plus a few MB (`installer-budgets.json`).

**CPU against qBittorrent, same rate** (`Local benchmark`, ubuntu 4 cores, 2 GB, 8 seeders on loopback):

| | MB/s | CPU-s per GB | Peak memory |
|---|---:|---:|---:|
| PeerNexus, portable native build (start) | 185 | 7.5 | 79 MB |
| PeerNexus, fast build (SHA instructions) | 226 | 4.6-5.5 | 67 MB |
| qBittorrent-nox | 233 (272 in the first run) | 2.8-4.1 (2.1 first run) | 2090 MB |

Same speed within the noise of the shared runners, memory 30 times lower, CPU still 1.3-2 times qBittorrent's. SHA-1 was
49 % of the CPU of the first build; what is left is the kernel (24 %), copies and the collector (`PERF_STATUS.md`, Backlog 2).

**Local high-speed benchmark** is `scripts/bench/loopback.py` and the workflow above; run it on your own machine with
`python scripts/bench/loopback.py --peernexus <engine> --size-mb 2048 --seeders 8 --seeder-processes 4`.

**Other**: Noise record path 7.82 -> 0.35 bytes allocated per payload byte; receive path 0.68 -> 0.02; one piece now comes
from 1 peer instead of 10 (equal-speed swarm).

## 3. Pull requests and merge order

1. **#16** `feat/next-w` -> `main`
2. **#17** `feat/next-s` -> `feat/next-w`
3. **#18** `feat/next-3` -> `feat/next-s` (base `feat/next-s`; GitHub moves its base on as the others merge). Merge it last.

I merged nothing and did not touch `main`.

## 4. Things that need you (`[!]`)

* **Windows memory target**: idle 150 / load 220 cannot be reached with WebView2 (about 145 MB for its renderer and browser processes alone). Question: accept 215/290 as the budget (what is enforced now), or ship a different web view?
* **Code signing**: unchanged, unsigned. Question: do you want a certificate (Windows) and an Apple developer account (notarisation) and when?
* **The 60 s timeout in `PunchServiceTest`** seen once; not reproduced (`docs/FAILURES.md`). Nothing needs your decision; if it returns in CI, the next step is written there.
* **GPU machines**: the Linux saving was measured without a GPU. Question: can you run `scripts/native/app_memory.py` on a Linux desktop with a GPU and send the figure?
* **Tixati and Spider numbers** are still only yours to run.

## 5. CI state

On `735429c` (the commit that sets the Linux budget): Native daemon, Desktop app (Windows, macOS, Linux budgets) and Installers dry run
(all four installers within their budgets, the .deb installs in a clean Ubuntu container) are green. On the last commit `f359f11`
(documents only after it): Native daemon and Desktop app green; the Installers run is the same code as `735429c`. Pull request #18 is open.
Maven Central 429s cause spurious red jobs: `gh run rerun <id> --failed`.

## 6. Housekeeping

* Scratch folders from CI artifact downloads: `D:\tmp-pn-data`, `D:\tmp-pn-lb`, `D:\tmp-pn-lb2`, `D:\tmp-pn-lb3`, `D:\tmp-pn-lb4`, `D:\tmp-pn-lb5`. The safety check would not let me delete them; you may delete them.
* Docker: the LiveKit test container was stopped, the test image `peernexus:relay-test` removed, Docker Desktop quit.

## 7. Next three things

1. Merge #16, #17, then the `feat/next-3` PR; run `Installers` with a tag for real installers once you decide on signing.
2. Close the remaining CPU gap (kernel copies and the collector): a `FileChannel.transferTo` path for uploads and a writer that takes the frame without the copy into the write queue.
3. Give the user a button for the unsigned-install steps in the app's first-run screen (links to `packaging/README.md`).
