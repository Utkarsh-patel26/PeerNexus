#!/bin/sh
# Build the headless daemon as a native executable with GraalVM native-image.
# Usage: scripts/native/build.sh <classes-or-jar> <output-dir>
# The input is the class path of the daemon: target/classes and the jars it needs, never the JavaFX ones.
set -eu
INPUT="$1"
OUT="${2:-native-out}"
mkdir -p "$OUT"
# on Windows the tool is native-image.cmd, which a POSIX shell does not find under its short name
NI=native-image
command -v native-image >/dev/null 2>&1 || NI=native-image.cmd
"$NI" \
  --no-fallback \
  -O2 \
  -march=compatibility \
  --enable-url-protocols=http,https \
  -R:MaxHeapSize=160m \
  -R:MaxNewSize=24m \
  -cp "$INPUT" \
  -o "$OUT/peernexus" \
  com.example.jtorrent.DaemonMain
