#!/usr/bin/env bash
# Read-only health, RAM/ZRAM, process-limit, storage and AOT status of the Mi Box 4.
# Adapted from andreytsar/mibox4-tuning (see docs/tuning.md).
# Usage: ./scripts/check/status.sh
# Dependencies: adb, device.local.txt (ADB_SERIAL)

set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=scripts/lib.sh
source "$SCRIPT_DIR/../lib.sh"

adb_connect

# Expand variables and commands on the remote Android shell, not locally.
# shellcheck disable=SC2016
adb_sh '
echo "=== DEVICE ==="
echo "Model:   $(getprop ro.product.model) ($(getprop ro.product.device))"
echo "Android: $(getprop ro.build.version.release) ($(getprop ro.build.display.id))"
echo "Kernel:  $(uname -r)"
echo "Uptime:  $(uptime)"

echo ""
echo "=== POWER & FOCUS ==="
dumpsys power | grep -E "mWakefulness=|mHoldingDisplaySuspendBlocker" | head -n 4
dumpsys window | grep -m1 "mCurrentFocus"

echo ""
echo "=== MEMORY & ZRAM ==="
dumpsys meminfo | grep -A 6 "Total RAM:"

echo ""
echo "=== TOP 10 PROCESSES BY PSS ==="
dumpsys meminfo | grep -A 11 "Total PSS by process:"

echo ""
echo "=== STORAGE (/data) ==="
df -h /data

echo ""
echo "=== PROCESS LIMIT & ANIMATIONS ==="
dumpsys activity settings | grep -E "CUR_MAX_CACHED_PROCESSES|CUR_MAX_EMPTY_PROCESSES"
echo "window_animation_scale=$(settings get global window_animation_scale)"
echo "transition_animation_scale=$(settings get global transition_animation_scale)"
echo "animator_duration_scale=$(settings get global animator_duration_scale)"
echo "screensaver_enabled=$(settings get secure screensaver_enabled)"
echo "screensaver_components=$(settings get secure screensaver_components)"

echo ""
echo "=== WIFI ==="
dumpsys wifi | grep -m1 "mWifiInfo SSID:" || true

echo ""
echo "=== CORE APPS AOT STATUS ==="
for p in com.spocky.projengmenu com.google.android.youtube.tv com.netflix.ninja com.spotify.tv.android org.videolan.vlc com.disney.disneyplus; do
    st="$(dumpsys package "$p" 2>/dev/null | grep "status=" | head -n 1)"
    if [ -n "$st" ]; then
        echo "  $p:$st"
    fi
done

echo ""
echo "=== PACKAGES ==="
echo "installed: $(pm list packages | wc -l)  disabled: $(pm list packages -d | wc -l)"
pm list packages | sed "s/^package://" | sort
echo ""
echo "--- disabled ---"
pm list packages -d | sed "s/^package://" | sort
'
