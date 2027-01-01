#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

export JAVA_HOME="${JAVA_HOME:?Set JAVA_HOME to your JDK directory}"
export ANDROID_HOME="${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK directory}"
export PATH="$JAVA_HOME/bin:$PATH"

echo "=== DirectVC: Running Go Tests ==="
(
  cd server
  go test -race -v ./...
)

echo "=== DirectVC: Running Shared Code Tests ==="
./gradlew :core:jvmTest --no-daemon

echo "=== DirectVC: Running Android Unit Tests ==="
./gradlew testDebugUnitTest --no-daemon

echo "=== DirectVC: Running Shared Code Tests as a Linux Program ==="
./gradlew :core:linuxX64Test --no-daemon

echo "=== DirectVC: All Tests Passed Successfully ==="
