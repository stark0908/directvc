#!/usr/bin/env bash
# Builds libreminder-engine.so inside a WebRTC checkout and puts it next to this script.
#
# Usage: WEBRTC=/path/to/webrtc linux/engine/build.sh
# WEBRTC holds depot_tools/ and src/, where src is at the revision of scripts/build_webrtc_custom.sh
# and has patches/0002-aes256-srtp-dtls.patch applied.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
src="${WEBRTC:?Set WEBRTC to the folder with depot_tools and src}/src"
export PATH="$WEBRTC/depot_tools:$PATH" DEPOT_TOOLS_UPDATE=0 DEPOT_TOOLS_METRICS=0

grep -q "DirectVC Section 3.3" "$src/rtc_base/openssl_stream_adapter.cc" ||
  { echo "The security patch is not applied in $src" >&2; exit 1; }

# The name in the desktop's sound settings.
sound="$src/modules/audio_device/linux/audio_device_pulse_linux.cc"
! grep -q '"WEBRTC VoiceEngine"' "$sound" || sed -i 's/"WEBRTC VoiceEngine"/"Reminder"/' "$sound"

mkdir -p "$src/reminder"
for file in "$here"/*.cc "$here"/*.h "$here/BUILD.gn" "$here/../../core/src/linuxX64Main/c/door.h"; do
  cmp -s "$file" "$src/reminder/$(basename "$file")" || cp "$file" "$src/reminder/"
done
# WebRTC only knows targets that its main file mentions.
grep -q '"//reminder:reminder-engine"' "$src/BUILD.gn" ||
  printf 'group("reminder") {\n  deps = [ "//reminder:reminder-engine" ]\n}\n' >>"$src/BUILD.gn"

out="$src/out/linux"
mkdir -p "$out"
cmp -s "$here/args.gn" "$out/args.gn" || { cp "$here/args.gn" "$out/args.gn"; (cd "$src" && gn gen out/linux); }
nice ninja -C "$out" -j "${JOBS:-10}" reminder-engine
strip -o "$here/libreminder-engine.so" "$out/libreminder-engine.so"
ls -l "$here/libreminder-engine.so"
