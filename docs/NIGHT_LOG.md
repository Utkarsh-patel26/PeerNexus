# Night log

One line per commit, push or decision (IST).

- 2026-12-16 14:46 IST started; main at 9b261e0, no open PRs, everything already merged; working branch feat/next
- 14:52 IST Item 0 done: password check now in WebServer.start/HeadlessServer.start (ServerNeedsPasswordTest), `password reset` command (CliPasswordResetTest); committed on feat/next
- 16:14 commit: call signalling over the room channel (CallSignal pieces, RoomService.signal, REST route)
- 16:14 commit: relay mints per-room TURN credentials (GET /turn/<room>), engine GET /api/rooms/{id}/ice
- 16:14 commit: ui call mesh (perfect negotiation), calls store, call panel on the party screen
- 16:14 found+fixed: extension messages drained the chat send bucket ("sending too fast" during calls); test added
- 16:14 found+fixed: glare left some browser connections without candidates; the impolite side now always offers first
- 16:14 e2e-calls.mjs: 3 and 4 headless Chromium (fake devices) each with own engine + loopback relay: video, mute/camera flags, chat, leave all pass; added to ci.yml
- 16:41 W3 done except 4-person TURN-only (FAILURES.md); Docker stopped
- 16:45 W4 started: relay LiveKit tokens + engine /sfu route committed
- 17:52 W4 done: LiveKit tokens, /sfu, SFU client, mesh<->SFU switch, paging, e2e-sfu (6 browsers) green x3; Docker stopped
