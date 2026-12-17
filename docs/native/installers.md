# Installers: sizes, what is in them, and what was decided

Measured by the "Installers dry run" workflow (every installer is built the way a release would build it, nothing is
published). Sizes in MB (1 MB = 1 048 576 bytes). Budgets are in `installer-budgets.json` and checked by
`packaging/check_sizes.py` in the same workflow; a build over its budget fails.

| Installer | Before (e8b6844, one engine) | Now (cebbc05, two engines on x86-64) | Budget |
| --- | --- | --- | --- |
| Windows NSIS (`-setup.exe`) | 55.0 | 65.6 | 70 |
| Windows MSI | 73.7 | 88.0 | 95 |
| macOS dmg, Apple silicon | 43.0 | 43.0 (one engine, the fast one) | 65 |
| macOS dmg, Intel | 45.4 | 59.6 | 65 |
| Linux `.deb` / `.rpm` | n/a (job failed on a Maven 429) | 41.2 / 41.2 | 45 |
| Linux AppImage | n/a | 117.1 | 125 |

## Why the budgets are not lower

The first budgets (nsis 80, msi 80, dmg 70, deb 30, rpm 30, appimage 90) were targets set before anything was measured.
What is in an installer: the shell (Tauri + the system web view's loader), the web UI, the engine, and the minimal FFmpeg
(about 16 MB as a program, `ffmpeg.md`), mpv on Windows and macOS. The engine is a GraalVM native image of about 42 MB.

* **Two engines on x86-64.** A native image fixes the CPU features it may use when it is built. The portable build
  (`-march=compatibility`) runs SHA-1, which is half the CPU of a download, as plain Java at 200-380 MB/s; the build that
  names the SHA instructions runs it at about 1.8 GB/s (measurements in `sha1-trial.md`). Intel CPUs before Ice Lake
  (2019) and many older ones have no SHA instructions, and a build that names them stops with an illegal instruction
  there. So the x86-64 installers carry both (`peernexus` and `peernexus-sha`), and the shell chooses at start with
  `is_x86_feature_detected!("sha")`. The price is one more engine: +10.6 MB NSIS, +14.3 MB MSI, +14.2 MB dmg Intel.
  The measured effect on the same benchmark: 11.1 CPU-s per GB with the portable build, 5.5 with the fast one, and a
  speed that went from 170 to 226 MB/s against qBittorrent's 233. Apple silicon always has the SHA instructions, so the
  macOS arm64 installer carries only the fast build and did not grow.
* **MSI is bigger than NSIS** for the same files: the MSI cabinet compresses less than the NSIS LZMA stream. Only the
  size of the MSI differs; it is the format that company installers want, so it stays.
* **Linux packages are 41 MB** because they carry both engines and the minimal FFmpeg and use the system's web view and
  mpv. The AppImage also carries the web view's libraries, which is why it is 117 MB.

What was tried to make them smaller and did not help is in `sha1-trial.md` (`RuntimeCheckedCPUFeatures` does not give a
runtime choice in a native image, so one engine cannot do both) and `ffmpeg.md` (the FFmpeg is already the minimal build).

## Decisions

* **No code signing.** The installers are unsigned. The README and `packaging/README.md` say how to install an unsigned
  program (SmartScreen: More info, Run anyway; macOS: right-click, Open, or `xattr -d com.apple.quarantine`). CI is
  ready for signing (the steps take certificates from secrets) and does not sign while the secrets are not set.
* **mpv on Linux.** The `.deb` and `.rpm` depend on the distribution's `mpv`. The AppImage does not bundle one: there is
  no pinned static mpv build for Linux that can be checked the way the Windows and macOS ones are (`mpv-sources.txt`),
  and bundling mpv with its libraries (GPL) would add tens of MB to an AppImage that is already over 100 MB. Instead the
  app says so when it needs mpv and cannot find it: "... cannot be played because mpv was not found. Install mpv
  (https://mpv.io/installation/: apt install mpv, brew install mpv, or a Windows build) and PeerNexus finds it, or set
  PEERNEXUS_MPV ...". Every Linux distribution has mpv in its repositories.
* **FFmpeg** is the minimal LGPL build made from source in CI for all four platforms (`ffmpeg.md`).
