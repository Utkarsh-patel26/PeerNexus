# Watch party: status

Written from the code and the tests. Legend: ✅ implemented and tested, ⚠️ implemented but only partly tested or not run where it matters, ❌ missing. Branch `feat/watch-party` (from `feat/player`). Engine only: the JavaFX GUI is being replaced, so there is no window for rooms; the CLI, REST and WebSocket are the surfaces.

## Summary table

| Item | Status | What proves it |
|---|---|---|
| W1 rooms through the relay (create, join, leave) | ✅ | `RoomTest` (14 tests, 3 to 5 members through a loopback `RelayServer`, Noise on every link) |
| Invite links `peernexus://room/…` and `https://<relay>/r/…` | ✅ | `RoomLinkTest` (8): both forms, key only in the fragment of the https form, malformed links refused |
| Member list with presence, host = creator | ✅ | `RoomTest`: away on a dropped link, back in the same place, forgotten after the grace time |
| Chat and emoji reactions, bounded and rate limited | ✅ | `RoomTest`: size limits (chat 1000 B, reaction 32 B, name 40 B), 5 msg/s with a burst of 10, refused at the sender and again at the host |
| End-to-end encryption between members | ✅ | `RoomCodecTest` (AES-256-GCM with room id, sender and counter as associated data, Ed25519 signature inside); a wrong key is refused (`RoomTest`); the relay sees only Noise |
| Replay protection | ✅ | `aJoinMessageThatIsRecordedAndSentAgainIsNotAnswered`; mutant (counter check off) killed |
| Reconnects and host hand-off to the longest-present member | ✅ | `RoomTest`: graceful hand-off, host crash, the next in line gone too |
| CLI `peernexus room create \| join \| say` | ⚠️ | `CliRoomIntegrationTest` (3). **There is no standalone `room leave`**: the CLI runs in one process, so leaving is `/leave` or end of input in the session; from outside, REST `DELETE /api/rooms/{id}` |
| REST and WebSocket events | ✅ | `ReadmeEndpointsTest` (README rows equal the router's routes), `RoomActivityEvent` broadcast as `{"type":"room",…}` |
| W2 clock offset (several samples, median) | ✅ | `ClockSyncTest` (8): median of the best half of 16 samples, within 30 ms for 50 to 200 ms delays |
| W2 host commands with a scheduled start | ✅ | `WatchPartySimTest`: play, pause, seek, speed carry a start time 600 ms ahead on the host's clock |
| W2 drift correction | ✅ | `DriftControllerTest`; speed 0.95 to 1.05 for gaps up to 1 s, hard seek over 1 s |
| W2 buffering policy (pause the room, or the laggard catches up) | ✅ | `WatchPartySimTest` (both policies) |
| Only the host steers | ✅ | `onlyTheHostSteersAndAMemberCannotSpeakForTheHost`; mutant killed |
| Real mpv member | ✅ locally and in CI | `WatchPartyRealMpvIT`; the `player-real-mpv` job runs `**/*RealMpv*IT.java` and passed on PR #10 (run 49475936521) |
| Wiring: REST `/api/rooms/{id}/watch…`, `SessionBackend`, `WatchPartyService` | ⚠️ | REST routes and README rows are tested for existence; the path from a REST call to a real download streaming in a real room is not covered by one test |

## Measured sync spread (target: within 150 ms of the host)

| Test | After play | While playing | After pause | After seek | After speed change |
|---|---|---|---|---|---|
| Simulated network, virtual clock (`WatchPartySimTest`, seeded, 50 to 200 ms delays, clocks skewed) | 32 ms | 62 ms (30 s) | 0 | 0 | 61 ms |
| Same, one minute, players 1.5% fast and 1.2% slow | worst 79 ms | | | | |
| Loopback through a real relay and real clocks (`WatchPartyRoomTest`, 3 members, clocks 4 s and 2.5 s off, players 1.0, 1.5, 1.2% off, 50 to 200 ms jitter, seed fixed) | 59 to 108 ms | 72 to 73 ms | 0 | 0 | 107 to 113 ms |
| After the host left (new host takes over) | | 53 ms | 0 | | |
| Real mpv 0.42 as the member, local Windows run (`WatchPartyRealMpvIT`, member clock 3 s off, 50 to 200 ms jitter) | 40 ms | | 0 | 0 | 0 (play again) |
| Same test in CI, Ubuntu with apt's mpv (PR #10) | 0 ms (host 4000 ms, member 4000 ms) | | 0 | 0 | 0 (play again) |

The ranges are from two runs of the loopback test. The 0 ms values after a pause or a seek are real: both players stand still at the same position. mpv reports its position in 40 ms frame steps, which is why the real-mpv numbers are multiples of 40.

## Mutant proofs

| Mutant | Test | Result |
|---|---|---|
| drift controller never changes the speed | `WatchPartySimTest` | killed (5 tests) |
| drift controller never hard seeks | `WatchPartySimTest` | killed (3 tests) |
| clock offset = largest sample, not the median | `ClockSyncTest` | killed |
| a member obeys a timeline from anyone | `WatchPartySimTest` | killed |
| no rate limit at the host | `RoomTest` | killed |
| replayed messages accepted | `RoomTest` | **survived**; test added (`aJoinMessage…`), then killed |

## Bugs the tests found

- `RelaySession.close()` did not end a read waiting in the same session, so a node that closed its own link never noticed (a dropped member never reconnected). Found by `RoomTest.aMemberWhoseConnectionDrops…` (red), pinned by `RelaySocketTest.closingASocketEndsTheReadThatWaitsInItAtOnce` (red before the fix), fixed in `RelaySession`.
- `RoomService.create` failed with "not connected to its relay yet" when it ran in the first moments after the node started, because the home relay connects in the background. The first full verify hit it once in `CliRoomIntegrationTest` (it passed alone and in a subset of the integration tests, so the cause is inferred from the code, not reproduced). `RoomServiceTest` is red without the wait and green with it (create and join wait up to 20 s for the relay).
- Room threads were virtual threads blocking in `synchronized` code, which pins carrier threads on Java 21 and starved the relay's own threads after a few tests. They are platform daemon threads now.

## Open items and limits

- Rooms need a relay that has an http(s) or ws(s) address; a tcp-only relay cannot be named in a link. Members of one room must share one relay.
- If two groups of members lose each other at the same moment, each can elect its own host (split brain). No merge is done.
- The host is the creator; a crashed host is replaced by the longest-present member after a short retry window.
- No window for rooms (the GUI is being replaced); no voice or video.
- Real mpv in CI: the first run is the one above (spread 0 ms at every check; mpv reports positions in 40 ms steps, so 0 means both stood on the same frame).
