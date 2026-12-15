# setup-mibox4

Setup and notes for the **Xiaomi Mi Box 4** (Android TV box) in the homelab.

The device specifics that are not sensitive (IP, MAC, serial) live in
`device.local.txt`, which is gitignored - this README only documents what is
safe to publish.

## Hardware

| | |
| --- | --- |
| Model | Xiaomi Mi Box 4 (`MIBOX4`) |
| Device codename | `oneday` |
| SoC platform | Amlogic `gxl` (S905 family), `ro.boot.hardware=amlogic` |
| CPU | 4 cores, ARMv8 (v8l), kernel reports `armv8l` - 32-bit userland (`armeabi-v7a`) on a 64-bit kernel |
| Kernel | 4.9.113, built 2021-09-28 |
| RAM | ~2 GB (2,034,840 kB total) |
| Storage | ~5 GB `/data` (86% used at first inspection), 232 MB `/cache` |
| Display | 1920x1080 (1080p TV output) |
| Power | Micro-USB, adapter-powered (no battery) |
| Network | Wi-Fi only (`wlan0`) - no Ethernet interface exists on this model |

## Software

| | |
| --- | --- |
| OS | Android 9 (API 28), TV edition |
| Build | `PI.3933 release-keys` (`Xiaomi/oneday/oneday:9/PI/3933:user/release-keys`), built 2021-09-28 |
| Root | none - `ro.debuggable=0`, `ro.secure=1`, release-keys build, adb runs as the `shell` user |
| Termux | not installed |
| Installed apps | ~99 packages |

## Access

- **adb over Wi-Fi** on TCP 5555 is enabled persistently
  (`persist.adb.tcp.port=5555`):

  ```sh
  adb connect <device-ip>:5555
  adb -s <device-ip>:5555 shell
  ```

  The first connection shows an "Allow USB debugging" dialog on the TV - tick
  "Always allow" and accept. adb authorization uses the host key at
  `~/.android/adbkey`.
- No ssh server (port 22 closed), no adbd on 5037, no web UI (80/443 closed).
- Without root, scripts can only be pushed and run as the `shell` user, e.g.
  `adb push script.sh /data/local/tmp/ && adb shell sh /data/local/tmp/script.sh`.

## Homelab integration

The box is registered in the homelab DHCP and DNS (setup-motog8power repo):

- `dhcp-reservations.local` - static lease by Wi-Fi MAC (AdGuard Home DHCP)
- `dns-rewrites.conf` - `mibox4.home.arpa`, `mibox4.lan`, `mibox4.local` -> the box IP

## Notes

- Wi-Fi power-save makes the box answer slowly when idle (hundreds of ms of
  ping latency); it responds instantly once a connection wakes it.
- With 2 GB RAM and no root, keep any workload light - adb-driven scripts and
  read-only collection, not services running on the box.
