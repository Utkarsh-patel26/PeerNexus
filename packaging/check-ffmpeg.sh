#!/usr/bin/env bash
# Checks a built FFmpeg: it is LGPL (no GPL or non-free component), it has the components the watch party needs, and it makes a
# playable MP4 out of the sample movie with the software H.264 encoder, the same way MovieService starts it.
# Usage: packaging/check-ffmpeg.sh <path of the ffmpeg program>
set -euo pipefail
ff="${1:?usage: check-ffmpeg.sh <ffmpeg>}"
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
license="$("$ff" -hide_banner -L 2>&1 | head -4 | tr '\r\n' '  ' | tr -s ' ')"  # the text wraps across lines
echo "$license"
case "$license" in *"Lesser General Public License"*) ;; *) echo "not LGPL"; exit 1 ;; esac
conf="$("$ff" -hide_banner -buildconf 2>&1)"
for bad in --enable-gpl --enable-nonfree --enable-version3 --enable-libx264 --enable-libx265 --enable-libfdk-aac; do
  case "$conf" in *"$bad"*) echo "the build has $bad"; exit 1 ;; esac
done
encoders="$("$ff" -hide_banner -encoders 2>&1)"
echo "$encoders" | grep -q libopenh264 || { echo "no OpenH264"; exit 1; }
echo "$encoders" | grep -qE "^ A[.A-Z]* aac " || { echo "no AAC encoder"; exit 1; }
"$ff" -hide_banner -loglevel error -nostdin -i "$here/testdata/sample.mkv" -map 0:v:0 -map "0:a:0?" \
  -vf "scale=-2:'min(1080,ih)'" -c:v libopenh264 -b:v 4M -allow_skip_frames 0 -pix_fmt yuv420p -c:a aac -b:a 160k -ac 2 \
  -f mp4 -movflags frag_keyframe+empty_moov+default_base_moof "$tmp/out.mp4"
test "$(wc -c < "$tmp/out.mp4")" -gt 5000
"$ff" -hide_banner -loglevel error -nostdin -i "$tmp/out.mp4" -f null - 2>&1 | head -5
echo "ffmpeg ok: $(wc -c < "$ff") bytes, made $(wc -c < "$tmp/out.mp4") bytes of MP4"
