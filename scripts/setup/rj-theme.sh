#!/usr/bin/env bash
# Build the RJ romantic artwork for the Mi Box 4 and push it to the box.
#
# Palette (same "Blue Romantic" colors as glance/glance.yml in setup-motog8power):
#   background #080F21   primary #80B0FF
# Blue-only theme: LtvLauncher accent color to pick with the remote: #80B0FF, theme dark.
#
#   ./scripts/setup/rj-theme.sh           # build + push to /sdcard/Pictures/rj
#   ./scripts/setup/rj-theme.sh --build  # build only

# shellcheck disable=SC1091
source "$(dirname "$0")/../lib.sh"

ASSETS="$REPO_ROOT/assets"
BUILD="$REPO_ROOT/.build/rj"
RJ_LOGO="$ASSETS/rj-logo.png"
BG='#080F21'
W=1920
H=1080
PUSH_DIR=/storage/emulated/0/Pictures/rj

DO_PUSH=1
case "${1:-}" in
    --build) DO_PUSH=0 ;;
    -h | --help)
        sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'
        exit 0
        ;;
    "") ;;
    *) die "unknown argument: $1 (try --help)" ;;
esac

[[ -f "$RJ_LOGO" ]] || die "missing $RJ_LOGO"
command -v magick >/dev/null || die "ImageMagick (magick) is required"
mkdir -p "$BUILD"

# 1920x1080 wallpaper: navy background, RJ logo centered.
magick -size "${W}x${H}" xc:"$BG" \
    \( "$RJ_LOGO" -resize 960x288 \) \
    -gravity center -composite "$BUILD/rj-wallpaper-1920x1080.png"

# Bigger logo, for the Fotoo photo screensaver.
magick -size "${W}x${H}" xc:"$BG" \
    \( "$RJ_LOGO" -resize 1280x384 \) \
    -gravity center -composite "$BUILD/rj-splash-1920x1080.png"

log "built $BUILD/rj-wallpaper-1920x1080.png"
log "built $BUILD/rj-splash-1920x1080.png"

if [[ "$DO_PUSH" -eq 1 ]]; then
    adb_connect
    if ! adb_sh "test -d /storage/emulated/0"; then
        warn "/storage/emulated/0 is missing - mounting the emulated storage volume"
        adb_sh "sm mount emulated" || true
    fi
    adb_sh "mkdir -p $PUSH_DIR"
    adb -s "$ADB_SERIAL" push "$BUILD/rj-wallpaper-1920x1080.png" "$PUSH_DIR/" >/dev/null
    adb -s "$ADB_SERIAL" push "$BUILD/rj-splash-1920x1080.png" "$PUSH_DIR/" >/dev/null
    log "pushed to $PUSH_DIR on the box"
fi
