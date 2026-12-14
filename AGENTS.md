---
description: Multi-agent workspace isolation, GitHub PR CI Train submission, and zero-polling validation subscription rules for AuraHacks.
---

# AuraHacks Multi-Agent CI Train Protocol

When multiple agents or subagents work concurrently on different XREAL Aura mods in this repository, **always** follow this centralized CI Train protocol so changes never overwrite each other or collide on the single physical XREAL Aura Puck.

## Hard Rules

1. **Isolated Worktree & Branch Only**:
   - **Never** edit or commit directly on `main` when running as a concurrent worker/subagent.
   - Always create or work inside an isolated worktree & branch first:
     ```bash
     tools/ci-train worktree <short-mod-slug>
     ```
2. **Never Compete for the Physical Puck During Parallel Dev**:
   - Do **not** directly deploy APKs, restart `com.android.systemui`, run heavy `dexdump`/`strings` on the Puck, or flash LT7911UXC firmware when other agents may be active.
   - Let the centralized GitHub Actions CI Train (`mac-puck-hil` self-hosted runner) serialize all on-device HIL validation.
   - If you must inspect the Puck directly, always pass `-s 192.168.50.198:5555` (verify `ro.product.device == axrpuck`) and never touch unrelated USB Android devices.
3. **Zero Proprietary Blobs & Zero Personal Paths**:
   - Never commit `.bin`, `.apk`, `.img`, `.ko`, `.zip`, `.so` files.
   - Never hardcode personal macOS home directory paths in tracked files — use `$HOME` or `os.path.expanduser("~")`.
4. **Submit via CI Train & Subscribe to Validation Results**:
   - Commit cleanly on your feature branch, then enqueue onto the centralized train:
     ```bash
     tools/ci-train submit --agent "<your-role>" --probes "<dim,sf,audio,usbhid,dpin>"
     ```
   - Capture the returned `pr` number and **immediately subscribe in the background** (zero-polling reactive wakeup — launch with low `WaitMsBeforeAsync` and end your turn to wait cleanly):
     ```bash
     tools/ci-train watch --pr <N> --format json
     ```
   - When woken up by `watch`:
     - **`status == "LANDED"`**: Verify `live_verified == true` and inspect `verified_artifacts` (on-device `apk_sha256`, `daemon_sha256`, `sf_so_sha256`). Clean up your worktree (`tools/ci-train cleanup <slug>`) and report `main_sha`, PR URL, and the exact verified on-device artifact hashes.
     - **`status == "EJECTED"` or `"CONFLICT"`**: Read `reason`, `failed_jobs`, and `run_url` (or `gh pr view <N> --comments`). Rebase/fix on your branch, push, and re-enqueue with `tools/ci-train retry --pr <N>` (or `tools/ci-train submit`), then `watch` again.
5. **No Unverified Claims & Orthogonal Live Verification**:
   - **Never** claim a device change is verified or running on the glasses unless the CI Train HIL verdict confirms `live_verified == true` with matching on-device artifact SHA-256 hashes (for every modified subsystem: userspace `app/`+`daemon/` AND/OR `spaceflinger_mods/`).
   - Never pass `--skip-hil` on PRs modifying device code (`app/`, `daemon/`, `spaceflinger_mods/`, boot/build scripts).
   - To bring a drifted Puck into full verified parity with current `main` (userspace + SpaceFlinger), use the audited rollback-safe `tools/ci-train sync-puck`.

For detailed troubleshooting, risk tiers, and adding new HIL probes, load the `ci-train` skill (`.agents/skills/ci-train/SKILL.md`).
