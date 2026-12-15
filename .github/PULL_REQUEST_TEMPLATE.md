## Summary
<!-- Briefly explain what this PR changes and why. Link any related Issue/Discussion (e.g., Closes #12). -->

## Type of Change
- [ ] Bug fix
- [ ] New feature / preset
- [ ] Documentation / GitHub Pages update
- [ ] Build / CI / maintenance

## Verification
- [ ] Local checks pass (`bash -n`, `python3 -m unittest discover`, `make -C patcher test`, and `./build_and_install.sh --build-only` if app/daemon touched)
- [ ] Tested on physical XREAL Aura Puck (`axrpuck`) *(or marked N/A for docs/CI-only PRs)*
- [ ] No proprietary vendor binaries (`.bin`, `.apk`, `.img`, `.ko`), personal paths, device serials, or HDCP keys are included
- [ ] Updated relevant docs (`README.md`, `docs/`, or subdirectory README) if user-facing behavior changed

## Hardware Safety Notes (if touching kernel, sysfs, or LT7911UXC)
<!-- Explain how changes remain reversible and verify bandwidth/CRC/fallback behavior. -->
