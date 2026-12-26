#!/usr/bin/env bash
# Non-root ADB tuning for the Mi Box 4 (MIBOX4 / oneday).
# Ported from andreytsar/mibox4-tuning and adapted for Android 9 (API 28).
# See docs/tuning.md for the origin and the Android 9 differences.
# Usage: ./scripts/setup/tune.sh [OPTIONS]
# Dependencies: adb, device.local.txt (ADB_SERIAL)

set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=scripts/lib.sh
source "$SCRIPT_DIR/../lib.sh"

DRY_RUN=0
DO_SETTINGS=0
DO_PROCESS_LIMIT=0
DO_DEBLOAT=0
DO_DISABLE_STOCK_LAUNCHER=0
DO_BG_RESTRICT=0
DO_AOT_COMPILE=0
DO_CLEAN=0
KEEP_SCREENSAVER=1

usage() {
  cat <<'EOF'
Usage: tune.sh [OPTIONS]

Options:
  --safe                   settings + process-limit + clean (recommended default)
  --all                    every module except --disable-stock-launcher
  --settings               Animations off, scanning/telemetry off, ZRAM on
  --no-screensaver         Also turn the screensaver off (it stays ON by default)
  --process-limit          Enforce max_cached_processes=4
  --debloat                Apply debloat.conf (uninstall/disable/keep lines)
  --disable-stock-launcher Also disable the stock home (only with an alt launcher)
  --bg-restrict            RUN_ANY_IN_BACKGROUND=ignore for Play Store/streaming
  --aot-compile            AOT-compile core launcher/streaming apps with -m speed
  --clean                  am kill-all, trim caches only if /data is low
  --dry-run                Print ADB commands without executing them
  -h, --help               Show this help
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --safe)
      DO_SETTINGS=1
      DO_PROCESS_LIMIT=1
      DO_CLEAN=1
      shift
      ;;
    --all)
      DO_SETTINGS=1
      DO_PROCESS_LIMIT=1
      DO_DEBLOAT=1
      DO_BG_RESTRICT=1
      DO_AOT_COMPILE=1
      DO_CLEAN=1
      shift
      ;;
    --settings)
      DO_SETTINGS=1
      shift
      ;;
    --no-screensaver)
      KEEP_SCREENSAVER=0
      shift
      ;;
    --process-limit)
      DO_PROCESS_LIMIT=1
      shift
      ;;
    --debloat)
      DO_DEBLOAT=1
      shift
      ;;
    --disable-stock-launcher)
      DO_DISABLE_STOCK_LAUNCHER=1
      shift
      ;;
    --bg-restrict)
      DO_BG_RESTRICT=1
      shift
      ;;
    --aot-compile)
      DO_AOT_COMPILE=1
      shift
      ;;
    --clean)
      DO_CLEAN=1
      shift
      ;;
    --dry-run)
      DRY_RUN=1
      shift
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    --)
      shift
      break
      ;;
    *)
      usage >&2
      die "unknown argument: $1"
      ;;
  esac
done

if ((DO_SETTINGS + DO_PROCESS_LIMIT + DO_DEBLOAT + DO_BG_RESTRICT + DO_AOT_COMPILE + DO_CLEAN + DO_DISABLE_STOCK_LAUNCHER == 0)); then
  usage >&2
  die "no module selected"
fi

adb_shell() {
  if [[ "$DRY_RUN" -eq 1 ]]; then
    # stderr: call sites redirect stdout to /dev/null to hide adb output
    printf '[dry-run] adb -s %s shell %s\n' "${ADB_SERIAL:-<device>}" "$*" >&2
  else
    # /dev/null stdin: adb would otherwise swallow the caller's stdin
    # (e.g. the debloat.conf lines read by a while loop)
    adb_sh "$@"
  fi
}

if [[ "$DRY_RUN" -eq 0 ]]; then
  adb_connect
  INSTALLED_PKGS="$(adb_sh pm list packages | tr -d '\r' | sed 's/^package://')"
  SDK="$(sdk_level)"
else
  INSTALLED_PKGS=""
  SDK=28
fi

# device_config exists from Android 10 (API 29) on.
HAS_DEVICE_CONFIG=0
if [[ "$SDK" -ge 29 ]]; then
  HAS_DEVICE_CONFIG=1
fi

is_installed() {
  local pkg="$1"
  [[ "$DRY_RUN" -eq 1 ]] && return 0
  grep -Fxq "$pkg" <<<"$INSTALLED_PKGS"
}

# 1. System & UI responsiveness settings
if [[ "$DO_SETTINGS" -eq 1 ]]; then
  log "[settings] UI, telemetry, scanning and ZRAM settings"
  screensaver_line=""
  if [[ "$KEEP_SCREENSAVER" -eq 0 ]]; then
    screensaver_line='settings put secure screensaver_enabled 0'
  fi
  device_config_line=""
  if [[ "$HAS_DEVICE_CONFIG" -eq 1 ]]; then
    device_config_line='device_config put activity_manager use_compaction true'
  fi
  adb_shell "
        settings put global window_animation_scale 0.0
        settings put global transition_animation_scale 0.0
        settings put global animator_duration_scale 0.0

        settings put global wifi_scan_always_enabled 0
        settings put global wifi_wakeup_enabled 0
        settings put global wifi_networks_available_notification_on 0
        settings put global network_recommendations_enabled 0
        settings put global netstats_enabled 0
        settings put global user_experience_enabled 0
        settings put global upload_apk_enable 0
        settings put global package_verifier_enable 0
        settings put global verifier_verify_adb_installs 0
        settings put global patchwall_enable false
        settings put secure location_mode 0
        ${screensaver_line}

        settings put global zram_enabled 1
        ${device_config_line}
    " || warn "[settings] some settings failed (older Android?) - continuing"
fi

# 2. Enforce max_cached_processes=4
if [[ "$DO_PROCESS_LIMIT" -eq 1 ]]; then
  log "[process-limit] max_cached_processes=4"
  adb_shell 'settings put global activity_manager_constants max_cached_processes=4'
  if [[ "$HAS_DEVICE_CONFIG" -eq 1 ]]; then
    # Best-effort on Android 10+; activity_manager_constants above already covers Pie.
    adb_shell 'device_config put activity_manager max_cached_processes 4' || true
  fi

  if [[ "$DRY_RUN" -eq 0 ]]; then
    current="$(adb_sh 'dumpsys activity settings | grep -oE "CUR_MAX_CACHED_PROCESSES=[0-9]+" | cut -d= -f2' | tr -d '\r')"
    if [[ "$current" == "4" ]]; then
      log "    active: CUR_MAX_CACHED_PROCESSES=$current"
    else
      # Android 12+ can keep a runtime override; clear it via the binder
      # transaction code read from this firmware's boot-framework.oat.
      warn "    override active (CUR_MAX_CACHED_PROCESSES=$current) - trying to clear it"
      # Remote shell snippet uses \$ and single quotes intentionally.
      # shellcheck disable=SC2016
      tx_code="$(adb_sh '
                oatdump --oat-file=/system/framework/arm/boot-framework.oat \
                    --class-filter="IActivityManager\$Stub\$Proxy" \
                    --method-filter="setProcessLimit" \
                    --no-disassemble 2>/dev/null \
                | awk "/setProcessLimit\\(int\\)/, /transact\\(/" \
                | sed -n "s/.*const\/16 v[0-9]*, #+\([0-9]*\).*/\1/p" \
                | head -n 1
            ' | tr -d '\r')"
      if [[ "$tx_code" =~ ^[0-9]+$ ]]; then
        adb_sh "service call activity ${tx_code} i32 -1" >/dev/null
        adb_sh 'dumpsys activity settings | grep -E "CUR_MAX_CACHED_PROCESSES|CUR_MAX_EMPTY_PROCESSES"'
      else
        warn "    could not read the setProcessLimit transaction code; skipped"
      fi
    fi
  fi
fi

# 3. Debloat from debloat.conf (action<TAB>package, like setup-motog8power)
if [[ "$DO_DEBLOAT" -eq 1 ]]; then
  conf="$REPO_ROOT/debloat.conf"
  [[ -f "$conf" ]] || die "debloat.conf not found - copy debloat.conf.example and review it"
  log "[debloat] applying $conf"
  while IFS=$'\t ' read -r action pkg _ || [[ -n "${action:-}" ]]; do
    if [[ -z "$action" || "$action" == \#* || -z "$pkg" ]]; then
      continue
    fi
    case "$action" in
      uninstall)
        if is_installed "$pkg"; then
          # Non-fatal if already uninstalled for user 0 or protected on this build.
          adb_shell "pm uninstall --user 0 $pkg" >/dev/null || true
        fi
        ;;
      disable)
        if is_installed "$pkg"; then
          # Non-fatal if already disabled or unavailable on this build.
          adb_shell "pm disable-user --user 0 $pkg" >/dev/null || true
        fi
        ;;
      keep)
        if is_installed "$pkg"; then
          # Non-fatal if already enabled.
          adb_shell "pm enable $pkg" >/dev/null || true
        fi
        ;;
      *) warn "unknown debloat action '$action' for $pkg" ;;
    esac
  done <"$conf"
fi

if [[ "$DO_DISABLE_STOCK_LAUNCHER" -eq 1 ]]; then
  log "[launcher] disabling the stock home (only with an alternative launcher)"
  if [[ "$DRY_RUN" -eq 1 ]]; then
    printf '[dry-run] verify an alternative launcher is enabled, then disable the stock home\n' >&2
  else
    enabled_pkgs="$(adb_sh pm list packages -e | tr -d '\r' | sed 's/^package://')"
    if grep -Eq '^(com\.spocky\.projengmenu|me\.efesser\.flauncher|app\.mibox\.launcher|io\.github\.kobiregev\.volt|com\.leanbitlab\.ltvL|com\.klevico\.monet)$' <<<"$enabled_pkgs"; then
      for stock in com.mitv.tvhome.atv com.google.android.tvlauncher; do
        if is_installed "$stock"; then
          # Non-fatal if already disabled on this build.
          adb_sh "pm disable-user --user 0 $stock" >/dev/null || true
          log "    disabled $stock"
        fi
      done
    else
      warn "    no alternative launcher enabled - keeping the stock home"
    fi
  fi
fi

# 4. Restrict background activity for Play Store & streaming apps
if [[ "$DO_BG_RESTRICT" -eq 1 ]]; then
  log "[bg-restrict] background execution limits"
  # YouTube TV (Cobalt) is intentionally excluded: restricting it forces
  # slow cold JS-engine boots on the Cortex-A53.
  for pkg in com.android.vending com.netflix.ninja com.spotify.tv.android com.disney.disneyplus; do
    if is_installed "$pkg"; then
      # Best-effort: appops keys vary slightly by Android TV release.
      adb_shell "cmd appops set $pkg RUN_ANY_IN_BACKGROUND ignore; cmd appops set $pkg RUN_IN_BACKGROUND ignore" || true
    fi
  done
fi

# 5. AOT-compile core apps with -m speed
if [[ "$DO_AOT_COMPILE" -eq 1 ]]; then
  log "[aot-compile] compiling with -m speed (can take a few minutes)"
  for pkg in com.spocky.projengmenu com.google.android.youtube.tv com.netflix.ninja com.spotify.tv.android org.videolan.vlc com.disney.disneyplus; do
    if is_installed "$pkg"; then
      log "    $pkg"
      # Non-fatal if a package cannot be compiled on this firmware.
      adb_shell "cmd package compile -m speed -f $pkg" || true
    fi
  done
fi

# 6. Cache & memory cleanup
if [[ "$DO_CLEAN" -eq 1 ]]; then
  log "[clean] killing cached processes, trimming caches only if /data is low"
  # Expand variables on the remote Android shell, not locally.
  # shellcheck disable=SC2016
  adb_shell '
        avail_kb="$(df -k /data | awk "NR==2 {print \$4}")"
        if [ -n "$avail_kb" ] && [ "$avail_kb" -lt 1048576 ]; then
            pm trim-caches 10G >/dev/null 2>&1 || true
        fi
        am kill-all >/dev/null 2>&1 || true
        if cmd activity send-trim-memory com.android.systemui RUNNING_CRITICAL >/dev/null 2>&1; then
            for proc in com.android.tv.settings com.google.android.inputmethod.latin com.google.android.gms com.android.systemui; do
                cmd activity send-trim-memory "$proc" COMPLETE >/dev/null 2>&1 || \
                cmd activity send-trim-memory "$proc" RUNNING_CRITICAL >/dev/null 2>&1 || true
            done
        fi
    ' || warn "[clean] some cleanup commands are not supported on this Android version"
fi

log "done"
