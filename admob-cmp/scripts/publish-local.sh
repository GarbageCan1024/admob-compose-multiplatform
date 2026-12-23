#!/usr/bin/env sh
# Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
set -eu

# Resolve repository root by walking up from this script's location
REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
GRADLE_CMD="$REPO_ROOT/gradlew"

if [ ! -x "$GRADLE_CMD" ]; then
  GRADLE_CMD="gradle"
fi

cd "$REPO_ROOT"
exec "$GRADLE_CMD" publishLocalM2
