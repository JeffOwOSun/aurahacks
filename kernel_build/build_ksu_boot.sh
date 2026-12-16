#!/usr/bin/env bash
set -euo pipefail

BASE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PATCH_REPO="$BASE_DIR/xreal-aura-kernel-patches"
KSU_APK="$BASE_DIR/KernelSU_v3.3.1_32680-release.apk"

# Prevent Windows Git Bash / MSYS2 from mangling Docker volume mount paths
export MSYS_NO_PATHCONV=1

# Isolate DOCKER_CONFIG so desktop credential/scout hooks never stall pulls
export DOCKER_CONFIG="${DOCKER_CONFIG:-/tmp/empty_docker_cfg}"
mkdir -p "$DOCKER_CONFIG"
if [ -z "${DOCKER_HOST:-}" ]; then
  if [ -S "$HOME/.docker/run/docker.sock" ]; then
    export DOCKER_HOST="unix://$HOME/.docker/run/docker.sock"
  elif [ -S "/var/run/docker.sock" ]; then
    export DOCKER_HOST="unix:///var/run/docker.sock"
  fi
fi

if ! docker info >/dev/null 2>&1; then
  echo "ERROR: Docker daemon is not running. Please start Docker first."
  exit 1
fi

# 1. Fetch upstream xreal-aura-kernel-patches + real Git LFS stock boot_b.img.gz if missing
if [ ! -d "$PATCH_REPO/patches" ]; then
  echo "=== Fetching shinyquagsire23/xreal-aura-kernel-patches ==="
  mkdir -p "$PATCH_REPO"
  curl -fsSL https://github.com/shinyquagsire23/xreal-aura-kernel-patches/archive/refs/heads/main.tar.gz \
    | tar -xz --strip-components=1 -C "$PATCH_REPO"
fi

if [ ! -f "$PATCH_REPO/stock_bins/boot_b.img.gz" ] || ! gzip -t "$PATCH_REPO/stock_bins/boot_b.img.gz" 2>/dev/null || [ "$(wc -c < "$PATCH_REPO/stock_bins/boot_b.img.gz")" -lt 1000000 ]; then
  echo "=== Fetching Git LFS stock_bins/boot_b.img.gz (~14 MB) ==="
  mkdir -p "$PATCH_REPO/stock_bins"
  curl -fsSL "https://media.githubusercontent.com/media/shinyquagsire23/xreal-aura-kernel-patches/main/stock_bins/boot_b.img.gz" \
    -o "$PATCH_REPO/stock_bins/boot_b.img.gz.tmp"
  gzip -t "$PATCH_REPO/stock_bins/boot_b.img.gz.tmp"
  mv -f "$PATCH_REPO/stock_bins/boot_b.img.gz.tmp" "$PATCH_REPO/stock_bins/boot_b.img.gz"
fi

# 2. Fetch matching KernelSU Manager v3.3.1 (versionCode=32680) APK if missing
if [ ! -f "$KSU_APK" ] || [ "$(wc -c < "$KSU_APK")" -lt 1000000 ]; then
  echo "=== Downloading KernelSU_v3.3.1_32680-release.apk ==="
  curl -fsSL "https://github.com/tiann/KernelSU/releases/download/v3.3.1/KernelSU_v3.3.1_32680-release.apk" \
    -o "$KSU_APK.tmp"
  mv -f "$KSU_APK.tmp" "$KSU_APK"
fi

# 3. Optional legacy 60_90_unlock.zip (skipped if host lacks 'zip', e.g. Windows Git Bash — AuraHacks-Suite v4 includes 90Hz natively)
if command -v zip >/dev/null 2>&1 && [ -x "$PATCH_REPO/modules/60_90_unlock/build.sh" ] && [ ! -f "$PATCH_REPO/modules/60_90_unlock/60_90_unlock.zip" ]; then
  echo "=== Packaging optional legacy 60_90_unlock.zip ==="
  (cd "$PATCH_REPO/modules/60_90_unlock" && ./build.sh) || true
fi

HOST_ARCH="$(uname -m)"
if [ "$HOST_ARCH" != "arm64" ] && [ "$HOST_ARCH" != "aarch64" ]; then
  echo "NOTE: Detected non-ARM64 host ($HOST_ARCH). Building ARM64 kernel under QEMU emulation typically takes 45-90 minutes."
  echo "      Ensure Docker Desktop has at least 6 GB RAM and 10 GB free disk space allocated."
fi

chmod +x "$BASE_DIR/container_build.sh"
echo "=== Building XREAL Aura GKI Kernel + KernelSU v3.3.1 inside Ubuntu 24.04 ARM64 container ==="
docker run --rm --platform linux/arm64 \
  -v "$BASE_DIR:/work" \
  ubuntu:24.04 bash /work/container_build.sh
