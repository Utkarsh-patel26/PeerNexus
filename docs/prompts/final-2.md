# PeerNexus: make main green and close the proposed waivers (unattended long run)

PR #19 is merged, so `main` has everything. Branch `feat/final-2` from `main`. Same mechanics and rules as `docs/prompts/to-100.md`:
- unattended; QUEUE.md and NIGHT_LOG.md kept current
- build → test → fix → push per Part
- sole author, no attribution lines
- no skips or placeholders
- one Maven build at a time
- Docker only when needed, then quit
- never merge to `main` or force-push it

Finish with `docs/MORNING.md` and a PR to `main`.

## Part 1: make `main` fully green (first)
1. **The movie e2e bug is a real bug, not a test problem.** When the host shares a second movie in the same call (after a stopped share), viewers never get the picture. The host logs `cannot set publishing layers, encodings mismatch`.
   - Start Docker and run LiveKit as `ci.yml` does, then reproduce it locally with `ui/scripts/e2e-movie.mjs`.
   - Log the host's publish result and the viewers' subscription events.
   - Fix the cause. Likely the previous track/publication or its simulcast layer set isn't fully unpublished, or it's reused with different encodings.
   - Add a test for "share, stop, share a different movie, and viewers see the second one", plus a third share for good measure.
2. **Confirm the `e2e-calls.mjs` port fix in CI.**
3. **CodeQL SHA-1.** BitTorrent requires SHA-1 for piece hashes (BEP 3), and the DHT and info-hashes need it too; it isn't used for security there.
   - Add a short code comment at each such use saying so.
   - Add `SECURITY.md` explaining which cryptography protects what: Noise, ChaCha20-Poly1305, AES-GCM, Ed25519, PBKDF2. SHA-1 is only for protocol identifiers and integrity against accidental corruption.
   - Make sure SHA-1 is not used anywhere that does need security; if it is, replace it.
   - Do NOT dismiss alerts or exclude queries yourself; I'll dismiss the protocol ones in GitHub.
4. **CI green on every workflow** on the PR. Re-run Maven Central 429 failures.

## Part 2: proposed waivers, decided
Approved, so move them to the approved table as W5–W9: **P5** (English only for now), **P7** (no arm64 installers), **P8** (the tray's own menu), **P9** (the updater end to end, until I add the secret), and **P3's Safari part** (no real Safari on runners).

**Not approved. Do these:**
- **P1 and P2: slow links and pulled networks.** These don't need two machines. On the GitHub Ubuntu runner (sudo is available), use **Linux network namespaces with veth pairs**:
  - put each participant's browser and engine in its own namespace
  - shape a link with `tc netem` (rate, delay, loss)
  - take a link down and back up with `ip link set ... down/up` during a live call

  Test that the slow participant gets a lower layer, and that a pulled network reconnects (media and room) within a set time. Add it as a CI job (Linux only) with a reusable script.
- **P3, the Firefox part:** run the guest page and the call tests in **Playwright Firefox** with fake media (`media.navigator.streams.fake`, `media.navigator.permission.disabled`), and in **Playwright WebKit** as the closest thing to Safari.
- **P4: auto-ducking end to end.** Feed Chrome a real voice recording as its microphone with `--use-file-for-fake-audio-capture=<wav>`. Generate the WAV with a TTS tool or a licence-free speech sample, checked into test resources with its licence. Assert the movie volume drops while the speaker is active and comes back after.
- **P6: the full fixture.** Build the end-to-end test: two engines, a relay, a share, a room, a real download streaming into mpv in a real room. Play a short file to the end and check sync and completion. It's worth the day.
- **P10: CPU per GB at most 1.1× qBittorrent's.** Do the receive-path rewrite:
  - read into pooled **direct** buffers
  - hash with `MessageDigest.update(ByteBuffer)` on the direct buffer
  - write to disk with `FileChannel.write` from the same buffer
  - no copy to the heap

  Measure 3 runs. If the median still isn't ≤ 1.1×, record exactly where the CPU goes and propose a waiver with the number reached.

## Part 3: final proof
- `scripts/completeness.py`: zero open items except approved waivers, and no proposed waivers left.
- Full suite three times in a row on HEAD, plus all e2e, including the new netns job, Firefox and WebKit. All green, no flakes.
- CI green on every workflow. Open a PR to `main`.

## MORNING.md
- what was fixed (especially the movie bug's cause)
- the waivers table (approved only)
- the CPU numbers before and after
- netns results (layer under throttling, reconnect time)
- auto-ducking result
- the CI state
- what I need to do:
  - dismiss the protocol SHA-1 alerts in GitHub
  - add the updater secret
  - merge
  - tag
