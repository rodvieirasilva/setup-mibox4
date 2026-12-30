#!/usr/bin/env bash
# Download, verify (SHA-256), and install RJ Super Launcher APK (app.mibox.launcher)
# from GitHub Releases onto the Mi Box 4 over ADB.
#
# Usage:
#   ./scripts/setup/rj-launcher.sh                    # download latest + install + launch
#   ./scripts/setup/rj-launcher.sh --dry-run          # preview URLs, target path, and ADB commands
#   ./scripts/setup/rj-launcher.sh --download-only    # download and verify into .build/rj-launcher/ only
#   ./scripts/setup/rj-launcher.sh --version v2.0.0   # pin a specific release tag
#
# Dependencies: curl, sha256sum, adb (unless --dry-run or --download-only)
# Exit codes: 0 success, 1 runtime/verification error, 2 usage error, 130 interrupted

set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=scripts/lib.sh
source "$SCRIPT_DIR/../lib.sh"

RJ_LAUNCHER_REPO="${RJ_LAUNCHER_REPO:-rodvieirasilva/rj-launcher}"
PACKAGE_NAME="app.mibox.launcher"
MAIN_ACTIVITY="${PACKAGE_NAME}/.MainActivity"
APK_NAME="rj-super-launcher.apk"
CHECKSUM_NAME="rj-super-launcher.apk.sha256"
BUILD_DIR="$REPO_ROOT/.build/rj-launcher"
APK_PATH="$BUILD_DIR/$APK_NAME"
CHECKSUM_PATH="$BUILD_DIR/$CHECKSUM_NAME"

DRY_RUN=0
DOWNLOAD_ONLY=0
VERSION="latest"
APK_URL=""
CHECKSUM_URL=""
TMP_DIR=""

cleanup() {
  if [[ -n "$TMP_DIR" && -d "$TMP_DIR" ]]; then
    rm -rf -- "$TMP_DIR"
  fi
}

on_err() {
  local line="$1"
  local cmd="$2"
  printf 'ERROR: %s:%s: command failed: %s\n' "${BASH_SOURCE[0]}" "$line" "$cmd" >&2
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'on_err "$LINENO" "$BASH_COMMAND"' ERR

usage() {
  cat <<'EOF'
Usage: rj-launcher.sh [OPTIONS]

Download the RJ Super Launcher Android TV APK (app.mibox.launcher) from GitHub
Releases into .build/rj-launcher/, verify its SHA-256 checksum against
rj-super-launcher.apk.sha256, install it onto the Mi Box 4 over ADB, and start
the launcher activity.

Options:
  --version <tag>   Release tag to download (e.g. v2.0.0; default: latest)
  --download-only   Download and verify into .build/rj-launcher/ without using ADB
  --dry-run         Print download URLs, target path, and ADB commands without
                    downloading or modifying anything
  -h, --help        Show this help

Examples:
  ./scripts/setup/rj-launcher.sh --dry-run
  ./scripts/setup/rj-launcher.sh --download-only
  ./scripts/setup/rj-launcher.sh --version v2.0.0
  ./scripts/setup/rj-launcher.sh

Exit codes:
  0    Success
  1    Download, checksum verification, or ADB error
  2    Invalid command-line usage
  130  Interrupted (SIGINT)
EOF
}

usage_error() {
  printf 'ERROR: %s\n' "$*" >&2
  printf "Run '%s --help' for usage.\n" "$(basename -- "${BASH_SOURCE[0]}")" >&2
  exit 2
}

require_cmd() {
  local cmd="$1"
  command -v "$cmd" >/dev/null 2>&1 || die "$cmd is required"
}

validate_version() {
  local ver="$1"
  [[ -n "$ver" ]] || usage_error "--version requires a non-empty release tag"
  if [[ ! "$ver" =~ ^[A-Za-z0-9._-]+$ ]]; then
    usage_error "invalid version tag: $ver"
  fi
}

parse_args() {
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --dry-run)
        DRY_RUN=1
        shift
        ;;
      --download-only)
        DOWNLOAD_ONLY=1
        shift
        ;;
      --version)
        [[ $# -ge 2 ]] || usage_error "--version requires a tag argument"
        VERSION="$2"
        validate_version "$VERSION"
        shift 2
        ;;
      --version=*)
        VERSION="${1#--version=}"
        validate_version "$VERSION"
        shift
        ;;
      -h | --help)
        usage
        exit 0
        ;;
      --)
        shift
        if [[ $# -gt 0 ]]; then
          usage_error "unexpected positional argument: $1"
        fi
        break
        ;;
      *)
        usage_error "unknown argument: $1"
        ;;
    esac
  done
}

resolve_urls() {
  local base_url
  if [[ "$VERSION" == "latest" ]]; then
    base_url="https://github.com/${RJ_LAUNCHER_REPO}/releases/latest/download"
  else
    base_url="https://github.com/${RJ_LAUNCHER_REPO}/releases/download/${VERSION}"
  fi
  APK_URL="${base_url}/${APK_NAME}"
  CHECKSUM_URL="${base_url}/${CHECKSUM_NAME}"
}

print_dry_run() {
  local serial="${ADB_SERIAL:-<ADB_SERIAL>}"
  log "[dry-run] version:      $VERSION"
  log "[dry-run] apk url:      $APK_URL"
  log "[dry-run] checksum url: $CHECKSUM_URL"
  log "[dry-run] target path:  $APK_PATH"
  log "[dry-run] verify:       sha256sum -c $CHECKSUM_NAME"
  if [[ "$DOWNLOAD_ONLY" -eq 1 ]]; then
    log "[dry-run] skip adb install (--download-only)"
    return 0
  fi
  log "[dry-run] adb -s $serial install -r $APK_PATH"
  log "[dry-run] adb -s $serial shell am start -n $MAIN_ACTIVITY"
}

download_and_verify() {
  require_cmd curl
  require_cmd sha256sum

  mkdir -p -- "$BUILD_DIR"
  TMP_DIR="$(mktemp -d "$BUILD_DIR/.tmp.XXXXXX")"

  log "downloading $CHECKSUM_URL"
  curl -fsSL --retry 3 --retry-delay 2 -o "$TMP_DIR/$CHECKSUM_NAME" "$CHECKSUM_URL"

  log "downloading $APK_URL"
  curl -fsSL --retry 3 --retry-delay 2 -o "$TMP_DIR/$APK_NAME" "$APK_URL"

  local expected_line
  # Normalize CRLF if present and extract the exact SHA-256 entry for the APK.
  expected_line="$(
    tr -d '\r' <"$TMP_DIR/$CHECKSUM_NAME" |
      grep -E "^[0-9a-fA-F]{64}[[:space:]]+[*]?(\./)?${APK_NAME}$" |
      head -n 1 || true
  )"
  [[ -n "$expected_line" ]] || die "$CHECKSUM_NAME does not contain a SHA-256 entry for $APK_NAME"

  printf '%s\n' "$expected_line" >"$TMP_DIR/expected.sha256"
  log "verifying SHA-256 checksum for $APK_NAME"
  (cd -- "$TMP_DIR" && sha256sum -c -- expected.sha256)

  mv -f -- "$TMP_DIR/$APK_NAME" "$APK_PATH"
  mv -f -- "$TMP_DIR/$CHECKSUM_NAME" "$CHECKSUM_PATH"
  log "verified and saved $APK_PATH"
}

install_apk() {
  require_adb
  require_adb_serial
  adb_connect

  log "installing $APK_PATH onto $ADB_SERIAL"
  adb -s "$ADB_SERIAL" install -r "$APK_PATH"

  log "starting $MAIN_ACTIVITY"
  adb_sh am start -n "$MAIN_ACTIVITY"

  log "installed $PACKAGE_NAME ($VERSION)"
}

main() {
  parse_args "$@"
  resolve_urls

  if [[ "$DRY_RUN" -eq 1 ]]; then
    print_dry_run
    exit 0
  fi

  download_and_verify

  if [[ "$DOWNLOAD_ONLY" -eq 1 ]]; then
    exit 0
  fi

  install_apk
}

main "$@"
