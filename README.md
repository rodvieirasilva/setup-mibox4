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

## Repo

| Path | Purpose |
| --- | --- |
| `scripts/check/connect.sh` | adb connect + model info |
| `scripts/check/status.sh` | read-only health/RAM/storage/AOT report |
| `scripts/setup/tune.sh` | non-root tuning modules (ported from [mibox4-tuning](https://github.com/andreytsar/mibox4-tuning), adapted to Android 9) |
| `scripts/setup/revert.sh` | undo tuning and re-enable disabled packages |
| `debloat.conf.example` | reviewable package list for `tune.sh --debloat` |
| `docs/tuning.md` | what was ported and which Android 12 features do not exist on Android 9 |

mise tasks: `connect`, `status`, `tune`, `tune-dry`, `revert`.

## Tuning

```bash
mise run status     # read-only report
mise run tune-dry   # preview the safe set
mise run tune       # animations off, scanning/telemetry off, max_cached_processes=4, cleanup
mise run revert     # undo
```

Applied on 2026-12-15: `CUR_MAX_CACHED_PROCESSES` 32 -> 4 (empty 16 -> 2),
animations off, Wi-Fi scanning/telemetry off, `/data` 86% -> 61% after the
cache trim. The screensaver stays on - it is the rootless stand-in for the RJ
splash screen.

Debloat is opt-in: `cp debloat.conf.example debloat.conf`, review it, then
`mise run tune -- --debloat`. Only `pm disable-user` is used (data preserved).

## RJ romantic theme

The moto repo themes the boot chain because it has Magisk root; this box has a
locked bootloader, so the theme lives in the custom launcher
(`submodules/mibox-launcher`, package `app.mibox.launcher`) using the `#080F21`
navy / `#7AA2F7` / `#7DCFFF` blue palette, while Fotoo remains the screensaver:

- `RjSplash`: animated `R ♥ J` splash screen with beating heart, bubble rings,
  and drifting blue hearts
- `RibbonBackdrop`: navy gradient with luminous blue glass ribbon, faint blue
  hearts, and a subtle `R ♥ J` watermark
- Featured pins: Stremio, SmartTube, and Tiviate (plus an `RJ Splash` demo tile
  in All apps)

![RJ Home](docs/images/rj-home.png)
![RJ All apps](docs/images/rj-apps.png)
![RJ Splash](docs/images/rj-splash.png)

## Notes

- Wi-Fi power-save makes the box answer slowly when idle (hundreds of ms of
  ping latency); it responds instantly once a connection wakes it.
- With 2 GB RAM and no root, keep any workload light - adb-driven scripts and
  read-only collection, not services running on the box.
