#!/usr/bin/env bash
# DirectVC: Repeatable custom WebRTC build script for arm64-v8a with H.265 enabled
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
BUILD_DIR="${1:-$HOME/webrtc_build}"
OUTPUT_AAR="${2:-$REPO_DIR/app/libs/libwebrtc.aar}"
echo "Setting up WebRTC custom build in $BUILD_DIR..."

mkdir -p "$BUILD_DIR"
cd "$BUILD_DIR"

if [ ! -d "depot_tools" ]; then
    echo "Cloning depot_tools..."
    git clone --depth 1 https://chromium.googlesource.com/chromium/tools/depot_tools.git
fi
export PATH="$BUILD_DIR/depot_tools:$PATH"

if [ ! -d "src" ]; then
    echo "Fetching WebRTC for Android..."
    fetch --nohooks --no-history webrtc_android
fi

cd "$BUILD_DIR/src"

# Apply patches from repo
echo "Applying DirectVC WebRTC custom patches..."
if [ -f "$REPO_DIR/patches/0001-java17-release.patch" ]; then
    (cd build && git apply --check "$REPO_DIR/patches/0001-java17-release.patch" 2>/dev/null && git apply "$REPO_DIR/patches/0001-java17-release.patch" || echo "Patch 0001 already applied or skipped")
fi
if [ -f "$REPO_DIR/patches/0002-aes256-srtp-dtls.patch" ]; then
    (git apply --check "$REPO_DIR/patches/0002-aes256-srtp-dtls.patch" 2>/dev/null && git apply "$REPO_DIR/patches/0002-aes256-srtp-dtls.patch" || echo "Patch 0002 already applied or skipped")
fi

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
enable_libaom = false
rtc_include_dav1d_in_internal_decoder_factory = false
'

echo "Building native libjingle_peerconnection_so and Java bindings..."
autoninja -C out/Release-arm64 -j 4 sdk/android:libjingle_peerconnection_so sdk/android:libwebrtc

echo "Packaging custom libwebrtc.aar into $OUTPUT_AAR..."
mkdir -p "$(dirname "$OUTPUT_AAR")"
python3 -c "
import zipfile, os
with zipfile.ZipFile('$OUTPUT_AAR', 'w', compression=zipfile.ZIP_DEFLATED) as aar:
    aar.write('sdk/android/AndroidManifest.xml', 'AndroidManifest.xml')
    aar.write('out/Release-arm64/lib.java/sdk/android/libwebrtc.jar', 'classes.jar')
    aar.write('out/Release-arm64/libjingle_peerconnection_so.so', 'jni/arm64-v8a/libjingle_peerconnection_so.so')
print('Built AAR size:', os.path.getsize('$OUTPUT_AAR'))
"

echo "Build complete. Artifact: $OUTPUT_AAR"
