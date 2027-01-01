#!/usr/bin/env bash
# Builds the Linux app and installs it for this user, without root. `install.sh remove` takes it away again;
# the pairings stay in ~/.local/share/reminder and in the keyring.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
prefix="${PREFIX:-$HOME/.local}"
if [ "${1:-}" = remove ]; then
  rm -f "$prefix/bin/reminder" "$prefix/lib/reminder/libreminder-engine.so" \
    "$prefix/share/applications/reminder.desktop" "$prefix/share/icons/hicolor/scalable/apps/reminder.svg"
  rmdir "$prefix/lib/reminder" 2>/dev/null || true
  echo "Removed from $prefix"
  exit
fi
cmake -S "$here" -B "$here/build/release" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$prefix"
cmake --build "$here/build/release" -j "${JOBS:-8}"
cmake --install "$here/build/release" --strip
echo "Installed. Start Reminder from the menu, or run $prefix/bin/reminder"
