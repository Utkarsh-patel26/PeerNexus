#!/usr/bin/env bash
# Fills <dest> (src-tauri/tools) with the programs the installer carries beside the app: mpv (Windows and macOS; the Linux
# packages use the system's, see packaging/README.md) checked against the sha256 pinned in packaging/mpv-sources.txt, and the
# FFmpeg that CI built from source. A system with nothing to bundle gets an installer without it.
# Usage: packaging/fetch-tools.sh <dest>
set -euo pipefail
dest="${1:?usage: fetch-tools.sh <dest>}"
here="$(cd "$(dirname "$0")" && pwd)"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) system=windows ;;
  Darwin) system="macos-$(uname -m)" ;;
  *) system=linux ;;
esac
work="$(mktemp -d)"
mkdir -p "$dest"

# mpv: the existing script puts it in <work>/content/mpv
content="$(bash "$here/fetch-mpv.sh" "$work/mpv")"
if [ "$system" = windows ] && { [ -z "$content" ] || [ ! -s "$content/mpv/mpv.exe" ]; }; then
  echo "Windows installers require the pinned mpv.exe" >&2
  exit 1
fi
if [ -n "$content" ] && [ -d "$content/mpv" ]; then
  rm -rf "$dest/mpv"
  cp -R "$content/mpv" "$dest/mpv"
  echo "mpv: bundled for $system"
else
  echo "mpv: not bundled for $system"
fi

# FFmpeg: not a download of somebody else's binary. The minimal LGPL build of packaging/build-ffmpeg.sh, made by CI
# (.github/actions/ffmpeg) into $FFMPEG_DIR (default ffmpeg-out) before this runs; without it the installer has no FFmpeg
# and the app looks for one on the PATH (README, "Watch party").
built="${FFMPEG_DIR:-ffmpeg-out}"
if [ "$system" = windows ] && [ ! -s "$built/ffmpeg.exe" ]; then
  echo "Windows installers require ffmpeg.exe in $built" >&2
  exit 1
fi
exe="$built/ffmpeg"; [ -f "$built/ffmpeg.exe" ] && exe="$built/ffmpeg.exe"
if [ ! -f "$exe" ]; then
  echo "ffmpeg: not bundled for $system (no build in $built)"
  exit 0
fi
rm -rf "$dest/ffmpeg"
mkdir -p "$dest/ffmpeg"
cp "$built"/* "$dest/ffmpeg/"
echo "ffmpeg: bundled for $system ($(basename "$exe"), $(du -h "$exe" | cut -f1))"
