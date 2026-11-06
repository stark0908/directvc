#!/usr/bin/env bash
# DirectVC: Repeatable custom WebRTC build script for arm64-v8a with H.265 enabled
# Requirements: Linux x86_64 build host with >= 50 GB free disk space.
set -euo pipefail

BUILD_DIR="${1:-$HOME/webrtc_build}"
echo "Setting up WebRTC custom build in $BUILD_DIR..."

mkdir -p "$BUILD_DIR"
cd "$BUILD_DIR"

if [ ! -d "depot_tools" ]; then
    echo "Cloning depot_tools..."
    git clone https://chromium.googlesource.com/chromium/tools/depot_tools.git
fi
export PATH="$BUILD_DIR/depot_tools:$PATH"

if [ ! -d "src" ]; then
    echo "Fetching WebRTC for Android..."
    fetch --nohooks webrtc_android
    cd src
    git checkout branch-heads/6261  # Chromium WebRTC M124 stable
    gclient sync
    cd ..
fi

cd "$BUILD_DIR/src"

echo "Configuring GN arguments for arm64-v8a with H.265 enabled and minimal codecs..."
gn gen out/Release-arm64 --args='
target_os = "android"
target_cpu = "arm64"
is_debug = false
is_component_build = false
rtc_include_tests = false
rtc_use_h265 = true
rtc_use_h264 = true
rtc_libvpx_build_vp9 = false
rtc_enable_protobuf = false
rtc_enable_sctp = true
rtc_include_pulse_audio = false
rtc_enable_av1 = false
'

echo "Building libwebrtc.aar for DirectVC..."
autoninja -C out/Release-arm64 libwebrtc

echo "Build complete. Artifacts located in $BUILD_DIR/src/out/Release-arm64/"
