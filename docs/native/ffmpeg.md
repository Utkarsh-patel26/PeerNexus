# The FFmpeg that ships with PeerNexus

PeerNexus uses FFmpeg for two things: making a movie playable for a watch party (probing, remuxing, subtitles to WebVTT,
re-encoding to H.264 + AAC) and sharing the screen. It used to ship a full "GPL" Windows build of 167 MB, which was most
of the installer. It now ships a **minimal LGPL build made from source in CI** (`packaging/build-ffmpeg.sh`,
composite action `.github/actions/ffmpeg`, cached by the hash of the script and the pinned sources).

## What is in it

| Part | How |
|---|---|
| Version | FFmpeg 8.1.4, from `ffmpeg.org`, sha256 pinned in `packaging/ffmpeg-build-sources.txt` |
| Licence | **LGPL-2.1** only. Built without `--enable-gpl`, `--enable-nonfree`, `--enable-version3`; no x264/x265. `packaging/check-ffmpeg.sh` fails the build if `ffmpeg -L` does not say LGPL |
| Built with | `--disable-everything --disable-autodetect --disable-network`, then only what is listed here switched on |
| Demuxers | matroska/webm, mov/mp4, avi, mpegts, mpegps, ogg, flv, asf, mp3, wav, flac, aac, ac3, eac3, dts, truehd, raw h264/hevc, ivf |
| Decoders | video: H.264, HEVC, MPEG-1/2/4, VC-1, WMV, H.263, VP8, VP9, Theora, MJPEG; audio: AAC, AC-3, E-AC-3, MP2, MP3, Opus, Vorbis, FLAC, ALAC, DTS, TrueHD, WMA, PCM |
| Encoders | H.264 through the **hardware encoder of the machine**: NVENC (NVIDIA), AMF (AMD), QSV/oneVPL (Intel), VideoToolbox (macOS); **OpenH264** (Cisco, BSD) as the software fallback; AAC (native); `wrapped_avframe` and `pcm_s16le` for the checks |
| Muxer | mp4 (and null for checks) |
| Filters | scale, format, fps, setpts, aresample and the plumbing they need |
| Programs | `ffmpeg` only: no `ffprobe`, no `ffplay`, no docs, no network protocols (`file` and `pipe` only) |
| Platforms | Windows x64, Linux x64, macOS arm64, macOS x86_64 (each built on its own runner) |

The encoder choice is made at run time (`FfmpegEncoders`, `MovieService`): the hardware encoders are tried in order, the
first one that opens wins, OpenH264 is the last. Subtitles are shown from the text files of the torrent, so no subtitle
encoder is needed. A machine with no hardware encoder still plays everything; it just
re-encodes on the CPU at a lower speed (OpenH264 is a constrained-baseline-capable encoder, tuned for real time).

## Sizes (CI, FFmpeg 8.1.4)

| Platform | `ffmpeg` binary |
|---|---:|
| Windows x64 | 15.7 MB |
| Linux x64 | 16.4 MB |
| macOS arm64 | 9.3 MB |
| macOS x86_64 | 11.8 MB |

(167.6 MB before for Windows.) `check-ffmpeg.sh` also transcodes a sample to a ~250 KB MP4 to prove the build encodes.

## Sources and checksums

Every source is downloaded by URL and checked against its sha256 before it is built; the list is
`packaging/ffmpeg-build-sources.txt` (FFmpeg, OpenH264 2.7.0, nv-codec-headers n12.2.72.0, AMF headers 1.5.3, libvpl
2.17.0). The built binary itself is not bit-for-bit reproducible (compilers embed paths and timestamps), so what is
pinned is the input, not the output. The release notes of a tagged release name the commit, so the sources are known.

## Licence obligations (LGPL-2.1)

* FFmpeg stays a **separate program** that PeerNexus starts as a process; it is never linked into PeerNexus.
* The source of the exact build is `packaging/build-ffmpeg.sh` plus the pinned tarballs above; a user can rebuild it.
* Third-party notices for FFmpeg (LGPL-2.1) and OpenH264 (BSD-2-Clause) go in the installer's licence folder with the notices of mpv (GPL, also a separate program). That folder is not written yet: it is item 3 in the "next" list of `docs/MORNING.md`.

## One thing a lawyer should read: H.264 patents

OpenH264 is BSD-licensed and Cisco pays the H.264 patent royalties **only for the binary Cisco itself distributes**. A
program built from the source (as here) does not get that cover. The hardware encoders (NVENC, AMF, QSV, VideoToolbox)
are the ones the operating system's vendor licenses. In practice: the software fallback should be used only where the
hardware path is missing, and a project that ships to many users in countries with software patents should either
download Cisco's own binary at first run (Cisco's licence terms allow that) or accept the risk. This is recorded as an
open question in `docs/MORNING.md`; nothing in the code needs to change to take either answer.
