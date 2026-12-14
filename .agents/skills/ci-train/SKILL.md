---
name: ci-train
description: >-
  Use when developing, testing, or landing XREAL Aura mods concurrently with
  other agents via the centralized GitHub PR CI Train + Mac Puck HIL runner.
  Covers isolated worktrees, submitting PRs, subscribing to landed commit SHAs
  and HIL verdicts without polling, handling ejections/conflicts, and adding
  new hardware probes.
---

# AuraHacks Centralized CI Train Runbook

The AuraHacks CI Train serializes all concurrent mod changes through a single GitHub PR merge train backed by:
- **Stage 1 (`offline-ci` on GitHub `ubuntu-latest`)**: ShellCheck, `bash -n`, Python & Java unit tests, blob/path guards, Android APK + ARM64 `aura_inputd` build.
- **Stage 2 (`puck-hil` on local Mac self-hosted runner `mac-puck-hil`)**: Exclusive ADB lease on the physical XREAL Aura Puck (`axrpuck`), automatic risk-tier deploy/rollback, 90 Hz / thermal / SpaceFlinger / `aura_inputd` invariants, and mod-specific probes.
- **Stage 3 (`finalize` on GitHub `ubuntu-latest`)**: Auto-merges passing PRs into `main` (recording exact `main_sha`), ejects failures with structured diagnostics, and FIFO-drains the next `train:queued` PR.

## End-to-End Subagent Workflow

### 1. Create an Isolated Worktree
```bash
tools/ci-train worktree my-mod-name
# Outputs JSON: {"worktree_path": "../aurahacks-wt-my-mod-name", "branch": "mod/my-mod-name", ...}
```
Do all edits, builds, and local unit tests inside that worktree directory.

### 2. Commit & Submit to the Train
```bash
cd ../aurahacks-wt-my-mod-name
# Commit your changes cleanly
tools/ci-train submit \
  --agent "dimming-hud-dev" \
  --title "fix(hud): bidirectional 5-level electrochromic dimming" \
  --probes "dim"
```
Optional flags:
- `--probes dim,sf,audio,usbhid,dpin`: Request additional targeted Puck HIL probes (auto-inferred from changed paths too).
- `--skip-hil`: Adds `hil:skip` for pure docs/offline PRs if you explicitly want to bypass the Mac runner.
- `--disruptive`: Adds `hil:disruptive` to allow Tier 2 live SystemUI restart even when the glasses display is `state ON`.

`submit` outputs JSON containing `"pr"`, `"url"`, `"head_sha"`, and `"watch_cmd"`.

### 3. Subscribe for Landed Commit SHA & Validation Result (Zero Polling!)
Run `watch` as a background command (`WaitMsBeforeAsync: 500`, `NotificationTimeoutSeconds: 900`) and end your turn to wait reactively:
```bash
tools/ci-train watch --pr <N> --format json
```
How wakeup works:
- Local Mac runner writes instant events to `$HOME/.cache/aurahacks-ci-train/events.jsonl` on HIL completion.
- `watch` monitors both the local event log and the PR's authoritative GitHub verdict (`<!-- ci-train-verdict:{...} -->` + `mergeCommit.oid`).
- Exits `0` with `{"status": "LANDED", "main_sha": "...", "pr": N, "url": "...", "run_url": "..."}` once merged onto `main`.
- Exits `2` with `{"status": "EJECTED" | "CONFLICT", "reason": "...", "failed_jobs": [...], "run_url": "..."}` on failure.

### 4. Handle Ejection or Conflict
- **On `CONFLICT`**:
  ```bash
  git fetch origin main && git rebase origin/main
  # Resolve conflicts, re-run local unit tests
  git push --force-with-lease
  tools/ci-train retry --pr <N>
  ```
- **On `EJECTED`**:
  Inspect the structured verdict + HIL report posted directly on the PR (`gh pr view <N> --comments`) or via `gh run view <run_id> --log-failed`, fix the code, commit, push, and run `tools/ci-train retry --pr <N>`, then re-run `tools/ci-train watch --pr <N> --format json`.

### 5. Clean Up After `LANDED`
```bash
tools/ci-train cleanup my-mod-name
```

## Risk Tiers Enforced by `tests/hil/run_hil.py`
| Tier | Triggered Paths | Hardware Behavior |
| :--- | :--- | :--- |
| **Tier 0 (`offline`)** | `docs/`, `*.md`, `.github/`, `tools/`, `tests/`, `mac_ultrawide/` | Read-only Puck baseline health check (gracefully skips if Puck asleep) |
| **Tier 1 (`userspace`)** | `app/`, `daemon/`, `99_aurahacks.sh`, `build_and_install.sh` | Snapshots existing `aura_inputd` & APK -> deploys -> runs invariants & probes -> **auto-rolls back on failure** |
| **Tier 2 (`system`)** | `spaceflinger_mods/` | Runs SpaceFlinger ELF64 patcher unit tests + wear guard (`state ON` blocks disruptive restart unless `hil:disruptive`) |
| **Tier 3 (`firmware-gated`)** | `dpin_ultrawide/`, `kernel_build/` | **Never auto-flashes hardware firmware**; enforces full offline EDID/CamX unit tests and flags manual flash |

## Adding a New Mod Probe
1. Add a new branch in `run_mod_probes()` inside `tests/hil/run_hil.py` (keep probes fast, non-destructive, and read-safe by default).
2. Map relevant paths in `classify_changed_files()` in `tests/hil/run_hil.py`.
3. Add a matching offline unit test in `tests/hil/test_ci_train.py`.

## Checking Queue & Runner Status
```bash
tools/ci-train status
```
