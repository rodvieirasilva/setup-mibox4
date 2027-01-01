# setup-mibox4

Rootless ADB setup, aggressive reversible debloat, RAM/storage tuning, and
companion Android TV apps for the **Xiaomi Mi Box 4** (`MIBOX4` / `oneday`) in
the homelab.

Device-specific values (IP, MAC, serial) live in `device.local.txt`, which is
gitignored — this repository only tracks safe, publishable configuration and
scripts.

## Hardware

| | |
| --- | --- |
| Model | Xiaomi Mi Box 4 (`MIBOX4`) |
| Device codename | `oneday` |
| SoC platform | Amlogic `gxl` (S905 family), `ro.boot.hardware=amlogic` |
| CPU | 4 cores, ARMv8 (v8l), kernel reports `armv8l` — 32-bit userland (`armeabi-v7a`) on a 64-bit kernel |
| Kernel | 4.9.113, built 2021-09-28 |
| RAM | ~2 GB (2,034,840 kB total) |
| Storage | ~5 GB `/data` (86% used at first inspection), 232 MB `/cache` |
| Display | 1920x1080 (1080p TV output) |
| Power | Micro-USB, adapter-powered (no battery) |
| Network | Wi-Fi only (`wlan0`) — no Ethernet interface exists on this model |

## Software

| | |
| --- | --- |
| OS | Android 9 (API 28), TV edition |
| Build | `PI.3933 release-keys` (`Xiaomi/oneday/oneday:9/PI/3933:user/release-keys`), built 2021-09-28 |
| Root | none — `ro.debuggable=0`, `ro.secure=1`, release-keys build, `adb` runs as `shell` |
| Termux | not installed |
| Installed apps | ~99 packages before debloat |

## Debloat

### Why aggressive debloating matters on the Mi Box 4

The Mi Box 4 ships with **~2 GB of RAM** and **~5 GB of `/data`** (86% full at
first inspection). Out of the box, Xiaomi/MiTV telemetry daemons, Alphonso ACR
ad-tracking, PatchWall/Mi Channel feeds, Google TV recommendation rows, unused
preinstalled streaming apps, and non-TV AOSP services continuously consume
memory, wake up in the background, and crowd out the apps you actually watch.

### Safe and 100% reversible without root

`scripts/setup/tune.sh --debloat` reads `debloat.conf` (`action<TAB>package`)
and applies only **rootless, user-0 Package Manager operations** — `/system` is
never modified and every change can be undone anytime:

| Action | ADB command | Effect & reversibility |
| --- | --- | --- |
| `uninstall` | `pm uninstall --user 0 <pkg>` | Removes the app for user 0 (frees active RAM/background wakes while keeping the APK on `/system`). Restore anytime with `adb shell cmd package install-existing <pkg>` or `mise run revert`. |
| `disable` | `pm disable-user --user 0 <pkg>` | Freezes the package while preserving its app data. Restore anytime with `adb shell pm enable <pkg>` or `mise run revert`. |
| `keep` | `pm enable <pkg>` | Explicitly ensures core apps and dependencies stay enabled (`Stremio`, `Fotoo`, `VLC`, `Gboard`, `WebView`, `Play Store`, `GMS`, `GSF`). |

### Package groups in `debloat.conf`

| Group | Action | Examples & notes |
| --- | --- | --- |
| **Streaming bloat** | `uninstall` | Netflix, Disney+, Prime Video, Pluto TV, Globoplay, Belas Artes, YouTube, YouTube Music, Play Movies, Live Channels (Moonlight & Chromecast stay commented out as optional) |
| **Xiaomi / MiTV telemetry & ad feeds** | `disable` | `com.miui.tv.analytics`, `tv.alphonso.alphonso_eula` (ACR ads), Mi Channel ads, MiLink, MiTV download/player/webcontent, autoinstalls (both `xiaomi` and the typo `xioami` variant), OTA update service |
| **Google TV recommendations & bloat** | `disable` | `com.google.android.tvrecommendations` (home screen ads row), feedback, partnersetup, onetimeinitializer, calendar syncadapter, setupwraith, Play Games, bugreportsender, TalkBack |
| **Unused AOSP services** | `disable` | `camera2`, `printspooler`, `backupconfirm`, `settings.intelligence`, `sharedstoragebackup`, `wallpaperbackup`, `providers.calendar` |
| **Critical packages intentionally kept** | `keep` / commented | `com.google.android.katniss` (provides `VoiceInputActivity` / `RecognitionService` for the remote voice mic), `com.bo.fotoo` (screensaver), `com.stremio.one`, `org.videolan.vlc`, `com.google.android.inputmethod.latin` (Gboard), `com.google.android.webview`, `com.android.vending` / `com.google.android.gms` / `com.google.android.gsf` (Play Store & Google services) |

### Run debloat

```bash
cp debloat.conf.example debloat.conf   # copy & review package list (skip if using tracked debloat.conf)
mise run debloat-dry                   # preview: ./scripts/setup/tune.sh --debloat --dry-run
mise run debloat                       # apply:   ./scripts/setup/tune.sh --debloat
mise run status                        # verify RAM, storage, and installed vs disabled packages
mise run revert                        # undo tuning, re-enable disabled & reinstall uninstalled packages
```

## Tuning

```bash
mise run status     # read-only health/RAM/storage/AOT report
mise run tune-dry   # preview the safe tuning set
mise run tune       # animations off, scanning/telemetry off, max_cached_processes=4, cleanup
mise run revert     # undo tuning and restore packages
```

Applied on 2026-12-15: `CUR_MAX_CACHED_PROCESSES` `32 -> 4` (empty `16 -> 2`),
animations off, Wi-Fi scanning/telemetry off, `/data` `86% -> 61%` after the
cache trim. The screensaver stays on — it is the rootless stand-in for the RJ
splash screen. See [docs/tuning.md](docs/tuning.md) for Android 9 vs Android 12
porting details.

## Access

- **adb over Wi-Fi** on TCP 5555 is enabled persistently
  (`persist.adb.tcp.port=5555`):

  ```sh
  adb connect <device-ip>:5555
  adb -s <device-ip>:5555 shell
  ```

  The first connection shows an "Allow USB debugging" dialog on the TV — tick
  "Always allow" and accept. `adb` authorization uses the host key at
  `~/.android/adbkey`.
- No SSH server (port 22 closed), no `adbd` on 5037, no web UI (80/443 closed).
- Without root, scripts can only be pushed and run as the `shell` user, e.g.
  `adb push script.sh /data/local/tmp/ && adb shell sh /data/local/tmp/script.sh`.

## Homelab integration

The box is registered in the homelab DHCP and DNS (`setup-motog8power` repo):

- `dhcp-reservations.local` — static lease by Wi-Fi MAC (AdGuard Home DHCP)
- `dns-rewrites.conf` — `mibox4.home.arpa`, `mibox4.lan`, `mibox4.local` -> the box IP

## RJ companion apps & theme

Because the Mi Box 4 has a locked bootloader, the RJ experience lives in
dedicated companion Android TV apps using the `#080F21` navy / `#7AA2F7` /
`#7DCFFF` blue palette, while Fotoo remains the screensaver:

- **RJ Super Launcher** ([rodvieirasilva/rj-launcher](https://github.com/rodvieirasilva/rj-launcher),
  [latest GitHub Release APK](https://github.com/rodvieirasilva/rj-launcher/releases/latest),
  package `app.mibox.launcher`):
  - `RjSplash` & extensible Design System themes (8 built-in themes + custom JSON themes in `/sdcard/Android/data/app.mibox.launcher/files/themes/` with live hot-reload)
  - Embedded LAN REST API (`:8788`), MCP server, OpenObserve OTLP hostmetrics, and built-in GitHub Releases auto-updater
  - Download, verify (`rj-super-launcher.apk.sha256`), and install over ADB (no local Android SDK/Gradle compile needed):

    ```bash
    mise run rj-launcher-dry                       # preview URLs, target path, and ADB commands
    ./scripts/setup/rj-launcher.sh --download-only # download & verify into .build/rj-launcher/ only
    mise run rj-launcher                           # download, verify, install, and launch on Mi Box 4
    ```
- **RJ Files** ([rodvieirasilva/rj-files](https://github.com/rodvieirasilva/rj-files),
  [latest GitHub Release APK](https://github.com/rodvieirasilva/rj-files/releases/latest),
  package `app.rjfiles`):
  - Android TV 9 on the Mi Box 4 ships without `DocumentsUI` (only a bare
    `DocumentsStub`), so apps that open a system folder/file picker fail.
  - `rj-files` provides a resilient, TV-remote-friendly `DocumentsProvider` and
    SAF folder/file picker with an always-available internal storage fallback
    even when adopted USB storage is unplugged.
  - Download, verify (`SHA256SUMS.txt`), and install over ADB:

    ```bash
    mise run rj-files-dry                       # preview URLs, target path, and ADB commands
    ./scripts/setup/rj-files.sh --download-only # download & verify into .build/rj-files/ only
    mise run rj-files                           # download, verify, install, and grant storage permissions
    ```

![RJ Home](docs/images/rj-home.png)
![RJ All apps](docs/images/rj-apps.png)
![RJ Splash](docs/images/rj-splash.png)

## Observability

This repository has no runtime service, `process-compose`, OpenTelemetry Collector
or log shipper of its own: the scripts only drive ADB and download GitHub Release
APKs. The Mi Box 4's telemetry comes from the apps running on the box, following
the homelab engineering checklist at
`ai-utils/skills/engineering-guides/observability-checklist.md`
(`/home/rvs/dev/ai-utils/skills/engineering-guides/observability-checklist.md`).

- **Source:** **RJ Super Launcher** (`app.mibox.launcher`,
  [rj-launcher](https://github.com/rodvieirasilva/rj-launcher), source at
  `/home/rvs/dev/rj-launcher`) has built-in OpenObserve OTLP/JSON hostmetrics
  (every 60 s) and an embedded LAN API on port `8788`
  (`http://mibox4.home.arpa:8788`): `/healthz`, `/readyz`, `/version`,
  `/metrics` (Prometheus text), `/statlite/metrics` (StatLite v1 JSON),
  `/openapi.json`, `/llms.txt`, and `POST /api/v1/telemetry/push` to force an
  immediate OTLP push.
- **OpenObserve identity:** `host.name` / `host.id` = `mibox4`,
  `service.name` = `rj-super-launcher`, `deployment.environment` = `homelab`,
  `os.description` = `Android 9 TV (MIBOX4)`, `host.arch` = `arm`. OTLP/JSON
  hostmetrics land in the `system_*` metric streams (for example
  `system_cpu_logical_count`, `system_memory_usage`,
  `system_filesystem_usage`, `system_network_io`, `system_uptime`). The homelab
  vmagent in `setup-motog8power/openobserve/vmagent.yaml` also scrapes
  `/metrics` as job `rj-super-launcher` (`host=mibox4`,
  `service=rj-super-launcher`, `instance=mibox4.home.arpa:8788`,
  `env=homelab`), feeding the `rj_launcher_*` metric streams, and
  `setup-motog8power/openobserve/otelcol.yaml` probes
  `http://mibox4.home.arpa:8788/healthz`. Launcher logs (`AppLogger`) go only
  to Android logcat and are not shipped to OpenObserve.
- **Configuration (owned by rj-launcher, not this repository):** the OTLP
  endpoint and credentials are provisioned at runtime via `PUT /api/v1/ui/config`
  or `./scripts/deploy-adb.sh --configure-otlp` in the rj-launcher repository,
  using `RJ_OTLP_ENDPOINT`, `RJ_OTLP_HOST_HEADER`, `RJ_OTLP_HOST_NAME`
  (default `mibox4`), `RJ_OTLP_USER` and `RJ_OTLP_PASSWORD`. This repository
  stores no observability secrets or `.env` (`device.local.txt` and `.env` are
  gitignored).

## Repo

| Path | Purpose |
| --- | --- |
| `scripts/lib.sh` | Shared ADB and logging helpers sourced by all scripts |
| `scripts/check/connect.sh` | `adb connect` + model/device/Android version info |
| `scripts/check/status.sh` | Read-only health, RAM/ZRAM, storage, process-limit, AOT & package report |
| `scripts/setup/tune.sh` | Non-root tuning & debloat modules (ported from [mibox4-tuning](https://github.com/andreytsar/mibox4-tuning), adapted to Android 9) |
| `scripts/setup/revert.sh` | Undo tuning, re-enable disabled packages, and reinstall uninstalled packages |
| `scripts/setup/rj-theme.sh` | Build and push 1920x1080 RJ wallpaper & screensaver assets |
| `scripts/setup/rj-launcher.sh` | Download, verify (SHA-256), and install the [rj-launcher](https://github.com/rodvieirasilva/rj-launcher/releases/latest) APK (`app.mibox.launcher`) over ADB (`mise run rj-launcher` / `mise run rj-launcher-dry`) |
| `scripts/setup/rj-files.sh` | Download, verify (SHA-256), and install the [rj-files](https://github.com/rodvieirasilva/rj-files/releases/latest) APK (`app.rjfiles`) over ADB (`mise run rj-files` / `mise run rj-files-dry`) |
| `debloat.conf` | Active debloat package list (`uninstall` / `disable` / `keep`) |
| `debloat.conf.example` | Annotated template for `debloat.conf` |
| `docs/tuning.md` | Porting notes and Android 9 vs Android 12 differences |
| `submodules/mibox4-tuning` | Upstream non-root tuning reference |

## Development & Checks (`mise`)

Tooling (`shellcheck`, `shfmt`, `gitleaks`) is managed via `mise.toml`:

```bash
mise install          # install shellcheck, shfmt, and gitleaks
mise run check        # run lint (bash -n + shellcheck), format-check (shfmt), and secrets (gitleaks)
mise run lint         # syntax check + shellcheck -S warning on scripts/**/*.sh
mise run format       # format scripts/ in place with shfmt -w -i 2 -ci
mise run format-check # verify formatting without modifying files
mise run secrets      # scan git history with gitleaks
```

## Notes

- Wi-Fi power-save makes the box answer slowly when idle (hundreds of ms of
  ping latency); it responds instantly once a connection wakes it.
- With 2 GB RAM and no root, keep any workload light — ADB-driven scripts and
  read-only collection, not background services running on the box.
