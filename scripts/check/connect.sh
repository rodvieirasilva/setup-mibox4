#!/usr/bin/env bash
# Connect to the Mi Box over adb and print basic model info.
# Usage: ./scripts/check/connect.sh
# Dependencies: adb, device.local.txt (ADB_SERIAL)

set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=scripts/lib.sh
source "$SCRIPT_DIR/../lib.sh"

adb_connect
adb -s "$ADB_SERIAL" devices -l
# Expand getprop on the remote Android shell, not locally.
# shellcheck disable=SC2016
adb_sh 'printf "model=%s device=%s android=%s\n" "$(getprop ro.product.model)" "$(getprop ro.product.device)" "$(getprop ro.build.version.release)"'
