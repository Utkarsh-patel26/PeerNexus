# Architecture

How PeerNexus is put together, written from the code of branch `feat/next-3`. Package names are under
`com.example.jtorrent`. Files named in the text exist; when one moves, this page is wrong, so check it with the code.

## The three programs

```mermaid
flowchart LR
    subgraph Installer
        Shell["Shell (Rust, Tauri v2)\nwindow, tray, single instance,\npeernexus:// links"]
        UI["Web UI (Svelte 5, TypeScript)\nin the system web view\nui/src"]
        Engine["Engine (Java 21, GraalVM native image)\npeernexus / peernexus-sha"]
        Tools["Separate programs\nFFmpeg (LGPL), mpv (GPL)"]
    end
    Shell -- "starts, restarts, hands over links" --> Engine
    Shell -- "web view" --> UI
    UI -- "HTTP + server-sent events\n127.0.0.1, token" --> Engine
    Engine -- "starts as processes" --> Tools
    Engine <--> Swarm["Peers, trackers, DHT"]
    Engine <--> Relay["Relay server (HomeRelay)\nLiveKit for calls"]
```

* **The engine** is the whole product: it downloads, shares, streams, and runs watch parties. It can run alone
  (`peernexus` CLI and `web/HeadlessServer`), which is how the tests and the benchmarks use it.
* **The shell** (`src-tauri/src/main.rs`) owns the window and the tray, starts the engine as a sidecar and, on x86-64,
  chooses between the two engine builds by the CPU (`engine_name`: the build with the SHA instructions when the CPU has
  them, `docs/native/sha1-trial.md`).
* **The UI** (`ui/`) knows only the engine's HTTP interface (`web/RestRouter`, `ManagementController`,
  `PlayerController`, `ObservabilityController`) and a stream of events. There is no JavaFX any more.

## Inside the engine

```mermaid
flowchart TB
    Web["web/ HeadlessServer, RestRouter\nAuthManager, Origins"]
    Mgr["core/ TorrentSessionManager\nAppServices"]
    Sess["core/ TorrentSession\none per torrent"]
    Sched["core/ RequestScheduler\nPeerWindows, EndgameManager"]
    PM["storage/ PieceManager\nBlockRequestTracker"]
    BW["storage/ BlockWriter\n(write behind)"]
    DM["storage/ DiskManager\nPieceVerifier"]
    PC["peer/ PeerConnection\nMessage, BlockBuffers"]
    NC["noise/ NoiseChannel\n(private shares)"]
    Disc["core/ PeerDiscovery\ntracker/, dht/, discovery/ (LSD)\nDialQueue (BEP 40)"]
    Net["net/ holepunch/ relay/ utp/\nconnection ladder"]
    Share["share/ room/ watchparty/\nplayer/ streaming/"]
    Web --> Mgr --> Sess
    Sess --> Sched --> PM
    Sess --> PC
    PC --> NC
    PC --> BW --> DM
    DM -->|"piece hash checked"| PM
    Sess --> Disc --> Net --> PC
    Web --> Share --> Sess
```

### A download, in order

1. `PeerDiscovery` asks trackers (`tracker/`), the DHT (`dht/`) and the local network (`discovery/`) at once; peers
   found go into `DialQueue`, which dials them in the BEP 40 order of `peer/PeerPriority`.
2. `net/HappyEyeballs`, `holepunch/` and `relay/` make the connection ladder: direct, hole punched, relayed. A
   `PeerConnection` (one reader thread per peer) does the handshake (BEP 3, 10, 11) and, for private shares,
   wraps the socket in a `NoiseChannel`.
3. `RequestScheduler` keeps each peer's queue as long as the peer can carry (`PeerWindows`), picks blocks by the piece
   strategy of `PieceManager` (rarest first, streaming priority, file priorities), and keeps one piece with one peer
   (whole-piece affinity: `pieceOwner`).
4. A PIECE message arrives in a reused array (`BlockBuffers`); `TorrentSession.handlePieceData` hands the block to
   `BlockWriter`, which writes it behind the reader thread through `DiskManager` (at most 128 files open).
5. When all blocks of a piece are on disk, a worker reads it back, `PieceVerifier` checks the hash, and `PieceManager` marks it
   complete; HAVE goes out to the peers, and `StreamingManager` or the player is told if it waits for that piece.

## Sharing and watching

```mermaid
sequenceDiagram
    participant S as Sender (share/)
    participant D as DHT / relay record
    participant R as Receiver
    S->>D: RecordPublisher: signed record (identity/)
    R->>D: SenderLocator: finds the record by the link
    R->>S: connection ladder, Noise handshake (noise/)
    S-->>R: encrypted pieces (PrivateShareFiles, PrivateCipher)
    R->>R: PrivateRangeReader: play while downloading
```

* **Private shares** (`share/`) are a torrent whose pieces are encrypted for one link; the sender is found through a
  signed record, the connection is a Noise channel, and the receiver can play the file while it arrives.
* **Rooms** (`room/`) carry people and messages over the relay (`RelayRoomTransport`); **watch parties**
  (`watchparty/`) run on a room: a shared clock (`ClockSync`), drift control (`DriftController`), a queue with votes,
  control handed to one person, reactions, and calls through LiveKit (`relay/LiveKitTokens`). The movie is converted
  by FFmpeg (`MovieService`, `FfmpegEncoders`) and played by mpv (`player/mpv`) or in the browser guest page the relay
  serves (`relay/GuestSite`, `ui/src/guest`).
* **The relay** (`relay/HomeRelay`, `RelayMain`) is one small server (`deploy/relay`) that forwards bytes between two
  peers that cannot reach each other and serves the guest page.

## Where the CPU goes

On the loopback benchmark (`docs/native/` and `PERF_STATUS.md`) a download is: SHA-1 of the pieces (halved by the fast
engine), the kernel's copies, the block copy into the write queue, and the collector; the symbolised profile is in `PERF_STATUS.md`.
Reading a profile: `.github/workflows/bench-loopback.yml` prints `perf top` of a symbolised build.

## Checks that keep it this way

* `javac -Xlint:all` with `failOnWarning`, checkstyle on main and test sources (`config/checkstyle.xml`), svelte-check,
  vitest and knip on the UI.
* Budgets in CI: engine size and idle memory (`docs/native/budgets.json`), the app's memory (`desktop-budgets.json`),
  installer sizes (`installer-budgets.json`), idle CPU of the UI (`ui.yml`).
* Allocation tests with a byte budget: `NoiseAllocationTest`, `ReceiveAllocationTest`; cost tests of the scheduler:
  `RequestSchedulerSelectionCostTest`.
