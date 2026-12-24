# Changelog

All notable changes to PeerNexus. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the
versions follow [Semantic Versioning](https://semver.org/). The version number lives in one file, `VERSION`;
`scripts/set-version.py` writes it to every place that holds one and `VersionSourceTest` checks that they agree.

## [Unreleased]

### Added
- Open a torrent's download folder, or show one of its files in it, from the torrent page.
- Hand a room to another member, who has to agree; the lock and the removed people go along.
- Room codes: twelve letters that open an invitation for ten minutes.
- Choose who can join a party, people on this network or friends through a relay; PeerNexus never swaps one for the other.
- Pick the movie for a room from a list of your videos.
- Several `.torrent` files can be dropped or pasted at once and are reviewed one after another.
- Optional HTTP proxy for trackers, and optional binding of peer connections to one address and interface.

### Changed
- Links and file prompts that arrive together wait their turn, and none replaces what you are typing.
- Setup is shorter, and the install help no longer tells you to click past your system's security warnings.
- Peers that connect to you are downloaded from too, not only served.
- A peer that keeps delivering is kept for as long as it does; before, every connection was closed after five minutes. A busy peer that makes you wait is kept while nobody else needs its place.
- Downloads need far fewer calls to the system: neighbouring blocks are written to the disk together, requests to a peer travel in groups, and checking one piece no longer holds up the writing of others.

### Fixed
- The keyboard stays inside an open dialog and goes back to where it was when the dialog closes; the command palette shows where the focus is.
- Reduced motion also covers theme switches and notifications, and long file paths wrap instead of being cut off.
- A finished download sometimes kept every processor core busy for five seconds before the engine ended (native builds).
- Peers you download from get the blocks they ask for: some were told they may ask and then never answered.
- Downloads survive interrupted saves, a full disk and denied access, and resume only verified data.
- Hybrid (v1 and v2) magnet links are accepted, padding files are not saved, and v2-only torrents say why they are refused.
- A download through a relay no longer ends the connection your rooms and shares use at that relay, or the other way round.
- The player page shows the volume, mute and speed mpv really has, and says why it is waiting: paused, no peers, or a part nobody has.
- A jump in a film no longer hangs while mpv waits for a piece of the place it left.
- Jumping around in a film: the last place chosen wins, also when the engine answers late, and the download drops the old place at once.
- The desktop app starts its engine again after a crash; the tray menu has Restart engine.
- Private magnet links stay private after a restart.
- Two copies of the app can no longer write the same settings or the same files.
- A paused torrent keeps its files after a restart: another torrent can no longer overwrite them.
- Guests of a party on the local network reconnect after a short break, and are told when the host's computer is gone.
- A video that cannot be opened in a party says why and can be tried again.
- Pause and Resume answer at once in every view, and a second click asks nothing more.
- The player page says paused, finished, failed or buffering instead of always "buffer healthy".
- A computer without a camera can talk in a call, and one without a microphone can be seen; a device can be turned on later.
- Changing the microphone or camera during a call through the call server reaches the others.
- Opening an invite as the first thing after a start no longer fails now and then because two relay connections got in each other's way.
- Someone who was removed from a room, or kept out of a locked one, can no longer enter its call on the media server: the call moves to a secret name that only the members get. All members need this version for that.
- A shared movie or screen that cannot be sent again after the call moved is tried a few times; then the host is told that nobody sees it and can send it again.
- When the player refuses an audio track or subtitles, the menu goes back to what is in use.
- Jumping backwards in a film that is still downloading starts sooner: the new scene no longer waits behind megabytes it does not need yet (3.1 s before, 0.6 s after, one sender at 1.5 MB/s).
- The dashboard shows which scene a film is loading, and why it waits.
- A guest in a browser who is removed, or whose party ends, no longer keeps the camera and microphone on.
- When the computer that hosts a party on the local network gets another address, the party opens there and shows a new invite.
- Stop works at once while a film is still opening, and the player page no longer freezes meanwhile.
- Removing a download also closes the player that shows it; added again, it plays from the new download.
- A player window left behind by a crash is closed at the next start.
- A shared movie stops when its room ends or goes to another host.
- The movie quality picker appears when a call moves to the server.

## [1.0.0] - 2026-12-18

The first release with the new app: a Tauri desktop app around a native engine, with sharing, a player, watch parties and
installers for Windows, macOS and Linux. The installers are unsigned (see `packaging/README.md` for how to install
them).

### Added
- Desktop app (Tauri v2) with a new web interface (Svelte 5): dashboard, torrent detail, add sheet with file choice,
  torrent creation, queue ordering, settings, blocklist import, shares, rooms and the player, in ten themes, with a
  tray, links (`peernexus://`, `magnet:`), one running copy and optional close-to-tray.
- Native engine (GraalVM native image) as the app's sidecar; on x86-64 a second build with the SHA instructions that the
  app chooses when the processor has them.
- Sharing from your computer: private links with the key in the link, Noise-encrypted transfers, hole punching, relay
  fallback, resume, expiry and copy limits, `.torrent` export of public shares.
- Player: mpv (bundled on Windows and macOS) plays while it downloads, with seeking by priority.
- Watch parties: rooms with end-to-end encrypted messages, a shared clock and drift control, calls (camera, microphone,
  screen share) with up to four people directly and more through a call server, a shared queue with votes, control
  handed to one person, reactions at a moment of the video, own audio and subtitle choice, and a guest page that opens in
  any browser (`https://<relay>/r/<room>`).
- Minimal LGPL FFmpeg built from source in CI for the movie stream; third-party notices in the installer.
- Installers: NSIS and MSI (Windows), dmg for Apple silicon and Intel, deb, rpm and AppImage (Linux), with size budgets
  and smoke tests in CI.
- BEP 40 canonical peer priority, IPv6 happy eyeballs (RFC 8305) for relay connections, at most 128 open files per torrent,
  whole-piece affinity, reused receive buffers.
- One-command relay installer (`deploy/relay/install.sh`) and a guide for a free Oracle machine with DuckDNS.
- Release workflow that builds every installer and creates a draft release with checksums; CHANGELOG-based release notes.
- Coverage checks: every engine endpoint is used by the UI or listed with a reason, every setting is editable or listed
  with a reason, and no screen imports mock data.

### Changed
- Download CPU per GB halved by the SHA-1 fix; Noise and receive paths allocate almost nothing per block.
- Linux app memory from 549 to 249 MB idle by turning off WebKitGTK's DMA-BUF renderer.
- Compiler lint with `failOnWarning` and checkstyle on main and test sources.

### Removed
- The JavaFX interface and its dependencies (316 to 286 classes, 12 to 6 dependencies); 49 unused methods.

### Fixed
- The last pieces of a download could stall at 98 % with whole-piece affinity (found by CI, fixed with tests).
- PEX now advertises the encryption flag; the MSE plaintext branch has tests.

## [0.2.2] - 2026-12-15
### Fixed
- Releases and installer pipeline fixes (see the tag's commits).

## [0.2.1] - 2026-12-15
### Fixed
- Packaging and CI fixes after 0.2.0.

## [0.2.0] - 2026-12-14
### Added
- Sharing (private links, relay, hole punching), the player and the first watch party (PR #3 to #10).

## [0.1.0] - 2026-12-11
### Added
- Placeholders replaced by real behaviour and the wiring of the engine (PR #2).

## [0.0.7] - 2026-12-09
### Added
- Early engine and CLI releases (0.0.1 to 0.0.7 are the first commits of the engine).

[Unreleased]: https://github.com/Utkarsh-patel26/PeerNexus/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/Utkarsh-patel26/PeerNexus/compare/v0.2.2...v1.0.0
[0.2.2]: https://github.com/Utkarsh-patel26/PeerNexus/compare/v0.2.1...v0.2.2
[0.2.1]: https://github.com/Utkarsh-patel26/PeerNexus/compare/v0.2.0...v0.2.1
[0.2.0]: https://github.com/Utkarsh-patel26/PeerNexus/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/Utkarsh-patel26/PeerNexus/compare/v0.0.7...v0.1.0
[0.0.7]: https://github.com/Utkarsh-patel26/PeerNexus/releases/tag/v0.0.7
