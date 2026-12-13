#!/usr/bin/env python3
"""
Zero-brick XREAL Aura DP-In Ultrawide + 1080p90Hz KernelSU Module Builder.

No proprietary vendor binaries are stored in this repository. Run with `--pull`
to extract stock `lt7911_fw.bin`, `com.qti.sensormodule.longxunlt7911uxc.bin`,
and `com.qti.chiusecaseselector.so` directly from your own rooted XREAL Aura
Puck, or pass `--stock-fw` / `--stock-sm` / `--stock-chi`.

Presets (both preserve stock 1920x1080 @ 60/72Hz AND unlock 1920x1080 @ 90Hz):
  --preset B (default): 3440x1440@60Hz (21:9 CVT-RB) + 3840x1080@60Hz (32:9) + 1080p@90/72/60Hz
  --preset A          : 2560x1080@60Hz (21:9 CVT-RB) + 3840x1080@60Hz (32:9) + 1080p@90/72/60Hz

Examples:
  python3 build_dpin_ultrawide.py --pull --preset B
  python3 build_dpin_ultrawide.py --pull --preset A --install
"""

import argparse
import hashlib
import os
import struct
import subprocess
import sys
import zipfile

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(SCRIPT_DIR)

STOCK_FW_CRC8 = 0x02
STOCK_SM_CRC64 = 0xBCC288A9ED803687


def make_dtd(pclk_10khz, hact, hblk, hfp, hsync, vact, vblk, vfp, vsync, w_mm, h_mm, flags=0x1A):
    """Build an 18-byte EDID 1.3/1.4 Detailed Timing Descriptor.
    flags=0x1A: digital separate sync, +Hsync, -Vsync (VESA CVT-RB standard).
    """
    assert 1 <= pclk_10khz <= 0xFFFF
    assert 0 <= hact <= 0xFFF and 0 <= hblk <= 0xFFF
    assert 0 <= vact <= 0xFFF and 0 <= vblk <= 0xFFF
    assert 0 <= hfp <= 0x3FF and 0 <= hsync <= 0x3FF
    assert 0 <= vfp <= 0x3F and 0 <= vsync <= 0x3F
    assert 0 <= w_mm <= 0xFFF and 0 <= h_mm <= 0xFFF
    b = bytearray(18)
    b[0] = pclk_10khz & 0xFF
    b[1] = (pclk_10khz >> 8) & 0xFF
    b[2] = hact & 0xFF
    b[3] = hblk & 0xFF
    b[4] = ((hact >> 8) << 4) | ((hblk >> 8) & 0x0F)
    b[5] = vact & 0xFF
    b[6] = vblk & 0xFF
    b[7] = ((vact >> 8) << 4) | ((vblk >> 8) & 0x0F)
    b[8] = hfp & 0xFF
    b[9] = hsync & 0xFF
    b[10] = ((vfp & 0x0F) << 4) | (vsync & 0x0F)
    b[11] = (
        (((hfp >> 8) & 0x03) << 6)
        | (((hsync >> 8) & 0x03) << 4)
        | (((vfp >> 4) & 0x03) << 2)
        | ((vsync >> 4) & 0x03)
    )
    b[12] = w_mm & 0xFF
    b[13] = h_mm & 0xFF
    b[14] = ((w_mm >> 8) << 4) | ((h_mm >> 8) & 0x0F)
    b[15] = 0
    b[16] = 0
    b[17] = flags
    return bytes(b)


def decode_dtd(dtd):
    pclk = (dtd[0] | (dtd[1] << 8)) * 10  # kHz
    hact = dtd[2] | ((dtd[4] & 0xF0) << 4)
    hblk = dtd[3] | ((dtd[4] & 0x0F) << 8)
    vact = dtd[5] | ((dtd[7] & 0xF0) << 4)
    vblk = dtd[6] | ((dtd[7] & 0x0F) << 8)
    htot, vtot = hact + hblk, vact + vblk
    fps = (pclk * 1000.0) / (htot * vtot)
    hfreq = pclk / float(htot)
    return (hact, vact, fps, pclk / 1000.0, htot, vtot, hfreq)


def make_range_limits(vmin, vmax, hmin_khz, hmax_khz, max_pclk_mhz):
    b = bytearray([0x00, 0x00, 0x00, 0xFD, 0x00, vmin, vmax, hmin_khz, hmax_khz, max_pclk_mhz // 10, 0x00, 0x0A])
    b.extend(b"      ")
    assert len(b) == 18
    return bytes(b)


def make_monitor_name(name):
    raw = (name[:13] + "\n").encode("ascii")
    raw = raw.ljust(13, b" ")[:13]
    return b"\x00\x00\x00\xfc\x00" + raw


def crc8_lt7911(data):
    """Exact driver CRC-8 (poly=0x31) over 0xFF-padded 65,535 bytes (matches dpin_cci_util.ko)."""
    padded = data + b"\xff" * (0xFFFF - len(data))
    crc = 0
    for byte in padded:
        crc ^= byte
        for _ in range(8):
            crc = (((crc << 1) ^ 0x31) & 0xFF) if (crc & 0x80) else ((crc << 1) & 0xFF)
    return crc


def parser_crc64(buf):
    """Exact Qualcomm CamX ParserCRC64::Validate (verified bit-for-bit against stock 0xbcc288a9ed803687)."""
    tbl = []
    for i in range(256):
        c = i
        for _ in range(8):
            c = ((c >> 1) ^ 0x42F0E1EBA9EA3693) if (c & 1) else (c >> 1)
        tbl.append(c)
    payload = buf[:-8]
    crc = 0xFFFFFFFFFFFFFFFF
    for b in payload + struct.pack("<I", len(payload)):
        crc = tbl[(crc ^ b) & 0xFF] ^ (crc >> 8)
    return (~crc) & 0xFFFFFFFFFFFFFFFF


def detect_puck_serial(explicit_serial=None):
    if explicit_serial:
        return explicit_serial
    out = subprocess.check_output(["adb", "devices", "-l"], text=True)
    for line in out.splitlines():
        if "axrpuck" in line or "Android_XR_Puck" in line:
            return line.split()[0]
    raise RuntimeError("XREAL Aura Puck not found in 'adb devices -l'. Pass --serial <id>.")


def pull_stock_from_puck(serial, dest_dir):
    """Pull unmodified stock firmware, sensormodule & CHI selector from rooted Puck (checks backup dir first)."""
    os.makedirs(dest_dir, exist_ok=True)
    fw_local = os.path.join(dest_dir, "lt7911_fw.bin")
    sm_local = os.path.join(dest_dir, "com.qti.sensormodule.longxunlt7911uxc.bin")
    chi_local = os.path.join(dest_dir, "com.qti.chiusecaseselector.so")

    adb = ["adb", "-s", serial]
    pull_cmd = (
        'su -c "'
        'if [ -f /data/adb/dpin_ultrawide_backup/stock_lt7911_fw.bin ]; then '
        '  cp -f /data/adb/dpin_ultrawide_backup/stock_lt7911_fw.bin /data/local/tmp/_stock_lt7911_fw.bin; '
        'else '
        '  cp -f /vendor/firmware/lt7911_fw.bin /data/local/tmp/_stock_lt7911_fw.bin; '
        'fi; '
        'if [ -f /data/adb/dpin_ultrawide_backup/stock_sensormodule.bin ]; then '
        '  cp -f /data/adb/dpin_ultrawide_backup/stock_sensormodule.bin /data/local/tmp/_stock_sm.bin; '
        'else '
        '  cp -f /vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin /data/local/tmp/_stock_sm.bin; '
        'fi; '
        'if [ -f /data/adb/dpin_ultrawide_backup/stock_chiusecaseselector.so ]; then '
        '  cp -f /data/adb/dpin_ultrawide_backup/stock_chiusecaseselector.so /data/local/tmp/_stock_chi.so; '
        'else '
        '  cp -f /vendor/lib64/com.qti.chiusecaseselector.so /data/local/tmp/_stock_chi.so; '
        'fi; '
        'chmod 644 /data/local/tmp/_stock_lt7911_fw.bin /data/local/tmp/_stock_sm.bin /data/local/tmp/_stock_chi.so"'
    )
    subprocess.check_call(adb + ["shell", pull_cmd])
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_lt7911_fw.bin", fw_local])
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_sm.bin", sm_local])
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_chi.so", chi_local])
    subprocess.call(adb + ["shell", "rm -f /data/local/tmp/_stock_lt7911_fw.bin /data/local/tmp/_stock_sm.bin /data/local/tmp/_stock_chi.so"])
    return fw_local, sm_local, chi_local


def patch_chi_usecase_selector(stock_chi_path, out_path, new_max_width=8192):
    """Patch ELF64 .data TargetRange maxWidth caps (4096..7999 -> 8192) in com.qti.chiusecaseselector.so.

    Required so UsecaseXR accepts 6880x1440 (3440x1440 RDI) and 7680x1080 (3840x1080 RDI) streams
    instead of returning -38 (pSelectedUsecase is NULL) when stock TargetRange maxWidth is 5488/5312.
    """
    raw = open(stock_chi_path, "rb").read()
    assert raw[:4] == b"\x7fELF" and raw[4] == 2 and raw[5] == 1, "Expected 64-bit little-endian ELF"

    e_shoff = struct.unpack_from("<Q", raw, 40)[0]
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", raw, 58)
    shstr_off = struct.unpack_from("<Q", raw, e_shoff + e_shstrndx * e_shentsize + 24)[0]
    shstr_sz = struct.unpack_from("<Q", raw, e_shoff + e_shstrndx * e_shentsize + 32)[0]
    shstr = raw[shstr_off:shstr_off + shstr_sz]

    data_off = data_sz = 0
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        sh_name, _sh_type, _sh_flags, _sh_addr, sh_offset, sh_size = struct.unpack_from("<IIQQQQ", raw, off)
        name = shstr[sh_name:shstr.find(b"\x00", sh_name)].decode("ascii", "replace")
        if name == ".data":
            data_off, data_sz = sh_offset, sh_size
            break
    assert data_off > 0 and data_sz > 0, "Could not locate ELF .data section in com.qti.chiusecaseselector.so"

    patched = bytearray(raw)
    count = 0
    for a in range(data_off + 8, data_off + data_sz - 8, 4):
        minw, minh, maxw, maxh = struct.unpack_from("<IIII", raw, a - 8)
        if minw == 0 and minh == 0 and 4096 <= maxw <= 7999 and 2160 <= maxh <= 6500:
            struct.pack_into("<I", patched, a, new_max_width)
            count += 1

    assert count > 0, "Found 0 TargetRange maxWidth entries to patch (is input already patched?)"
    open(out_path, "wb").write(patched)
    return bytes(patched), count


def build_module(stock_fw_path, stock_sm_path, stock_chi_path, out_dir, preset, verify_stock_crc=True):
    os.makedirs(out_dir, exist_ok=True)
    preset = preset.upper()
    assert preset in ("A", "B"), "Preset must be A or B"

    # ==========================================================================
    # 1. Build Patched LT7911UXC Firmware (EDID @ 0x153E..0x163D ONLY!)
    # ==========================================================================
    stock_fw = open(stock_fw_path, "rb").read()
    assert len(stock_fw) == 34307, f"Expected stock 34,307B lt7911_fw.bin, got {len(stock_fw)}B"
    assert stock_fw[0x1000:0x1004] == b"\x04\x02\x01\x00", "Unexpected LT7911UXC FW version (expected 0x04020100)"
    if verify_stock_crc:
        assert crc8_lt7911(stock_fw) == STOCK_FW_CRC8, (
            "Input lt7911_fw.bin does not match stock CRC-8 (0x02) — refuse to double-patch!"
        )

    stock_edid = stock_fw[0x153E:0x163E]
    assert stock_edid[:8] == b"\x00\xff\xff\xff\xff\xff\xff\x00"
    assert sum(stock_edid[:128]) % 256 == 0 and sum(stock_edid[128:256]) % 256 == 0

    stock_1080p60 = stock_edid[54:72]
    stock_1080p72 = stock_edid[72:90]

    # Exact VESA CVT-RB v1 timings (all strictly < 360.0 MHz 2-lane HBR2 DP 24bpp limit)
    if preset == "B":
        # 3440x1440 @ 60.00Hz CVT-RB v1: 319.90 MHz (88.9% DP link), H=88.86kHz, MIPI=1359.6 Mbps/ln
        dtd_primary = make_dtd(
            pclk_10khz=31990,
            hact=3440, hblk=160, hfp=48, hsync=32,
            vact=1440, vblk=41,  vfp=3,  vsync=10,
            w_mm=797, h_mm=334, flags=0x1A,
        )
        m1_cfg = dict(
            label="3440x1440@60Hz", rdi_w=6880, rdi_h=1440,
            llpc=3600, fll=1481, hblk=160, vblk=41, opclk=680000000, settle=22,
            max_h=1440, cm_w=80, cm_h=33,
        )
    else:
        # 2560x1080 @ 60.00Hz CVT-RB v1: 181.27 MHz (50.4% DP link), H=66.64kHz, MIPI=805.1 Mbps/ln
        dtd_primary = make_dtd(
            pclk_10khz=18127,
            hact=2560, hblk=160, hfp=48, hsync=32,
            vact=1080, vblk=31,  vfp=3,  vsync=10,
            w_mm=673, h_mm=284, flags=0x1A,
        )
        m1_cfg = dict(
            label="2560x1080@60Hz", rdi_w=5120, rdi_h=1080,
            llpc=2720, fll=1111, hblk=160, vblk=31, opclk=410000000, settle=22,
            max_h=1080, cm_w=67, cm_h=28,
        )

    dtd_3840x1080_60 = make_dtd(
        pclk_10khz=26664,  # 266.64 MHz -> 60.00Hz exact, H=66.66kHz, MIPI=1146.6 Mbps/ln
        hact=3840, hblk=160, hfp=48, hsync=32,
        vact=1080, vblk=31,  vfp=3,  vsync=10,
        w_mm=1193, h_mm=336, flags=0x1A,
    )
    dtd_1920x1080_90 = make_dtd(
        pclk_10khz=21060,  # 210.60 MHz -> 90.00Hz exact, H=101.25kHz, MIPI=922.4 Mbps/ln
        hact=1920, hblk=160, hfp=48, hsync=32,
        vact=1080, vblk=45,  vfp=3,  vsync=5,
        w_mm=597, h_mm=336, flags=0x1A,
    )

    edid = bytearray(stock_edid)
    edid[21] = m1_cfg["cm_w"]
    edid[22] = m1_cfg["cm_h"]
    edid[54:72] = dtd_primary
    edid[72:90] = dtd_3840x1080_60
    edid[90:108] = make_range_limits(vmin=48, vmax=95, hmin_khz=30, hmax_khz=110, max_pclk_mhz=350)
    edid[108:126] = make_monitor_name("AXR Puck UW")
    edid[126] = 1
    edid[127] = (-sum(edid[:127])) & 0xFF

    # CEA-861 Extension Block 1: keep exact stock audio/speaker/HDMI VSDB blocks (bytes 128..147)
    dtd_start = edid[130]
    assert dtd_start == 20
    pos = 128 + dtd_start
    for d in [dtd_1920x1080_90, stock_1080p72, stock_1080p60]:
        edid[pos:pos + 18] = d
        pos += 18
    for z in range(pos, 255):
        edid[z] = 0
    edid[255] = (-sum(edid[128:255])) & 0xFF

    assert sum(edid[:128]) % 256 == 0 and sum(edid[128:256]) % 256 == 0

    patched_fw = bytearray(stock_fw)
    patched_fw[0x153E:0x163E] = edid
    assert len(patched_fw) == 34307
    assert patched_fw[:0x153E] == stock_fw[:0x153E] and patched_fw[0x163E:] == stock_fw[0x163E:]

    fw_out = os.path.join(out_dir, "lt7911_fw_ultrawide.bin")
    open(fw_out, "wb").write(patched_fw)

    print(f"=== [Preset {preset}] 1. PATCHED LT7911UXC FIRMWARE VERIFIED ===")
    print(f"File: {fw_out} ({len(patched_fw)} B, driver CRC-8=0x{crc8_lt7911(bytes(patched_fw)):02x})")
    for label, off in [
        ("Base DTD#1 (Preferred)", 54),
        ("Base DTD#2", 72),
        ("CEA  DTD#1", 148),
        ("CEA  DTD#2", 166),
        ("CEA  DTD#3", 184),
    ]:
        hact, vact, fps, pclk, htot, vtot, hfreq = decode_dtd(edid[off:off + 18])
        mipi = 4.0 * pclk + 80.0
        print(f"  {label:22s}: {hact}x{vact} @ {fps:6.2f}Hz | pclk={pclk:6.2f}MHz ({pclk/3.6:4.1f}% DP) | "
              f"{htot}x{vtot} H={hfreq:6.2f}kHz | MIPI={mipi:6.1f}Mbps/ln")

    # ==========================================================================
    # 2. Build Patched CamX SensorModule (Exact Offsets + ParserCRC64)
    # ==========================================================================
    stock_sm = open(stock_sm_path, "rb").read()
    assert len(stock_sm) == 7773, f"Expected stock 7,773B sensormodule, got {len(stock_sm)}B"
    stock_crc_stored = struct.unpack_from("<Q", stock_sm, 0x1E55)[0]
    stock_crc_calc = parser_crc64(stock_sm)
    assert stock_crc_stored == stock_crc_calc, "Input sensormodule CRC-64 self-check failed!"
    if verify_stock_crc:
        assert stock_crc_stored == STOCK_SM_CRC64, (
            f"Input sensormodule does not match stock CRC64 (0x{STOCK_SM_CRC64:016x}) — refuse to double-patch!"
        )

    assert struct.unpack_from("<II", stock_sm, 0x11B4) == (3840, 1080)
    assert struct.unpack_from("<II", stock_sm, 0x173A) == (3840, 1080)
    assert struct.unpack_from("<II", stock_sm, 0x17F2) == (2560, 720)
    assert struct.unpack_from("<II", stock_sm, 0x18A2) == (1440, 480)

    sm = bytearray(stock_sm)
    struct.pack_into("<II", sm, 0x11B4, 7680, m1_cfg["max_h"])

    # Mode 0: Keep 3840x1080 RDI (1920x1080 @ 60/72/90Hz!), raise opClk -> 470 MHz for 90Hz
    struct.pack_into("<I", sm, 0x1336, 470000000)

    # Mode 1: Primary 21:9 ultrawide (KEEP frameRate=30.0 for TEMPLATE_PREVIEW matching!)
    struct.pack_into("<IIII", sm, 0x1482, m1_cfg["llpc"], m1_cfg["fll"], m1_cfg["hblk"], m1_cfg["vblk"])
    struct.pack_into("<I", sm, 0x1492, m1_cfg["opclk"])
    struct.pack_into("<I", sm, 0x14C2, m1_cfg["settle"])
    struct.pack_into("<II", sm, 0x17F2, m1_cfg["rdi_w"], m1_cfg["rdi_h"])

    # Mode 2: 3840x1080 @ 60Hz CVT-RB -> 7680x1080 RDI, opClk=574 MHz, settle=22 (110ns), KEEP fps=30.0
    struct.pack_into("<IIII", sm, 0x15DE, 4000, 1111, 160, 31)
    struct.pack_into("<I", sm, 0x15EE, 574000000)
    struct.pack_into("<I", sm, 0x161E, 22)
    struct.pack_into("<II", sm, 0x18A2, 7680, 1080)

    new_crc = parser_crc64(bytes(sm))
    struct.pack_into("<Q", sm, 0x1E55, new_crc)
    assert parser_crc64(bytes(sm)) == struct.unpack_from("<Q", sm, 0x1E55)[0]

    sm_out = os.path.join(out_dir, "com.qti.sensormodule.longxunlt7911uxc_ultrawide.bin")
    open(sm_out, "wb").write(sm)

    print("\n=== 2. PATCHED CAMX SENSORMODULE VERIFIED ===")
    print(f"File: {sm_out} ({len(sm)} B) | pixelArraySize={struct.unpack_from('<II', sm, 0x11B4)}")
    print(f"  Mode 0 (1080p 60/72/90Hz): RDI=(3840, 1080) opClk=470.0MHz fps=30.0")
    print(f"  Mode 1 ({m1_cfg['label']:14s}): RDI=({m1_cfg['rdi_w']}, {m1_cfg['rdi_h']}) opClk={m1_cfg['opclk']/1e6:.1f}MHz settle={m1_cfg['settle']} ({m1_cfg['settle']*5}ns) fps=30.0")
    print(f"  Mode 2 (3840x1080@60Hz)  : RDI=(7680, 1080) opClk=574.0MHz settle=22 (110ns) fps=30.0")
    print(f"  ParserCRC64              : 0x{new_crc:016x}")

    # ==========================================================================
    # 3. Build Patched CHI UsecaseSelector (TargetRange maxWidth -> 8192)
    # ==========================================================================
    chi_out = os.path.join(out_dir, "com.qti.chiusecaseselector_uw.so")
    patched_chi, chi_patch_count = patch_chi_usecase_selector(stock_chi_path, chi_out, new_max_width=8192)
    print("\n=== 3. PATCHED CHI USECASE SELECTOR VERIFIED ===")
    print(f"File: {chi_out} ({len(patched_chi):,} B) | patched {chi_patch_count} TargetRange maxWidth entries -> 8192")

    # ==========================================================================
    # 4. Package KernelSU v3.3.1 Module (xreal_dpin_ultrawide.zip)
    # ==========================================================================
    module_prop = (
        "id=xreal_dpin_ultrawide\n"
        "name=XREAL Aura DP-In Ultrawide & 1080p90Hz\n"
        "version=v1.0.1\n"
        "versionCode=101\n"
        "author=AuraHacks\n"
        f"description=Adds {m1_cfg['label']} (21:9), 3840x1080@60Hz (32:9), and 1920x1080@90Hz "
        "native USB-C DP-In modes via LT7911UXC EDID + CamX sensormodule bind-mount, "
        "with 1-command stock recovery (dpin-edid).\n"
    )

    customize_sh = f"""#!/system/bin/sh
ui_print "**************************************************"
ui_print " XREAL Aura DP-In Ultrawide (Preset {preset}: {m1_cfg['label']} / 3840x1080)"
ui_print " + 1920x1080 @ 90Hz Unlock (Zero-Brick Edition)"
ui_print "**************************************************"

mkdir -p /data/adb/dpin_ultrawide_backup
if [ ! -f /data/adb/dpin_ultrawide_backup/stock_lt7911_fw.bin ]; then
  cp -f /vendor/firmware/lt7911_fw.bin /data/adb/dpin_ultrawide_backup/stock_lt7911_fw.bin
  ui_print "- Saved stock LT7911UXC firmware backup"
fi
if [ ! -f /data/adb/dpin_ultrawide_backup/stock_sensormodule.bin ]; then
  cp -f /vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin /data/adb/dpin_ultrawide_backup/stock_sensormodule.bin
  ui_print "- Saved stock CamX sensormodule backup"
fi
if [ ! -f /data/adb/dpin_ultrawide_backup/stock_chiusecaseselector.so ]; then
  cp -f /vendor/lib64/com.qti.chiusecaseselector.so /data/adb/dpin_ultrawide_backup/stock_chiusecaseselector.so
  ui_print "- Saved stock CHI UsecaseSelector backup"
fi

set_perm "$MODPATH/system/bin/dpin-edid" 0 0 0755
if [ -d /data/adb/ksu/bin ]; then
  ln -sf "/data/adb/modules/xreal_dpin_ultrawide/system/bin/dpin-edid" /data/adb/ksu/bin/dpin-edid
fi
ui_print "- Installed! Reboot to mount CamX modes, then run 'dpin-edid flash-uw' over Wi-Fi ADB with DP cable unplugged."
"""

    post_fs_data_sh = """#!/system/bin/sh
MODDIR="${0%/*}"
LOG="$MODDIR/mount.log"
STAGE="/dev/.xr_dpin_ultrawide"

[ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ] && exit 0

{
  echo "=== xreal_dpin_ultrawide post-fs-data ($(date)) ==="
  if [ -d /data/adb/ksu/bin ] && [ -x "$MODDIR/system/bin/dpin-edid" ]; then
    ln -sf "$MODDIR/system/bin/dpin-edid" /data/adb/ksu/bin/dpin-edid
  fi

  mkdir -p "$STAGE"
  umount "$STAGE" 2>/dev/null || true
  mount -t tmpfs -o size=4M,mode=0755 tmpfs "$STAGE"

  # 1. Bind-mount patched CamX sensormodule (matches SELinux u:object_r:vendor_file:s0)
  SM_SRC="$MODDIR/files/com.qti.sensormodule.longxunlt7911uxc.bin"
  SM_STG="$STAGE/com.qti.sensormodule.longxunlt7911uxc.bin"
  SM_DST="/vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin"
  if [ -f "$SM_SRC" ] && [ -f "$SM_DST" ]; then
    cp -f "$SM_SRC" "$SM_STG"
    chown 0:0 "$SM_STG"
    chmod 0644 "$SM_STG"
    chcon u:object_r:vendor_file:s0 "$SM_STG"
    mount --bind "$SM_STG" "$SM_DST"
    echo "Bind-mounted $SM_STG -> $SM_DST (rc=$?)"
  fi

  # 2. Bind-mount patched LT7911UXC firmware (matches SELinux u:object_r:vendor_firmware_file:s0)
  FW_SRC="$MODDIR/files/lt7911_fw.bin"
  FW_STG="$STAGE/lt7911_fw.bin"
  FW_DST="/vendor/firmware/lt7911_fw.bin"
  if [ -f "$FW_SRC" ] && [ -f "$FW_DST" ]; then
    cp -f "$FW_SRC" "$FW_STG"
    chown 0:0 "$FW_STG"
    chmod 0644 "$FW_STG"
    chcon u:object_r:vendor_firmware_file:s0 "$FW_STG"
    mount --bind "$FW_STG" "$FW_DST"
    echo "Bind-mounted $FW_STG -> $FW_DST (rc=$?)"
  fi

  # 3. Bind-mount patched CHI UsecaseSelector (raises TargetRange maxWidth 5488/5312 -> 8192 for 6880x1440 & 7680x1080)
  CHI_SRC="$MODDIR/files/com.qti.chiusecaseselector.so"
  CHI_STG="$STAGE/com.qti.chiusecaseselector.so"
  CHI_DST="/vendor/lib64/com.qti.chiusecaseselector.so"
  if [ -f "$CHI_SRC" ] && [ -f "$CHI_DST" ]; then
    cp -f "$CHI_SRC" "$CHI_STG"
    chown 0:0 "$CHI_STG"
    chmod 0644 "$CHI_STG"
    chcon u:object_r:vendor_file:s0 "$CHI_STG"
    mount --bind "$CHI_STG" "$CHI_DST"
    echo "Bind-mounted $CHI_STG -> $CHI_DST (rc=$?)"
  fi

  mount -o remount,ro "$STAGE" 2>/dev/null || true
} >"$LOG" 2>&1
"""

    uninstall_sh = """#!/system/bin/sh
rm -f /data/adb/ksu/bin/dpin-edid
"""

    dpin_edid_cli = f"""#!/system/bin/sh
set -eu
SYS_DIR="/sys/devices/platform/soc/soc:lt7911uxc"
MOD_DIR="/data/adb/modules/xreal_dpin_ultrawide"
BAK_DIR="/data/adb/dpin_ultrawide_backup"
FW_DST="/vendor/firmware/lt7911_fw.bin"
STAGE="/dev/.xr_dpin_ultrawide"

cmd="${{1:-status}}"

show_status() {{
  echo "=== LT7911UXC Hardware Status ==="
  cat "$SYS_DIR/firmware_upgrade" 2>/dev/null || echo "(unavailable)"
  echo "=== Active Mounted Firmware SHA-256 ==="
  sha256sum "$FW_DST" 2>/dev/null || true
  [ -f "$BAK_DIR/stock_lt7911_fw.bin" ] && echo "Stock backup: $(sha256sum "$BAK_DIR/stock_lt7911_fw.bin")"
  echo "=== Live Stream Info ==="
  cat "$SYS_DIR/lt7911_stream_info" 2>/dev/null || true
  echo "=== Camera 5 RAW Stream Sizes ==="
  # Dump to temp file first — never pipe dumpsys media.camera into head (SIGPIPE kills camera provider!)
  dumpsys media.camera >/data/local/tmp/_dpin_cam_dump.txt 2>/dev/null || true
  grep -E "opaqueRawSize|5120|6880|7680|3840" /data/local/tmp/_dpin_cam_dump.txt | head -n 12 || true
  rm -f /data/local/tmp/_dpin_cam_dump.txt
}}

do_flash() {{
  label="$1"
  echo "=== Flashing LT7911UXC SPI ($label) via hardware I2C-SPI bridge ==="
  echo "NOTE: USB-C host/DP cable MUST be unplugged (run over Wireless ADB)."
  dmesg -c >/dev/null 2>&1 || true
  if ! echo 2 > "$SYS_DIR/firmware_upgrade"; then
    echo "ERROR: Write rejected (make sure USB-C DP cable is unplugged!)"
    dmesg | grep -i lt7911 | tail -n 10 || true
    exit 1
  fi
  echo "Triggered forced upgrade (echo 2); waiting for erase + program + byte-exact readback verify (~8-12s)..."
  i=0
  while [ "$i" -lt 20 ]; do
    sleep 1
    i=$((i + 1))
    if dmesg | grep -q "LT7911 power down complete"; then
      break
    fi
  done
  sleep 1
  dmesg | grep -iE "lt7911|upgrade|crc|verify|flash|error|fail" | tail -n 20 || true
  echo "=== Post-Flash Hardware Readback (Version + Untouched HDCP Key) ==="
  cat "$SYS_DIR/firmware_upgrade" 2>/dev/null || true
}}

case "$cmd" in
  status)
    show_status
    ;;
  flash-uw)
    if ! grep -q "$FW_DST" /proc/mounts 2>/dev/null; then
      mkdir -p "$STAGE"
      cp -f "$MOD_DIR/files/lt7911_fw.bin" "$STAGE/lt7911_fw.bin"
      chmod 0644 "$STAGE/lt7911_fw.bin"
      chcon u:object_r:vendor_firmware_file:s0 "$STAGE/lt7911_fw.bin"
      mount --bind "$STAGE/lt7911_fw.bin" "$FW_DST"
    fi
    do_flash "Preset {preset}: {m1_cfg['label']} + 3840x1080 + 1080p90"
    ;;
  restore-stock)
    echo "=== Restoring 100% Stock LT7911UXC Firmware & CamX SensorModule ==="
    umount "$FW_DST" 2>/dev/null || true
    umount /vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin 2>/dev/null || true
    umount /vendor/lib64/com.qti.chiusecaseselector.so 2>/dev/null || true
    touch "$MOD_DIR/disable" 2>/dev/null || true
    do_flash "STOCK 1920x1080@60/72Hz"
    echo "Stock firmware restored! Reboot Puck to restore stock CamX sensormodule."
    ;;
  *)
    echo "Usage: dpin-edid <status | flash-uw | restore-stock>"
    exit 1
    ;;
esac
"""

    zip_path = os.path.join(out_dir, "xreal_dpin_ultrawide.zip")
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("module.prop", module_prop)
        zf.writestr("customize.sh", customize_sh)
        zf.writestr("post-fs-data.sh", post_fs_data_sh)
        zf.writestr("uninstall.sh", uninstall_sh)
        zf.writestr("system/bin/dpin-edid", dpin_edid_cli)
        zf.writestr("files/lt7911_fw.bin", bytes(patched_fw))
        zf.writestr("files/com.qti.sensormodule.longxunlt7911uxc.bin", bytes(sm))
        zf.writestr("files/com.qti.chiusecaseselector.so", patched_chi)

    print("\n=== 4. PACKAGED KERNELSU MODULE ===")
    print(f"Module ZIP : {zip_path} ({os.path.getsize(zip_path):,} B)")
    print(f"SHA-256 FW : {hashlib.sha256(patched_fw).hexdigest()}")
    print(f"SHA-256 SM : {hashlib.sha256(sm).hexdigest()}")
    print(f"SHA-256 CHI: {hashlib.sha256(patched_chi).hexdigest()}")
    print("ALL_BUILD_ASSERTIONS_PASSED")
    return zip_path


def main():
    ap = argparse.ArgumentParser(description="Build zero-brick XREAL Aura DP-In Ultrawide KernelSU module")
    ap.add_argument("--preset", choices=["A", "B", "a", "b"], default="B",
                    help="A = 2560x1080 + 3840x1080 + 1080p90; B = 3440x1440 + 3840x1080 + 1080p90 (default)")
    ap.add_argument("--pull", action="store_true",
                    help="Pull stock vendor firmware, sensormodule & CHI selector directly from connected rooted Puck")
    ap.add_argument("--stock-fw", default=os.path.join(REPO_ROOT, "research_dump/lt7911_fw.bin"),
                    help="Path to unmodified stock lt7911_fw.bin")
    ap.add_argument("--stock-sm", default=os.path.join(REPO_ROOT, "research_dump/com.qti.sensormodule.longxunlt7911uxc.bin"),
                    help="Path to unmodified stock com.qti.sensormodule.longxunlt7911uxc.bin")
    ap.add_argument("--stock-chi", default=os.path.join(REPO_ROOT, "research_dump/com.qti.chiusecaseselector.so"),
                    help="Path to unmodified stock com.qti.chiusecaseselector.so")
    ap.add_argument("--serial", default=None, help="Specific ADB device serial (optional)")
    ap.add_argument("--install", action="store_true", help="Push & install module via KernelSU ksud after building")
    args = ap.parse_args()

    stock_fw = args.stock_fw
    stock_sm = args.stock_sm
    stock_chi = args.stock_chi
    serial = None

    if args.pull or (not os.path.exists(stock_fw) or not os.path.exists(stock_sm) or not os.path.exists(stock_chi)):
        serial = detect_puck_serial(args.serial)
        print(f"=== Pulling stock vendor binaries from Puck ({serial}) ===")
        stock_fw, stock_sm, stock_chi = pull_stock_from_puck(serial, os.path.join(REPO_ROOT, "research_dump"))

    zip_path = build_module(stock_fw, stock_sm, stock_chi, SCRIPT_DIR, args.preset)

    if args.install:
        serial = serial or detect_puck_serial(args.serial)
        adb = ["adb", "-s", serial]
        print(f"\n=== Installing {os.path.basename(zip_path)} on Puck ({serial}) ===")
        subprocess.check_call(adb + ["push", zip_path, "/data/local/tmp/xreal_dpin_ultrawide.zip"])
        subprocess.check_call(adb + [
            "shell",
            'su -c "/data/adb/ksud module install /data/local/tmp/xreal_dpin_ultrawide.zip '
            '&& chmod 755 /data/adb/modules_update/xreal_dpin_ultrawide/system/bin/dpin-edid"'
        ])
        print("Installed! Reboot Puck, then run 'adb shell su -c \"dpin-edid flash-uw\"' over Wireless ADB with USB-C DP cable unplugged.")


if __name__ == "__main__":
    main()
