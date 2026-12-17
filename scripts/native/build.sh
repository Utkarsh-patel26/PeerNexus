#!/bin/sh
# Build the headless daemon as a native executable with GraalVM native-image.
# Usage: scripts/native/build.sh <classes-or-jar> <output-dir>
# The input is the class path of the daemon: target/classes and the jars it needs.
#
# NATIVE_FLAVOUR=fast builds the engine for CPUs that have the SHA instructions (the x86-64 SHA extensions: AMD Zen,
# Intel from Ice Lake and Alder Lake; the Arm crypto extensions: every Apple silicon chip). A native executable does not
# choose its SHA-1 code at run time as the JVM does, so a plain build hashes at 200 to 380 MB/s in Java code and this one at
# 1.4 to 2 GB/s (docs/native/sha1-trial.md). A fast build stops with "illegal instruction" on a CPU without them: the
# shell picks the plain one there (src-tauri/src/main.rs).
set -eu
case "${NATIVE_FLAVOUR:-plain}" in
  fast)
    case "$(uname -m)" in
      arm64|aarch64) FLAVOUR_FLAGS="-H:CPUFeatures=FP,ASIMD,CRC32,LSE,SHA1,SHA2,AES,PMULL" ;;
      *) FLAVOUR_FLAGS="-H:CPUFeatures=SSE,SSE2,SSE3,SSSE3,SSE4_1,SSE4_2,POPCNT,SHA" ;;
    esac ;;
  *) FLAVOUR_FLAGS="" ;;
esac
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
  $FLAVOUR_FLAGS \
  ${NATIVE_IMAGE_EXTRA:-} \
  -cp "$INPUT" \
  -o "$OUT/peernexus" \
  com.example.jtorrent.Main
