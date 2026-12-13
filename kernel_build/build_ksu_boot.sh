#!/usr/bin/env bash
set -euo pipefail

BASE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PATCH_REPO="$BASE_DIR/xreal-aura-kernel-patches"
KSU_APK="$BASE_DIR/KernelSU_v3.3.1_32680-release.apk"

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

if [ ! -f "$PATCH_REPO/stock_bins/boot_b.img.gz" ] || [ "$(wc -c < "$PATCH_REPO/stock_bins/boot_b.img.gz")" -lt 1000000 ]; then
  echo "=== Fetching Git LFS stock_bins/boot_b.img.gz (~14 MB) ==="
  mkdir -p "$PATCH_REPO/stock_bins"
  curl -fsSL "https://media.githubusercontent.com/media/shinyquagsire23/xreal-aura-kernel-patches/main/stock_bins/boot_b.img.gz" \
    -o "$PATCH_REPO/stock_bins/boot_b.img.gz"
fi

# 2. Fetch matching KernelSU Manager v3.3.1 (versionCode=32680) APK if missing
if [ ! -f "$KSU_APK" ]; then
  echo "=== Downloading KernelSU_v3.3.1_32680-release.apk ==="
  curl -fsSL "https://github.com/tiann/KernelSU/releases/download/v3.3.1/KernelSU_v3.3.1_32680-release.apk" \
    -o "$KSU_APK"
fi

# 3. Build 60_90_unlock.zip KernelSU module if missing
if [ -x "$PATCH_REPO/modules/60_90_unlock/build.sh" ] && [ ! -f "$PATCH_REPO/modules/60_90_unlock/60_90_unlock.zip" ]; then
  echo "=== Packaging 60_90_unlock.zip ==="
  (cd "$PATCH_REPO/modules/60_90_unlock" && ./build.sh)
fi

chmod +x "$BASE_DIR/container_build.sh"
echo "=== Building XREAL Aura GKI Kernel + KernelSU v3.3.1 inside Ubuntu 24.04 ARM64 container ==="
docker run --rm --platform linux/arm64 \
  -v "$BASE_DIR:/work" \
  ubuntu:24.04 bash /work/container_build.sh
