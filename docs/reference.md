# PeerNexus technical reference

[Back to PeerNexus](../README.md)

Run command examples from the repository root.

## Table of Contents

- [Features](#features)
- [Architecture](#architecture)
- [Requirements](#requirements)
- [Building the Project](#building-the-project)
- [Running the Application](#running-the-application)
  - [Interface Mode](#1-interface-mode)
  - [Headless / Server Mode](#2-headless--server-mode)
  - [CLI Commands](#3-cli-commands)
  - [Docker](#4-docker)
  - [Docker Compose (Staging)](#5-docker-compose-staging)
- [Watch while downloading](#watch-while-downloading)
- [Watch parties: rooms](#watch-parties-rooms)
- [Measuring speed](#measuring-speed)
- [Share files with anyone](#share-files-with-anyone)
- [Running a relay](#running-a-relay)
- [CLI Reference](#cli-reference)
- [Configuration](#configuration)
- [Testing](#testing)
- [CI/CD Pipeline](#cicd-pipeline)
- [Protocol Support](#protocol-support)
- [Project Structure](#project-structure)
- [Contributing](#contributing)

---

## Features

### Core Protocol
| Feature | Description |
|---|---|
| Full BEP 3 | Piece selection, choking/unchoking, endgame mode |
| DHT (BEP 5) | Trackerless peer discovery via Kademlia DHT |
| Metadata Exchange (BEP 9/10) | Fetch `.torrent` metadata from peers via magnet links |
| PEX (BEP 11) | Decentralised peer exchange |
| Multi-tracker (BEP 12) | Announce to multiple trackers per torrent |
| UDP Tracker (BEP 15) | Lightweight tracker protocol |
| Compact Peers (BEP 23) | Compact peer list parsing |
| Magnet Links | Full magnet URI support without a `.torrent` file |
| UPnP | Automatic NAT port mapping |
| Encryption | Optional message stream encryption |

### Download Engine
- **Rarest-first piece selection** with random first-piece strategy to help seeding health
- **Endgame mode** — once every remaining block is requested, asks other peers for the same blocks (at most three per block) and cancels the losers
- **Token-bucket rate limiter** — precise per-torrent and global upload/download caps
- **Torrent versions** — v1 torrents and hybrids (v1 and v2 in one) work, both through their v1 half; a hybrid whose
  two file lists disagree is refused. A v2-only torrent or magnet link is refused before anything is written. The
  padding between the files of a hybrid is never stored or listed.
- **One writer per file** — a torrent keeps its files while it is paused, and after a restart. Another torrent that
  wants the same file is refused, also when it runs in a second PeerNexus process of the same user. Processes may seed
  the same complete files together. The claims are hashed paths in `~/.peernexus/claims`; those of a process that has
  ended no longer count. Other users, containers and computers are not seen.
- **Download queue** — `maxActiveDownloads`, `maxActiveSeeds` and `maxActiveTorrents` (0 = no limit); the rest show as Queued and start in priority order, which you can change (the interface, `POST /api/torrents/{hash}/queue`, `GET|PUT /api/settings/queue`)
- **Persistent state** — resumes incomplete downloads across restarts
- **Pause all / resume all** from the interface or the command palette

### Interfaces
- **Browser interface** — dashboard, torrent pages with Overview, Files, Peers and Trackers, shares, watch party, network check, settings, six themes, a command palette (Ctrl/Cmd+K) and drag and drop of .torrent files and links
  - Drop, paste or browse for multiple .torrent files in **Add torrent**. The queue holds up to 128 files of up to 4 MB each. Clipboard file support depends on the browser. Identical files are flagged even when renamed. **Choose files** checks the current torrent with the engine, which also catches torrents already in your downloads.
  - **Remove** skips one queued file. Starting or cancelling a selection moves to the next queued file. Closing the initial Add dialog keeps the queue and unfinished link in this tab until you reload or exit.
- **REST API** (port 8080) — programmatic control over downloads
- **WebSocket stream** (port 8081) — one JSON frame per event: `{"type":"stats",...}` per running torrent every second, `{"type":"state","hash","oldStatus","newStatus"}` when a torrent starts, completes, seeds or pauses, `{"type":"dht","nodes","queriesPerSecond","peers"}` while a DHT node runs, and `{"type":"torrent","event","hash"}` when a torrent is added or removed
- **Player** — plays a video or audio file while it downloads, with mpv; see [Watch while downloading](#watch-while-downloading)
- **Terminal UI** — lightweight TUI for headless environments
- **CLI** — scriptable command-line tools for automation

### Ops & Observability
- **Multi-stage Docker build** — Maven builder → minimal JRE 21 image, non-root user
- **Health endpoint** — `GET /api/stats` for container health checks
- **Metrics and diagnostics** — `GET /api/metrics` (JSON, or Prometheus text with `Accept: text/plain`) and `GET /api/diagnostics` (text dump; also Help → Save diagnostics and `debug dump`); the web password is never included
- **Rotating log file** — `logFile`, `logLevel`, `logMaxFileKB` and `logBackupCount` control the log; `GET /api/diagnostics` shows it
- **Structured logging** — configurable log level and file output
- **SBOM generation** — CycloneDX software bill of materials on every release
- **Security scanning** — CodeQL, OWASP Dependency-Check, Trivy, Gitleaks

---

## Architecture

```
+--------------------------------------------------------------------------+
|                            PeerNexus Runtime                             |
|                                                                          |
|  +--------------+   +--------------+   +----------------------------+    |
|  |   Browser    |   |   REST API   |   |     CLI / Terminal UI      |    |
|  |  interface   |   |  (port 8080) |   |     (stdin / stdout)       |    |
|  +------+-------+   +------+-------+   +-------------+--------------+    |
|         |                  |                          |                  |
|         +------------------+--------------------------+                  |
|                                    |                                     |
|                         +----------v----------+                          |
|                         |  TorrentSessionMgr  |                          |
|                         |  (multi-torrent hub)|                          |
|                         +----------+----------+                          |
|                                    |                                     |
|          +-------------------------+---------------------+               |
|          |                         |                     |               |
|  +-------v--------+    +-----------v------+   +---------v----------+     |
|  | TorrentSession |    | DownloadCoord.   |   |  PieceManager      |     |
|  | (per-torrent)  |    | RequestScheduler |   |  DiskManager       |     |
|  | ChokingMgr     |    | RateLimiter      |   |  StorageVerifier   |     |
|  | PeerScorer     |    | ConnectionLimiter|   |  BlockIndex        |     |
|  +-------+--------+    +-----------+------+   +---------+----------+     |
|          |                         |                     |               |
|          +-------------------------+---------------------+               |
|                                    |                                     |
|                         +----------v----------+                          |
|                         |   Peer Wire Layer   |                          |
|                         | Handshake  Bitfield |                          |
|                         | Request    Piece    |                          |
|                         | Extended Protocol   |                          |
|                         +----------+----------+                          |
|                                    |                                     |
|       +----------------------------+-------------------------+           |
|       |                            |                         |           |
|  +----v------+          +----------v-----+        +---------v-----+      |
|  |  Tracker  |          |   DHT Node     |        |  PEX Manager  |      |
|  | HTTP/UDP  |          | (BEP 5 / Kad.) |        |   (BEP 11)    |      |
|  +-----------+          +----------------+        +---------------+      |
|                                                                          |
|  +-----------------------------------------------------------------+     |
|  |                       Support Services                          |     |
|  |  EventBus  Persistence  Logging  UPnP / NAT-PMP / PCP           |     |
|  |  Encryption  Streaming  Download queue                          |     |
|  +-----------------------------------------------------------------+     |
+--------------------------------------------------------------------------+

Network Ports:
  TCP 6881  -->  Peer wire protocol (upload / download)
  UDP 6881  -->  DHT queries + UDP tracker announces
  TCP 8080  -->  REST API
  TCP 8081  -->  WebSocket stats
```

### Component Summary

| Package | Responsibility |
|---|---|
| `core` | Session lifecycle, choking, peer scoring, endgame, queue management |
| `peer` | Peer wire protocol — handshake, messages, connection state |
| `storage` | Piece validation, disk I/O, file mapping, block index |
| `tracker` | HTTP and UDP tracker announces and responses |
| `dht` | Kademlia DHT node, routing table, peer lookup |
| `scheduler` | Bandwidth limiter, choker, peer statistics |
| `app` | What the REST API shares with the settings: validation and saving of settings, blocklist import, file progress, torrent creation |
| `web` | REST endpoints, WebSocket broadcaster |
| `cli` | Command line: dispatch to the server and the commands (download, magnet, create, validate-torrent, debug) |
| `persistence` | Torrent state serialisation / deserialisation |
| `events` | Internal event bus (decoupled pub/sub) |
| `encryption` | Optional MSE/PE message stream encryption |
| `streaming` | Progressive playback via sequential piece selection |
| `metadata` | Torrent file creation, info-hash extraction |
| `parser` | Bencode encoder/decoder |

---

## Requirements

| Dependency | Minimum Version | Notes |
|---|---|---|
| JDK | 21 | OpenJDK or Eclipse Temurin recommended |
| Maven | 3.8 | Build tool |
| Docker | 20.10+ | Optional — only needed for Docker/integration tests |
| Docker Compose | v2 | Optional — staging environment |

> The interface is a web page, so any machine with a browser can use it; a server needs no display at all.

For desktop packages and bundled media tools, see the [installer guide](../packaging/README.md). For a local browser build, see [Run from source](../README.md#run-from-source).

## Building the Project

```bash
# Full build with tests
mvn clean verify

# Build without running tests (faster)
mvn clean package -DskipTests

# Build without integration tests only
mvn clean verify -DskipITs

# Build and generate coverage report
mvn clean verify jacoco:report

# Build and generate SBOM (CycloneDX)
mvn clean package cyclonedx:makeAggregateBom
```

The build produces:

```
target/
├── peernexus.jar        # Fat JAR — all dependencies bundled, ~50-80 MB
├── bom.xml                 # CycloneDX SBOM
└── site/jacoco/            # Coverage HTML report (after jacoco:report)
```

---

## Running the Application

### 1. Interface Mode

Started with no command, the program runs the server for this computer only (`--bind 127.0.0.1`) and opens the browser interface. Build the interface once (`cd ui && npm ci && npm run build`); the program finds it in a `ui` folder next to the jar or in `ui/dist` of a checkout, or in the folder named by `--ui-dir`.

```bash
java -jar target/peernexus.jar
```

The page asks for the web password. There is no default one: the first start makes a random password, prints it once in the terminal, and keeps only a salted hash of it (`webPasswordHash` in the settings file). Start with `--password <text>` (or set `PEERNEXUS_PASSWORD`, which keeps it out of the list of processes) to use a password of your own for that run (it is never written), or run `password reset` (on this computer, it needs the settings file) to get a new random one. The server refuses to start without a password while other computers can reach it (any `--bind` other than a loopback address, or none); `--password ""` is accepted only with `--bind 127.0.0.1`.

**With a custom config file:**
```bash
java -jar target/peernexus.jar --config /path/to/my-config.json
```

**With a custom download directory:**
```bash
java -jar target/peernexus.jar \
  --config config.json \
  -o /mnt/data/downloads
```

**With a different media stream port:**
```bash
java -jar target/peernexus.jar --stream-port 9000
```

The options only apply to this run; settings you save in the interface are written to the config file.

**With bandwidth limits:**
```bash
# Limit upload to 500 KB/s, download to 2000 KB/s
java -jar target/peernexus.jar \
  --max-upload 500 \
  --max-download 2000
```

---

### 2. Headless / Server Mode

Run without a display — suitable for servers, Docker containers, and CI.

```bash
java -jar target/peernexus.jar serve
```

`headless` is an alias for `serve`. The REST API listens on port **8080**, WebSocket stats on port **8081** and the media stream server on the stream port (default **8082**).

**Custom ports:**
```bash
java -jar target/peernexus.jar serve \
  --port 9090 \
  --ws-port 9091 \
  --stream-port 9092
```

**With JVM memory tuning (recommended for containers):**
```bash
java -XX:MaxRAMPercentage=75.0 \
     -XX:+UseG1GC \
     -jar target/peernexus.jar serve
```

**The browser interface.** Build `ui/` (`npm ci && npm run build`) and give the folder to the server; the page is then served at `/`, on the same address as the API, so it needs no cross-site permission:
```bash
java -jar target/peernexus.jar serve --ui-dir ui/dist --bind 127.0.0.1
# open http://127.0.0.1:8080/ and enter the web password
```
Each `serve` process needs exclusive use of its settings file and active state directory. If another process owns either one, close it or use a separate configuration and state directory. Saving a new state directory takes effect on restart. The running server keeps both original locks until shutdown. The files `<config>.server.lock` and `<stateDirectory>/.server.lock` can remain after exit. The operating system releases their locks automatically. Leave the files in place. These locks coordinate cooperating servers on filesystems that support locking. They do not reserve download destinations or prevent edits by other tools.

Stop the server before running `password reset` against its settings file. The `id`, `download`, `magnet`, `get`, `play` and `bench` commands also require an available state directory when they run independently. Settings saves check for changes on disk. If another editor has saved a change, restart to load it before retrying. An external editor that writes during the final file replacement can still race the server.

The settings page sends an optional `expected` object with `PUT /api/settings`. Its keys must match the edited fields and its values are the original values from `GET /api/settings`. A conflicting edit rejects the entire patch unless the requested value already matches. The draft stays visible. Revert discards the draft and reloads the current settings. Older clients that omit `expected` can still replace current values.

Within a running queue, the first torrent to open storage reserves all its payload names, including skipped files that may share pieces. Pausing or finishing keeps the reservation. Use a different folder for another torrent with the same filename. Removing the owner releases its reservation after shutdown. These reservations do not survive restart or protect against other processes.

The default OS link launcher looks for the owner of `config.json` in its working directory. The daemon registers a local listener under `config.json.handoff` so a saved profile change cannot redirect incoming links before restart. If the owner cannot accept a link, open the running window and retry. A successful handoff means a connected page queued the message or the browser opener started. It does not confirm a download. When no server owns the configuration or profile, the command can download directly.

`--bind 127.0.0.1` makes the REST API and the WebSocket reachable from this computer only. The API refuses a request that carries an `Origin` from another site (403), and the WebSocket needs the same password: the `Authorization` header from a program, or from a page the sub-protocol `pn-basic.<admin:password in base64url>` (a page cannot add a header to a WebSocket). Without the right password the upgrade is answered 401. A `.torrent` file chosen in the page is sent as `torrentBase64` in `POST /api/torrents` (4 MB at most) and kept in `<stateDirectory>/uploads`; `"chooseFiles": true` makes the torrent wait for `POST /api/torrents/{hash}/files/confirm`.

**Check the REST API:**
```bash
curl http://localhost:8080/api/stats
```

**REST API.** Every request except `/health` needs HTTP Basic authentication (the user name `admin` and the web password). Answers are JSON of the form `{"success": true, "data": ...}` or `{"success": false, "error": "..."}`; the two exceptions are noted below. Whatever the window can do, these endpoints can do too:

| Method | Path | What it does |
|--------|------|--------------|
| `GET` | `/health` | No password. `{"status": "ok", "subsystems": {...}}` with 200 while the REST API, WebSocket, stats ticker, stream server, peer listener and queue all run, 503 `degraded` otherwise |
| `GET` | `/api/stats` | Totals over all torrents |
| `GET` | `/api/torrents` | List torrents with state, progress, rates and `queuePosition`. A storage failure returns state `ERROR` with an `error` message. |
| `POST` | `/api/torrents` | Add with `{"input": "<file or magnet>", "outputDir": "<dir>"}`. An omitted or blank directory uses the configured download folder at submission. |
| `POST` | `/api/torrents/create` | Create a torrent: `{"source", "output", "trackers": [], "comment", "private", "pieceSize": "Auto (recommended)"}` |
| `POST` | `/api/torrents/pause-all` | Stop every running torrent |
| `POST` | `/api/torrents/resume-all` | Start every stopped torrent |
| `GET` | `/api/torrents/{hash}` | Returns `contentDirectory`, files, trackers and the piece map. The absolute path on the engine host starts as the chosen destination and can include a torrent root folder once storage opens. File entries include the original `index`, priority, progress and an optional `media` hint of `video` or `audio`. During file selection, `usableBytes` reports destination capacity available to the engine account or `spaceError` explains the failed check. Confirmation rechecks capacity. Existing data gets credit only after piece verification. |
| `DELETE` | `/api/torrents/{hash}` | Remove a torrent |
| `POST` | `/api/torrents/{hash}/start` | Start or resume |
| `POST` | `/api/torrents/{hash}/stop` | Stop |
| `POST` | `/api/torrents/{hash}/queue` | Move in the queue: `{"move": "top|bottom|up|down"}` |
| `GET` | `/api/torrents/{hash}/peers` | Connected peers |
| `GET` | `/api/torrents/{hash}/files/{index}/stream` | A file of a torrent that is still downloading, with HTTP Range support (also `HEAD`) |
| `POST` | `/api/torrents/{hash}/peers/ban` | Ban a literal IP across downloads with `{"ip": "203.0.113.9"}`. Returns connections `closed` and whether the ban was `saved` in `banlist.txt` under the state directory. A failed save leaves the ban active in memory. |
| `POST` | `/api/torrents/{hash}/peers/disconnect` | Drop one connection on this torrent with `{"ip":"203.0.113.10","port":6881}` from the peer list. Legacy `address` accepts IPv4:port or [IPv6]:port. A stale endpoint returns `disconnected: false`. |
| `POST` | `/api/torrents/{hash}/reveal` | Show the torrent's folder in the file manager, or with `{"index": n}` one of its files. Only from the computer that runs PeerNexus; nothing is ever opened with its own program. |
| `POST` | `/api/torrents/{hash}/files/confirm` | Confirm with `{"expected":"222","priorities":"302"}`. Each digit follows the original file index, with 0 skip, 1 low, 2 normal and 3 high. Both strings must cover every file, up to 500,000. A conflicting change returns 409. An empty body retains the earlier confirmation behavior. |
| `PUT` | `/api/torrents/{hash}/files/{index}` | File priority: `{"priority": "SKIP|LOW|NORMAL|HIGH"}` |
| `GET` | `/api/settings` | Every setting of the settings dialog |
| `PUT` | `/api/settings` | Change any of them (same validation as the dialog; nothing changes unless all are valid) |
| `GET` | `/api/settings/limits` | Speed limits in KB/s |
| `PUT` | `/api/settings/limits` | Change them |
| `GET` | `/api/settings/queue` | Queue limits |
| `PUT` | `/api/settings/queue` | Change them |
| `POST` | `/api/blocklist` | Import a blocklist file: `{"path": "<file>"}` |
| `GET` | `/api/shares` | Every share with status, peers, rates, availability and limits |
| `POST` | `/api/shares` | Share a file or folder below `sharedRoots`: `{"path": "...", "private": true, "expiresAt": "...", "maxCopies": 3}` |
| `GET` | `/api/shares/{hash}` | One share |
| `DELETE` | `/api/shares/{hash}` | Stop sharing and forget it (files stay) |
| `POST` | `/api/shares/{hash}/pause` | Stop serving, keep the share |
| `POST` | `/api/shares/{hash}/resume` | Serve again |
| `PUT` | `/api/shares/{hash}/terms` | Set when it stops: `{"expiresAt": "...", "maxCopies": 3}` |
| `POST` | `/api/shares/{hash}/export` | Write the `.torrent` of a public share to `{"target": "..."}` (below `sharedRoots`; 409 if the file exists or the share is private) |
| `GET` | `/api/player` | What the player is doing: state, position, duration, buffering with its percentage, the downloaded ranges and the audio and subtitle tracks |
| `POST` | `/api/player/play` | Send `{"hash": "...", "file": 0}` with the original file index. Known skipped files and ordinary non-media files return HTTP 409. For accepted requests, follow the player state for loading, playback and errors. |
| `POST` | `/api/player/pause` | Pause |
| `POST` | `/api/player/resume` | Go on playing |
| `POST` | `/api/player/stop` | Stop and close the player |
| `POST` | `/api/player/seek` | Go to a time: `{"positionMs": 83456, "play": true}`; with `play` it starts from there once that position's data is in |
| `POST` | `/api/player/speed` | `{"speed": 1.5}` (0.25 to 4) |
| `POST` | `/api/player/volume` | `{"percent": 80}` (0 to 130) or `{"muted": true}` |
| `POST` | `/api/player/audio` | Use an audio track: `{"id": 2}` |
| `POST` | `/api/player/subtitle` | Use a subtitle track: `{"id": 1}`, or `{"id": -1}` for none |
| `GET` | `/api/rooms` | The rooms this node is in, each with its members, its last messages and its invitation links |
| `POST` | `/api/rooms` | Make a room and host it: `{"name": "Movie night", "displayName": "Ada"}` (both optional); the answer has the links. With `"autoHost": true` also `"mode"`: `"internet"` (needs a relay) or `"local"` (this network only); a way that does not work is an error, never swapped for the other |
| `POST` | `/api/rooms/join` | Join a room: `{"link": "peernexus://room/...", "displayName": "Bea"}`; the link may also be a room code |
| `GET` | `/api/rooms/hosting` | How this node could host now: `{"relay", "relayConnected", "localAddress", "localProblem"}` |
| `GET` | `/api/rooms/{id}` | One room: members with presence and who the host is, and the last 100 chat lines and reactions |
| `DELETE` | `/api/rooms/{id}` | Leave a room (the host hands it to the member who has been there longest) |
| `POST` | `/api/rooms/{id}/say` | Send `{"text": "hello", "messageId": "draft-42"}` (up to 1000 bytes, five messages a second). The ID is optional. |
| `POST` | `/api/rooms/{id}/react` | React: `{"emoji": "🎉"}` |
| `POST` | `/api/rooms/{id}/code` | Make a short code for the invitation, good for ten minutes (host only); an earlier one ends |
| `DELETE` | `/api/rooms/{id}/code` | End the code now (host only) |
| `GET` | `/api/rooms/{id}/videos` | The videos in the downloads and shared folders, for the host to choose from (host only; the room never gets this list) |
| `POST` | `/api/rooms/{id}/watch/retry` | Open what the room watches again on this computer, after `error` in the watch state said why it failed |
| `GET` | `/api/rooms/{id}/ice` | The ICE servers for a call: TURN credentials that the room's relay mints for this room (an hour or so), or an empty list when its relay has no TURN server. No public STUN server is ever assumed |
| `POST` | `/api/rooms/{id}/moderate` | The host asks someone to mute, removes someone, or locks the room: `{"action": "mute", "nodeId": "..."}`, `"remove"` (the person is told and cannot come back while this node hosts), `{"action": "lock"}` (nobody new can come in; people who were in can come back) and `"unlock"`. Host only |
| `POST` | `/api/rooms/{id}/movie` | Share a video with the room (host only): `{"path": "/downloads/Film.mkv"}`, a video inside your downloads or shared folders. The page plays it and sends it to the others through the call server in three sizes. Answers `{"movie": {"name", "url", "mp4", "ffmpeg"}}` |
| `POST` | `/api/rooms/{id}/movie/subtitles` | Choose subtitles for the shared movie (host only): `{"path": "/downloads/Film.srt"}`, a `.srt` or `.vtt` file of up to 2 MB inside your downloads or shared folders. Answers `{"url": "/movie/<link>/subs.vtt"}`; the host's page sends the line that is on screen to the room, and each person can switch the subtitles off for themselves |
| `GET` | `/api/rooms/{id}/movie` | The movie this node shares with the room (host only), or `{"movie": null}` |
| `DELETE` | `/api/rooms/{id}/movie` | Stop sharing the movie (host only) |
| `GET` | `/api/rooms/{id}/sfu` | How to join the room's LiveKit server (calls with more than four people): `{"sfu": {"url", "token"}}` with a token the room's relay mints for this node and room, or `{"sfu": {}}` when the relay has none |
| `POST` | `/api/rooms/{id}/signal` | Send a call signal (WebRTC description or candidates, end to end encrypted like chat) to one member or all: `{"to": "<member id or *>", "data": "<text up to 60000 characters>"}`; members send it back as `{"type":"room","event":"signal","from":…,"data":…}` on the WebSocket |
| `GET` | `/api/rooms/{id}/watch` | What the room watches together: playing or not, the position, the speed, whether this node's clock is in step with the host's, and the policy |
| `POST` | `/api/rooms/{id}/watch` | Attach what the room watches (host only): `{"locator": "peernexus://s/...", "file": 0, "title": "Movie"}`; every member streams it |
| `POST` | `/api/rooms/{id}/watch/play` | Everyone plays, a moment from now (host only) |
| `POST` | `/api/rooms/{id}/watch/pause` | Everyone pauses (host only) |
| `POST` | `/api/rooms/{id}/watch/seek` | Everyone goes to a position: `{"positionMs": 600000}` (host only) |
| `POST` | `/api/rooms/{id}/watch/speed` | Everyone plays at a speed: `{"speed": 1.25}` (host only) |
| `POST` | `/api/rooms/{id}/watch/policy` | What the room does when somebody waits for data: `{"policy": "PAUSE_ROOM"}` or `"LAGGARD_CATCHES_UP"` (host only) |
| `POST` | `/api/rooms/{id}/watch/react` | React at the moment of the video (anybody in the room): `{"emoji": "😂"}`; whoever watches this video in this room later sees it at the same moment (the list is `reactions` in the watch state; kept while the room lasts) |
| `POST` | `/api/rooms/{id}/queue` | Suggest a video for the room's queue (anybody in the room): `{"locator": "peernexus://s/...", "file": 0, "title": "Movie"}`; the suggester's vote goes with it; at most 12 videos |
| `POST` | `/api/rooms/{id}/queue/{item}/vote` | Vote for a queued video, or take the vote back with `{"on": false}` (anybody in the room) |
| `POST` | `/api/rooms/{id}/queue/next` | Play the top voted video now: it is attached to the room and leaves the queue (host only; it also happens by itself when a video ends) |
| `DELETE` | `/api/rooms/{id}/queue/{item}` | Take a video out of the queue (host only) |
| `GET` | `/api/network` | How this computer can be reached (NAT, addresses, relay, what to expect); kept for a minute |
| `POST` | `/api/network/check` | Run that check again now |
| `GET` | `/api/metrics` | Counters, gauges and histograms; Prometheus text with `Accept: text/plain` |
| `GET` | `/api/diagnostics` | Text dump for bug reports (never contains the web password) |

Chat drafts stay in memory in the current tab for the last 16 rooms. During a send you can type the next message. Retry resubmits the original text with its original ID. Dismiss clears the retry prompt and leaves the current input intact. Copy any unsent text before reloading the tab. Browser guests connected directly to a relay can copy an unsent draft if the room closes.

For REST retries use a unique message ID of 1 to 64 ASCII letters, digits, underscores or hyphens. A running room remembers the last 512 successful identified submissions from this node. Reusing an ID with different text returns a conflict. Use a new ID to intentionally repeat a message. Acceptance means the local room accepted the send. It does not establish delivery to every participant. Rejoining, restarting the engine or exhausting the ID history ends duplicate protection.

A shared movie is played from `GET /movie/<link>` (the file, with Range requests) `GET /movie/<link>/subs.vtt` (the chosen subtitles as WebVTT), or `GET /movie/<link>/mp4?start=<seconds>` (what FFmpeg makes of it, for files a browser cannot play). These two need no password: the link is long and random, belongs to one room, works for 12 hours and ends when the host stops sharing. FFmpeg is found through the variable `PEERNEXUS_FFMPEG`, then next to the program, then the PATH.

The separate media stream server (`--stream-port`) serves `GET /stream/{infoHash}/{fileIndex}` for players. Port 8081 streams the WebSocket frames described above.


---

### 3. CLI Commands

Every command is `java -jar target/peernexus.jar <command> [options]`; `--help` lists them. A command that fails exits with a non-zero status (1 = the command failed, 2 = the command line is wrong).

#### Download a torrent file

```bash
java -jar target/peernexus.jar download <torrent-file> [output-dir]

# Examples
java -jar target/peernexus.jar download ubuntu.torrent
java -jar target/peernexus.jar download ubuntu.torrent /mnt/data/downloads
java -jar target/peernexus.jar download ubuntu.torrent ./out --max-download 1000
```

#### Download from a magnet link

```bash
java -jar target/peernexus.jar magnet <magnet-uri> [output-dir]

# Example
java -jar target/peernexus.jar magnet \
  "magnet:?xt=urn:btih:HASH&dn=Name&tr=udp%3A%2F%2Ftracker.example.com" \
  ./downloads
```

The default `dhtBootstrapNodes` list can use built-in fallback routers.
A different list uses only its own entries for bootstrap. Use `host:port`,
`IPv4:port` or `[IPv6]:port`. Names resolve when the node tries to join.
Duplicate endpoints are contacted once per attempt. An empty or entirely
invalid list in config.json provides no bootstrap destinations. Switch off
DHT to disable DHT traffic.

Custom lists keep their routing caches separate from the default `dht.state`
and from each other. A node can learn additional contacts from its routers
and other peers. A custom bootstrap list does not restrict later DHT traffic
to those addresses.

Applying DHT settings updates the running torrent and sender-record services.
Turning DHT off stops local sender publication and lookup. Records already
stored by other nodes can remain until they expire. Re-enabling DHT allows
the sender service to publish again without reconnecting the home relay.

#### Recovering after a connection loss

Once a torrent has its file list, losing all peers leaves the download active.
Peer discovery retries after 5, 10, 15 and then 30 seconds between rounds.
An address change or a long gap between checks can bring the next round
forward. Trackers still have their own minimum intervals. A waiting torrent
keeps its queue slot. Pause it to let a queued download start instead.

If a default stream read is still waiting after one minute and the download
has no connected peers, the engine allows up to three more minutes for the
pieces to arrive. A new seek can interrupt that wait. Player and browser
timeouts may be shorter. An explicitly configured read timeout still applies.

A failed magnet metadata request or a required network binding that became
unavailable can still require **Resume**. Restore the required network first.

#### Linux headless mode in a WireGuard namespace

Use this opt-in launcher if you already run a dedicated Linux network namespace
with an IPv4 WireGuard tunnel. It requires Python 3, iproute2, Java 21 and
the engine JAR. Run it as an unprivileged account **inside the namespace**.
Replace the example interface and address with yours.

```sh
python3 scripts/vpn-run.py wg0 192.0.2.9 target/peernexus.jar serve --bind 127.0.0.1
```

The launcher checks that loopback and the chosen WireGuard interface are up,
that no other interfaces exist, and that the main IPv4 table has a default
route through the tunnel. The tunnel must already be configured with its
underlying transport outside the namespace. The launcher creates no tunnel,
routes or firewall rules. Access the loopback API from the same namespace.

- Keep the namespace dedicated for the entire run. Its lack of any second
  external interface prevents fallback. An administrator adding another
  network path breaks this isolation. The engine checks the route when
  dialing and during session monitoring. These checks cannot enforce
  firewall policy or detect a silent VPN endpoint with an intact route.
- JVM hostname resolution uses [vpn-hosts](../scripts/vpn-hosts), which
  lists only localhost. Use numeric destinations or a reachable numeric
  HTTP tracker proxy for named trackers. Direct hostname-based services,
  including public DHT bootstrap names, may be unavailable. Configure
  numeric bootstrap nodes or turn DHT off.
- If the default route disappears, restore it and choose **Resume**.
  An interface change may require restarting the launcher. This mode is
  specific to Linux and does not change desktop or Windows networking.

#### Peer TCP source and tracker proxy

To bind outbound **torrent peer TCP** connections to an assigned local IP,
set `PEERNEXUS_PEER_TCP_SOURCE` to a numeric IPv4 or IPv6 address before
starting the engine. Use TCP or Auto. Auto disables uTP fallback for these
connections. Both magnet metadata and payload connections need matching
address families. Wildcard, multicast and link-local addresses are rejected.
If the address disappears, restore it and choose **Resume**. Restart the
engine after changing the variable.

PeerNexus checks the interface index during a run, including while it waits
for metadata, a retry or your file selection. If the address moves to another
interface, review your network before resuming. By default a new run accepts
the current interface. To require a specific interface across retries, also
set `PEERNEXUS_PEER_TCP_INTERFACE` to its exact Java network interface name
(for example `tun0` on Linux). This requires `PEERNEXUS_PEER_TCP_SOURCE`.
Restart the engine after changing either setting.

These settings check the local address and its owning interface. The operating system still
chooses the route. It is not a VPN kill switch and does not bind incoming
listeners, trackers, DNS, DHT, LAN discovery, relay or hole-punch traffic.

To route **tracker requests only** through an HTTP forward proxy, set
`PEERNEXUS_TRACKER_PROXY=http://127.0.0.1:3128` in the engine environment
before launch. Replace the example with a trusted numeric address and port.
Bracket IPv6 addresses. Credentials and proxy hostnames are unsupported.
Unset the variable to restore default networking. An empty or invalid value
blocks announces. Restart the engine after changing the variable.

HTTP requests go through the proxy, which can read the full HTTP request.
HTTPS uses CONNECT. If the proxy is unavailable, restore it and retry the
announce. UDP trackers are disabled while this option is set. Use a torrent
with a working HTTP or HTTPS tracker. Peer connections, DHT, local discovery,
relays and other services can still use direct connections. This option
does not enforce a VPN or hide your address from the swarm.

HTTP trackers can redirect up to three times within the same origin. If a tracker
moves to a different host, scheme or port, obtain the current announce URL from
its operator. Peer entries in dictionary responses must contain numeric IP
addresses. PeerNexus still resolves configured tracker hostnames.

UDP announces negotiate a connection ID on each new socket. Replies must match
the selected endpoint and transaction. IPv4 and IPv6 tracker replies use
different compact peer widths. Tracker discovery logs and benchmark timelines
identify the origin only. The tracker transport and authenticated tracker view
still use full URLs, which can contain private access keys.

A magnet with tracker URLs uses those trackers to find metadata peers. Until
the metadata confirms the torrent is public, PeerNexus holds back DHT and
local discovery. If the trackers are offline, use the original `.torrent`
file or wait for a tracker to return. A magnet without trackers can use
public discovery when enabled. That can reveal the hash to public trackers,
DHT nodes or nearby clients **before** the private flag is known. Use the
original `.torrent` for private content. If a trackerless magnet turns out
to be private, PeerNexus stops before downloading payload and asks for
the original file. The download list remembers that restriction across
restarts. Removing the entry also removes its saved restriction.
PeerNexus accepts up to 16 MiB of metadata from peers.

#### Download a share link

```bash
java -jar target/peernexus.jar get <link> [output-dir]
```

The link is a `peernexus://s/...` link, the same link behind `https://<relay>/s/...`, or a magnet link. The same link
can be sent to the REST API: `POST /api/torrents` with `{"link": "...", "outputDir": "..."}`.

Every path to the sender is tried at the same time: the addresses in the link, a session through the link's relay
(or, when that relay is gone, the relay in the sender's record in the DHT), and a direct connection punched through both
routers. The first that finishes its encrypted handshake carries the transfer, and a direct connection that opens later
takes over without restarting it. The command prints `Connected to the sender via relay` (or `LAN`, `direct IPv6`,
`direct IPv4`, `punched`) as the path changes; the peer list of the interface and the `via` field of `GET /api/peers` show the
same. Without a relay in the link, a sender that cannot be reached directly is reported as "Can't reach the sender"
after about half a minute rather than waited for.

#### Share a file or folder

```bash
java -jar target/peernexus.jar share <file-or-folder>
java -jar target/peernexus.jar share --private <file-or-folder>
```

Prints the link to send and serves the share until you press Ctrl+C. Put the address of a relay you run (see
[Running a relay](#running-a-relay)) under `relays` in `config.json` first, or the link only works where the other side
can reach this computer directly. [docs/first-real-test.md](../docs/first-real-test.md) walks through a first transfer
between two networks.

With `--private` the content is encrypted before it is shared: each file is split into 64 KiB chunks, encrypted with
AES-256-GCM under a key derived (HKDF-SHA256) from a random 256-bit share key, and an encrypted copy is kept in the state
directory under `private/` (it needs as much free disk space as the content; the command checks first). The key is part
of the link (`k=`) and is written nowhere else: not to the DHT, not to a relay, tracker or log. A private share is
announced to nobody (no DHT, no peer exchange, no local-network announcement, no tracker), so it is found only through
the link. The receiving side decrypts when the download completes, checking every chunk: a wrong or incomplete link or
changed data gives an error and no output. `get` writes the decrypted content to the download folder and removes the
encrypted copy. Anyone holding the whole link can read the share, so send it the way you would send a password.

#### My shares

```bash
java -jar target/peernexus.jar shares
java -jar target/peernexus.jar shares --json
```

Lists what this node shares: status (sharing, paused, expired, content changed), size, how many recipients finished,
and any limit. Shares are kept across restarts. In the interface the same list is the Shares page, with
pause, resume and remove, each connected recipient with how it is connected, and "safe to go offline" once a
recipient holds a whole copy. A share can stop by itself at a date or after a number of recipients finished
(`PUT /api/shares/{hash}/terms`). Removing a share never touches your files.

Headless: `POST /api/shares` with `{"path": "..."}` shares a file or folder, but only below the folders listed under
`sharedRoots` in `config.json` (empty means the API cannot share anything; paths are resolved first, so `..` and
symbolic links cannot leave a root).

#### Check how this computer can be reached

```bash
java -jar target/peernexus.jar doctor
java -jar target/peernexus.jar doctor --json
java -jar target/peernexus.jar doctor --report peernexus-report.zip
```

Reports IPv4 and IPv6 availability, the public addresses the relay sees, the NAT type (cone or symmetric, told apart
with two relays), whether the router opened a port (UPnP, NAT-PMP, PCP), whether a carrier-grade NAT or a second router
is likely, the relay and how long it takes to answer, and what to expect: "Direct connections likely" or "Will use relay
for most peers". The same report is `GET /api/network` (`POST /api/network/check` to run it again), and the Network
item of the Tools menu, which also puts a one-line summary in the status bar. `--report <file.zip>` writes a bundle to
attach to a bug report: the check, the version and system, the connection settings and the last 400 log lines, with
share links, keys, passwords, the last part of IP addresses, node ids and your home folder removed.

#### Create a torrent file

```bash
java -jar target/peernexus.jar create <source-dir> <output.torrent> [announce-url]

# Minimal
java -jar target/peernexus.jar create ./my-files output.torrent

# With tracker and options
java -jar target/peernexus.jar create ./my-files output.torrent \
  http://tracker.example.com/announce \
  --add-tracker udp://tracker2.example.com:1337/announce \
  --comment "My release" \
  --piece-size 524288 \
  --private

# Force overwrite existing output file
java -jar target/peernexus.jar create ./my-files output.torrent -f
```

#### Validate a torrent file

```bash
java -jar target/peernexus.jar validate-torrent <torrent-file>

# Example
java -jar target/peernexus.jar validate-torrent ubuntu.torrent
```

#### Check what a tracker answers

```bash
java -jar target/peernexus.jar debug announce <torrent-file> --tracker http://tracker.example.com/announce
```

To collect what a bug report needs (system, settings, log tail; the web password is never included):

```bash
java -jar target/peernexus.jar debug dump --output diagnostics
```

---

### 4. Docker

#### Build the image

```bash
# Standard build
docker build -f docker/Dockerfile -t peernexus:latest .

# With a specific version tag
docker build -f docker/Dockerfile -t peernexus:1.0.0 .

# Rebuild without cache
docker build --no-cache -f docker/Dockerfile -t peernexus:latest .
```

#### Run the container

**Minimal (ephemeral, no persistence):**
```bash
docker run -d \
  -p 8080:8080 \
  -p 8081:8081 \
  -p 6881:6881 \
  -p 6881:6881/udp \
  peernexus:latest
```

**With persistent volumes (recommended):**
```bash
docker run -d \
  --name peernexus \
  -p 8080:8080 \
  -p 8081:8081 \
  -p 6881:6881 \
  -p 6881:6881/udp \
  -v peernexus-downloads:/app/downloads \
  -v peernexus-state:/app/state \
  -v peernexus-logs:/app/logs \
  peernexus:latest
```

**With a custom config file:**
```bash
docker run -d \
  --name peernexus \
  -p 8080:8080 \
  -p 6881:6881/udp \
  -v $(pwd)/config.json:/app/config.json:ro \
  -v peernexus-downloads:/app/downloads \
  -v peernexus-state:/app/state \
  peernexus:latest
```

**With resource limits:**
```bash
docker run -d \
  --name peernexus \
  --memory=512m \
  --cpus=1.0 \
  -p 8080:8080 \
  -p 6881:6881/udp \
  -e JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -Djava.awt.headless=true" \
  -v peernexus-downloads:/app/downloads \
  -v peernexus-state:/app/state \
  peernexus:latest
```

#### Useful Docker commands

```bash
# Check health
docker inspect --format='{{.State.Health.Status}}' peernexus
curl http://localhost:8080/api/stats

# View logs
docker logs peernexus
docker logs -f peernexus          # follow
docker logs --tail 100 peernexus  # last 100 lines

# Open a shell inside the container
docker exec -it peernexus /bin/sh

# Stop / start / restart
docker stop peernexus
docker start peernexus
docker restart peernexus

# Remove container (preserves named volumes)
docker rm -f peernexus

# Remove container AND volumes
docker rm -f peernexus
docker volume rm peernexus-downloads peernexus-state peernexus-logs
```

#### Environment variables

| Variable | Default | Description |
|---|---|---|
| `JAVA_OPTS` | `-XX:MaxRAMPercentage=75.0 -Djava.awt.headless=true` | JVM flags passed to the process |

#### Exposed ports

| Port | Protocol | Purpose |
|---|---|---|
| `6881` | TCP | BitTorrent peer wire protocol |
| `6881` | UDP | DHT queries + UDP tracker |
| `8080` | TCP | REST API |
| `8081` | TCP | WebSocket stats |
| `8082` | TCP | Media stream server (`streamPort`); listens on 127.0.0.1 only, so a Docker port mapping does not reach it |

---

### 5. Docker Compose (Staging)

A production-like staging environment is provided via `docker-compose.staging.yml`.

```bash
# Start staging
IMAGE_TAG=peernexus:latest docker compose -f docker-compose.staging.yml up -d

# Check status
docker compose -f docker-compose.staging.yml ps

# View logs
docker compose -f docker-compose.staging.yml logs -f

# Stop
docker compose -f docker-compose.staging.yml down

# Stop and remove volumes
docker compose -f docker-compose.staging.yml down -v
```

The staging compose file pre-configures:
- JSON log driver with rotation (10 MB max, 3 files)
- Health check every 15 s (30 s grace period, 5 retries)
- CPU limit: 1.0 core, memory limit: 512 MB
- Named volumes: `staging-downloads`, `staging-state`, `staging-logs`

---

## Watch while downloading

Play a video or audio file while it is still downloading. Playback starts as soon as the first pieces are in; a seek
moves the download to the new position at once; and an MP4 whose index (`moov`) is at the end of the file gets its last
pieces first, so it can start at all.

```bash
java -jar target/peernexus.jar play <link>
java -jar target/peernexus.jar play <link> --file 2
```

Instead of a link you can give the hash of a download this node already has, a `.torrent` file, or a file on this
computer. `--file N` plays the Nth file (1 is the first); without it the biggest video or audio file is played. While it
plays, the command prints
"Buffering N%" (the share of the pieces needed next that have arrived) when it has to wait for data.

**Which player.** PeerNexus drives [mpv](https://mpv.io) as a separate program over its JSON IPC (a named pipe on
Windows, a Unix socket elsewhere), so it plays MKV, MP4, WebM, AVI, HEVC, AV1 and audio files with their embedded
subtitle and audio tracks. mpv is found in this order: the `PEERNEXUS_MPV` environment variable, an `mpv` folder next to
the application (where the installers put it), then the PATH (on macOS also Homebrew). mpv is a separate program that is
never linked into PeerNexus, so its GPL does not reach this code. If mpv is not found, PeerNexus says so and how to
install it (`apt install mpv`, `brew install mpv`, or `winget install mpv`).

**Subtitles and audio.** Embedded tracks are listed and selectable. A `.srt`, `.ass`, `.ssa`, `.vtt` or `.sub` file in
the same torrent (next to the video or in a `Subs` folder) is offered automatically, and a subtitle file from your
computer can be added.

**Where the picture appears.** mpv opens its own window, with its own on-screen controls. Embedding the picture in the
PeerNexus page (`--wid`) is not done by default: it cannot be checked without a screen.

**From a program.** The REST API starts playback and reads its state; see `/api/player` in the endpoint list above.

## Watch parties: rooms

On the desktop, open **Watch Party** and select **Create the room**. With no configured web relay,
PeerNexus starts a temporary listener on a private IPv4 address, preferring Wi-Fi. Keep the host connected.
Choose **Copy invite** and send the private link to friends on the same network. Each friend opens the
invite in PeerNexus and selects **Join**. Everyone selects **Join the call** before the host shares a screen
or sends a movie from a downloads or shared folder. Guest Wi-Fi isolation can prevent devices from connecting.
A direct call sends one copy of the movie per viewer, so the host needs enough upload bandwidth.

For different networks, use **Friends on another network** and enter a reachable PeerNexus relay
such as `wss://relay.example.org/relay` using your own host name. A configured web relay is used automatically.
An invite contains the room key. Send it privately. Browser-only guests require a relay with LiveKit for media.
The desktop POST requests opt into automatic hosting with `autoHost` and invitation routing with `useInviteRelay`.

The CLI uses configured relays for hosting.

```bash
java -jar target/peernexus.jar room create --name "Movie night" --as Ada
java -jar target/peernexus.jar room join <link> --as Bea
java -jar target/peernexus.jar room say <link> "running ten minutes late"
java -jar target/peernexus.jar room leave <link> --password <text>
```

`room create` prints two links for the same room: `peernexus://room/<id>?n=...&r=...&k=...` and
`https://<relay>/r/<id>#n=...&r=...&k=...`. In the https form everything after `#` stays in the browser and is never
sent to the relay that serves the page. Then it shows the chat: type a line to say it, `/react <emoji>`, `/members`,
`/link` and `/leave` (or Ctrl+D). `room say` joins, says one thing and leaves, for scripts. `room leave` asks the program that is running (`serve`, on this computer, at `--port` or the `webPort` setting) to leave a room, by its link or id; it needs the web password (`--password`, or the `PEERNEXUS_PASSWORD` variable). A node with no relay of its
own joins through the relay named in the link. Making a room from the CLI needs a relay with a web address (`ws://` or `wss://`)
under `relays` in the settings, because a raw TCP relay cannot be named in a link.

**Joining from a browser, with nothing installed.** The web link opens a page that the relay itself serves
(`https://<relay>/r/<id>`): enter a name and you are a guest in the room, in the browser: members, chat, reactions, the
call (camera and microphone) and the video or screen the host shares, with its subtitles. The page does the encrypted
connection and the signed, sealed room messages itself (code in `ui/src/guest/`, built by `npm run build:guest` and
included in the jar and in the relay's Docker image), so the room key, which is after the `#`, never reaches the relay,
and no file is downloaded to the guest's computer. Calls and shared videos need the relay's call server (LiveKit, see
`deploy/relay/`): the apps move the call there as soon as a guest is in it. Without one the guest still has chat,
reactions and members, and the page says why there is no video. Tested in Chromium; Firefox and Safari use the same
standard browser APIs but are not part of the tests yet.

**Privacy.** Every message is sealed with the room key (AES-256-GCM) that is in the link, and signed with the sender's
node key, so the host and the relay can neither read a message nor write one in somebody's name; a member who knows the
key still cannot speak for another member. The connection to the host is a second layer: the same Noise handshake as
other PeerNexus connections, with the host's NodeId from the link. Anyone who has the whole link can join, so share it
as you would a key. The relay sees which two nodes talk and how much, not what.

**Limits.** At most 32 members, a chat message up to 1000 bytes, a reaction up to 32 bytes, a name up to 40 bytes, five
messages a second per member (a burst of ten); a member that sends faster is told to slow down and the rest is dropped.

**Room codes.** The host can make a code such as `K7QF-2MXA-7TRC@relay.example.net` to read out loud instead of sending the
link. The invitation is sealed with a key made from the code before it goes to the relay, so the relay cannot read it. A
code works for ten minutes, ends when the host ends it, leaves or hands the room over, and stops working after eight wrong
guesses. The part after `@` may be left out when the other person uses the same relay. A locked room stays locked for
somebody with a code, and the name of a room never opens it.

**Handing the room over.** The host can ask a member to take over. Nothing changes until that person agrees; the offer ends
after a minute, and the host can take it back. The first host stays as a member, and the lock and the list of removed people
go along. A guest in a plain browser cannot host, so its page declines.

**Leaving and losing the host.** A member who loses its connection is shown as away and keeps its place for a minute
if it comes back. In a room on a relay, a host that leaves names the member who has been there longest as the next host; when
it disappears, every member tries the old host for a few seconds and then the others in the same order, so they agree
without talking to each other. Everyone who is still there stays; the invitation of the room now names the new host.
If two groups of members lose each other at the same time, each may end up with a host of its own; the room does not
repair that.

A party on the local network runs on the host's computer. It ends for everyone when the host leaves, and about a minute
after that computer can no longer be reached. To let it go on, hand it over first: it then moves to the next host's
computer with a new invitation, and browser guests have to open that one.

**From a program.** The REST API makes, joins and drives rooms (see `/api/rooms` above), and everything that happens
arrives on the WebSocket as `{"type": "room", "room": "<id>", "event": "chat" | "reaction" | "joined" | "left" | "away" |
"back" | "host" | "offer" | "locked" | "unlocked" | "reconnecting" | "reconnected" | "notice" | "closed", ...}`.

## Measuring speed

`bench` downloads a torrent for a fixed time and prints what happened from the inside: when the first peer and the first
piece came, how many peers were connected after 5, 10, 30 and 60 seconds, the rate, the request queue per peer, and what
the trackers, the DHT and the connection attempts did.

```bash
java -jar peernexus.jar bench ubuntu-24.04.5-live-server-amd64.iso.torrent --seconds 120 --csv bench.csv --timeline timeline.csv
```

`scripts/bench/bench.py` runs PeerNexus and qBittorrent-nox one after the other in Docker, each cold, on the same torrent,
and measures both from the outside (peers and bytes, CPU and memory as Docker reports them); `scripts/bench/summarize.py`
turns the files into a table. It uses the real internet, so it is never part of `mvn verify`. Use only legal public
torrents (for example the Ubuntu, Debian or Fedora ISOs). Results are in `docs/bench/`.

## Share files with anyone

PeerNexus can send a file or folder to someone who has nothing installed but PeerNexus and a link. No account, no
upload to a server: the receiver downloads straight from your computer.

### How it works

1. You run `peernexus share <path>` (or the Shares page of the interface). The content is hashed and a
   link is printed: `peernexus://s/...`.
2. You send the link any way you like (chat, e-mail). The link holds your node's identity, your addresses, the relay
   you use, and the hash of the content.
3. The receiver opens the link (`peernexus get <link>`, or pastes it into Open Link, or clicks it once the link handler
   is registered, see [packaging/README.md](../packaging/README.md)). Every way of reaching you is tried at the same
   time: your addresses in the link, a session through your relay, and a direct connection punched through both
   routers. The first one to finish its encrypted handshake carries the transfer; a direct connection that opens later
   takes over without restarting it.
4. Everything between the two computers is encrypted (Noise, bound to the node identity in the link), and every piece
   is checked against the hash. A relay forwards frames it cannot read.

### What the sender must do

- **Keep PeerNexus running** until the receiver has all of it. The interface says "safe to go offline" when
  at least one recipient holds a complete copy and others can fetch from them.
- **Set a relay** (`"relays": [...]` in `config.json`, see [Running a relay](#running-a-relay)) unless the receiver can
  reach you directly. Without one the link works on the same network and where your router lets connections in
  (UPnP/NAT-PMP, IPv6, a port forward). Run `peernexus doctor` to see which case you are in before you send anything.
- Send the **whole** link.

### Public and private shares

| | Public (default) | Private (`share --private`) |
|---|---|---|
| Content on the wire | encrypted by the connection | encrypted by the connection **and** AES-256-GCM under a key that is only in the link |
| Found through | the link; the DHT and local network may also find the swarm by its hash | the link only; never announced to the DHT, peers, local network or a tracker |
| Cost to the sender | none | an encrypted copy on disk (needs as much free space as the content) |
| If the link leaks | anyone with it can download | anyone with the whole link can download and decrypt |
| Playing a video while it downloads | yes | yes: the player asks for a range, and only the encrypted chunks that hold it are fetched, checked and decrypted |
| A piece that goes bad on the recipient's disk | fetched again | fetched again (up to three times) when a chunk will not decrypt; if the pieces on disk are fine the sender's copy itself is damaged and the error says so |

### The "via" labels

While a transfer runs `get` prints, and the peer list shows, how the sender is being reached:

| via | Meaning |
|---|---|
| LAN | the same local network |
| direct IPv6 / direct IPv4 | a direct connection over the internet |
| punched | a direct connection opened through both routers with the relay's help |
| relay | everything goes through the relay: slower, limited by the relay's bandwidth settings |

### Limits

- A share link names one sender. If that computer is off and nobody else has the data, the link does nothing.
- Networks that allow only web traffic (some colleges and offices) can still use a relay on port 443 (`https://`); a
  network that blocks everything but an allow-list of sites cannot be crossed at all.
- A relay's speed is capped by its settings (default 25 Mbit/s per node, enough for a video stream); most transfers move to a direct connection.
- An expired or paused share (My shares) refuses new downloads; removing a share never deletes your files. On the
  Shares page the "Stops after" box and the "Copies" number set when a share ends; they apply to new shares and,
  with "Set limits", to the one selected.

## Running a relay

A relay lets two computers that cannot reach each other directly (home routers, company firewalls, mobile networks)
exchange a share. It **stores no files and sees no file names or share hashes**: both sides connect out to it, it
checks that each one owns the NodeId it claims (an Ed25519 signature over a challenge it issues), and then forwards
opaque, already encrypted frames between two authenticated PeerNexus nodes. It does not forward for strangers. PeerNexus ships
**no relay address**; you run one (a small free-tier VM is enough) or use one someone gave you, and put its address
in `relays` in `config.json`. Without a relay, links still work on the same network and wherever the other side can
reach you directly.

### Start one

```bash
# Docker (the image's command is `peernexus`)
docker run -d --name relay --restart unless-stopped \
  -p 7700:7700 -p 7700:7700/udp -p 7701:7701 \
  peernexus relay

# or from the jar
java -jar peernexus.jar relay --tcp-port 7700 --http-port 7701
```

| Port | Used for |
|---|---|
| 7700/tcp | nodes keep one outbound connection here |
| 7700/udp | "which address do you see me at" (address discovery) |
| 7701/tcp | `GET /healthz` and `GET /metrics` (Prometheus); keep this one private |
| `--ws-port` (443) | the same service over WebSocket, for networks that only let web traffic out |

Settings come from a JSON file (`--config relay.json`), then from `PEERNEXUS_RELAY_*` environment variables, then
from the options; the last one wins. A misspelled name or an unusable value stops the relay with a message that names
it.

| Setting (file / option) | Environment variable | Default | Meaning |
|---|---|---|---|
| `bind` / `--bind` | `PEERNEXUS_RELAY_BIND` | `0.0.0.0` | address to listen on |
| `tcpPort`, `udpPort`, `httpPort` | `PEERNEXUS_RELAY_TCP_PORT` ... | 7700, 7700, 7701 | ports |
| `webSocketPort` / `--ws-port` | `PEERNEXUS_RELAY_WEB_SOCKET_PORT` | off | WebSocket port, `0` = any free port |
| `tlsKeystore` / `--tls-keystore` | `PEERNEXUS_RELAY_TLS_KEYSTORE` | none | PKCS12 file; without it the WebSocket port speaks plain `ws://` |
| `tlsKeystorePassword` | `PEERNEXUS_RELAY_TLS_KEYSTORE_PASSWORD` | | keep it in the environment, not in a file |
| `trustForwardedFor` | `PEERNEXUS_RELAY_TRUST_FORWARDED_FOR` | false | believe `X-Forwarded-For` (only behind your own front-end web server) |
| `nodeKbps`, `globalKbps` | `PEERNEXUS_RELAY_NODE_KBPS`, `..._GLOBAL_KBPS` | 25000, 100000 | bandwidth per node and in total, in kilobits per second (0 = unlimited) |
| `sessionMb` | `PEERNEXUS_RELAY_SESSION_MB` | 4096 | most one relayed connection may carry |
| `maxSessionsPerNode`, `maxSessionsGlobal` | `..._MAX_SESSIONS_PER_NODE`, `..._MAX_SESSIONS_GLOBAL` | 16, 2000 | open connections |
| `idleSeconds` | `PEERNEXUS_RELAY_IDLE_SECONDS` | 120 | a silent connection is closed |
| `registrationsPerIpPerMinute`, `connectsPerIpPerMinute` | `..._REGISTRATIONS_PER_IP_PER_MINUTE`, `..._CONNECTS_PER_IP_PER_MINUTE` | 30, 60 | per-address rate limits |
| `queueFrames` | `PEERNEXUS_RELAY_QUEUE_FRAMES` | 64 | frames waiting for a slow node; beyond it the sender is paused |
| `turnSecret` | `PEERNEXUS_RELAY_TURN_SECRET` | none | the secret shared with a coturn server (`use-auth-secret`); with `turnUrls` it makes `GET /turn/<room>` hand out time-limited TURN credentials for that room |
| `turnUrls` | `PEERNEXUS_RELAY_TURN_URLS` | none | comma-separated `turn:`/`turns:` addresses of that server, for example `turn:turn.example.org:3478,turns:turn.example.org:5349` |
| `turnTtlSeconds` | `PEERNEXUS_RELAY_TURN_TTL_SECONDS` | 3600 | how long a credential works (60 to 86400) |
| `liveKitUrl`, `liveKitKey`, `liveKitSecret` | `PEERNEXUS_RELAY_LIVE_KIT_URL`, `..._KEY`, `..._SECRET` | none | a LiveKit server for calls with many people: the `ws://`/`wss://` address browsers use, and the API key and secret (32 characters or more) it shares with the relay; the relay hands each room member a token for `GET /livekit/<room>/<node>` |
| `guestDirectory` | `PEERNEXUS_RELAY_GUEST_DIRECTORY` | the page in the jar | the folder of the page that browsers open from a room link (`https://<relay>/r/<room>#...`): `guest.html` and the files it loads; the page speaks the room's protocol itself, the relay only serves it |

A node that asks to be connected to another one that is unknown, offline or unwilling always gets the same
"unavailable" answer, so the relay cannot be used to find out who is online or what they share. When the relay stops
(`docker stop`, SIGTERM) it first tells every node to reconnect to a backup relay.

### A free certificate for port 443 (Let's Encrypt through Caddy)

Point a DNS name at the VM, then let [Caddy](https://caddyserver.com) get and renew the certificate and pass
WebSocket traffic to the relay's plain WebSocket port:

```bash
# the relay: plain ws:// on localhost only, behind the web server
docker run -d --name relay --restart unless-stopped --network host \
  -e PEERNEXUS_RELAY_WEB_SOCKET_PORT=8443 -e PEERNEXUS_RELAY_BIND=127.0.0.1 \
  -e PEERNEXUS_RELAY_TRUST_FORWARDED_FOR=true peernexus relay
```

Then give Caddy [`deploy/relay/Caddyfile`](../deploy/relay/Caddyfile) (replace the name in it with yours): it fetches and
renews the Let's Encrypt certificate by itself and passes `/relay` to the relay on `127.0.0.1:8443`.

Nodes then use `"relays": ["https://relay.example.org"]`. (Caddy replaces any `X-Forwarded-For` a
client sends, which is why `trustForwardedFor` is safe only when nothing but Caddy can reach that port.) With the
relay bound to `127.0.0.1` the raw TCP port is not reachable from outside; if you also want nodes to use `tcp://`, run
a second relay process without `--bind`, or bind to the public address and let Caddy use `127.0.0.1` through a port
mapping. To terminate TLS in the relay instead, create a PKCS12 file from the certificate and give it with
`--tls-keystore` and `PEERNEXUS_RELAY_TLS_KEYSTORE_PASSWORD`.

### One command: Docker Compose with Caddy on 443

[`deploy/relay/docker-compose.yml`](../deploy/relay/docker-compose.yml) runs the relay and Caddy together (Caddy gets and
renews the certificate). On a VM with Docker:

```bash
git clone <this repository> && cd PeerNexus/deploy/relay
sed -i 's/relay.example.org/your.dns.name/' Caddyfile.compose
cp relay.env.example relay.env        # set the bandwidth caps you can afford
docker compose up -d
```

Open **443/tcp**, **80/tcp** (certificate challenge), **7700/tcp** and **7700/udp** in the machine's firewall; keep 7701
(metrics) and 8443 (the relay's WebSocket port, reachable by Caddy only) closed. Without Docker use the systemd unit
[`peernexus-relay.service`](../deploy/relay/peernexus-relay.service). Before announcing the address, go through
[`deploy/relay/HARDENING.md`](../deploy/relay/HARDENING.md).

**Resources.** The relay needs little CPU and about 256-512 MB of memory for a few hundred nodes. What you pay for is
bandwidth: every relayed byte is received and sent, so a 100 000 kbit/s total cap can use roughly 1 TB a day in each
direction (the per-node cap of 25 000 kbit/s is about 270 GB a day for one busy node). Set `PEERNEXUS_RELAY_GLOBAL_KBPS` to what your allowance can carry.

### Parties across the internet: what to run, and how to check it

A person far away needs three things from the relay's machine. Only the first is always needed.

| What | Why | How |
|---|---|---|
| the relay | carries the room, its messages and the invitation page | `docker-compose.yml`, above |
| a TURN server | carries voice and video between two networks that cannot reach each other directly | add `docker-compose.turn.yml` |
| a LiveKit server | calls of more than four people, and guests who only have a browser | add `docker-compose.livekit.yml` |

[`install.sh`](../deploy/relay/install.sh) sets up all three and makes the secrets on that machine; nothing secret is in this
repository. The movie is never stored on the server: it only passes through.

To try it without a server or a public address:

1. The relay with a certificate of your own: follow the comment at the top of
   [`docker-compose.local.yml`](../deploy/relay/docker-compose.local.yml), then enter `https://localhost:8443` as the relay.
2. A call that may use nothing but TURN, with three real engines and browsers with made-up cameras (needs Docker, Node and a
   built jar). It fails when any path is direct:

   ```bash
   cd ui && npm ci && npm run build
   TURN_SECRET=test-secret docker compose -f ../deploy/relay/docker-compose.turn-test.yml up -d
   PEERNEXUS_JAR=../target/peernexus.jar TURN_ONLY=1 E2E_TURN_SECRET=test-secret \
     E2E_TURN_URL='turn:127.0.0.1:3478?transport=udp' npm run e2e:calls
   ```

3. Networks that are really apart: `npm run e2e:netns` (Linux, root) puts each person in a network of their own, slows one down
   and pulls a cable.

On a running call, `GET /api/rooms/{id}/ice` shows whether the relay hands out a TURN server; each tile's tooltip says whether
that connection is direct or relayed.

### Put your relay in the release build

A build from source has no relay. A release build can carry yours so users change nothing: in the repository's
Settings > Secrets and variables > Actions > Variables, add `PEERNEXUS_RELAYS` with a JSON list, for example
`["https://relay.example.org", "tcp://203.0.113.9:7700"]`, then push a `v*` tag. The release workflow adds
`{"relays": [...]}` to the jar as `release-config.json` after the tests have run. To do the same by hand:
`jar uf target/peernexus.jar -C <folder holding release-config.json> release-config.json`.

A user's own `relays` in `config.json` always replaces it.

### Several relays

List a few under `relays`. A node joins the quickest one that answers, checks again every ten minutes, moves when
another is clearly faster (a gain of at least 30% and 15 ms), reconnects with a jittered, growing delay when the
connection drops, and registers again when the network changes.

---

## CLI Reference

The same text is printed by `--help`:

```
Usage: java -jar peernexus.jar [command] [options]

Commands:
  (none), serve, headless          Start the server: REST API, WebSocket, streaming and the browser interface
  relay [options]                  Run a relay for other nodes to be reached through (see below)
  download <torrent> [output-dir]  Download a .torrent file and exit when it is complete
  magnet <uri> [output-dir]        Download from a magnet link
  get <link> [output-dir] [--files] Download a share link (peernexus://, https:// or magnet:);
                                   --files lists the files first and asks which to get
  bench <torrent|magnet> [--seconds N] [--csv file] [--timeline file]
                                   Download for a fixed time and print peers, rates and a timeline
  play <link|hash|file> [--file N] Play a video or audio file while it downloads (a link, the hash of a
                                   download this node has, a .torrent file, or a file on this computer);
                                   needs mpv for most formats; --file N picks the Nth file (1 is the first)
  room create [--name <room>] [--as <name>]
                                   Open a watch-party room: prints the links to invite people with, then
                                   shows the chat; type to talk, /react <emoji>, /members, /leave
  room join <link> [--as <name>]   Join a room by its peernexus://room/ or https://<relay>/r/ link
  password reset [--config <file>] Make a new random web password: shown once, only its hash is kept
  room say <link> <text>           Join a room, say one thing and leave
  room leave <link|id> [--port <n>] [--password <text>]
                                   Make the running program (serve) leave a room; the password may also
                                   be in PEERNEXUS_PASSWORD
  create <source> <out.torrent> [announce-url]
                                   Create a torrent (--add-tracker, --comment, --piece-size,
                                   --private, -f to overwrite)
  validate-torrent <torrent>       Check a torrent file and print what it contains
  share [--private] <file-or-folder>
                                   Share a file or folder: prints the link to give the recipient and
                                   keeps sharing until you press Ctrl+C; --private shares an encrypted
                                   copy that only someone holding the whole link can read
  doctor [--json] [--report <file.zip>]
                                   Check how this computer can be reached: NAT, addresses, relay,
                                   and whether direct connections or the relay are to be expected;
                                   --report also writes a redacted bundle to attach to a bug report
  shares [--json]                  List what this node shares, with status, limits and recipients
  id [--reset-identity]            Print this node's id (made on first run); --reset-identity
                                   replaces a damaged identity file with a new one
  debug announce <torrent> --tracker <uri>
                                   Send one announce to a tracker and print the answer
  debug dump [--output <dir>]      Write a diagnostic dump (system, config, log tail; no password)
  help, --help, -h                 Show this text
  --version                        Show the version

Options (serve, download, magnet):
  -c, --config <file>              Config file (default: config.json)
  -o, --output <dir>               Download directory
  --max-upload <KB/s>              Upload limit, 0 = unlimited
  --max-download <KB/s>            Download limit, 0 = unlimited
  --stream-port <port>             Port of the media stream server
  -v, --verbose                    Debug logging

Options (relay): settings come from a JSON file, then PEERNEXUS_RELAY_* variables, then these:
  -c, --config <file>              Relay settings file (JSON)
  --bind <address>                 Address to listen on (default 0.0.0.0)
  --tcp-port, --udp-port, --http-port <port>
                                   Node connections, address discovery, /healthz and /metrics
                                   (defaults 7700, 7700, 7701)
  --ws-port <port>                 Also serve WebSocket (443 for wss://); off by default
  --tls-keystore <file>            PKCS12 certificate for --ws-port; password in
                                   PEERNEXUS_RELAY_TLS_KEYSTORE_PASSWORD. Without it the port speaks
                                   plain ws:// for a web server in front of it such as Caddy

Options (serve only):
  --port <port>                    REST API port (default 8080)
  --ws-port <port>                 WebSocket port (default 8081)
  --password <text>                Web password
  --ui-dir <dir>                   Also serve the browser interface from this folder at /
  --bind <address>                 Listen on this address only (127.0.0.1: this computer only)
  --open                           Open the interface in the default browser once it is up
  --download-dir <dir>             Same as --output
```

---

## Configuration

Copy the example and edit to taste:

```bash
cp config.example.json config.json
```

`listenAddress` applies when the incoming peer listener opens. Use a numeric local address such as
`127.0.0.1` for loopback. If binding fails, the listener stays closed and the log records the reason.
Loopback listeners skip physical LAN multicast discovery and automatic port mapping.
Other binds can still use multiple interfaces for LAN discovery. Outbound traffic,
separate DHT sockets and DNS can still use other interfaces.
This setting provides no VPN or proxy enforcement.

`config.json` reference:

```jsonc
{
  // Network
  "port": 6881,                      // TCP+UDP BitTorrent port
  "listenAddress": "0.0.0.0",        // Incoming peer TCP and shared UDP, numeric local IP (0.0.0.0 for all interfaces)
  "maxPeers": 200,                   // Maximum simultaneous peer connections per torrent (500 in all)

  // Bandwidth (0 = unlimited)
  "uploadSlots": 4,                  // Concurrent upload slots per torrent
  "maxUploadKBps": 0,
  "maxDownloadKBps": 0,

  // Paths
  "downloadDirectory": "./downloads",
  "stateDirectory": "./state",       // Profile folder. Changes take effect on restart and leave existing files in place.

  // Peer discovery
  "dhtEnabled": true,
  "pexEnabled": true,
  "lsdEnabled": true,                 // find peers on the local network (BEP 14): same-network transfers need no internet
  "transport": "auto",                // dial peers over tcp, utp (BEP 29, on the DHT's UDP port) or auto (TCP, then uTP)

  // Reaching this computer from the internet (see "Running a relay"; empty = LAN and direct connections only)
  "relays": [],                      // e.g. ["https://relay.example.org", "tcp://203.0.113.5:7700"]

  // Security
  "encryption": "disabled",           // MSE message stream encryption: disabled, enabled (prefer, fall back) or forced
  "checkForUpdates": false,           // the desktop app asks GitHub for a newer signed version at start (see docs/updater.md)

  // Logging
  "logLevel": "INFO",                // DEBUG | INFO | WARN | ERROR
  "logFile": "./logs/jtorrent.log",      // rotated at logMaxFileKB, logBackupCount old files kept
  "logMaxFileKB": 10240,
  "logBackupCount": 5
}
```

Then pass it at runtime:

```bash
java -jar target/peernexus.jar --config config.json
```

---

## Testing

Nothing in the test suite touches the public internet. Every test that uses the network binds loopback addresses and port 0, and talks to fakes that live in `src/test/java/com/example/jtorrent/support/` (an HTTP tracker, a UDP tracker, a seeder, a leecher, a peer-exchange peer, a UPnP gateway, a WebSocket client). Time-dependent code takes an injected clock or periodic runner, so no test waits on a real timer, and `NoSkippedTestsGuardTest` bans `Thread.sleep`, `@Disabled`, assumptions and tests without an assertion.

### Unit tests

```bash
mvn test                                  # every *Test class except the integration and stress ones
mvn test -Dtest=PieceManagerTest          # one class
mvn test -Dtest="*Scheduler*"             # a pattern
```

### Coverage report

```bash
mvn clean test jacoco:report
open target/site/jacoco/index.html    # macOS
xdg-open target/site/jacoco/index.html  # Linux
start target/site/jacoco/index.html   # Windows
```

Minimum coverage gates enforced by CI: **72% line coverage**, **63% branch coverage** (measured by the unit tests alone: 74.9% and 65.9%).

### Integration tests

Ten end-to-end scenarios, each a `*IntegrationTest` class in `src/test/java/com/example/jtorrent/integration/`, run by Failsafe against real sessions and sockets on loopback:

| Scenario | Class |
|----------|-------|
| One seeder, two leechers, three files: byte-identical, every received byte uploaded by someone | `MultiFileTransferIntegrationTest` |
| Forced encryption: encrypted connections only | `ForcedEncryptionIntegrationTest` |
| Peers found only through the DHT | `DhtOnlyIntegrationTest` |
| Peers found only through peer exchange | `PexIntegrationTest` |
| Magnet link: metadata through BEP 9, then the content | `MagnetMetadataIntegrationTest` |
| A corrupt peer is blamed, banned and disconnected | `CorruptPeerIntegrationTest` |
| A 200 KB/s upload limit, measured on an injected clock | `UploadLimitIntegrationTest` |
| An HTTP Range request to the stream endpoint | `StreamingRangeIntegrationTest` |
| `Main download` end to end | `CliDownloadThroughMainIntegrationTest` |
| Stop half way and resume | `RestartResumeIntegrationTest` |

```bash
mvn clean verify                                                  # unit tests, then the integration tests
mvn clean test-compile failsafe:integration-test failsafe:verify  # only the integration tests
```

### Stress tests

Three `*StressTest` classes (50 peers on one torrent, 20 torrents through one listening port, a 100-node DHT) run in the nightly workflow and on demand:

```bash
mvn clean test-compile failsafe:integration-test failsafe:verify -Pstress
```

### How it's tested

- **Test first.** Each fix starts with a test that fails for the right reason (an assertion or a timeout, not a compile error).
- **No skipped or empty runs.** The build has no `-DskipTests`, no `failIfNoTests=false` and no hidden excludes; `BuildConfigurationGuardTest` fails if one appears, and `.github/scripts/check-test-reports.sh` fails CI when any report shows a skipped test or no tests ran, after every Maven test step.
- **Nothing unreachable, nothing unfinished.** `ReachabilityGuardTest` fails for production classes that no entry point reaches; `NoPlaceholdersGuardTest` fails for placeholder wording in `src/main`; `ReadmeScopeTest`, `ReadmeCliExamplesTest` and `ReadmeEndpointsTest` keep this file in line with the code (features, CLI usage text, REST endpoints).
- **The interface is tested in a real browser.** `npm test`, `npm run verify` (layout checks in every theme), `npm run perf` (idle CPU budget) and `npm run e2e` (the built page against the real jar: password, adding a .torrent, saving a setting, sharing, a watch-party room, an incoming link) run in CI.

---

## CI/CD Pipeline

```
Push / PR
    │
    ├─► Quality        Maven validate · Checkstyle (Google style)
    ├─► Build & Test   Compile · Unit tests · JaCoCo coverage gate
    ├─► Integration    The ten *IntegrationTest scenarios on loopback (Failsafe)
    ├─► Artifact       Fat JAR · CycloneDX SBOM
    └─► Docker*        Multi-stage build · GHCR push · Trivy scan · health verify
                       (* main branch only)

Tag push (v*)
    └─► Release        GitHub Release · versioned Docker tags · SBOM attachment

Nightly (02:00 UTC)
    ├─► Full regression suite
    ├─► Stress & performance tests
    └─► OWASP Dependency-Check (NVD)

Weekly (Sunday 04:00 UTC)
    └─► CodeQL SAST analysis

On failure
    └─► Slack notification or GitHub Issue (label: ci-failure)
```

### Workflow Files

| File | Trigger | Purpose |
|---|---|---|
| `ci.yml` | Push to `main`/`develop`, all PRs | Build, test, Docker image |
| `deploy.yml` | Release event / manual dispatch | Staging deploy + smoke tests |
| `release.yml` | Tag push `v*` | GitHub Release + Docker tags |
| `preview.yml` | PR open/sync | Ephemeral per-PR preview env |
| `nightly.yml` | Cron 02:00 UTC | Regression + stress + OWASP |
| `codeql.yml` | Push, PR, weekly | SAST static analysis |
| `auto-version.yml` | Push to `main` | Semantic versioning from commits |
| `notify.yml` | Nightly / CodeQL failure | Slack / GitHub Issue alert |

### Conventional Commits → Versioning

The `auto-version` workflow derives the next semver from commit message prefixes:

| Prefix | Version bump |
|---|---|
| `feat:` | Minor (`1.0.0` → `1.1.0`) |
| `fix:` | Patch (`1.0.0` → `1.0.1`) |
| `breaking:` | Major (`1.0.0` → `2.0.0`) |
| `[skip-version]` in message | No bump |

### Required Secrets

| Secret | Required | Purpose |
|---|---|---|
| `GITHUB_TOKEN` | Auto-provided | Packages, releases, PR comments |
| `NVD_API_KEY` | Optional | OWASP Dependency-Check rate-limit avoidance |
| `SLACK_WEBHOOK_URL` | Optional | Failure Slack notifications |

---

## Protocol Support

| BEP | Title |
|---|---|
| BEP 3 | The BitTorrent Protocol Specification |
| BEP 5 | DHT Protocol |
| BEP 9 | Extension for Peers to Send Metadata Files |
| BEP 10 | Extension Protocol |
| BEP 11 | Peer Exchange (PEX) |
| BEP 12 | Multitracker Metadata Extension |
| BEP 15 | UDP Tracker Protocol |
| BEP 23 | Tracker Returns Compact Peer Lists |

### Supported Message Types

```
Handshake · KeepAlive · Choke · Unchoke · Interested · NotInterested
Have · Bitfield · Request · Piece · Cancel
Extended handshake · Metadata exchange (ut_metadata)
Port (DHT)
```

---

## Project Structure

```
PeerNexus/
├── .github/
│   ├── workflows/              CI/CD pipeline definitions
│   └── dependabot.yml          Automated dependency updates
│
├── docker/
│   └── Dockerfile              Multi-stage production build
│
├── src/
│   ├── main/java/com/example/jtorrent/
│   │   ├── Main.java                   Application entry point
│   │   ├── cli/                        Command line: dispatch and commands
│   │   ├── config/                     Configuration loading and validation
│   │   ├── core/                       Session management, choking, peer scoring
│   │   ├── dht/                        Kademlia DHT implementation
│   │   ├── encryption/                 Message stream encryption (MSE/PE)
│   │   ├── events/                     Internal event bus
│   │   ├── app/                        Settings, blocklist, file progress, torrent creation
│   │   ├── logging/                    Structured logging and metrics
│   │   ├── metadata/                   Torrent file creation and info parsing
│   │   ├── network/                    Connection utilities
│   │   ├── parser/                     Bencode encoder/decoder
│   │   ├── peer/                       Peer wire protocol state machine
│   │   ├── persistence/                Session and torrent state serialisation
│   │   ├── scheduler/                  Bandwidth and request scheduling
│   │   ├── storage/                    Piece management and disk I/O
│   │   ├── streaming/                  Sequential piece selection for playback
│   │   ├── tracker/                    HTTP and UDP tracker clients
│   │   ├── ui/                         Terminal UI
│   │   ├── util/                       Shared utilities
│   │   └── web/                        REST API and WebSocket server
│   │
│   └── test/java/com/example/jtorrent/ Unit tests, plus integration/ and stress/
│
│
├── terraform/                          Infrastructure-as-code
├── downloads/                          Default download output directory
├── state/                              Persisted session data
├── config.example.json                 Annotated configuration template
├── docker-compose.staging.yml          Staging deployment compose file
└── pom.xml                             Maven project descriptor
```

---

## Contributing

1. Fork the repository and create a feature branch from `main`
2. Write your changes with tests — `mvn clean verify` must pass
3. Follow [Conventional Commits](https://www.conventionalcommits.org/) for your commit messages (the auto-versioner reads them)
4. Open a pull request — CI will run automatically and a preview environment will be deployed

### Development Commands

```bash
# Verify everything (build + unit + integration)
mvn clean verify

# Run only unit tests during active development
mvn test

# Check code style (non-blocking but reported)
mvn checkstyle:check

# Regenerate SBOM
mvn cyclonedx:makeAggregateBom
```

---

## License

MIT License — see [LICENSE](../LICENSE) for details.
