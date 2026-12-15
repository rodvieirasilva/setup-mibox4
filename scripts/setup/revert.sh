#!/usr/bin/env bash
# Revert the tuning applied by tune.sh (animations, scanning, process limit,
# appops restrictions) and re-enable every user-disabled package.
# Adapted from andreytsar/mibox4-tuning.

# shellcheck disable=SC1091
source "$(dirname "$0")/../lib.sh"

adb_connect

log "restoring animation, scanning, screensaver and process limit defaults"
adb_sh '
    settings put global window_animation_scale 1.0
    settings put global transition_animation_scale 1.0
    settings put global animator_duration_scale 1.0
    settings put global wifi_scan_always_enabled 1
    settings put global netstats_enabled 1
    settings put global package_verifier_enable 1
    settings put global verifier_verify_adb_installs 1
    settings put secure screensaver_enabled 1
    settings delete global activity_manager_constants
' || warn "some settings could not be restored"

log "resetting background appops restrictions"
for pkg in com.android.vending com.netflix.ninja com.spotify.tv.android com.disney.disneyplus com.google.android.youtube.tv; do
    adb_sh "cmd appops set $pkg RUN_ANY_IN_BACKGROUND default; cmd appops set $pkg RUN_IN_BACKGROUND default" >/dev/null 2>&1 || true
done

log "re-enabling all user-disabled packages"
disabled="$(adb_sh pm list packages -d | tr -d '\r' | sed 's/^package://')"
for pkg in $disabled; do
    adb_sh "pm enable $pkg" >/dev/null 2>&1 || true
done

conf="$REPO_ROOT/debloat.conf"
if [[ -f "$conf" ]]; then
    log "reinstalling packages marked uninstall in debloat.conf"
    while IFS=$'\t ' read -r action pkg _; do
        [[ "$action" == "uninstall" && -n "$pkg" ]] || continue
        adb_sh "cmd package install-existing $pkg" >/dev/null 2>&1 || true
    done <"$conf"
fi

log "revert complete - reboot the Mi Box to apply the ActivityManager defaults"
