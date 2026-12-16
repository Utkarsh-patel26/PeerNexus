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

## Calls (W3): video and voice between 2 to 4 members, in the web UI

Browser WebRTC, one connection between each pair (a mesh). The signalling (descriptions, ICE candidates, hello, mute and camera state) goes over the existing end-to-end encrypted room channel, so the relay and the TURN server never see who is calling whom. Branch `feat/next-w`.

| Item | Status | What proves it |
|---|---|---|
| Signalling over the room channel (message type 100, split into 1400-character pieces, up to 60 000 characters, per sender reassembly) | ✅ | `CallSignalTest` (8), `RoomServiceSignalTest` (4, three nodes through a real loopback relay); `POST /api/rooms/{id}/signal`, WebSocket `{"type":"room","event":"signal"}` |
| Signals do not use up what chat may send | ✅ | `aBurstOfSignalsDoesNotUseUpWhatChatMaySend` (failed before the fix: "You are sending too fast" right after a call started) |
| TURN credentials minted by the relay per room (HMAC-SHA1 of `<expiry>:<room>` under a secret shared with coturn, 1 h) | ✅ | `TurnCredentialsTest` (8): the exact HMAC, expiry, bad room ids, 404 without TURN, the secret never in `/metrics`, also on the WebSocket port; `RoomServiceIceTest`; a real coturn (Docker) accepted the credential and allocated a relay candidate |
| `GET /api/rooms/{id}/ice` (what the page passes to WebRTC) | ✅ | `RestRouterTest`, `ReadmeEndpointsTest`; the e2e checks the page gets the room relay's TURN server |
| Perfect negotiation, the impolite side always offers first, candidates batched (about 80 ms) | ✅ | `ui/tests/calls.test.ts` (14, fake peer connections: joins at the same moment, four members in a full mesh, late joiner learns names, candidates before the description, message count bounded) |
| Camera and microphone on and off (the tracks are really switched off), device picker, speaking highlight, per-person quality (round trip and loss), layouts grid, speaker (pin) and beside the movie | ✅ for the controls, ⚠️ layouts only exercised by hand | `ui/scripts/e2e-calls.mjs` |
| Real browsers: 3 and 4 headless Chromium with fake cameras, each with its own engine, one loopback relay | ✅ | `npm run e2e:calls` (PARTICIPANTS=3 or 4): everyone sees everyone's live video (a playing `<video>` of non-zero size), mute and camera-off are seen by the others, chat arrives during the call, leaving removes the tile. Runs in `ci.yml` |
| Media only through TURN (`iceTransportPolicy: relay`) | ✅ for 3 people over TCP, ⚠️ not for 4 | `TURN_ONLY=1` with coturn in Docker: 3 people pass and the page reports every route as `relay`. 4 people through a single TCP TURN on Docker Desktop failed to connect all pairs (see `docs/FAILURES.md`) |
| coturn in `deploy/relay/` | ✅ written, ⚠️ only run on the loopback | `docker-compose.turn.yml` (host network, per-room shared-secret credentials, private ranges denied, quotas, TLS), `docker-compose.turn-test.yml`, Caddy routes `/turn/*` |
| Linux webview | ⚠️ | The page says calls need the system browser when the engine's window is WebKitGTK (no tested way to check it from here) |

Real findings from the browser runs: (1) two members who offered at the same moment left some connections with no candidates (the rollback in the browser), fixed by making only the side with the smaller node id offer first; (2) call signals drained the chat rate limit, so chat said "sending too fast" during calls; fixed in `Room.broadcast` and covered by a test that failed before.
