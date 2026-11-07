#!/usr/bin/env bash
# DirectVC: Repeatable custom WebRTC build script for arm64-v8a with H.265 enabled
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
BUILD_DIR="${1:-$HOME/webrtc_build}"
OUTPUT_AAR="${2:-$REPO_DIR/app/libs/libwebrtc.aar}"
WEBRTC_REVISION="d2a33df5a6ecee860e7d30691cdd8376d02f8f11"

echo "Setting up WebRTC custom build in $BUILD_DIR..."

mkdir -p "$BUILD_DIR"
cd "$BUILD_DIR"

if [ ! -d "depot_tools" ]; then
    echo "Cloning depot_tools..."
    git clone --depth 1 https://chromium.googlesource.com/chromium/tools/depot_tools.git
fi
export PATH="$BUILD_DIR/depot_tools:$PATH"

if [ ! -d "src" ]; then
    echo "Fetching WebRTC for Android at pinned revision $WEBRTC_REVISION..."
    fetch --nohooks --no-history webrtc_android
    (cd src && git checkout "$WEBRTC_REVISION" && gclient sync -D --no-history --nohooks && gclient runhooks)
fi

cd "$BUILD_DIR/src"

# Function to strictly apply patches without silently swallowing errors
apply_patch_strict() {
    local patch_path="$1"
    local target_dir="${2:-.}"
    local patch_name
    patch_name="$(basename "$patch_path")"
    echo "Processing patch: $patch_name..."
    if [ ! -f "$patch_path" ]; then
        echo "ERROR: Patch file $patch_path does not exist!" >&2
        exit 1
    fi

    # Check if the patch is already cleanly applied
    if git -C "$target_dir" apply --reverse --check "$patch_path" &>/dev/null; then
        echo "Patch $patch_name is already applied."
    else
        echo "Applying $patch_name to $target_dir..."
        if ! git -C "$target_dir" apply "$patch_path"; then
            echo "ERROR: Failed to apply $patch_name cleanly!" >&2
            exit 1
        fi
        echo "Successfully applied $patch_name."
    fi
}

echo "Applying DirectVC WebRTC custom patches..."
apply_patch_strict "$REPO_DIR/patches/0001-java17-release.patch" "$BUILD_DIR/src/build"
apply_patch_strict "$REPO_DIR/patches/0002-aes256-srtp-dtls.patch" "$BUILD_DIR/src"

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
