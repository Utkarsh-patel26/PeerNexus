# SHARE_REPORT

Branch: `feat/share` (from `main`, which contains the merged `fix/placeholders-and-wiring`). Not pushed.
Workflow as in FIX_REPORT.md: RED test, implementation, a full `mvn -B clean verify -Dbuild.dir=target-cli`
(0 failures / 0 errors / 0 skipped) on the item's own tree, one commit per item. Each commit's row below is filled in
by the next commit, which knows its hash. Where a new class had to exist for a test to compile, a stub that returns
nothing useful was written first, so the RED is an assertion and not a compile error.

## Commits

| Commit | Item | RED failure | Tests after (surefire / failsafe) |
|---|---|---|---|
| `73edb76` | N0a multi-file torrents under a root folder | `ConditionTimeoutException: ... was not fulfilled within 30 seconds` (the seeder, given the parent of the shared folder, never completed because files were expected loose) | 1359 / 13 |
| `c840025` | N0b `forkedProcessTimeoutInSeconds` 1800 on surefire and failsafe | `BuildTimeoutGuardTest`: `Expecting actual: ... to contain pattern: <forkedProcessTimeoutInSeconds>1800` | 1359 / 13 |
| `12f4a0d` | T0 de-flake of two integration tests, found while verifying N1 | `MultiFileTransferIntegrationTest`: `bytes received by the two leechers expected: 270008L but was: 286392L`; `StreamingRangeIntegrationTest`: `expected: 206 but was: 409` and `Failed to delete temp directory ... out\payload.bin`; `DiskManagerClosedTest`: `Expecting code to raise a throwable.` | 1359 / 13 |

| `5809930` | N1 node identity | `IdentityStoreTest`: `Expecting actual not to be null` (stub), `Base32Test` `[f] expected: "my" but was: ""`, `CliIdentityTest`: `Unknown command: id` | 1380 / 13 |
| `b5c032d` | T1 CI fix: no test binds the fixed DHT port | CI run 48818151355 on main: `DhtNodeTest.testCreateDefaultDhtNode ... java.net.BindException: Address already in use` | 1377 / 13 |
| `d43e9fe` | T2 scheduler gave up on a tick when the random piece pick was fully requested | `RequestSchedulerPriorityTest` (200 fresh rounds): piece 1 never requested; seen in a full verify as `[a full pipeline was sent] Expecting size of: [57, 58, 59] to be greater than 3 but was 3` | 1379 / 13 |
| `45d0917` | T3 workflows lower-case the image name | `WorkflowImageNameGuardTest`: `Expecting empty but was: [deploy.yml, preview.yml, release.yml]`; PR Preview run 48878884384: `invalid tag ghcr.io/Utkarsh-patel26/PeerNexus:pr-3: repository name must be lowercase` | 1379 / 13 |

## N0a, N0b notes

- **N0a.** A multi-file torrent is saved in `<output>/<torrent name>/`. The name is made a safe folder name (no
  separators, no characters Windows refuses, never empty or `..`). A torrent that already has completed pieces in its
  state, or whose files are loose in the output directory with nothing under the root folder, keeps the old layout;
  the choice is recorded in the state file (`layout` = `legacy` or `rooted`) so it never flips.
  `TorrentSession.getContentDirectory()` is the folder that holds the files. The two guard tests for the old layout
  passed on their first run (they describe behaviour that already existed); they stay as regression guards.
- **N0b.** Both plugins now fail a hung forked JVM after 1800 s.
- **N0c** (verify each item on its own tree) was followed: items were committed one at a time.

## T0: what the flakes were (all four were in tests or in resource handling, none in N1)

1. `MultiFileTransferIntegrationTest` asserted bytes received equal exactly 2x the size. The counter is documented as
   "duplicates included", and an end-game duplicate of one 16 KiB piece made it 286392. The assertion is now
   `>=`; completeness is still proven by the byte comparison of every file.
2. `StreamingRangeIntegrationTest` got 409 because the 6-piece download finished in milliseconds and, with
   `seedAfterComplete(false)`, the finished session ended, and the endpoint answers 409 for a session that is not
   running. The test now keeps the session alive and waits for it to be running with metadata.
3. The same test sometimes could not delete its temp directory (`out\payload.bin` still open on Windows): a worker
   finishing a block after `stop()` closed the disk manager silently reopened the file. `DiskManager.closeForGood()`
   (used by `stop()` and after a recheck) now refuses any later access, `reopen()` is what a user-requested recheck of
   a stopped session calls first. Unit test: `DiskManagerClosedTest`.

## N1: node identity

- `identity/NodeIdentity` holds an Ed25519 pair (its public key is the NodeId, 32 bytes, shown as 52 lower-case base32
  characters) and a **separate** X25519 pair for the transport handshake (no Ed25519 to X25519 conversion).
- `identity/IdentityStore` keeps `identity.json` in the state directory. It is written to a temp file that is
  restricted to its owner **before** the keys go in, then moved into place atomically. A new install makes the keys on
  first run; the same keys come back after a restart.
- A damaged file (bad JSON, missing field, or keys that do not belong together: checked by a test signature and a test
  key agreement) raises `IdentityCorruptedException` whose message names the file and `--reset-identity`; the file is
  left untouched. `reset()` is only called on the user's say-so (CLI flag, or the Yes button of the About dialog) and
  keeps the old file as `identity.json.bak`.
- `identity/OwnerOnlyFiles` takes its POSIX and ACL attribute views by injection. POSIX: owner read/write only.
  Windows: an ACL with the owner as the only entry. A file system with neither is an error, not an open key file.
  Tests use mocks of both views so they run on every OS.
- `peernexus id [--reset-identity] [--config f]` prints the NodeId. The About dialog shows it (`IdentityPresenter`
  holds the logic: READY / NEEDS_CONFIRMATION / ERROR). `util/Base32` (RFC 4648, strict) is also what N3 will use.
- README usage text updated (a test compares it with the program's own).

## T1: the CI failure on main

The only failure of CI run 48818151355 (and of the PR run before it) was `DhtNodeTest.testCreateDefaultDhtNode`: `new DhtNode()` binds the fixed port 6881 and the test never closed the node, so any other test that had left a node on 6881 made it fail on the CI machine. The no-argument constructor was used by nothing but three tests (production takes the port from the config), so it was deleted together with its constant; the three tests that bound 6881 (two of them swallowed the bind error and printed "skipping") were removed, and `testCreateDhtNode` now closes its node. The custom-port tests that remain cover the constructor.

## T2, T3

- **T2.** While no piece is complete the strategy picks a piece at random. If that piece's blocks were all already requested, `RequestScheduler` returned nothing and the peer got no request that tick (about 5% of ticks in the priority test). It now picks again, up to 32 times, before giving up on the tick.
- **T3.** The PR Preview, deploy and release workflows built the image tag from the mixed-case repository name, which Docker refuses. Each job now lower-cases it into `IMAGE_NAME` first; a guard test checks every workflow.
