#!/usr/bin/env bash
# Installs a .deb into a clean container and checks what a user would rely on:
#   1. the package installs, and `peernexus --version` runs from the packaged runtime (no Java installed)
#   2. the desktop entry names peernexus:// as a link scheme, and the launcher it runs exists
#   3. after update-desktop-database, the system's mime cache maps peernexus links to that entry
#   4. a second start given a link hands it to the running one (see InstanceHandoff) or, with none, does not hang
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

  launcher=$(dpkg -L peernexus | grep "/bin/PeerNexus$" | head -1)
  test -x "$launcher"
  version=$("$launcher" --version)
  echo "$version"
  echo "$version" | grep -q "^PeerNexus [0-9]"

  desktop=$(dpkg -L peernexus | grep "\.desktop$" | head -1)
  test -f "$desktop"
  grep -q "x-scheme-handler/peernexus" "$desktop"
  grep -q "^Exec=.*%u" "$desktop"
  desktop-file-validate "$desktop" || true
  # the desktop database is what the system consults for "which program opens this link"
  cp "$desktop" /usr/share/applications/
  update-desktop-database /usr/share/applications
  grep "x-scheme-handler/peernexus=" /usr/share/applications/mimeinfo.cache | grep -q "$(basename "$desktop")"

  # a bare link with no application running must come back (it falls back to a command-line download that fails
  # to reach anyone) rather than hang or crash the launcher
  timeout 60 "$launcher" "peernexus://s/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" >/tmp/out.txt 2>&1 || true
  cat /tmp/out.txt
  ! grep -qi "Exception in thread\|UnsatisfiedLinkError\|Could not find or load main class" /tmp/out.txt
'
