#!/usr/bin/env bash
# Builds the stand-in sidecar (src-tauri/dev-sidecar) into src-tauri/binaries/ under the name the shell wants, so that
# `cargo build` in src-tauri works on a machine with no native daemon. Not for releases: those use scripts/native/build.sh.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
triple="$(rustc -vV | sed -n 's/^host: //p')"
ext=""; case "$triple" in *windows*) ext=".exe" ;; esac
(cd "$root/src-tauri/dev-sidecar" && cargo build --release)
mkdir -p "$root/src-tauri/binaries"
cp "$root/src-tauri/dev-sidecar/target/release/peernexus-dev-sidecar$ext" "$root/src-tauri/binaries/peernexus-$triple$ext"
echo "src-tauri/binaries/peernexus-$triple$ext"
