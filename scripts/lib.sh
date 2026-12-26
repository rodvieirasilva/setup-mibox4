#!/usr/bin/env bash
# Shared helpers for the setup-mibox4 scripts.
# Source this file; do not execute it directly.

set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEVICE_FILE="$REPO_ROOT/device.local.txt"

# Load device.local.txt if present (IP, MAC, serial - gitignored).
if [[ -f "$DEVICE_FILE" ]]; then
  set -a
  # Local gitignored device config; path is resolved at runtime.
  # shellcheck disable=SC1090
  source "$DEVICE_FILE"
  set +a
fi

log() { printf '==> %s\n' "$*"; }
warn() { printf 'WARN: %s\n' "$*" >&2; }
die() {
  printf 'ERROR: %s\n' "$*" >&2
  exit 1
}

require_adb() {
  command -v adb >/dev/null 2>&1 || die "adb is required (install android-tools)"
}

require_adb_serial() {
  : "${ADB_SERIAL:?ADB_SERIAL is not set - see device.local.txt}"
}

# Connect (idempotent) and fail unless the box answers as a device.
adb_connect() {
  require_adb
  require_adb_serial
  # adb connect may exit non-zero when already connected; verify with get-state below.
  adb connect "$ADB_SERIAL" >/dev/null 2>&1 || true
  local state
  state="$(adb -s "$ADB_SERIAL" get-state 2>&1 || true)"
  [[ "$state" == "device" ]] || die "$ADB_SERIAL is not ready (state='$state')"
}

adb_sh() {
  require_adb
  require_adb_serial
  adb -s "$ADB_SERIAL" shell "$@" </dev/null
}

sdk_level() {
  adb_sh getprop ro.build.version.sdk | tr -d '\r'
}
