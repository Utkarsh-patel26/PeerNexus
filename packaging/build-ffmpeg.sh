#!/usr/bin/env bash
# Builds the minimal FFmpeg that the installers carry, from source, for the system this runs on.
#
# What the watch party uses FFmpeg for: reading a movie file a browser cannot play (the common containers and codecs),
# scaling it to at most 1080 lines and making a streamable MP4 (H.264 video, AAC sound) out of it. So the build has
#   - only the demuxers, decoders, parsers, filters and the MP4 muxer that does, and the file and pipe protocols;
#   - the hardware H.264 encoders of the system (NVENC, Quick Sync, AMF on Windows and Linux where they exist, and
#     VideoToolbox on macOS) and OpenH264 (BSD) as the software fallback; the AAC encoder is FFmpeg's own.
# It is built without --enable-gpl, --enable-nonfree and --enable-version3, so it is LGPL-2.1: no x264, no x265, no
# fdk-aac. packaging/check-ffmpeg.sh verifies that on the result.
#
# OpenH264 is built from Cisco's source; the BSD licence covers the code, while Cisco's patent grant covers only the
# binaries Cisco itself distributes. Whoever ships a build made here carries the H.264 patent position of any H.264 encoder
# (the same as with the hardware encoders' vendors' drivers); this is recorded in docs/native/ffmpeg.md.
#
# Usage: packaging/build-ffmpeg.sh <output folder>      (puts ffmpeg[.exe] and BUILDINFO.txt there)
# Linux: needs build-essential nasm pkg-config cmake libva-dev libdrm-dev curl xz-utils.
# macOS: needs nasm (Intel only), pkg-config. Windows: run in an MSYS2 MINGW64 shell with mingw-w64-x86_64-toolchain,
# nasm, make, diffutils, pkgconf, cmake, ninja, curl, xz, tar.
set -euo pipefail
out="${1:?usage: build-ffmpeg.sh <output folder>}"
here="$(cd "$(dirname "$0")" && pwd)"
jobs="$(nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 2)"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) system=windows; exe=.exe ;;
  Darwin) system="macos-$(uname -m)"; exe= ;;
  *) system=linux; exe= ;;
esac
work="${FFMPEG_WORK:-$(mktemp -d)}"
prefix="$work/prefix"
mkdir -p "$work/src" "$prefix" "$out"
out="$(cd "$out" && pwd)"  # absolute: the build changes directory
export PKG_CONFIG_PATH="$prefix/lib/pkgconfig:$prefix/lib64/pkgconfig:${PKG_CONFIG_PATH:-}"

fetch() { # name -> extracted folder (printed)
  local name="$1" line url sha file actual
  line="$(grep -E "^$name " "$here/ffmpeg-build-sources.txt")"
  read -r _ url sha <<<"$line"
  file="$work/src/$(basename "$url")"
  [ -f "$file" ] || curl -fsSL --connect-timeout 20 --max-time 600 --retry 3 --retry-all-errors -o "$file" "$url"
  actual="$( (sha256sum "$file" 2>/dev/null || shasum -a 256 "$file") | cut -d' ' -f1)"
  if [ "$actual" != "$sha" ]; then echo "$name: the download does not match its pinned sha256 (got $actual)" >&2; exit 1; fi
  mkdir -p "$work/src/$name"
  tar -xf "$file" -C "$work/src/$name" --strip-components=1
  echo "$work/src/$name"
}

configure_extra=()
# NVENC (Windows, Linux): the headers only; the program loads the driver's library when it runs
if [ "$system" = windows ] || [ "$system" = linux ]; then
  dir="$(fetch nv-codec-headers)"
  make -C "$dir" PREFIX="$prefix" install
  configure_extra+=(--enable-ffnvcodec --enable-nvenc --enable-encoder=h264_nvenc)
fi
# AMF (Windows): the headers only
if [ "$system" = windows ]; then
  dir="$(fetch amf-headers)"
  mkdir -p "$prefix/include"
  cp -R "$dir/AMF" "$prefix/include/AMF"
  configure_extra+=(--enable-amf --enable-encoder=h264_amf)
fi
# Quick Sync (Windows, Linux): the oneVPL dispatcher, which finds the Intel runtime at run time
if [ "$system" = windows ] || [ "$system" = linux ]; then
  dir="$(fetch libvpl)"
  vpl_flags=()
  # MinGW: the dispatcher defines wcscpy_s as a macro before windows.h brings in stralign.h, which uses the real one
  [ "$system" = windows ] && vpl_flags=(-DCMAKE_CXX_FLAGS="-include windows.h")
  cmake -S "$dir" -B "$work/vpl-build" -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$prefix" \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_TOOLS=OFF -DBUILD_EXAMPLES=OFF -DBUILD_TESTS=OFF -DBUILD_PREVIEW=OFF \
    -DINSTALL_EXAMPLE_CODE=OFF -DBUILD_EXPERIMENTAL=OFF -DCMAKE_INSTALL_LIBDIR=lib ${vpl_flags[@]+"${vpl_flags[@]}"}
  cmake --build "$work/vpl-build" -j "$jobs"
  cmake --install "$work/vpl-build"
  configure_extra+=(--enable-libvpl --enable-encoder=h264_qsv)
fi
# VideoToolbox (macOS)
if [ "${system%%-*}" = macos ]; then
  configure_extra+=(--enable-videotoolbox --enable-encoder=h264_videotoolbox)
fi

# OpenH264, the software H.264 encoder, built static
dir="$(fetch openh264)"
case "$system" in
  windows) o=(OS=mingw_nt ARCH=x86_64) ;;
  macos-arm64) o=(OS=darwin ARCH=arm64) ;;
  macos-x86_64) o=(OS=darwin ARCH=x86_64) ;;
  *) o=(OS=linux ARCH=x86_64) ;;
esac
make -C "$dir" -j "$jobs" "${o[@]}" PREFIX="$prefix" BUILDTYPE=Release install-static >/dev/null 2>"$work/openh264.err" || { tail -40 "$work/openh264.err" >&2; exit 1; }
configure_extra+=(--enable-libopenh264 --enable-encoder=libopenh264)

ffdir="$(fetch ffmpeg)"
demuxers=matroska,mov,avi,mpegts,mpegps,ogg,flv,asf,mp3,wav,flac,aac,ac3,eac3,dts,dtshd,truehd,mpegvideo,h264,hevc,m4v,ivf
decoders=h264,hevc,mpeg4,mpeg2video,mpeg1video,vc1,wmv1,wmv2,wmv3,msmpeg4v1,msmpeg4v2,msmpeg4v3,h263,h263p,vp8,vp9,theora,mjpeg
decoders+=,aac,aac_latm,ac3,eac3,mp3,mp3float,mp2,mp2float,opus,vorbis,flac,alac,dca,truehd,mlp,wmav1,wmav2,wmapro
decoders+=,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_f32le,pcm_u8,pcm_bluray,pcm_dvd
parsers=h264,hevc,aac,aac_latm,ac3,mpegaudio,mpeg4video,mpegvideo,vc1,vp8,vp9,opus,vorbis,flac,dca,h263,mjpeg
bsfs=aac_adtstoasc,h264_mp4toannexb,hevc_mp4toannexb,extract_extradata,vp9_superframe,vp9_superframe_split,mpeg4_unpack_bframes,null,setts,dts2pts
filters=scale,format,aformat,aresample,anull,null,fps,setpts,asetpts,buffer,buffersink,abuffer,abuffersink,copy

ldflags=()
[ "$system" = windows ] && ldflags=(--extra-ldflags="-static -static-libgcc" --extra-libs="-lstdc++ -lcfgmgr32 -lole32 -ladvapi32 -lshlwapi")
[ "$system" = linux ] && ldflags=(--extra-ldflags="-static-libgcc" --extra-libs="-lstdc++ -ldl -lpthread")
mkdir -p "$work/ffbuild"
cd "$work/ffbuild"
if ! "$ffdir/configure" --prefix="$work/ffinstall" --pkg-config-flags=--static \
  --disable-everything --disable-autodetect --disable-doc --disable-debug --disable-network --disable-ffplay --disable-ffprobe \
  --enable-ffmpeg --enable-avfilter --enable-swscale --enable-swresample \
  --enable-protocol=file,pipe --enable-demuxer="$demuxers" --enable-decoder="$decoders" --enable-parser="$parsers" \
  --enable-bsf="$bsfs" --enable-muxer=mp4,null --enable-encoder=aac,wrapped_avframe,pcm_s16le --enable-filter="$filters" \
  ${ldflags[@]+"${ldflags[@]}"} ${configure_extra[@]+"${configure_extra[@]}"}; then
  tail -80 ffbuild/config.log >&2
  exit 1
fi
make -j "$jobs"
strip "ffmpeg$exe" 2>/dev/null || true
cp "ffmpeg$exe" "$out/ffmpeg$exe"
{
  echo "FFmpeg minimal build for $system, built $(date -u +%Y-%m-%dT%H:%MZ)"
  cat "$here/ffmpeg-build-sources.txt" | grep -v '^#'
  echo "sha256 of the program: $( (sha256sum "$out/ffmpeg$exe" 2>/dev/null || shasum -a 256 "$out/ffmpeg$exe") | cut -d' ' -f1)"
  "$out/ffmpeg$exe" -hide_banner -buildconf 2>&1 | head -80 || true
} > "$out/BUILDINFO.txt"
cp "$ffdir/COPYING.LGPLv2.1" "$out/COPYING.LGPLv2.1"
printf 'FFmpeg is a separate program (LGPL-2.1, built from the source pinned in packaging/ffmpeg-build-sources.txt), shipped beside PeerNexus and run as its own process.\nIt includes OpenH264 (BSD-2-Clause, Cisco) and, where listed in BUILDINFO.txt, headers of NVENC, AMF and oneVPL (MIT).\n' > "$out/PEERNEXUS-FFMPEG-NOTICE.txt"
echo "built $out/ffmpeg$exe ($(du -h "$out/ffmpeg$exe" | cut -f1))"
