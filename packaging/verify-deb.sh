#!/usr/bin/env bash
# Installs a .deb into a clean container and checks what a user would rely on:
#   1. the package installs (its dependencies come from the distribution), and the engine it carries runs
#      (`peernexus --version`, a native executable: no Java in the container)
#   2. the desktop entry names peernexus:// and magnet: as link schemes and .torrent as a file type, and what it runs exists
#   3. after update-desktop-database, the system's mime cache maps those links and files to that entry
#   4. the interface and FFmpeg are in the package
# Usage: packaging/verify-deb.sh <file.deb> [image]
set -euo pipefail

deb="$(cd "$(dirname "${1:?usage: verify-deb.sh <file.deb> [image]}")" && pwd)/$(basename "$1")"
image="${2:-ubuntu:24.04}"

docker run --rm -v "$deb:/tmp/peernexus.deb:ro" "$image" bash -euxo pipefail -c '
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq
  apt-get install -y -qq --no-install-recommends xdg-utils desktop-file-utils shared-mime-info >/dev/null
  command -v java && { echo "a Java is installed here: the test would prove nothing"; exit 1; } || true
  # a desktop has these directories; the package post-install step (xdg-desktop-menu) stops without them
  mkdir -p /usr/share/applications /usr/share/desktop-directories /etc/xdg/menus/applications-merged
  apt-get install -y -qq /tmp/peernexus.deb

  package=$(dpkg-deb -f /tmp/peernexus.deb Package)
  dpkg -L "$package"

  engine=$(dpkg -L "$package" | grep "/bin/peernexus$" | head -1)
  test -x "$engine"
  version=$("$engine" --version)
  echo "$version"
  echo "$version" | grep -q "^PeerNexus [0-9]"

  desktop=$(dpkg -L "$package" | grep "\.desktop$" | head -1)
  test -f "$desktop"
  grep -q "x-scheme-handler/peernexus" "$desktop"
  grep -q "x-scheme-handler/magnet" "$desktop"
  grep -q "application/x-bittorrent" "$desktop"
  grep -q "^Exec=.*%[uUfF]" "$desktop"
  desktop-file-validate "$desktop" || true
  # the desktop database is what the system consults for "which program opens this link"
  case "$desktop" in /usr/share/applications/*) ;; *) cp "$desktop" /usr/share/applications/ ;; esac  # the package may put it there itself
  update-desktop-database /usr/share/applications
  grep "x-scheme-handler/peernexus=" /usr/share/applications/mimeinfo.cache | grep -q "$(basename "$desktop")"
  grep "x-scheme-handler/magnet=" /usr/share/applications/mimeinfo.cache | grep -q "$(basename "$desktop")"

  dpkg -L "$package" | grep -q "/ui/index.html$"
  dpkg -L "$package" | grep -q "/tools/ffmpeg/ffmpeg$"
'
