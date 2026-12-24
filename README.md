<div align="center">

# PeerNexus

**Watch while you download. Keep movie night in sync.**

[Run from source](#run-from-source) · [Desktop releases](https://github.com/Utkarsh-patel26/PeerNexus/releases) · [Architecture](#inside-the-engine) · [Self-hosting](#self-hosting-and-automation) · [Reference](docs/reference.md)

[![Build and test status](https://github.com/Utkarsh-patel26/PeerNexus/actions/workflows/ci.yml/badge.svg)](https://github.com/Utkarsh-patel26/PeerNexus/actions/workflows/ci.yml)
[![Documentation checks](https://github.com/Utkarsh-patel26/PeerNexus/actions/workflows/docs.yml/badge.svg)](https://github.com/Utkarsh-patel26/PeerNexus/actions/workflows/docs.yml)
[![MIT license](https://img.shields.io/badge/license-MIT-38bdf8)](LICENSE)

</div>

PeerNexus is a **BitTorrent client for Windows, macOS and Linux**. Pick a video, jump to a scene and the downloader follows the player. Friends can sync their own playback or watch a stream from your computer. You can also send a private folder with a link.

![Neon District dashboard showing an active queue, per-torrent progress, transfer rates and a one-minute speed graph](docs/images/dashboard.png)

## Get PeerNexus

**The first desktop build is a release candidate and is not signed.** Download it from [GitHub Releases](https://github.com/Utkarsh-patel26/PeerNexus/releases) and check it against the `SHA256SUMS` file there, or [run from source](#run-from-source). The [release workflow](.github/workflows/installers.yml) builds these packages.

| System | Desktop package | How to install |
| --- | --- | --- |
| Windows x64 | `-setup.exe` or `.msi` | Run the installer. The setup EXE installs for your user. |
| macOS 11+ | `.dmg` for Apple silicon or Intel | Open the disk image and drag PeerNexus into Applications. |
| Linux x86-64 | `.deb`, `.rpm` or `.AppImage` | Use your package manager or make the AppImage executable and run it. |

Desktop builds include the native engine and FFmpeg. No Java installation is required. Windows and macOS bundle **mpv** for playback. Linux uses system mpv, so install it separately if needed. Unsigned builds can trigger an OS warning. See [packaging and file associations](packaging/README.md).

## Your first download

1. Choose **Add magnet** and paste a link, or **Add torrent → Torrent file** and select a `.torrent`. Check **Save to**.
2. Select **Choose files**. For magnets, PeerNexus fetches the file list from peers in the background. Pick your files, set **High**, **Medium** or **Low** priority and choose **Start download**.
3. Open a torrent containing one video and select **Watch while it downloads**. The picture opens in a separate mpv window. The **Player** page shows downloaded ranges and lets you change audio and subtitles.

Press `Ctrl+K` for quick actions. Open a torrent’s **Files**, **Peers** or **Trackers** tab to change priorities or investigate a slow transfer. Even if trackers are offline, a download can continue through peers it already knows.

| Player · Blue Hour | Shares · Crimson Ink |
| :---: | :---: |
| [![Player controls showing the downloaded ranges, playhead, audio and subtitles](docs/images/player.png)](docs/images/player.png) | [![Private folder share with a QR code, link and controls for expiry and copies](docs/images/shares.png)](docs/images/shares.png) |

*Screenshots show demo data. Open either preview for the full-size view.*

## Watch together

On the same network, select **Watch party → Create the room → Copy invite**. Send the invite privately. Friends open it in PeerNexus or paste it under **Join with an invite**, then select **Join**. The room supports chat, reactions and a shared queue.

| Who has the video? | What to do |
| --- | --- |
| Everyone can fetch it | Enter a magnet or PeerNexus share link under **Video link** and select **Attach to the room**. Each participant fetches the media. The host controls the shared timeline. |
| Only the host has it | Everyone selects **Join the call**. Under **Movie stream**, the host enters a video path inside a download or shared folder and selects **Send to the room**. The host can also **Share a screen or window** where supported. |

Without a configured web relay, the host runs a temporary room listener on a private IPv4 address. Keep the host online. Guest Wi-Fi can block connections between devices.

For **friends on another network**, use a shared network that can reach the host or enter a [PeerNexus relay](docs/reference.md#running-a-relay) URL under **Friends on another network** before creating the room. PeerNexus uses a configured web relay automatically.

Room messages and call media take different paths. WebRTC can carry voice, video and screen sharing directly. Each direct viewer uses more host upload bandwidth. Deployments can add TURN for connectivity or LiveKit to forward media.

## Share a private folder

Open **Shares → New share**, enter a file or folder path, leave **Private** on and choose **Create the link**. Send the link or QR code privately and keep PeerNexus running. Allow disk space for an encrypted copy about the size of the original.

The recipient opens the link in PeerNexus. It includes the content hash and addresses to try. A configured relay can help peers connect through their routers or forward traffic when a direct path fails.

PeerNexus encrypts file chunks with AES-256-GCM. The full link carries the key, so **anyone with the link can read the share**. Set **Copies** or **Until (UTC)** and select **Save terms** to limit how long you serve it. Copy counts are approximate because the sender counts completed peers by IP address. Limits cannot recall existing copies.

## Inside the engine

PeerNexus implements its own **BitTorrent engine in Java 21**, including the peer wire protocol, metadata exchange, discovery, block scheduling and piece verification. The Svelte interface runs in a browser or a Tauri desktop window. The CLI uses the same engine.

~~~mermaid
flowchart TD
    UI["Desktop or browser"] <-->|WebRTC| V["Call peers<br/>or LiveKit"]
    UI <-->|REST and events| E["Java engine<br/>HTTP + WebSocket"]
    E <--> T["Torrent sessions<br/>DHT, trackers, peers"]
    E <--> R["Rooms and shares"]
    R <--> N["Direct peers<br/>or relay"]
    T <--> D["Files and<br/>resume state"]
    D -->|Verified pieces| S["Local HTTP stream"]
    S -->|Byte ranges| M["mpv"]
~~~

- **Finding peers.** Trackers, the distributed hash table (DHT), peer exchange and local discovery feed a pool of candidates. [TorrentSession](src/main/java/com/example/jtorrent/core/TorrentSession.java) limits concurrent peer workers using Java virtual threads. Upload slots and rate limits govern how much the client serves.
- **Choosing blocks.** [PieceManager](src/main/java/com/example/jtorrent/storage/PieceManager.java) tracks availability for rarest-first selection. The [scheduler](src/main/java/com/example/jtorrent/core/PeerWindows.java) sizes each peer’s request window from its transfer rate and recent minimum round-trip time. The minimum keeps delays from queued requests from inflating the window. A failed piece check puts the piece back into rotation. Saved state lets interrupted downloads resume.
- **Following a seek.** mpv requests byte ranges over loopback HTTP. [StreamingManager](src/main/java/com/example/jtorrent/streaming/StreamingManager.java) maps those ranges to pieces and updates the priority window. When duration is known, it targets five minutes at the average bitrate and caps that estimate at 2,048 pieces. New range requests correct the estimate. Playback waits for the required pieces, so a seek still depends on the swarm.
- **Keeping players in sync.** For attached media, each client estimates the host’s clock offset. The [drift controller](src/main/java/com/example/jtorrent/watchparty/DriftController.java) leaves tiny differences alone, adjusts speed by up to 5% for moderate drift and seeks for gaps over a second. For a movie sent from the host, the browser publishes a media track and can request FFmpeg conversion if needed.

[Architecture notes](docs/ARCHITECTURE.md) · [Source map](docs/reference.md#project-structure) · [Protocol support](docs/reference.md#protocol-support)

### A measured download

In three cold 120-second runs of the Ubuntu 24.04.5 live server ISO, the median time to the first piece was **3.7 seconds** (3.2–4.1 s). The median download rate over seconds 20–30 was **9.89 MB/s** (9.49–9.91).

These historical runs used Docker Desktop on Windows 11 with 16 virtual CPUs, about 10 GB of VM memory and a home connection behind NAT. Each run started with fresh state. The figures describe that swarm and connection. They do not measure video startup or seek latency.

[Raw samples and machine details](docs/bench/runs/final/) · [Workload](docs/bench/baseline.md) · [Runner](scripts/bench/bench.py) · [Calculation](scripts/bench/summarize.py)

## Run from source

From the repository root, use JDK 21, Maven 3.9 and Node.js 22 with npm. Install mpv for local playback and FFmpeg for movie conversion. The browser interface runs without the desktop shell.

```sh
npm --prefix ui ci
npm --prefix ui run build
mvn package -DskipTests
java -jar target/peernexus.jar serve --bind 127.0.0.1 --ui-dir ui/dist
```

Open `http://127.0.0.1:8080`. On a fresh configuration, the server prints a generated password once. The username is `admin`. To supply your own password for a run, set `PEERNEXUS_PASSWORD` before starting the server.

## Self-hosting and automation

Use `serve` for headless operation. The API works without a frontend build. If the engine finds one, it serves the dashboard too.

```sh
java -jar target/peernexus.jar serve --bind 127.0.0.1
```

In another terminal, run `curl -u admin http://127.0.0.1:8080/api/torrents` and enter the web password when prompted. For live events, connect to `ws://127.0.0.1:8081/` with HTTP Basic authentication during the upgrade. For monitoring, request `/api/metrics` with `Accept: text/plain`. Browser integrations can follow the [WebSocket handshake](ui/src/lib/engine/client.ts).

<details>
<summary><strong>Docker and relay setup</strong></summary>

The Docker image runs the headless engine. It includes the relay guest page, separate from the full dashboard. Set a strong `PEERNEXUS_PASSWORD` in your environment first. This example publishes management ports only on host loopback. Named volumes preserve downloads and transfer state. The container’s configuration is temporary.

```sh
docker build -f docker/Dockerfile -t peernexus .
docker run --rm -e PEERNEXUS_PASSWORD \
  -p 127.0.0.1:8080:8080 -p 127.0.0.1:8081:8081 \
  -v pn-downloads:/app/downloads -v pn-state:/app/state \
  peernexus serve --bind 0.0.0.0
```

For a separate local relay with a WebSocket listener, run the following from the source checkout after building the JAR.

```sh
java -jar target/peernexus.jar relay --bind 127.0.0.1 --ws-port 7702
```

This command binds the relay to loopback. For remote rooms, configure TLS and a reachable `wss://` endpoint ending in `/relay`. Review [deployment](deploy/relay/docker-compose.yml), [relay hardening](deploy/relay/HARDENING.md) and the [configuration reference](docs/reference.md#running-a-relay) before exposing services.

</details>

<details>
<summary><strong>CLI examples and built-in help</strong></summary>

Run one command at a time. Substitute your own paths and magnet URI. The source build (version `1.0.0`) uses the peer ID prefix `-PN1000-`. Run `java -jar target/peernexus.jar --help` to check a different build.

```sh
# Create and inspect a torrent from a folder you own
java -jar target/peernexus.jar create ./my-files output.torrent
java -jar target/peernexus.jar validate-torrent output.torrent

# Download, limit upload speed in KB/s, or play a selected file
java -jar target/peernexus.jar download example.torrent ./downloads --max-upload 500
java -jar target/peernexus.jar magnet "magnet:?xt=urn:btih:YOUR_INFO_HASH" ./downloads
java -jar target/peernexus.jar play example.torrent --file 1

# Share privately, inspect shares or check connectivity
java -jar target/peernexus.jar share --private ./my-files
java -jar target/peernexus.jar shares --json
java -jar target/peernexus.jar doctor --json
java -jar target/peernexus.jar id

# Use a separate configuration and media port
java -jar target/peernexus.jar serve --bind 127.0.0.1 --config config.json --stream-port 9000
```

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

</details>

<details>
<summary><strong>Default ports and HTTP route index</strong></summary>

The player reads from a separate loopback stream server (default **8082**). See the [API reference](docs/reference.md#2-headless--server-mode) for payloads, event formats and authentication.

| Port | Transport | Purpose |
| --- | --- | --- |
| `6881` | TCP and UDP | Peer traffic |
| `8080` | TCP | HTTP interface and REST |
| `8081` | TCP | WebSocket events |
| `8082` | TCP | Local player stream |

| Method | Downloads |
| --- | --- |
| `GET` | `/api/torrents` |
| `POST` | `/api/torrents` |
| `POST` | `/api/torrents/create` |
| `POST` | `/api/torrents/pause-all` |
| `POST` | `/api/torrents/resume-all` |
| `GET` | `/api/torrents/{hash}` |
| `DELETE` | `/api/torrents/{hash}` |
| `POST` | `/api/torrents/{hash}/start` |
| `POST` | `/api/torrents/{hash}/stop` |
| `POST` | `/api/torrents/{hash}/queue` |
| `GET` | `/api/torrents/{hash}/peers` |
| `GET` | `/api/torrents/{hash}/files/{index}/stream` |
| `POST` | `/api/torrents/{hash}/peers/ban` |
| `POST` | `/api/torrents/{hash}/peers/disconnect` |
| `POST` | `/api/torrents/{hash}/reveal` |
| `POST` | `/api/torrents/{hash}/files/confirm` |
| `PUT` | `/api/torrents/{hash}/files/{index}` |

| Method | Shares |
| --- | --- |
| `GET` | `/api/shares` |
| `POST` | `/api/shares` |
| `GET` | `/api/shares/{hash}` |
| `DELETE` | `/api/shares/{hash}` |
| `POST` | `/api/shares/{hash}/pause` |
| `POST` | `/api/shares/{hash}/resume` |
| `PUT` | `/api/shares/{hash}/terms` |
| `POST` | `/api/shares/{hash}/export` |

| Method | Player |
| --- | --- |
| `GET` | `/api/player` |
| `POST` | `/api/player/play` |
| `POST` | `/api/player/pause` |
| `POST` | `/api/player/resume` |
| `POST` | `/api/player/stop` |
| `POST` | `/api/player/seek` |
| `POST` | `/api/player/speed` |
| `POST` | `/api/player/volume` |
| `POST` | `/api/player/audio` |
| `POST` | `/api/player/subtitle` |

| Method | Watch parties |
| --- | --- |
| `GET` | `/api/rooms` |
| `POST` | `/api/rooms` |
| `POST` | `/api/rooms/join` |
| `GET` | `/api/rooms/hosting` |
| `GET` | `/api/rooms/{id}` |
| `POST` | `/api/rooms/{id}/code` |
| `DELETE` | `/api/rooms/{id}/code` |
| `GET` | `/api/rooms/{id}/videos` |
| `POST` | `/api/rooms/{id}/watch/retry` |
| `DELETE` | `/api/rooms/{id}` |
| `POST` | `/api/rooms/{id}/say` |
| `POST` | `/api/rooms/{id}/react` |
| `GET` | `/api/rooms/{id}/ice` |
| `POST` | `/api/rooms/{id}/moderate` |
| `POST` | `/api/rooms/{id}/movie` |
| `POST` | `/api/rooms/{id}/movie/subtitles` |
| `GET` | `/api/rooms/{id}/movie` |
| `DELETE` | `/api/rooms/{id}/movie` |
| `GET` | `/api/rooms/{id}/sfu` |
| `POST` | `/api/rooms/{id}/signal` |
| `GET` | `/api/rooms/{id}/watch` |
| `POST` | `/api/rooms/{id}/watch` |
| `POST` | `/api/rooms/{id}/watch/play` |
| `POST` | `/api/rooms/{id}/watch/pause` |
| `POST` | `/api/rooms/{id}/watch/seek` |
| `POST` | `/api/rooms/{id}/watch/speed` |
| `POST` | `/api/rooms/{id}/watch/policy` |
| `POST` | `/api/rooms/{id}/watch/react` |
| `POST` | `/api/rooms/{id}/queue` |
| `POST` | `/api/rooms/{id}/queue/{item}/vote` |
| `POST` | `/api/rooms/{id}/queue/next` |
| `DELETE` | `/api/rooms/{id}/queue/{item}` |

| Method | Service, settings and diagnostics |
| --- | --- |
| `GET` | `/health` |
| `GET` | `/api/stats` |
| `GET` | `/api/settings` |
| `PUT` | `/api/settings` |
| `GET` | `/api/settings/limits` |
| `PUT` | `/api/settings/limits` |
| `GET` | `/api/settings/queue` |
| `PUT` | `/api/settings/queue` |
| `POST` | `/api/blocklist` |
| `GET` | `/api/network` |
| `POST` | `/api/network/check` |
| `GET` | `/api/metrics` |
| `GET` | `/api/diagnostics` |

</details>

## Security and privacy

- Keep the management API and event stream on loopback unless you have configured access controls and TLS. A password alone does not encrypt HTTP traffic.
- Treat room invitations and private share links as secrets. Relays can observe connection metadata. Direct peers can see network addresses.
- A magnet without trackers can use public discovery before the engine learns whether the torrent is private. For private torrents, use the original `.torrent` file. [Security model and private reporting](SECURITY.md)

## Contributing

Start with the [Java engine](src/main/java/com/example/jtorrent/), [Svelte UI](ui/src/) or [Tauri shell](src-tauri/src/). Include a reproduction and a regression test with fixes. For visible changes, add a screenshot. Run the relevant checks from the repository root.

```sh
mvn verify
npm --prefix ui run check
npm --prefix ui test
```

[Report a bug](https://github.com/Utkarsh-patel26/PeerNexus/issues) · [Contribution guide](docs/reference.md#contributing) · [Testing](docs/reference.md#testing) · [Sample configuration](config.example.json)

[MIT license](LICENSE) · [Third-party notices](packaging/licenses/THIRD_PARTY_NOTICES.md)
