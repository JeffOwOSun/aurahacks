#!/usr/bin/env python3
"""
Zero-brick XREAL Aura SpaceFlinger Sharpness (2x-4K Precomposition Supersampling)
& Native Home Space Curved Ultrawide Panel (Route 1) KernelSU Module Builder.

No proprietary vendor binaries are stored in this repository. Run with `--pull`
to extract stock `/system_ext/lib64/libspaceflinger_jni_vulkan.so` directly from
your own rooted XREAL Aura Puck, patch it locally in-place inside its unused
1,496-byte RX page tail (0x4cd9a30..0x4cda000), and package `xreal_spaceflinger_mods.zip`.

Runtime controls via `xr-panel` CLI (instant, zero reboot required):
  xr-panel supersample 2.0   # 2x precomp texture (up to 4096x4096) — fixes blurry UI & 3440x1440/4K
  xr-panel supersample 1.0   # Stock 1x precomp texture
  xr-panel curve 1.8         # 1800R native cylindrical curved panel + exact curved raycast collider
  xr-panel curve 1.5         # Tighter 1500R curve
  xr-panel curve off         # Flat panels
  xr-panel aspect 1.85       # Auto-curve ultrawide (21:9 / 32:9) only (default)
  xr-panel aspect all        # Curve all wide Home Space panels (including 16:9 4K & 16:10)

Examples:
  python3 build_spaceflinger_mods.py --pull --install
"""

import argparse
import hashlib
import os
import struct
import subprocess
import tempfile
import zipfile

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(SCRIPT_DIR)

# Target binary constants verified on axrpuck Android XR 14 (UXP4.261012.001.O5)
RX_SEG_VADDR = 0x47B0000
RX_SEG_ORIG_SIZE = 0x529A28
RX_SEG_NEW_SIZE = 0x529FF0

CAVE_VA = 0x4CD9A30
ENTRY_PRECOMP_VA = 0x4CD9A30
ENTRY_MESH_VA = 0x4CD9AD8
ENTRY_COLLIDER_VA = 0x4CD9AE8

HOOK_PRECOMP_VA = 0x486DD10
HOOK_PRECOMP_ORIG_INSN = 0x7140067F  # cmp w19, #0x1000
HOOK_MESH_VA = 0x495CC20
HOOK_MESH_ORIG_INSN = 0x940D8680     # bl CreateSplitPanelMesh@plt
HOOK_COLLIDER_VA = 0x48EEFE8
HOOK_COLLIDER_ORIG_INSN = 0x940F4B8C # bl hasRayInputIntersection@plt

# Precompiled freestanding ARM64 code cave from sf_hooks.c (1,010 bytes, zero GOT relocs, BTI-clean).
# Verified SHA-256: 37d2be6e141c39ad9776523127bbcd25fc00dcf2f2b15f472cdaefa81e1223db
SF_HOOKS_HEX = (
    "5f2403d5fe0f1ef8f44f01a9f403002a1f040071e0031faa2b040054f303012a"
    "3f040071cb0300540010201e1f2003d5e01a00105000009401102e1e6202221e"
    "08b0a8520020211e204c201e0110211e0020211e21cc201e8002221e2008201e"
    "2108221e0201271e0020221e20d4221e0d0100540201271e4318201e4218211e"
    "6020221e624c221e0008221e2108221e0800381e2900381e008109aaf44f41a9"
    "fe0742f8c0035fd65f2403d55f2403d5e20308aa430000145f2403d5e80f1bfc"
    "0840201efa6701a9f90301aaf85f02a9f70302aaf803032af65703a9f50305aa"
    "f60304aaf44f04a9f30307aaf40306aafa0300aafe0700f9e20100b40821201e"
    "a1010054e006402d0240211e0820201e2340211e404c201e2820201e614c211e"
    "6800009401102e1e0820201e2118201e28cc281ee0031aaae10319aae20317aa"
    "e303182ae40316aae50315aae60314aae70313aafe0740f9f44f44a90041201e"
    "f65743a9f85f42a9fa6741a9e80745fc9ea0ff175f2403d5ffc301d1e1030091"
    "e83300fd0840201efe3700f99968ff971f040071cb000054e803403988000034"
    "e0030091fbc3ff970840621e0041201efe3740f9e83340fdffc30191c0035fd6"
    "5f2403d5ff4302d12004402dfe5707a9f44f08a9f30302aaf50301aaf40300aa"
    "380000940820201ec902005401e4006fe8031faae90300912169a83c08410091"
    "1fc101f1a1ffff54a11e40bda86640392820201e0d0200540802003428008052"
    "a10240fd890c8052e8530039e803009108710091e10300fde01b00bd11000014"
    "e80313aae00314aae10315aa6992ff971800001448feff34e8e29652e9030091"
    "281aa772000d040ee84d82526850b772e81300b92851009149008052e00300fd"
    "2a008052e93300b9f50300910a010039e80313aae00314aae10315aa00102e1e"
    "01102e1e02102e1e220080525792ff97f44f48a9fe5747a9ff430291c0035fd6"
    "5f2403d5eb2bbd6de923016d0940201e0800009000b54dbd08e4002ffe1300f9"
    "2021201ee4030054080000902a40201e00ad4dbd2020201e4403005408000090"
    "000000900080379100b14dbd9affff970800009001b94dbd0020211e24020054"
    "080000900b40201e0000009000fc379100a94dbd90ffff970820201e8d000054"
    "21192a1e2020201ec40000540800009000a54dbd2009201e6021201e084c2b1e"
    "0041201ee923416dfe1340f9eb2bc36cc0035fd61f85eb3ecdccec3f9a99193e"
    "6666e63f6666263f3333b33e706572736973742e617572616861636b732e7061"
    "6e656c5f737570657273616d706c6500706572736973742e617572616861636b"
    "732e63757276655f72616469757300706572736973742e617572616861636b73"
    "2e63757276655f6d696e5f61737065637400"
)
SF_HOOKS_BLOB = bytes.fromhex(SF_HOOKS_HEX)
assert len(SF_HOOKS_BLOB) == 1010


def encode_bl(pc, dst):
    diff = dst - pc
    assert diff % 4 == 0, "BL target must be 4-byte aligned"
    assert -(1 << 27) <= diff < (1 << 27), f"BL offset out of +/-128MB range: {diff:#x}"
    return 0x94000000 | ((diff >> 2) & 0x03FFFFFF)


def compile_sf_hooks_from_source(ndk_bin):
    """Optionally recompile sf_hooks.c directly via Android NDK clang + lld."""
    src_c = os.path.join(SCRIPT_DIR, "sf_hooks.c")
    with tempfile.TemporaryDirectory() as td:
        obj = os.path.join(td, "sf_hooks.o")
        elf = os.path.join(td, "sf_hooks.elf")
        out_bin = os.path.join(td, "sf_hooks.bin")
        ld_file = os.path.join(td, "sf_hooks.ld")
        with open(ld_file, "w", encoding="utf-8") as f:
            f.write(
                f"SECTIONS {{\n"
                f"  . = {CAVE_VA:#x};\n"
                f"  .blob : {{\n"
                f"    *(.text.entry_precomp)\n"
                f"    *(.text.entry_mesh)\n"
                f"    *(.text.entry_collider)\n"
                f"    *(.text .text.*)\n"
                f"    *(.rodata .rodata.*)\n"
                f"  }}\n"
                f"  /DISCARD/ : {{ *(.comment) *(.note.*) *(.eh_frame*) *(.ARM.*) }}\n"
                f"}}\n"
            )
        subprocess.check_call(
            [
                os.path.join(ndk_bin, "aarch64-linux-android34-clang"),
                "-Os", "-ffreestanding", "-fno-builtin", "-fno-stack-protector",
                "-fno-asynchronous-unwind-tables", "-fno-unwind-tables",
                "-fomit-frame-pointer", "-mbranch-protection=bti",
                "-c", src_c, "-o", obj,
            ]
        )
        subprocess.check_call(
            [
                os.path.join(ndk_bin, "ld.lld"),
                "-T", ld_file, "--nostdlib",
                "--defsym=plt_property_get=0x4cb3e20",
                "--defsym=plt_atof=0x4ccabc0",
                "--defsym=plt_create_split_panel_mesh=0x4cbe620",
                "--defsym=plt_create_panel=0x4cbe638",
                "--defsym=plt_has_ray_input_intersection=0x4cc1e18",
                obj, "-o", elf,
            ]
        )
        subprocess.check_call([os.path.join(ndk_bin, "llvm-objcopy"), "-O", "binary", elf, out_bin])
        nm_out = subprocess.check_output([os.path.join(ndk_bin, "llvm-nm"), elf], text=True)
        syms = {}
        for line in nm_out.splitlines():
            parts = line.split()
            if len(parts) >= 3:
                syms[parts[2]] = int(parts[0], 16)
        with open(out_bin, "rb") as f:
            blob = f.read()
        return (
            blob,
            syms["aurahacks_calc_precomp_size"],
            syms["aurahacks_panel_update_mesh"],
            syms["aurahacks_ray_intersect"],
        )


def patch_spaceflinger_so(
    stock_so_path,
    out_so_path,
    cave_blob=SF_HOOKS_BLOB,
    precomp_va=ENTRY_PRECOMP_VA,
    mesh_va=ENTRY_MESH_VA,
    collider_va=ENTRY_COLLIDER_VA,
):
    """Patch stock libspaceflinger_jni_vulkan.so (or libspaceflinger_jni.so) in-place."""
    with open(stock_so_path, "rb") as f:
        raw = f.read()

    assert raw[:4] == b"\x7fELF" and raw[4] == 2 and raw[5] == 1, "Expected 64-bit little-endian ELF"
    assert len(cave_blob) <= (RX_SEG_VADDR + RX_SEG_NEW_SIZE - CAVE_VA), "Code cave overflow!"

    buf = bytearray(raw)

    # 1. Verify untouched stock instructions & zeroed code cave before patching
    assert buf[CAVE_VA : CAVE_VA + len(cave_blob)] == b"\x00" * len(cave_blob), (
        "Target RX code cave @ 0x4cd9a30 is not all-zero (is input already patched?)"
    )
    assert struct.unpack_from("<I", buf, HOOK_PRECOMP_VA)[0] == HOOK_PRECOMP_ORIG_INSN, (
        f"Unexpected instruction at PrecompositedPanelController::Update ({HOOK_PRECOMP_VA:#x})"
    )
    assert struct.unpack_from("<I", buf, HOOK_MESH_VA)[0] == HOOK_MESH_ORIG_INSN, (
        f"Unexpected instruction at PanelRenderer::UpdateMesh ({HOOK_MESH_VA:#x})"
    )
    assert struct.unpack_from("<I", buf, HOOK_COLLIDER_VA)[0] == HOOK_COLLIDER_ORIG_INSN, (
        f"Unexpected instruction at PanelCollider::HasIntersection ({HOOK_COLLIDER_VA:#x})"
    )

    # 2. Extend RX PT_LOAD segment within its existing 4KB page (0x529a28 -> 0x529ff0)
    e_phoff = struct.unpack_from("<Q", buf, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", buf, 54)
    found_rx = False
    for i in range(e_phnum):
        po = e_phoff + i * e_phentsize
        p_type, _p_flags, _p_off, p_vaddr, _p_paddr, p_filesz, p_memsz, _p_align = struct.unpack_from(
            "<IIQQQQQQ", buf, po
        )
        if p_type == 1 and p_vaddr == RX_SEG_VADDR and p_filesz == RX_SEG_ORIG_SIZE and p_memsz == RX_SEG_ORIG_SIZE:
            struct.pack_into("<QQ", buf, po + 32, RX_SEG_NEW_SIZE, RX_SEG_NEW_SIZE)
            found_rx = True
            break
    assert found_rx, "Could not locate stock RX PT_LOAD segment (vaddr=0x47b0000, size=0x529a28)"

    # 3. Write verified ARM64 code cave
    buf[CAVE_VA : CAVE_VA + len(cave_blob)] = cave_blob

    # 4. Patch Hook 1: PrecompositedPanelController::Update @ 0x486dd10 (2x-4K supersampling)
    struct.pack_into(
        "<6I",
        buf,
        HOOK_PRECOMP_VA,
        0x2A1303E0,                              # mov w0, w19
        0x2A1603E1,                              # mov w1, w22
        encode_bl(HOOK_PRECOMP_VA + 8, precomp_va),
        0x2A0003F8,                              # mov w24, w0
        0xD360FC17,                              # lsr x23, x0, #32
        0xD503201F,                              # nop
    )

    # 5. Patch Hook 2: PanelRenderer::UpdateMesh(int) @ 0x495cc20 (100-seg cylindrical curved mesh)
    struct.pack_into("<I", buf, HOOK_MESH_VA, encode_bl(HOOK_MESH_VA, mesh_va))

    # 6. Patch Hook 3: PanelCollider::HasIntersection @ 0x48eefe8 (matching curved raycast collider)
    struct.pack_into("<I", buf, HOOK_COLLIDER_VA, encode_bl(HOOK_COLLIDER_VA, collider_va))

    with open(out_so_path, "wb") as f:
        f.write(buf)
    return bytes(buf)


def detect_puck_serial(explicit_serial=None):
    if explicit_serial:
        return explicit_serial
    out = subprocess.check_output(["adb", "devices", "-l"], text=True)
    for line in out.splitlines():
        if "axrpuck" in line or "Android_XR_Puck" in line:
            return line.split()[0]
    raise RuntimeError("XREAL Aura Puck not found in 'adb devices -l'. Pass --serial <id>.")


def pull_stock_spaceflinger(serial, dest_dir):
    os.makedirs(dest_dir, exist_ok=True)
    local_so = os.path.join(dest_dir, "libspaceflinger_jni_vulkan.so")
    adb = ["adb", "-s", serial]
    subprocess.check_call(
        adb
        + [
            "shell",
            'su -c "'
            'if [ -f /data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so ]; then '
            '  cp -f /data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so /data/local/tmp/_stock_sf.so; '
            'else '
            '  cp -f /system_ext/lib64/libspaceflinger_jni_vulkan.so /data/local/tmp/_stock_sf.so; '
            'fi; chmod 644 /data/local/tmp/_stock_sf.so"',
        ]
    )
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_sf.so", local_so])
    subprocess.call(adb + ["shell", "rm -f /data/local/tmp/_stock_sf.so"])
    return local_so


def build_module(stock_so_path, out_dir, cave_blob=SF_HOOKS_BLOB, precomp_va=ENTRY_PRECOMP_VA, mesh_va=ENTRY_MESH_VA, collider_va=ENTRY_COLLIDER_VA):
    os.makedirs(out_dir, exist_ok=True)
    patched_so_path = os.path.join(out_dir, "libspaceflinger_jni_vulkan_patched.so")
    patched_bytes = patch_spaceflinger_so(
        stock_so_path,
        patched_so_path,
        cave_blob=cave_blob,
        precomp_va=precomp_va,
        mesh_va=mesh_va,
        collider_va=collider_va,
    )

    module_prop = (
        "id=xreal_spaceflinger_mods\n"
        "name=XREAL Aura SpaceFlinger 4K Supersampling & Curved Panels\n"
        "version=v1.0.0\n"
        "versionCode=100\n"
        "author=AuraHacks\n"
        "description=Fixes blurry 2D Home Space panel precomposition (2x supersample up to 4096x4096) "
        "and enables native cylindrical curved ultrawide Home Space panels with exact curved raycast "
        "hit-testing. Runtime tunable via xr-panel CLI.\n"
    )

    customize_sh = """#!/system/bin/sh
ui_print "**************************************************"
ui_print " XREAL Aura SpaceFlinger Mods v1.0 (Zero-Brick)"
ui_print " 2x-4K Panel Supersampling + Curved Ultrawide"
ui_print "**************************************************"

mkdir -p /data/adb/spaceflinger_mods_backup
if [ ! -f /data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so ]; then
  if ! grep -q "/system_ext/lib64/libspaceflinger_jni_vulkan.so" /proc/mounts 2>/dev/null; then
    cp -f /system_ext/lib64/libspaceflinger_jni_vulkan.so /data/adb/spaceflinger_mods_backup/stock_libspaceflinger_jni_vulkan.so
    ui_print "- Saved stock libspaceflinger_jni_vulkan.so backup"
  fi
fi

set_perm "$MODPATH/system/bin/xr-panel" 0 0 0755
if [ -d /data/adb/ksu/bin ]; then
  ln -sf "/data/adb/modules/xreal_spaceflinger_mods/system/bin/xr-panel" /data/adb/ksu/bin/xr-panel
fi
ui_print "- Installed! Reboot Puck, then tune anytime with 'xr-panel status | supersample | curve | aspect'."
"""

    post_fs_data_sh = """#!/system/bin/sh
MODDIR="${0%/*}"
LOG="$MODDIR/mount.log"

[ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] && exit 0

{
  echo "=== xreal_spaceflinger_mods post-fs-data ($(date)) ==="
  if [ -d /data/adb/ksu/bin ] && [ -x "$MODDIR/system/bin/xr-panel" ]; then
    ln -sf "$MODDIR/system/bin/xr-panel" /data/adb/ksu/bin/xr-panel
  fi

  SRC="$MODDIR/files/libspaceflinger_jni_vulkan.so"
  DST="/system_ext/lib64/libspaceflinger_jni_vulkan.so"
  if [ -f "$SRC" ] && [ -f "$DST" ]; then
    chown 0:0 "$SRC"
    chmod 0644 "$SRC"
    chcon u:object_r:system_lib_file:s0 "$SRC"
    mount --bind "$SRC" "$DST"
    echo "Bind-mounted $SRC -> $DST (rc=$?)"
  fi
} >"$LOG" 2>&1
"""

    uninstall_sh = """#!/system/bin/sh
rm -f /data/adb/ksu/bin/xr-panel
"""

    xr_panel_cli = """#!/system/bin/sh
set -eu
MOD_DIR="/data/adb/modules/xreal_spaceflinger_mods"
DST="/system_ext/lib64/libspaceflinger_jni_vulkan.so"

cmd="${1:-status}"
val="${2:-}"

nudge_wiredmirror() {
  # Nudge WiredMirrorGen3 task bounds by 1px and back so PanelRenderer::UpdateMesh() fires live
  LINE=$(am stack list 2>/dev/null | grep -E "com\\.google\\.android\\.apps\\.vr\\.wiredmirror" | head -n 1 || true)
  [ -z "$LINE" ] && return 0
  TID=$(echo "$LINE" | sed -n 's/.*taskId=\\([0-9][0-9]*\\).*/\\1/p')
  BOUNDS=$(echo "$LINE" | sed -n 's/.*bounds=\\[\\([0-9]*\\),\\([0-9]*\\)\\]\\[\\([0-9]*\\),\\([0-9]*\\)\\].*/\\1 \\2 \\3 \\4/p')
  if [ -n "$TID" ] && [ -n "$BOUNDS" ]; then
    set -- $BOUNDS
    L=$1; T=$2; R=$3; B=$4
    R2=$((R - 1))
    [ "$R2" -le "$L" ] && R2=$((R + 1))
    am task resize "$TID" "$L" "$T" "$R2" "$B" >/dev/null 2>&1 || true
    sleep 0.2
    am task resize "$TID" "$L" "$T" "$R" "$B" >/dev/null 2>&1 || true
  fi
}

show_status() {
  echo "=== AuraHacks SpaceFlinger Panel Mods ==="
  if grep -q "$DST" /proc/mounts 2>/dev/null; then
    echo "Bind-mount  : ACTIVE ($DST)"
  else
    echo "Bind-mount  : INACTIVE (stock)"
  fi
  SS=$(getprop persist.aurahacks.panel_supersample)
  CR=$(getprop persist.aurahacks.curve_radius)
  MA=$(getprop persist.aurahacks.curve_min_aspect)
  echo "Supersample : ${SS:-2.0 (default)}x (clamped 4096x4096)"
  echo "Curve radius: ${CR:-1.8 (default)} m (0 = flat)"
  echo "Min aspect  : ${MA:-1.85 (default)} (0 = curve all wide windows)"
}

case "$cmd" in
  status)
    show_status
    ;;
  supersample|ss)
    case "$val" in
      off|stock) setprop persist.aurahacks.panel_supersample 1.0 ;;
      "") echo "Usage: xr-panel supersample <1.0..3.0 | off>"; exit 1 ;;
      *) setprop persist.aurahacks.panel_supersample "$val" ;;
    esac
    show_status
    ;;
  curve)
    case "$val" in
      off|flat) setprop persist.aurahacks.curve_radius 0 ;;
      "") echo "Usage: xr-panel curve <radius_meters | off> (e.g. 1.5, 1.8, 2.2, off)"; exit 1 ;;
      *) setprop persist.aurahacks.curve_radius "$val" ;;
    esac
    nudge_wiredmirror
    show_status
    ;;
  aspect)
    case "$val" in
      all) setprop persist.aurahacks.curve_min_aspect 0 ;;
      uw|ultrawide) setprop persist.aurahacks.curve_min_aspect 1.85 ;;
      "") echo "Usage: xr-panel aspect <min_ratio | uw | all>"; exit 1 ;;
      *) setprop persist.aurahacks.curve_min_aspect "$val" ;;
    esac
    nudge_wiredmirror
    show_status
    ;;
  restore-stock)
    echo "Disabling xreal_spaceflinger_mods and restoring stock SpaceFlinger..."
    touch "$MOD_DIR/disable" 2>/dev/null || true
    umount "$DST" 2>/dev/null || true
    killall com.android.systemui 2>/dev/null || true
    echo "Stock SpaceFlinger restored!"
    ;;
  *)
    echo "Usage: xr-panel <status | supersample <1.0..3.0|off> | curve <radius_m|off> | aspect <ratio|uw|all> | restore-stock>"
    exit 1
    ;;
esac
"""

    zip_path = os.path.join(out_dir, "xreal_spaceflinger_mods.zip")
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("module.prop", module_prop)
        zf.writestr("customize.sh", customize_sh)
        zf.writestr("post-fs-data.sh", post_fs_data_sh)
        zf.writestr("uninstall.sh", uninstall_sh)
        zf.writestr("system/bin/xr-panel", xr_panel_cli)
        zf.writestr("files/libspaceflinger_jni_vulkan.so", patched_bytes)

    print("=== SPACEFLINGER MODS MODULE PACKAGED ===")
    print(f"Module ZIP : {zip_path} ({os.path.getsize(zip_path):,} B)")
    print(f"Patched SO : {patched_so_path} ({len(patched_bytes):,} B)")
    print(f"SHA-256 SO : {hashlib.sha256(patched_bytes).hexdigest()}")
    print("ALL_SPACEFLINGER_ASSERTIONS_PASSED")
    return zip_path


def main():
    ap = argparse.ArgumentParser(description="Build zero-brick XREAL Aura SpaceFlinger Sharpness & Curved Panel KernelSU module")
    ap.add_argument("--pull", action="store_true", help="Pull stock libspaceflinger_jni_vulkan.so from connected rooted Puck")
    ap.add_argument(
        "--stock-so",
        default=os.path.join(REPO_ROOT, "research_dump/libspaceflinger_jni_vulkan.so"),
        help="Path to unmodified stock libspaceflinger_jni_vulkan.so",
    )
    ap.add_argument("--ndk-bin", default=None, help="Optional NDK llvm bin dir to recompile sf_hooks.c from source")
    ap.add_argument("--serial", default=None, help="Specific ADB device serial (optional)")
    ap.add_argument("--install", action="store_true", help="Push & install module via KernelSU ksud after building")
    args = ap.parse_args()

    cave_blob = SF_HOOKS_BLOB
    precomp_va, mesh_va, collider_va = ENTRY_PRECOMP_VA, ENTRY_MESH_VA, ENTRY_COLLIDER_VA
    if args.ndk_bin:
        print(f"=== Recompiling sf_hooks.c via {args.ndk_bin} ===")
        cave_blob, precomp_va, mesh_va, collider_va = compile_sf_hooks_from_source(args.ndk_bin)
        print(f"Compiled {len(cave_blob)} B (SHA256={hashlib.sha256(cave_blob).hexdigest()})")

    stock_so = args.stock_so
    serial = None
    if args.pull or not os.path.exists(stock_so):
        serial = detect_puck_serial(args.serial)
        print(f"=== Pulling stock libspaceflinger_jni_vulkan.so from Puck ({serial}) ===")
        stock_so = pull_stock_spaceflinger(serial, os.path.join(REPO_ROOT, "research_dump"))

    zip_path = build_module(stock_so, SCRIPT_DIR, cave_blob, precomp_va, mesh_va, collider_va)

    if args.install:
        serial = serial or detect_puck_serial(args.serial)
        adb = ["adb", "-s", serial]
        print(f"\n=== Installing {os.path.basename(zip_path)} on Puck ({serial}) ===")
        subprocess.check_call(adb + ["push", zip_path, "/data/local/tmp/xreal_spaceflinger_mods.zip"])
        subprocess.check_call(
            adb
            + [
                "shell",
                'su -c "/data/adb/ksud module install /data/local/tmp/xreal_spaceflinger_mods.zip '
                '&& chmod 755 /data/adb/modules_update/xreal_spaceflinger_mods/system/bin/xr-panel"',
            ]
        )
        print("Installed! Reboot Puck, then run 'adb shell su -c \"xr-panel status\"'.")


if __name__ == "__main__":
    main()
