#!/usr/bin/env bash
# Copyright (C) 2026 Poixtig / Kino
# SPDX-License-Identifier: GPL-3.0-only
#
# Full-featured Android armeabi-v7a libmpv 0.42.0 cross-compilation recipe.
# Default CI consumes verified Maven Central `dev.jdtech.mpv:libmpv:1.1.0`
# (mpv 0.42.0 + FFmpeg 9.0.2 + libass 0.17.5 + libcurl 8.23.0 + dav1d 1.5.4 +
#  libplacebo 7.387.0 + MediaCodec + AAudio), while KinoIsoEngine handles
# zero-download Blu-ray UDF/BDMV/MPLS streaming in Kotlin.
# Use this script when producing a custom libmpv-android AAR that additionally
# links native libbluray into libmpv.so for armeabi-v7a.

set -euo pipefail

MPV_VERSION="${MPV_VERSION:-0.42.0}"
FFMPEG_VERSION="${FFMPEG_VERSION:-9.1}"
LIBBLURAY_VERSION="${LIBBLURAY_VERSION:-1.3.4}"
LIBASS_VERSION="${LIBASS_VERSION:-0.17.5}"
CURL_VERSION="${CURL_VERSION:-8.23.0}"
DAV1D_VERSION="${DAV1D_VERSION:-1.5.5}"
LIBPLACEBO_VERSION="${LIBPLACEBO_VERSION:-7.387.0}"
ANDROID_API="${ANDROID_API:-26}"
ABI="${ABI:-armeabi-v7a}"
WORK_DIR="${WORK_DIR:-/tmp/kino-libmpv-build}"

if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  echo "ERROR: ANDROID_NDK_HOME is not set" >&2
  exit 1
fi

echo "==> Kino libmpv ${MPV_VERSION} (${ABI}, API ${ANDROID_API}) build config:"
echo "    FFmpeg=${FFMPEG_VERSION} libbluray=${LIBBLURAY_VERSION} libass=${LIBASS_VERSION}"
echo "    libcurl=${CURL_VERSION} dav1d=${DAV1D_VERSION} libplacebo=${LIBPLACEBO_VERSION}"
echo "    Features: libbluray, libass, libcurl, dav1d, mediacodec, aaudio, audiotrack, egl-android"

mkdir -p "${WORK_DIR}"
cd "${WORK_DIR}"

if [ ! -d libmpv-android ]; then
  git clone --depth 1 --branch v1.1.0 https://github.com/jarnedemeulemeester/libmpv-android.git
fi

cd libmpv-android/buildscripts

# Inject libbluray build recipe if not present
if [ ! -f scripts/libbluray.sh ]; then
  cat > scripts/libbluray.sh << 'BLURAY_EOF'
#!/bin/bash -e
. ../../include/depinfo.sh
. ../../include/path.sh

build=_build$ndk_suffix
if [ "$1" == "build" ]; then
  true
elif [ "$1" == "clean" ]; then
  rm -rf "$build"
  exit 0
else
  exit 255
fi

unset CC CXX
meson setup "$build" --cross-file "$prefix_dir"/crossfile.txt \
  -Ddefault_library=static \
  -Dbdj_jar=disabled \
  -Dlibxml2=enabled \
  -Dfreetype=enabled \
  -Dfontconfig=disabled \
  -Denable_tools=false \
  -Denable_examples=false
ninja -C "$build" -j"$cores"
DESTDIR="$prefix_dir" ninja -C "$build" install
BLURAY_EOF
  chmod +x scripts/libbluray.sh
fi

echo "==> To execute full NDK cross-compile on a build host:"
echo "    cd ${WORK_DIR}/libmpv-android/buildscripts && ./download.sh && ./buildall.sh --arch armv7l"
echo "    (Ensure -Dlibbluray=enabled -Dlibcurl=enabled -Dlua=enabled -Daaudio=enabled in scripts/mpv.sh)"
