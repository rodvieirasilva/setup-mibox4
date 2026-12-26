# AGENTS.md

Repository conventions and safety rules for `setup-mibox4`.

## Secrets & Local Files

- **Never commit** `device.local.txt`, `*.local.txt`, `.env`, IP addresses, MAC
  addresses, serial numbers, or credentials. All `*.local.txt` files are
  gitignored and must stay untracked.
- `debloat.conf` is intentionally tracked and contains only Android package
  names and actions — never put device identifiers or secrets in it.

## Checks Before Committing

Run the full check suite before every commit:

```bash
mise run check
```

This runs:
- `mise run lint` (`bash -n` and `shellcheck -S warning` on all scripts in `scripts/`)
- `mise run format-check` (`shfmt -d -i 2 -ci scripts/`)
- `mise run secrets` (`gitleaks git --no-banner --redact`)

All checks must pass with **zero warnings and zero errors**.

## Bash Scripting Conventions

- Every script starts with `#!/usr/bin/env bash` and `set -euo pipefail`.
- Resolve paths via `SCRIPT_DIR="$(cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)"`
  (never bare `$0`).
- Source `scripts/lib.sh` with a `# shellcheck source=scripts/lib.sh` directive.
- Quote all expansions (`"$var"`), avoid unquoted word splitting over command
  output (use `while IFS= read -r ...`), and justify any `# shellcheck disable=`
  or `|| true` with a comment.
- Format with `shfmt -w -i 2 -ci scripts/` (2-space indent, switch cases indented;
  matches `.editorconfig`).

## Non-Destructive ADB Policy

- The Mi Box 4 runs stock Android TV 9 (API 28) with a locked bootloader and no
  root. All scripts must use rootless, reversible `adb shell` operations only.
- Debloat actions must stay 100% reversible:
  - `uninstall` -> `pm uninstall --user 0 <pkg>` (reversible via `cmd package install-existing <pkg>`)
  - `disable` -> `pm disable-user --user 0 <pkg>` (reversible via `pm enable <pkg>`)
  - `keep` -> `pm enable <pkg>`
- Never disable stock launchers (`com.mitv.tvhome.atv`, `com.google.android.tvlauncher`)
  without first verifying an enabled alternative launcher.
- Keep `com.google.android.katniss` enabled so the Bluetooth remote voice
  microphone (`VoiceInputActivity` / `RecognitionService`) continues to work.
- Always preview changes with `--dry-run` (`mise run tune-dry`, `mise run debloat-dry`)
  before running mutating ADB commands against a live device.

## Build & Disk Hygiene

- Place generated artifacts and logs under `.build/` (gitignored), never in
  `/tmp` or tracked directories.
