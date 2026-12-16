#!/usr/bin/env bash
# Builds the installer for the system this runs on from the jar in target/ and the built interface in ui/dist:
#   Linux   -> .deb and .rpm        Windows -> .msi        macOS -> .dmg
# Usage: packaging/build-installer.sh <version> [output-dir]      (the version of the tag, e.g. 1.2.3 or 1.2.3-rc1)
# Needs a JDK 21 with jpackage; the .msi needs WiX 3 (present on GitHub's Windows runners), the .rpm needs rpmbuild.
set -euo pipefail

version="${1:?usage: build-installer.sh <version> [output-dir]}"
out="${2:-installers}"
here="$(cd "$(dirname "$0")" && pwd)"
root="$(dirname "$here")"
build_dir="${BUILD_DIR:-target}"
jar="$root/$build_dir/peernexus.jar"
[ -f "$jar" ] || { echo "missing $jar: run mvn verify first" >&2; exit 1; }
[ -f "$root/ui/dist/index.html" ] || { echo "missing ui/dist: run npm ci && npm run build in ui/ first" >&2; exit 1; }

# jpackage wants 1-3 numeric parts, and a macOS version must not start with 0
numeric="$(printf '%s' "$version" | sed -E 's/^v//; s/[-+].*$//' | cut -d. -f1-3)"
case "$numeric" in
  [0-9]*) ;;
  *) echo "cannot make an installer version out of '$version'" >&2; exit 1 ;;
esac
[ "$(uname -s)" = Darwin ] && [ "${numeric%%.*}" = 0 ] && numeric="1.${numeric#*.}"

stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
mkdir -p "$stage/input" "$stage/resources" "$root/$out"
cp "$jar" "$stage/input/peernexus.jar"
# the interface sits next to the program's folder, where the server looks for a ui folder
mkdir -p "$stage/content" && cp -r "$root/ui/dist" "$stage/content/ui"

modules="java.base,java.desktop,java.logging,java.management,java.naming,java.net.http,java.prefs,java.sql,java.xml,jdk.unsupported,jdk.crypto.ec,jdk.httpserver,java.scripting,jdk.jfr"
common=(
  --name PeerNexus
  --app-version "$numeric"
  --vendor PeerNexus
  --description "Share files with a link"
  --input "$stage/input"
  --main-jar peernexus.jar
  --main-class com.example.jtorrent.Main
  --add-modules "$modules"
  --app-content "$stage/content/ui"
  --java-options "-Xmx512m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k"
  --dest "$root/$out"
)

# mpv for the installers of Windows and macOS (from packaging/mpv-sources.txt, checked against its sha256); the Linux
# packages depend on the distribution's mpv instead. No pinned source, no bundle: the app then finds mpv elsewhere.
if [ "${PEERNEXUS_BUNDLE_MPV:-1}" = 1 ]; then
  content="$(bash "$here/fetch-mpv.sh" "$stage/mpv-work")"
  [ -z "$content" ] || common+=(--app-content "$content/mpv")
fi

case "$(uname -s)" in
  Linux)
    cp "$here/linux/jpackage.desktop" "$stage/resources/PeerNexus.desktop"
    for type in deb rpm; do
      command -v rpmbuild >/dev/null 2>&1 || [ "$type" = deb ] || { echo "no rpmbuild: skipping the .rpm"; continue; }
      jpackage "${common[@]}" --type "$type" --resource-dir "$stage/resources" \
        --linux-shortcut --linux-menu-group "Network;FileTransfer" --install-dir /opt \
        --linux-package-deps mpv
    done
    ;;
  Darwin)
    # jpackage's own Info.plist with CFBundleURLTypes added, so that peernexus:// links open PeerNexus
    cp "$here/macos/Info.plist" "$stage/resources/Info.plist"
    jpackage "${common[@]}" --type dmg --mac-package-identifier org.peernexus.app --resource-dir "$stage/resources"
    # one installer per architecture (it bundles an mpv of that architecture): name it so that two do not collide
    for dmg in "$root/$out"/*.dmg; do
      case "$dmg" in *-arm64.dmg|*-x86_64.dmg) ;; *) mv "$dmg" "${dmg%.dmg}-$(uname -m).dmg" ;; esac
    done
    ;;
  MINGW*|MSYS*|CYGWIN*)
    jpackage "${common[@]}" --type msi --win-menu --win-shortcut --win-per-user-install \
      --win-dir-chooser --win-upgrade-uuid 6f0f0b8a-3b7a-4f56-9d5c-0a9a1d3e5c11
    ;;
  *) echo "unsupported system: $(uname -s)" >&2; exit 1 ;;
esac
ls -l "$root/$out"
