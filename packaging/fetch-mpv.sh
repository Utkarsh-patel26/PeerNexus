#!/usr/bin/env bash
# Downloads the mpv for this system listed in packaging/mpv-sources.txt, checks its sha256, and unpacks it into
# <dir>/mpv (default: a new folder). Prints the folder to use as --app-content, or nothing when there is no pinned source.
# mpv stays a separate program in its own folder: PeerNexus never links it (it is GPL), the installer only ships it.
# Usage: packaging/fetch-mpv.sh <work-dir>
set -euo pipefail
work="${1:?usage: fetch-mpv.sh <work-dir>}"
here="$(cd "$(dirname "$0")" && pwd)"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) system=windows ;;
  Darwin) system="macos-$(uname -m)" ;;
  *) exit 0 ;;
esac
read -r _ url sha type < <(grep -E "^$system " "$here/mpv-sources.txt" || true)
if [ -z "${url:-}" ] || [ "$url" = "-" ] || [ "${sha:--}" = "-" ]; then
  echo "no pinned mpv for $system: the installer is built without mpv" >&2
  exit 0
fi
mkdir -p "$work/dl" "$work/content/mpv"
archive="$work/dl/mpv.$type"
curl -fsSL --retry 3 -o "$archive" "$url"
actual="$(sha256sum "$archive" 2>/dev/null | cut -d' ' -f1 || shasum -a 256 "$archive" | cut -d' ' -f1)"
if [ "$actual" != "$sha" ]; then
  echo "the mpv download does not match its pinned sha256 (got $actual): not bundling it" >&2
  exit 1
fi
case "$type" in
  7z) 7z x -y -o"$work/content/mpv" "$archive" >/dev/null ;;
  zip) unzip -q -o "$archive" -d "$work/content/mpv" ;;
  *) tar -xf "$archive" -C "$work/content/mpv" ;;
esac
if [ "${system#macos}" != "$system" ]; then
  # the archive holds mpv.app (or a folder with it): ship the bundle (its libraries are inside it)
  app="$(find "$work/content/mpv" -maxdepth 2 -name mpv.app -type d | head -1)"
  [ -n "$app" ] || { echo "no mpv.app in the archive" >&2; exit 1; }
  mv "$app" "$work/content/mpv.app.tmp"
  rm -rf "$work/content/mpv"
  mkdir -p "$work/content/mpv"
  mv "$work/content/mpv.app.tmp" "$work/content/mpv/mpv.app"
  [ -x "$work/content/mpv/mpv.app/Contents/MacOS/mpv" ] || { echo "no mpv program in mpv.app" >&2; exit 1; }
else
  [ -e "$work/content/mpv/mpv.exe" ] || [ -e "$work/content/mpv/mpv" ] || { echo "no mpv program in the archive" >&2; exit 1; }
fi
cp "$here/mpv-LICENSE-NOTICE.txt" "$work/content/mpv/PEERNEXUS-MPV-NOTICE.txt"
echo "$work/content"
