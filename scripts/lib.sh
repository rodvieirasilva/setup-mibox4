#!/usr/bin/env bash
# Shared helpers for the setup-mibox4 scripts.
# Source this file, do not execute it directly.

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEVICE_FILE="$REPO_ROOT/device.local.txt"

# Load device.local.txt if present (IP, MAC, serial - gitignored).
if [[ -f "$DEVICE_FILE" ]]; then
    set -a
    # shellcheck disable=SC1090
    source "$DEVICE_FILE"
    set +a
fi

: "${ADB_SERIAL:?ADB_SERIAL is not set - see device.local.txt}"

log() { printf '==> %s\n' "$*"; }
warn() { printf 'WARN: %s\n' "$*" >&2; }
die() {
    printf 'ERROR: %s\n' "$*" >&2
    exit 1
}

# Connect (idempotent) and fail unless the box answers as a device.
adb_connect() {
    adb connect "$ADB_SERIAL" >/dev/null 2>&1 || true
    local state
    state="$(adb -s "$ADB_SERIAL" get-state 2>&1 || true)"
    [[ "$state" == "device" ]] || die "$ADB_SERIAL is not ready (state='$state')"
}

adb_sh() { adb -s "$ADB_SERIAL" shell "$@" < /dev/null; }

sdk_level() { adb_sh getprop ro.build.version.sdk | tr -d '\r'; }
