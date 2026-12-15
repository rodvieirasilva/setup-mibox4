#!/usr/bin/env bash
# Connect to the Mi Box over adb and print basic model info.

# shellcheck disable=SC1091
source "$(dirname "$0")/../lib.sh"

adb_connect
adb -s "$ADB_SERIAL" devices -l
# shellcheck disable=SC2016
adb_sh 'printf "model=%s device=%s android=%s\n" "$(getprop ro.product.model)" "$(getprop ro.product.device)" "$(getprop ro.build.version.release)"'
