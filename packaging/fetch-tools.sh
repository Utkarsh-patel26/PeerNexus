#!/usr/bin/env bash
# Fills <dest> (src-tauri/tools) with the programs the installer carries beside the app: mpv (Windows and macOS; the Linux
# packages use the system's) and FFmpeg, each in its own folder, each checked against the sha256 pinned in
# packaging/mpv-sources.txt and packaging/ffmpeg-sources.txt. A system with nothing pinned gets an installer without it.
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
content="$(bash "$here/fetch-mpv.sh" "$work/mpv" || true)"
if [ -n "$content" ] && [ -d "$content/mpv" ]; then
  rm -rf "$dest/mpv"
  cp -R "$content/mpv" "$dest/mpv"
  echo "mpv: bundled for $system"
else
  echo "mpv: not bundled for $system"
fi

# FFmpeg
line="$(grep -E "^$system " "$here/ffmpeg-sources.txt" || true)"
read -r _ url sha type member <<<"$line"
if [ -z "${url:-}" ] || [ "$url" = "-" ] || [ "${sha:--}" = "-" ]; then
  echo "ffmpeg: not bundled for $system (nothing pinned)"
  exit 0
fi
mkdir -p "$work/ffmpeg-dl"
archive="$work/ffmpeg-dl/archive.$type"
curl -fsSL --connect-timeout 20 --max-time 300 --retry 3 --retry-all-errors -o "$archive" "$url"
actual="$( (sha256sum "$archive" 2>/dev/null || shasum -a 256 "$archive") | cut -d' ' -f1)"
if [ "$actual" != "$sha" ]; then
  echo "the FFmpeg download does not match its pinned sha256 (got $actual): not bundling it" >&2
  exit 1
fi
mkdir -p "$dest/ffmpeg"
python=python3; "$python" --version >/dev/null 2>&1 || python=python  # (on Windows python3 can be a Store stub)
"$python" "$here/extract_member.py" "$archive" "$type" "$member" "$dest/ffmpeg"
printf 'FFmpeg is a separate program (GPL build), shipped beside PeerNexus and run as its own process. Source and licence: see the pinned URL in packaging/ffmpeg-sources.txt.\n' > "$dest/ffmpeg/PEERNEXUS-FFMPEG-NOTICE.txt"
echo "ffmpeg: bundled for $system ($member)"
