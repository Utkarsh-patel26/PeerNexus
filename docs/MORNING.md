# Morning report: run 4 (`final-2.md`, branch `feat/final-2`, PR #20)

## What was fixed

- **The movie bug** (a second share after a stop left the viewers with no picture). Cause: after a stop, the call shrinks back
  to direct connections and drops the call server after 1.5 s without looking again. A share clicked in that window was
  published to a server that was about to go (or to none), and nobody republished when a server came back.
  Fix in `calls.svelte.ts` (the shrink looks again after its wait) and `movie.svelte.ts` (publish again when a server
  connects). Tests: vitest `calls-server` (4 of its 5 are red on the old code) and `ui/scripts/e2e-reshare.mjs` (share, stop,
  share another, a third; in CI).
- **Auto-ducking**: the movie's volume ignored speakers that the call server reports (`MoviePanel` read only the local
  list). Fixed; `ui/scripts/e2e-duck.mjs` now plays a recorded voice (`ui/tests/fixtures/voice.wav`, CC0, licence note next
  to it) as one participant's microphone: volume goes to 30 % while she talks and back to 100 %.
- **A real product bug the full fixture found**: a host who attached his own share to the room got no player (`Torrent
  already exists`). Fixed in `AppServices.addForPlayback`.
- **SHA-1 (CodeQL)**: every use is protocol use (BEP 3 and friends) and carries a comment; `SECURITY.md` says so. The
  DHT announce token is HMAC-SHA-256 and the unused unsalted password hash is gone.
- **Firefox and WebKit** (workflow Browsers): the guest page and the calls. Firefox keeps the camera request of a window that
  is not in front waiting, so the call test joins one window at a time, each brought to the front.
- **Network conditions** (workflow Network conditions, new): `scripts/netns/netns.sh` and `ui/scripts/e2e-netns.mjs`.
- **The whole path** (`ui/scripts/e2e-party.mjs`, in CI): two engines, a relay, a share, a room, a real download streaming
  into a real mpv on both; a 30 s video played to the end on both with the players within 40 ms (95th percentile) and the
  copy identical byte for byte.

## Results

| Check | Result |
|---|---|
| Slow link (1.5 Mbit, 60 ms, 1 % loss each way) | the slow viewer got the 640-wide layer after 6-9 s and kept playing; the viewer on a good cable kept 1280 |
| Layer grows back when the cable is good again | after 15-22 s |
| Cable pulled for 40 s from a running call | the picture was back after 12-15 s, the room (chat both ways) after 12-16 s |
| Auto-ducking | volume at most 0.35 while she talks, 1.0 again afterwards, the host's own copy not ducked |
| Full fixture | both players ended, skew median 0 ms, 95th percentile 40 ms, largest 40 ms |

## CPU per GB against qBittorrent (P10)

| | MB/s | CPU-s/GB | ratio |
|---|---|---|---|
| Before this run (median of three, `PERF_STATUS.md`) | 340 | 3.62 | 1.34 |
| After: the direct-buffer rewrite, switched on | 291 | 4.75 | 1.78 |
| After: the default build (rewrite off), same job | 291 | 3.73 | 1.40 |
| qBittorrent, same job | 281 | 2.67 | 1.00 |

The rewrite (no copy from socket to disk to hash) was built and tested, and measured **dearer**: a non-blocking read that
finds the socket empty costs a read, a select and a second read. It stays behind `PEERNEXUS_DIRECT_RECEIVE=on`. Where the CPU
goes: 16 % SHA-1 (required), about 41 % kernel (socket copy, wake-ups, page clearing). P10 stays a proposed waiver with 1.40
as the number reached. PeerNexus is as fast and uses 19 times less memory.

## Waivers

| ID | What | Status |
|---|---|---|
| W1-W4 | signing, Windows memory budget, deploying the public servers, real-world tests | approved earlier |
| W5 | interface strings in one messages file | approved |
| W6 | Linux arm64 and Windows arm64 installers | approved |
| W7 | the tray's own menu driven in the real app | approved |
| W8 | an update installed end to end, rc1 to rc2 | approved |
| W9 | a real Safari (WebKit stands in, in CI) | approved |
| P10 | CPU within 1.1 times of qBittorrent (reached 1.40) | proposed, awaiting your decision |
| P11 | WebKit call test runs in CI up to the chat only (the host's page stops answering on a runner when someone leaves; the whole test passes in WebKit locally, and in Chrome and Firefox in CI) | proposed, awaiting your decision |

`scripts/completeness.py`: 0 open items; two proposals (P10, P11) wait for your decision.

## CI state

Every check on PR #20 is green at the last commit (31 pass, 2 skipped): CI (build and unit tests, integration tests, real mpv,
package with every browser test), Browsers (Firefox, WebKit), Network conditions, Desktop app (Linux, macOS, Windows), Native
daemon, UI, Docs, Completeness, CodeQL, PR Preview. Failures met on the way and what they were: Maven Central not answering
twice (re-run), a RoomTest timeout on a slow runner (the wait is longer now), the Windows idle-CPU measurement (9-12 % on a
loaded runner once, passes on re-run), and WebKit (see P11). The CodeQL protocol SHA-1 alerts are left open for you (I do not
dismiss alerts). Local: `mvn clean verify` 4 times in a row (2468 unit + 63 integration tests, 0 failures, 0 skipped, 15.5 min
each); every e2e passed in Chrome; calls in Firefox (3 and 4 windows) and WebKit (3 windows, whole test locally).

## What you must do

1. In GitHub (Security, Code scanning) dismiss the protocol SHA-1 alerts ("used in tests / won't fix": BEP 3 requires SHA-1).
2. Add the updater secret (`TAURI_SIGNING_PRIVATE_KEY`, and its password if set) in the repository secrets; the key is in
   `C:\Users\utkar\.peernexus-keys\updater.key` and is not in git.
3. Decide on P10 (approve it as a waiver, or ask for the blocking-channel idea in `PERF_STATUS.md`) and P11.
4. Merge PR #20 into `main` (I did not), then tag the release.
