# Third-party software in PeerNexus

PeerNexus is installed together with the programs and libraries below. Their licences are theirs; this page says what they
are, how they are used and where their source is. The installer carries this page in its `licenses` folder.

## Separate programs (started as their own process, never linked)

| Program | Licence | Used for | Source |
|---|---|---|---|
| FFmpeg (a minimal build made from source in CI) | LGPL 2.1 or later; built without `--enable-gpl` and without `--enable-nonfree` | converting video and audio for watch parties and for the player | https://ffmpeg.org/ ; the exact tarball, its sha256 and the configure line are in `packaging/ffmpeg-build-sources.txt` and `packaging/build-ffmpeg.sh` of the PeerNexus source |
| mpv (Windows and macOS installers) | GPL 2 or later (the build used is GPL) | playing video and audio | https://github.com/mpv-player/mpv ; the build that was bundled is pinned in `packaging/mpv-sources.txt` |
| OpenH264 (only if the FFmpeg build includes it, see `docs/native/ffmpeg.md`) | BSD-2-Clause | H.264 encoding | https://github.com/cisco/openh264 |

FFmpeg is LGPL: you may replace it. The program is a separate file in the `tools` folder next to the app; put your own
build of FFmpeg there, or set `PEERNEXUS_FFMPEG`, and PeerNexus uses it. mpv is GPL and likewise a separate program:
delete the folder or set `PEERNEXUS_MPV` to use your own. H.264 may be covered by patents in some countries;
`docs/native/ffmpeg.md` says what the build does about it.

## In the engine (the program that does the downloading)

| Component | Licence |
|---|---|
| ZXing core (QR codes) | Apache 2.0 |
| The Java class library and the GraalVM native image runtime | GPL 2 with the Classpath Exception (OpenJDK and GraalVM Community Edition) |

## In the app window (the web interface)

| Component | Licence |
|---|---|
| Tauri and its plug-ins (shell, single instance, deep link) and the Rust crates they use | MIT or Apache 2.0 |
| Svelte, Vite (build time) | MIT |
| @noble/ciphers, @noble/curves, @noble/hashes | MIT |
| livekit-client | Apache 2.0 |
| qrcode-generator | MIT |
| Fonts from Fontsource (Bangers, Barlow, Exo 2, Figtree, Fraunces, JetBrains Mono, Nunito, Orbitron, Playfair Display, Source Sans 3, VT323, Zen Maru Gothic) | SIL Open Font Licence 1.1 |

The system's web view (WebView2, WebKit) is part of the operating system and has its own licence.

The full list with versions is the output of `mvn dependency:list`, `cargo tree` and `npm ls` in the PeerNexus source.
