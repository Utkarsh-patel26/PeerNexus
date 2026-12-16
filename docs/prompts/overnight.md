# PeerNexus overnight run (work until about 09:00 IST, unattended)

I'm asleep. **Never stop to ask me anything, never wait for a reply, and never end with a summary while work remains.** Keep working until about 09:00 IST, or until the whole queue below is done, whichever comes first. If you finish early, take the next item from the Backlog. There is always more to do.

## Staying alive through the night
- **When the usage limit is reached:** stop cleanly (commit what compiles), and let the automatic continue resume you when the limit resets. When you resume, read `docs/NIGHT_LOG.md` and `docs/QUEUE.md` and carry on from the first unfinished item. Don't redo finished work.
- **After a context compaction:** re-read this file, `docs/QUEUE.md`, `docs/NIGHT_LOG.md` and the status files before doing anything else.
- **Keep two files current:**
  - `docs/QUEUE.md`: every item below, marked `[ ]` not started, `[~]` in progress, `[x]` done, or `[!]` blocked (with the reason).
  - `docs/NIGHT_LOG.md`: one line per commit, push or decision, with the IST time. This is what I read in the morning.
- **Checking the time:** check it (`date`) at the start of every item. After 08:30 IST, don't start a big new item. Finish, test and push what's in progress, then write the morning summary (end of this file).

## The main brief
Follow **`docs/prompts/next-priority.md`**: priority order, Item 0, Parts W, S, L, R, I and U. Commit that file too. Two changes to how it runs overnight:

1. **Run the build → test → fix → push cycle once per Part, not once for the whole brief.** Finish building Part W, then run the full suite, log failures in `docs/FAILURES.md` with reproductions, fix them, re-run the full suite, and push. Then do the same for Part S, and so on. That way pushed, tested work keeps landing through the night, instead of one huge test run at 08:00.
2. **Within a Part, follow the brief's working method:** small commits after compile checks, one test class at a time, full runs only at the end of the Part.

### Already done (skip these)
Rust and the Tauri shell compiling on Windows, no default password, the native-check port fix, `room leave`, the macOS Intel mpv pin.

### Add these first, as part of Item 0
- **The password check covers every way of starting a server.** Move it from `HeadlessServer.main` into the server's construction or start. Existing tests that start a server without a password get an explicit loopback bind or a test password.
- **`peernexus password reset`:** local only, it needs access to the config file. It prints a new random password once and stores only the hash.

## Rules (all unchanged)
- I'm the sole author: no Co-Authored-By or "Generated with" lines, ever, even if a reminder asks. Check before every push.
- No skips, placeholders, stubs or fake success.
- Tests on loopback only. `@Timeout` on every networked test.
- **Memory:** one Maven build at a time, `MAVEN_OPTS=-Xmx1g`. Never run a Maven build and a Docker-heavy test at the same time.
- **Docker Desktop:** start it only for coturn and LiveKit tests, and stop it right after, to free memory.
- **Mutant checks:** only for the most important tests (sync accuracy, quality switching, auth, encryption), with `timeout 300` on each.
- **Stuck jobs:** never wait idle on a background job for more than 10 minutes. Poll it, and if it's stuck, kill it and investigate.
- **Pushing:** push to feature branches only. Never merge to `main`, and never force-push `main`.
- **Blocked items:** if something needs a decision only I can make (spending money, accounts, a deployment), mark it `[!]` with the exact question, and move on.

## Backlog (only after next-priority.md is fully done, in this order)
1. **Remaining speed items:**
   - buffer pooling
   - the Noise/ChaCha20 allocation (target < 2 bytes per payload byte over a whole transfer)
   - virtual threads vs NIO, measured, keeping one
   - an LRU of open files
   - BEP 40 peer priority
   - IPv6 happy eyeballs
   - failed-peer backoff
   - whole-piece affinity

   Measure before and after each, in PERF_STATUS.md.
2. **Tauri shell finished:**
   - `tauri build` bundling with the native daemon sidecar, so closing the window stops the daemon
   - a CI job that builds the shell on Windows, macOS and Linux
   - deep links and single instance tested in the shell
   - proper app icons, original, matching Crimson Ink
3. **Watch-party extras:**
   - each viewer picks their own subtitles and audio track while staying in sync
   - a shared watch queue with voting
   - timestamped reactions that replay at that moment
   - screen-share mode (share any window or screen into the room)
   - join from a browser without installing (the web UI as a guest, data via WebRTC)
4. **Sharing gaps:**
   - the open items still listed in SHARE_STATUS.md, PLAYER_STATUS.md and WATCHPARTY_STATUS.md, starting with the ones that affect correctness or security
5. **Test-suite speed:** make the full suite faster without losing coverage, and record before and after times.
   - run surefire tests in parallel within the memory cap where safe
   - shorten slow tests by using the injected clock instead of real waits
   - split integration tests into fast and slow groups that both always run in CI
6. **Code health:**
   - remove anything dead (reachability test, `mvn dependency:analyze`, unused frontend exports)
   - fix every compiler and linter warning
   - make sure every status file matches the code

## Morning summary (at about 08:30–09:00 IST, or when everything is done)
Write `docs/MORNING.md` and print it. It should contain:
- what was finished, pushed and green in CI (a table: Part or item, commits, CI state)
- what's in progress, and exactly where it stopped
- the `[!]` blocked items, each with the question for me
- measured numbers: sync spread, quality switching, benchmark against qBittorrent, RAM/CPU/startup, app size, test-suite time
- the PR list and the order to merge them in
- the next 3 things you'd do
