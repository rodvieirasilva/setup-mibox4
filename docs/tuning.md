# Tuning (ported from mibox4-tuning)

The tuning scripts come from
[andreytsar/mibox4-tuning](https://github.com/andreytsar/mibox4-tuning) (kept
as a git submodule at `submodules/mibox4-tuning`), a
non-root ADB suite written for this exact box (`MIBOX4`, `oneday`). That
project targets Android TV 12; this box runs Android 9 (`PI.3933`, API 28), so
the port keeps what works on Pie and guards the rest.

## Android 12 features that do not exist on Android 9

| Feature | Android 9 status | What the port does |
| --- | --- | --- |
| `device_config` | not present (API 29+) | skipped unless `ro.build.version.sdk >= 29` |
| `cmd activity send-trim-memory` | not present | probed at runtime, skipped when unsupported |
| `mOverrideMaxCachedProcesses` lock | not needed here | `activity_manager_constants` applies directly (`CUR_MAX_CACHED_PROCESSES=4`); the oatdump/service-call fallback stays for newer firmware |
| `use_compaction` | n/a | part of the guarded `device_config` block |

Everything else works on this build: `settings put`, `pm uninstall --user 0`,
`pm disable-user`, `cmd appops`, `cmd package compile`, `pm trim-caches`,
`am kill-all`, `oatdump`.

## Commands

```bash
mise run connect      # adb connect + model info
mise run status       # read-only health/RAM/storage report
mise run tune-dry     # preview the safe set
mise run tune         # settings + process limit + cleanup
mise run debloat-dry  # preview debloat.conf without changing anything
mise run debloat      # apply debloat.conf (uninstall/disable/keep)
mise run revert       # undo tuning, re-enable disabled & reinstall uninstalled packages
```

Selective modules:

```bash
./scripts/setup/tune.sh --settings
./scripts/setup/tune.sh --process-limit
./scripts/setup/tune.sh --bg-restrict
./scripts/setup/tune.sh --aot-compile
./scripts/setup/tune.sh --debloat                 # applies debloat.conf (review it first)
./scripts/setup/tune.sh --disable-stock-launcher  # only with an alternative launcher
```

## Debloat

`debloat.conf.example` and `debloat.conf` intersect the upstream package list
with what is actually installed on this Android 9 build, with risky or
hardware-dependent entries commented out and annotated (for example, keeping
`com.google.android.katniss` so the Bluetooth remote microphone still works).

Every action in `debloat.conf` is rootless and reversible:

- `uninstall` runs `pm uninstall --user 0 <pkg>` (reversible via
  `adb shell cmd package install-existing <pkg>` or `mise run revert`).
- `disable` runs `pm disable-user --user 0 <pkg>` (app data is preserved;
  reversible via `adb shell pm enable <pkg>` or `mise run revert`).
- `keep` runs `pm enable <pkg>` so core apps stay active.

## Notes from the upstream project

- Idle load average around 2.7 is normal on the Amlogic kernel 4.9 (D-state
  kernel threads count in load).
- ZRAM is active and beneficial on a 2 GB box.
- YouTube TV (Cobalt) is excluded from background restrictions and cache
  trimming: it re-parses its JS bundle on every cold start.
- Screensaver stays **on** in this port (upstream turns it off): it is the
  rootless stand-in for the RJ splash screen.
