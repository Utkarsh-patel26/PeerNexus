#!/bin/sh
# Build the headless daemon as a native executable with GraalVM native-image.
# Usage: scripts/native/build.sh <classes-or-jar> <output-dir>
# The input is the class path of the daemon: target/classes and the jars it needs, never the JavaFX ones.
set -eu
INPUT="$1"
OUT="${2:-native-out}"
mkdir -p "$OUT"
native-image \
  --no-fallback \
  -O2 \
  -march=compatibility \
  --enable-url-protocols=http,https \
  -R:MaxHeapSize=160m \
  -R:MaxNewSize=24m \
  -cp "$INPUT" \
  -o "$OUT/peernexus" \
  com.example.jtorrent.DaemonMain
