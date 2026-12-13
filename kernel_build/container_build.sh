#!/usr/bin/env bash
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive

echo "=== [1/5] Installing kernel build toolchain (LLVM/Clang 17) ==="
apt-get update -qq
apt-get install -y -qq --no-install-recommends \
  ca-certificates git python3 bc bison flex libssl-dev libelf-dev dwarves \
  clang-17 lld-17 llvm-17 make gzip xz-utils cpio kmod perl file gawk

export PATH="/usr/lib/llvm-17/bin:$PATH"
clang --version | head -n 1

PATCH_REPO="/work/xreal-aura-kernel-patches"
mkdir -p /tmp/build && cd /tmp/build

echo "=== [2/5] Fetching Qualcomm GKI kernel source (commit 566af981...) ==="
mkdir -p kp && cd kp
git init
git remote add origin https://git.codelinaro.org/clo/la/kernel/qcom.git
git fetch --filter=blob:none --depth=1 origin 566af981067275305a247f6ba7ed1756ef8f7320
git checkout -f FETCH_HEAD

echo "=== [3/5] Applying axrpuck GKI & KernelSU v3.3.1 patches ==="
git apply "$PATCH_REPO/patches/0001-axrpuck-gki-module-crc-and-localversion.patch"
git apply "$PATCH_REPO/patches/0003-axrpuck-kernelsu-integration.patch"

# Full history required so KernelSU computes version 32680 matching Manager APK v3.3.1
git clone --filter=blob:none -b v3.3.1 https://github.com/tiann/KernelSU.git ../KernelSU
ln -sfn ../../KernelSU/kernel drivers/kernelsu
echo "KernelSU commit count: $(git -C ../KernelSU rev-list --count HEAD)"

echo "=== [4/5] Configuring lean GKI .config + symbol trimming + CONFIG_KSU=y ==="
scripts/extract-ikconfig "$PATCH_REPO/stock_bins/boot_b.img.gz" > .config

cat android/abi_gki_aarch64 android/abi_gki_aarch64_* 2>/dev/null \
  | grep -E '^[[:space:]]+[A-Za-z_][A-Za-z0-9_]*[[:space:]]*$' \
  | awk '{print $1}' | sort -u > abi_symbollist.raw
echo "ABI symbol whitelist entries: $(wc -l < abi_symbollist.raw)"

scripts/config --set-str LOCALVERSION "" -e LOCALVERSION_AUTO
scripts/config --enable TRIM_UNUSED_KSYMS --set-str UNUSED_KSYMS_WHITELIST abi_symbollist.raw
scripts/config --set-val LOG_BUF_SHIFT 16
scripts/config --enable KSU --disable KSU_DEBUG

rm -f include/config/kernel.release
make ARCH=arm64 LLVM=1 olddefconfig
KREL="$(make -s ARCH=arm64 LLVM=1 kernelrelease)"
echo "kernelrelease = $KREL"
if [ "$KREL" != "6.1.162-android14-11-maybe-dirty" ]; then
  echo "ERROR: Unexpected kernelrelease '$KREL' (expected '6.1.162-android14-11-maybe-dirty')"
  exit 1
fi

echo "=== [5/5] Compiling Image & packaging boot-ksu-avb.img ==="
make -j"$(nproc)" ARCH=arm64 LLVM=1 Image

IMG_SIZE=$(stat -c "%s" arch/arm64/boot/Image)
echo "Built Image size: $IMG_SIZE bytes (max allowed: 35633664 bytes)"
if [ "$IMG_SIZE" -gt 35633664 ]; then
  echo "ERROR: Image exceeds 35633664 byte fixed AVB0 limit!"
  exit 1
fi

cp arch/arm64/boot/Image /work/Image-ksu
python3 "$PATCH_REPO/scripts/package_boot.py" \
  arch/arm64/boot/Image \
  /work/boot-ksu-avb.img \
  "$PATCH_REPO/stock_bins/boot_b.img.gz"

ls -lh /work/Image-ksu /work/boot-ksu-avb.img
sha256sum /work/boot-ksu-avb.img
echo "=== SUCCESS! Ready to flash boot-ksu-avb.img ==="
