#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_SCRIPT="$PROJECT_DIR/scripts/build_and_deploy.sh"
PLUGIN_CONFIG="$PROJECT_DIR/scripts/plugin.env"

if [[ -f "$PLUGIN_CONFIG" ]]; then
  # shellcheck disable=SC1090
  source "$PLUGIN_CONFIG"
fi

PROJECT_DISPLAY_NAME="${PROJECT_DISPLAY_NAME:-imagej-plugin}"

if [[ ! -x "$BUILD_SCRIPT" ]]; then
  echo "ERROR: Build script is not executable: $BUILD_SCRIPT" >&2
  exit 1
fi

checksum() {
  local stat_fmt
  local hash_cmd

  if stat -f "%N|%m|%z" / >/dev/null 2>&1; then
    stat_fmt='stat -f "%N|%m|%z"'
  else
    stat_fmt='stat -c "%n|%Y|%s"'
  fi

  if command -v sha256sum >/dev/null 2>&1; then
    hash_cmd='sha256sum'
  else
    hash_cmd='shasum -a 256'
  fi

  {
    find "$PROJECT_DIR/src" -type f -print0 2>/dev/null
    printf "%s\0" "$PROJECT_DIR/pom.xml"
    printf "%s\0" "$PROJECT_DIR/scripts/plugin.env"
  } | xargs -0 sh -c "$stat_fmt" 2>/dev/null | sort | eval "$hash_cmd" | awk '{print $1}'
}

echo "Starting $PROJECT_DISPLAY_NAME auto-deploy watcher..."
"$BUILD_SCRIPT" || true

last_sig="$(checksum || true)"

while true; do
  sleep 1
  new_sig="$(checksum || true)"
  if [[ "$new_sig" != "$last_sig" ]]; then
    last_sig="$new_sig"
    echo "Change detected. Rebuilding and deploying..."
    "$BUILD_SCRIPT" || echo "Build/deploy failed; watching for next change."
  fi
done
