#!/usr/bin/env python3
"""
Zero-brick XREAL Aura DP-In Ultrawide + 4K60 + 16:10 + 90Hz KernelSU Module Builder.

No proprietary vendor binaries are stored in this repository. Run with `--pull`
to extract stock `lt7911_fw.bin`, `com.qti.sensormodule.longxunlt7911uxc.bin`,
`com.qti.chiusecaseselector.so`, and `camxoverridesettings.txt` directly from
your own rooted XREAL Aura Puck, or pass `--stock-fw` / `--stock-sm` /
`--stock-chi` / `--stock-ovr`.

Presets:
  --preset C (default): 4-lane HBR2 (720 MHz) + 6-mode CamX (maxRAWSizes=8):
      3440x1440@60/90Hz (21:9), 3840x2160@60/30Hz (4K 16:9 + macOS HiDPI),
      2560x1600@60Hz (16:10), 1920x1200@90/60Hz (16:10),
      3840x1080@60Hz (32:9), 1920x1080@90/60Hz (16:9).
  --preset B          : 2-lane HBR2 (EDID-only FW, 3-mode CamX):
      3440x1440@60Hz (21:9) + 3840x1080@60Hz (32:9) + 1080p@90/72/60Hz.
  --preset A          : 2-lane HBR2 (EDID-only FW, 3-mode CamX):
      2560x1080@60Hz (21:9) + 3840x1080@60Hz (32:9) + 1080p@90/72/60Hz.

Examples:
  python3 build_dpin_ultrawide.py --pull --preset C
  python3 build_dpin_ultrawide.py --pull --preset C --install
"""

import argparse
import hashlib
import os
import re
import struct
import subprocess
import sys
import zipfile

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(SCRIPT_DIR)

STOCK_FW_CRC8 = 0x02
STOCK_SM_CRC64 = 0xBCC288A9ED803687

# LT7911UXC 8051 firmware 0x37F5..0x3816 (34 bytes):
# Stock sets XDATA[0x03BC]=0x14 (HBR2), XDATA[0x03BD]=0x02 (2 lanes), then reuses
# DEC A (0x14) to write 0x01 to XDATA[0x03B6..0x03B8] (TPS3/EnhancedFraming/TPS4),
# then zeroes R6/R5/R3/R2, sets R7=0x45, R1=0x22, LJMP 0x0AEA (?C?MEMSET; overwrites A).
# Patched writes 0x01 to [0x03B6..0x03B8] explicitly, sets [0x03BC]=0x14, [0x03BD]=0x04
# (4-lane HBR2 = 17.28 Gbps = 720 MHz max @ 24bpp), zeroes R6/R5/R3/R2, LJMP 0x0AEA.
LT7911_LANE_PATCH_OFFSET = 0x37F5
STOCK_LT7911_2LANE_SEQ = bytes.fromhex(
    "9003bc7414f0a37402f09003b614f0a3f0a3f07e007f457d007b007a007922020aea"
)
PATCH_LT7911_4LANE_SEQ = bytes.fromhex(
    "9003b67401f0a3f0a3f09003bc7414f0a37404f0e4fefdfbfa7f457922020aea0000"
)
assert len(STOCK_LT7911_2LANE_SEQ) == 34 and len(PATCH_LT7911_4LANE_SEQ) == 34

# QTI Parameter Parser V6.1.2 embedded ID offset tables for stock 7,773B lt7911 sensormodule.
# Each resolution mode occupies 48 (0x30) Section 3 IDs (Mode k starts at 0x18 + 48*k).
# When expanding from 3 to N modes, all IDs >= 0xA8 shift by +(N - 3) * 48.
SM_ROOT_SHIFT_OFFS = (
    0x130, 0x13C, 0x148, 0x150, 0x158, 0x160, 0x168, 0x170, 0x178,
    0x188, 0x190, 0x19C, 0x1A4, 0x1AC, 0x1B4, 0x1C0, 0x1CC, 0x1D8,
    0x1E0, 0x1E8, 0x1F0, 0x1F8, 0x200, 0x208, 0x210, 0x21C, 0x240,
    0x26C, 0x274, 0x294, 0x29C, 0x2A4, 0x2AC, 0x2B4, 0x2BC, 0x2DC,
)
SM_SUBBLOCK_SHIFT_OFFS = {
    0x09BF: tuple(i * 44 + x for i in range(8) for x in (0x08, 0x14, 0x28)),
    0x0B27: tuple(i * 44 + x for i in range(6) for x in (0x08, 0x14, 0x28)),
    0x0C2F: (0x08, 0x14, 0x28),
    0x0C5F: (0x08, 0x14, 0x28),
    0x0C8B: (0x10,),
    0x0C9F: (0x08, 0x14, 0x28),
    0x0CCB: (0x10,),
    0x0CDF: (0x08, 0x14, 0x28),
    0x0D1F: (0x08, 0x10, 0x18, 0x20, 0x2C, 0x3C),
    0x0D83: (
        0x0A, 0x12, 0x1A, 0x22, 0x2A, 0x32, 0x3A, 0x42, 0x4A, 0x52,
        0x5A, 0x62, 0x6A, 0x7A, 0x82, 0x8A, 0x96, 0x9E, 0xA6, 0xE2,
        0xEA, 0xF2, 0xFA, 0x102,
    ),
    0x0E89: (0x04,),
    0x0EA3: (0x04,),
    0x0EAB: (0x04,),
    0x0EB3: (0x04,),
    0x0EBB: (0x04,),
    0x0EC3: (0x04,),
    0x0EE5: (0x04,),
}
SM_MODE_RES_ID_OFFS = (
    0x008, 0x010, 0x020, 0x028, 0x054, 0x060, 0x068, 0x078, 0x080, 0x088,
    0x090, 0x098, 0x0A0, 0x0A8, 0x0B4, 0x0D0, 0x0D8, 0x0E0, 0x0E8, 0x0F0,
    0x0F8, 0x100, 0x108, 0x110, 0x118, 0x120, 0x128, 0x130, 0x138, 0x140,
    0x148, 0x150, 0x158,
)
SM_MODE_SC_ID_OFFS = (0x08, 0x10, 0x1C, 0x38, 0x44, 0x50, 0x58, 0x60, 0x68, 0x70, 0x78, 0x80)
SM_MODE_REG_ID_OFFS = (0x08, 0x14, 0x28)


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


def patch_lt7911_4lane_hbr2(fw_buf):
    """Safely patch LT7911UXC 8051 init routine (0x37F5..0x3816) from 2-lane to 4-lane HBR2."""
    buf = bytearray(fw_buf)
    orig = bytes(buf[LT7911_LANE_PATCH_OFFSET : LT7911_LANE_PATCH_OFFSET + 34])
    assert orig == STOCK_LT7911_2LANE_SEQ, (
        f"Unexpected LT7911UXC bytes at 0x{LT7911_LANE_PATCH_OFFSET:04x}: {orig.hex()}"
    )
    buf[LT7911_LANE_PATCH_OFFSET : LT7911_LANE_PATCH_OFFSET + 34] = PATCH_LT7911_4LANE_SEQ
    return bytes(buf)


def expand_sensormodule(stock_sm, modes, max_w=7680, max_h=2160):
    """Expand stock 3-mode QTI Parameter Parser V6.1.2 lt7911 sensormodule.bin to N >= 3 modes.

    When len(modes) == 3 with stock parameters, round-trips 100% bit-for-bit identically to stock 7,773B.
    """
    assert len(stock_sm) == 7773, f"Expected stock 7,773B sensormodule, got {len(stock_sm)}B"
    assert len(modes) >= 3, "Must provide at least 3 modes"
    extra = len(modes) - 3
    id_delta = extra * 48

    hdr_and_s4 = bytearray(stock_sm[:0x138])
    s3_raw = stock_sm[0x138:0xF30]
    s2_raw = stock_sm[0xF30:0xF68]
    s1_raw = stock_sm[0xF68:0x1E55]

    tmpl_res = bytearray(s1_raw[0x0392 : 0x0392 + 348])
    tmpl_sc = bytearray(s1_raw[0x07A6 : 0x07A6 + 132])
    tmpl_reg = bytearray(s1_raw[0x082E : 0x082E + 44])

    # 1. Build Section 1
    s1_head = bytearray(s1_raw[:0x0392])
    struct.pack_into("<II", s1_head, 0x11B4 - 0x0F68, max_w, max_h)
    struct.pack_into("<I", s1_head, 0x12F2 - 0x0F68, len(modes))
    if id_delta:
        for o in SM_ROOT_SHIFT_OFFS:
            v = struct.unpack_from("<I", s1_head, o)[0]
            assert 0xA8 <= v < 298, f"Unexpected root ID 0x{v:x} @ S1+0x{o:x}"
            struct.pack_into("<I", s1_head, o, v + id_delta)

    res_blob = bytearray()
    for m_idx, cfg in enumerate(modes):
        rec = bytearray(tmpl_res)
        if m_idx > 0:
            for o in SM_MODE_RES_ID_OFFS:
                struct.pack_into("<I", rec, o, struct.unpack_from("<I", rec, o)[0] + m_idx * 48)
        struct.pack_into("<IIII", rec, 0x2C, cfg["llpc"], cfg["fll"], cfg["hblk"], cfg["vblk"])
        struct.pack_into("<I", rec, 0x3C, cfg["opclk"])
        struct.pack_into("<d", rec, 0x48, cfg.get("fps", 30.0))
        struct.pack_into("<I", rec, 0x6C, cfg["settle"])
        res_blob.extend(rec)

    mid_blob = bytearray(s1_raw[0x07A6:0x09BE])
    for m_idx, rel_sc in ((0, 0x00), (1, 0x085E - 0x07A6), (2, 0x090E - 0x07A6)):
        struct.pack_into("<II", mid_blob, rel_sc + 0x2C, modes[m_idx]["rdi_w"], modes[m_idx]["rdi_h"])

    extra_sc_blob = bytearray()
    extra_sc_offs = []
    cur_s1_off = 0x09BE + extra * 348
    for m_idx in range(3, len(modes)):
        cfg = modes[m_idx]
        sc = bytearray(tmpl_sc)
        for o in SM_MODE_SC_ID_OFFS:
            struct.pack_into("<I", sc, o, struct.unpack_from("<I", sc, o)[0] + m_idx * 48)
        struct.pack_into("<II", sc, 0x2C, cfg["rdi_w"], cfg["rdi_h"])

        reg = bytearray(tmpl_reg)
        for o in SM_MODE_REG_ID_OFFS:
            struct.pack_into("<I", reg, o, struct.unpack_from("<I", reg, o)[0] + m_idx * 48)

        extra_sc_offs.append((cur_s1_off, cur_s1_off + 132))
        extra_sc_blob.extend(sc)
        extra_sc_blob.extend(reg)
        cur_s1_off += 176

    tail_blob = bytearray(s1_raw[0x09BE:])
    if id_delta:
        for orig_s1_off, rel_offs in SM_SUBBLOCK_SHIFT_OFFS.items():
            base = orig_s1_off - 0x09BE
            for r in rel_offs:
                v = struct.unpack_from("<I", tail_blob, base + r)[0]
                assert 0xA8 <= v < 298, f"Unexpected subblock ID 0x{v:x} @ S1+0x{orig_s1_off:x}+0x{r:x}"
                struct.pack_into("<I", tail_blob, base + r, v + id_delta)

    new_s1 = bytes(s1_head + res_blob + mid_blob + extra_sc_blob + tail_blob)
    assert len(new_s1) == len(s1_raw) + extra * (348 + 176)

    # 2. Build Section 3 (298 + extra*48 entries, 12B each)
    old_entries = [struct.unpack_from("<III", s3_raw, i * 12) for i in range(len(s3_raw) // 12)]
    new_entries = []
    for i in range(0xA8):
        off, sz, ref = old_entries[i]
        if i == 0x18:
            sz = 348 * len(modes)
        elif off >= 0x07A6:
            off += extra * 348
        new_entries.append((off, sz, ref))

    for k in range(extra):
        m_idx = 3 + k
        base_id = 0x18 + m_idx * 48
        sc_off, reg_off = extra_sc_offs[k]
        for j in range(48):
            off, sz, ref = old_entries[0x78 + j]
            if j == 0x03:
                new_entries.append((sc_off, 132, base_id + 0x03))
            elif j == 0x1B:
                new_entries.append((reg_off, 44, base_id + 0x1B))
            else:
                if off >= 0x07A6:
                    off += extra * 348
                new_entries.append((off, sz, ref))

    for i in range(0xA8, len(old_entries)):
        off, sz, ref = old_entries[i]
        if off >= 0x09BE:
            off += extra * (348 + 176)
        elif off >= 0x07A6:
            off += extra * 348
        if ref >= 0xA8:
            ref += id_delta
        new_entries.append((off, sz, ref))

    new_s3 = b"".join(struct.pack("<III", o, s, r) for o, s, r in new_entries)

    # 3. Update header directory offsets & sizes
    s3_new_sz = len(new_s3)
    s2_new_off = 0x138 + s3_new_sz
    s1_new_off = s2_new_off + len(s2_raw)
    s1_new_sz = len(new_s1)
    payload_sz = s1_new_off + s1_new_sz
    struct.pack_into("<I", hdr_and_s4, 0x1C, payload_sz)
    struct.pack_into("<I", hdr_and_s4, 0xBC, s3_new_sz)
    struct.pack_into("<I", hdr_and_s4, 0xC4, s2_new_off)
    struct.pack_into("<I", hdr_and_s4, 0xD0, s1_new_off)
    struct.pack_into("<I", hdr_and_s4, 0xD4, s1_new_sz)

    out = bytearray(bytes(hdr_and_s4) + new_s3 + s2_raw + new_s1 + b"\x00" * 8)
    crc = parser_crc64(bytes(out))
    struct.pack_into("<Q", out, len(out) - 8, crc)
    return bytes(out)


def patch_camx_overrides(stock_ovr_path, out_path, max_raw_sizes=8):
    """Raise maxRAWSizes in /vendor/etc/camera/camxoverridesettings.txt (stock is 3)."""
    text = open(stock_ovr_path, "r", encoding="utf-8").read()
    if re.search(r"^\s*maxRAWSizes\s*=", text, flags=re.MULTILINE):
        patched = re.sub(
            r"^\s*maxRAWSizes\s*=\s*\d+",
            f"maxRAWSizes={max_raw_sizes}",
            text,
            count=1,
            flags=re.MULTILINE,
        )
    else:
        sep = "" if (not text or text.endswith("\n")) else "\n"
        patched = f"{text}{sep}maxRAWSizes={max_raw_sizes}\n"
    open(out_path, "w", encoding="utf-8", newline="\n").write(patched)
    return patched.encode("utf-8")


def detect_puck_serial(explicit_serial=None):
    if explicit_serial:
        return explicit_serial
    out = subprocess.check_output(["adb", "devices", "-l"], text=True)
    for line in out.splitlines():
        if "axrpuck" in line or "Android_XR_Puck" in line:
            return line.split()[0]
    raise RuntimeError("XREAL Aura Puck not found in 'adb devices -l'. Pass --serial <id>.")


def pull_stock_from_puck(serial, dest_dir):
    """Pull unmodified stock firmware, sensormodule, CHI selector & CamX overrides from rooted Puck."""
    os.makedirs(dest_dir, exist_ok=True)
    fw_local = os.path.join(dest_dir, "lt7911_fw.bin")
    sm_local = os.path.join(dest_dir, "com.qti.sensormodule.longxunlt7911uxc.bin")
    chi_local = os.path.join(dest_dir, "com.qti.chiusecaseselector.so")
    ovr_local = os.path.join(dest_dir, "camxoverridesettings.txt")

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
        'if [ -f /data/adb/dpin_ultrawide_backup/stock_camxoverridesettings.txt ]; then '
        '  cp -f /data/adb/dpin_ultrawide_backup/stock_camxoverridesettings.txt /data/local/tmp/_stock_ovr.txt; '
        'else '
        '  cp -f /vendor/etc/camera/camxoverridesettings.txt /data/local/tmp/_stock_ovr.txt; '
        'fi; '
        'chmod 644 /data/local/tmp/_stock_lt7911_fw.bin /data/local/tmp/_stock_sm.bin /data/local/tmp/_stock_chi.so /data/local/tmp/_stock_ovr.txt"'
    )
    subprocess.check_call(adb + ["shell", pull_cmd])
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_lt7911_fw.bin", fw_local])
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_sm.bin", sm_local])
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_chi.so", chi_local])
    subprocess.check_call(adb + ["pull", "/data/local/tmp/_stock_ovr.txt", ovr_local])
    subprocess.call(
        adb
        + [
            "shell",
            "rm -f /data/local/tmp/_stock_lt7911_fw.bin /data/local/tmp/_stock_sm.bin "
            "/data/local/tmp/_stock_chi.so /data/local/tmp/_stock_ovr.txt",
        ]
    )
    return fw_local, sm_local, chi_local, ovr_local


def patch_chi_usecase_selector(stock_chi_path, out_path, new_max_width=8192):
    """Patch ELF64 .data TargetRange maxWidth caps (4096..7999 -> 8192) in com.qti.chiusecaseselector.so.

    Required so UsecaseXR accepts 6880x1440 (3440x1440 RDI), 7680x1080 (3840x1080 RDI),
    and 7680x2160 (4K RDI) streams instead of returning -38 (pSelectedUsecase is NULL).
    """
    raw = open(stock_chi_path, "rb").read()
    assert raw[:4] == b"\x7fELF" and raw[4] == 2 and raw[5] == 1, "Expected 64-bit little-endian ELF"

    e_shoff = struct.unpack_from("<Q", raw, 40)[0]
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", raw, 58)
    shstr_off = struct.unpack_from("<Q", raw, e_shoff + e_shstrndx * e_shentsize + 24)[0]
    shstr_sz = struct.unpack_from("<Q", raw, e_shoff + e_shstrndx * e_shentsize + 32)[0]
    shstr = raw[shstr_off : shstr_off + shstr_sz]

    data_off = data_sz = 0
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        sh_name, _sh_type, _sh_flags, _sh_addr, sh_offset, sh_size = struct.unpack_from("<IIQQQQ", raw, off)
        name = shstr[sh_name : shstr.find(b"\x00", sh_name)].decode("ascii", "replace")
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


def build_module(
    stock_fw_path,
    stock_sm_path,
    stock_chi_path,
    out_dir,
    preset,
    verify_stock_crc=True,
    stock_ovr_path=None,
):
    os.makedirs(out_dir, exist_ok=True)
    preset = preset.upper()
    assert preset in ("A", "B", "C"), "Preset must be A, B, or C"

    # ==========================================================================
    # 1. Build Patched LT7911UXC Firmware (EDID @ 0x153E..0x163D + 4-lane on C)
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

    dtd_3440x1440_60 = make_dtd(
        pclk_10khz=31990,  # 319.90 MHz -> 60.00Hz, H=88.86kHz, MIPI=1359.6 Mbps/ln
        hact=3440, hblk=160, hfp=48, hsync=32,
        vact=1440, vblk=41,  vfp=3,  vsync=10,
        w_mm=797, h_mm=334, flags=0x1A,
    )
    dtd_2560x1080_60 = make_dtd(
        pclk_10khz=18127,  # 181.27 MHz -> 60.00Hz, H=66.64kHz, MIPI=805.1 Mbps/ln
        hact=2560, hblk=160, hfp=48, hsync=32,
        vact=1080, vblk=31,  vfp=3,  vsync=10,
        w_mm=673, h_mm=284, flags=0x1A,
    )
    dtd_3840x1080_60 = make_dtd(
        pclk_10khz=26664,  # 266.64 MHz -> 60.00Hz, H=66.66kHz, MIPI=1146.6 Mbps/ln
        hact=3840, hblk=160, hfp=48, hsync=32,
        vact=1080, vblk=31,  vfp=3,  vsync=10,
        w_mm=1193, h_mm=336, flags=0x1A,
    )
    dtd_1920x1080_90 = make_dtd(
        pclk_10khz=21060,  # 210.60 MHz -> 90.00Hz, H=101.25kHz, MIPI=922.4 Mbps/ln
        hact=1920, hblk=160, hfp=48, hsync=32,
        vact=1080, vblk=45,  vfp=3,  vsync=5,
        w_mm=597, h_mm=336, flags=0x1A,
    )
    # Preset C additional modes (4-lane HBR2 = 720 MHz link budget, all < 600 MHz single-port MIPI):
    dtd_3840x2160_60 = make_dtd(
        pclk_10khz=53325,  # 533.25 MHz -> 60.00Hz CVT-RB v1, H=133.31kHz, MIPI=2213.0 Mbps/ln
        hact=3840, hblk=160, hfp=48, hsync=32,
        vact=2160, vblk=62,  vfp=3,  vsync=5,
        w_mm=597, h_mm=336, flags=0x1A,
    )
    dtd_2560x1600_60 = make_dtd(
        pclk_10khz=26863,  # 268.63 MHz -> 60.00Hz CVT-RB v1 (16:10), H=98.76kHz, MIPI=1154.5 Mbps/ln
        hact=2560, hblk=160, hfp=48, hsync=32,
        vact=1600, vblk=46,  vfp=3,  vsync=6,
        w_mm=640, h_mm=400, flags=0x1A,
    )
    dtd_1920x1200_90 = make_dtd(
        pclk_10khz=23438,  # 234.38 MHz -> 90.00Hz CVT-RB v1 (16:10), H=112.68kHz, MIPI=1017.5 Mbps/ln
        hact=1920, hblk=160, hfp=48, hsync=32,
        vact=1200, vblk=52,  vfp=3,  vsync=6,
        w_mm=640, h_mm=400, flags=0x1A,
    )
    dtd_3440x1440_90 = make_dtd(
        pclk_10khz=48700,  # 487.00 MHz -> 90.01Hz CVT-RB v1 (21:9), H=135.28kHz, MIPI=2028.0 Mbps/ln
        hact=3440, hblk=160, hfp=48, hsync=32,
        vact=1440, vblk=63,  vfp=3,  vsync=10,
        w_mm=797, h_mm=334, flags=0x1A,
    )

    edid = bytearray(stock_edid)
    if preset == "C":
        # 30" 16:10 physical size (64x40 cm = exact 1.600:1, ~102 PPI) matching both the XREAL Aura
        # 1920x1200 (16:10) optical panel and MacBook Pro (16:10) for zero-letterbox mirroring,
        # while keeping Base DTD#1 (2560x1600@60) as sole nativeMode so macOS DisplaysExt takes
        # resolutionsOfType(5) and lists ALL 6 aspect ratios directly in System Settings.
        edid[21] = 64
        edid[22] = 40
        # Base Standard Timings: 1920x1200@60 (16:10 = 0xD1 0x00) + 1920x1080@60 (16:9 = 0xD1 0xC0)
        edid[38:54] = bytes([0xD1, 0x00, 0xD1, 0xC0]) + bytes([0x01, 0x01]) * 6
        edid[54:72] = dtd_2560x1600_60
        edid[72:90] = dtd_3440x1440_60
        edid[90:108] = make_range_limits(vmin=48, vmax=95, hmin_khz=30, hmax_khz=145, max_pclk_mhz=550)
        edid[108:126] = make_monitor_name("AXR Puck UW")
        edid[126] = 1
        edid[127] = (-sum(edid[:127])) & 0xFF

        # CEA-861 Extension Block 1:
        # Stock bytes 128..147: 02 03 14 f1 | 41 00 (empty VDB) | 23 09 04 01 (Audio) | 83 01 00 00 (Spk) | 65 03 0c 00 10 00 (HDMI)
        assert stock_edid[130] == 20, f"Expected stock CEA dtd_start=20, got {stock_edid[130]}"
        cea_tail_blocks = stock_edid[134:148]  # Audio + Speaker + HDMI VSDB (14 bytes verbatim)
        vdb = bytes([0x42, 0x10, 0x5F])  # VIC 16 (1920x1080@60) + VIC 95 (3840x2160@30 fallback)
        dtd_start = 4 + len(vdb) + len(cea_tail_blocks)  # 21
        assert dtd_start == 21
        # Clear low nibble (native CEA DTD count = 0) so Base DTD#1 (2560x1600@60) is the sole native timing.
        edid[128:132] = bytes([0x02, 0x03, dtd_start, stock_edid[131] & 0xF0])
        edid[132 : 132 + len(vdb)] = vdb
        edid[132 + len(vdb) : 128 + dtd_start] = cea_tail_blocks
        pos = 128 + dtd_start  # 149
        cea_dtds = [
            dtd_3840x2160_60,
            dtd_3840x1080_60,
            dtd_1920x1200_90,
            dtd_1920x1080_90,
            dtd_3440x1440_90,
        ]
        for d in cea_dtds:
            edid[pos : pos + 18] = d
            pos += 18
        for z in range(pos, 255):
            edid[z] = 0
        edid[255] = (-sum(edid[128:255])) & 0xFF

        patched_fw = bytearray(patch_lt7911_4lane_hbr2(stock_fw))
        patched_fw[0x153E:0x163E] = edid
        assert len(patched_fw) == 34307
        dp_budget_mhz = 720.0
        dtd_report = [
            ("Base DTD#1 (Preferred)", 54),
            ("Base DTD#2", 72),
            ("CEA  DTD#1", 149),
            ("CEA  DTD#2", 167),
            ("CEA  DTD#3", 185),
            ("CEA  DTD#4", 203),
            ("CEA  DTD#5", 221),
        ]
        preset_summary = "3440x1440@60/90 + 4K@60/30 + 2560x1600@60 + 1920x1200@90/60 + 3840x1080@60 + 1080p@90/60 (4-lane HBR2)"
    else:
        if preset == "B":
            dtd_primary = dtd_3440x1440_60
            m1_cfg = dict(
                label="3440x1440@60Hz", rdi_w=6880, rdi_h=1440,
                llpc=3600, fll=1481, hblk=160, vblk=41, opclk=680000000, settle=22,
                max_h=1440, cm_w=80, cm_h=33,
            )
        else:
            dtd_primary = dtd_2560x1080_60
            m1_cfg = dict(
                label="2560x1080@60Hz", rdi_w=5120, rdi_h=1080,
                llpc=2720, fll=1111, hblk=160, vblk=31, opclk=410000000, settle=22,
                max_h=1080, cm_w=67, cm_h=28,
            )

        edid[21] = m1_cfg["cm_w"]
        edid[22] = m1_cfg["cm_h"]
        edid[54:72] = dtd_primary
        edid[72:90] = dtd_3840x1080_60
        edid[90:108] = make_range_limits(vmin=48, vmax=95, hmin_khz=30, hmax_khz=110, max_pclk_mhz=350)
        edid[108:126] = make_monitor_name("AXR Puck UW")
        edid[126] = 1
        edid[127] = (-sum(edid[:127])) & 0xFF

        dtd_start = edid[130]
        assert dtd_start == 20
        pos = 128 + dtd_start
        for d in [dtd_1920x1080_90, stock_1080p72, stock_1080p60]:
            edid[pos : pos + 18] = d
            pos += 18
        for z in range(pos, 255):
            edid[z] = 0
        edid[255] = (-sum(edid[128:255])) & 0xFF

        patched_fw = bytearray(stock_fw)
        patched_fw[0x153E:0x163E] = edid
        assert len(patched_fw) == 34307
        assert patched_fw[:0x153E] == stock_fw[:0x153E] and patched_fw[0x163E:] == stock_fw[0x163E:]
        dp_budget_mhz = 360.0
        dtd_report = [
            ("Base DTD#1 (Preferred)", 54),
            ("Base DTD#2", 72),
            ("CEA  DTD#1", 148),
            ("CEA  DTD#2", 166),
            ("CEA  DTD#3", 184),
        ]
        preset_summary = f"{m1_cfg['label']} + 3840x1080@60 + 1080p@90/72/60"

    assert sum(edid[:128]) % 256 == 0 and sum(edid[128:256]) % 256 == 0

    fw_out = os.path.join(out_dir, "lt7911_fw_ultrawide.bin")
    open(fw_out, "wb").write(patched_fw)

    print(f"=== [Preset {preset}] 1. PATCHED LT7911UXC FIRMWARE VERIFIED ===")
    print(f"File: {fw_out} ({len(patched_fw)} B, driver CRC-8=0x{crc8_lt7911(bytes(patched_fw)):02x})")
    if preset == "C":
        print("  4-lane HBR2 patch @ 0x37F5..0x3816: [0x03BC]=0x14 (HBR2), [0x03BD]=0x04 (4 lanes), [0x03B6..0x03B8]=0x01")
        print("  Std Timings: 1920x1200@60 (16:10), 1920x1080@60 (16:9) | CEA VICs: 16 (1080p60), 95 (4K30)")
    for label, off in dtd_report:
        hact, vact, fps, pclk, htot, vtot, hfreq = decode_dtd(edid[off : off + 18])
        mipi = 4.0 * pclk + 80.0
        print(
            f"  {label:22s}: {hact}x{vact} @ {fps:6.2f}Hz | pclk={pclk:6.2f}MHz ({100.0*pclk/dp_budget_mhz:4.1f}% DP) | "
            f"{htot}x{vtot} H={hfreq:6.2f}kHz | MIPI={mipi:6.1f}Mbps/ln"
        )

    # ==========================================================================
    # 2. Build Patched CamX SensorModule (3-mode on A/B, 6-mode on C + CRC64)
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

    if preset == "C":
        sm_modes = [
            dict(label="1080p 60/90Hz",    llpc=2200, fll=1125, hblk=220, vblk=45, opclk=470000000,  settle=22, rdi_w=3840, rdi_h=1080),
            dict(label="3440x1440 60/90",  llpc=3600, fll=1481, hblk=160, vblk=41, opclk=1050000000, settle=22, rdi_w=6880, rdi_h=1440),
            dict(label="3840x1080 60Hz",   llpc=4000, fll=1111, hblk=160, vblk=31, opclk=580000000,  settle=22, rdi_w=7680, rdi_h=1080),
            dict(label="1920x1200 60/90",  llpc=2080, fll=1252, hblk=160, vblk=52, opclk=540000000,  settle=22, rdi_w=3840, rdi_h=1200),
            dict(label="2560x1600 60Hz",   llpc=2720, fll=1646, hblk=160, vblk=46, opclk=580000000,  settle=22, rdi_w=5120, rdi_h=1600),
            dict(label="3840x2160 60/30",  llpc=4000, fll=2222, hblk=160, vblk=62, opclk=1150000000, settle=22, rdi_w=7680, rdi_h=2160),
        ]
        sm = expand_sensormodule(stock_sm, sm_modes, max_w=7680, max_h=2160)
        new_crc = struct.unpack_from("<Q", sm, len(sm) - 8)[0]
        assert parser_crc64(sm) == new_crc
    else:
        sm_modes = [
            dict(label="1080p 60/72/90Hz", llpc=2200, fll=1125, hblk=220, vblk=45, opclk=470000000, settle=18, rdi_w=3840, rdi_h=1080),
            dict(
                label=m1_cfg["label"], llpc=m1_cfg["llpc"], fll=m1_cfg["fll"],
                hblk=m1_cfg["hblk"], vblk=m1_cfg["vblk"], opclk=m1_cfg["opclk"],
                settle=m1_cfg["settle"], rdi_w=m1_cfg["rdi_w"], rdi_h=m1_cfg["rdi_h"],
            ),
            dict(label="3840x1080@60Hz", llpc=4000, fll=1111, hblk=160, vblk=31, opclk=574000000, settle=22, rdi_w=7680, rdi_h=1080),
        ]
        sm_buf = bytearray(stock_sm)
        struct.pack_into("<II", sm_buf, 0x11B4, 7680, m1_cfg["max_h"])
        struct.pack_into("<I", sm_buf, 0x1336, 470000000)
        struct.pack_into("<IIII", sm_buf, 0x1482, m1_cfg["llpc"], m1_cfg["fll"], m1_cfg["hblk"], m1_cfg["vblk"])
        struct.pack_into("<I", sm_buf, 0x1492, m1_cfg["opclk"])
        struct.pack_into("<I", sm_buf, 0x14C2, m1_cfg["settle"])
        struct.pack_into("<II", sm_buf, 0x17F2, m1_cfg["rdi_w"], m1_cfg["rdi_h"])
        struct.pack_into("<IIII", sm_buf, 0x15DE, 4000, 1111, 160, 31)
        struct.pack_into("<I", sm_buf, 0x15EE, 574000000)
        struct.pack_into("<I", sm_buf, 0x161E, 22)
        struct.pack_into("<II", sm_buf, 0x18A2, 7680, 1080)
        new_crc = parser_crc64(bytes(sm_buf))
        struct.pack_into("<Q", sm_buf, 0x1E55, new_crc)
        sm = bytes(sm_buf)
        assert parser_crc64(sm) == struct.unpack_from("<Q", sm, 0x1E55)[0]

    sm_out = os.path.join(out_dir, "com.qti.sensormodule.longxunlt7911uxc_ultrawide.bin")
    open(sm_out, "wb").write(sm)

    print("\n=== 2. PATCHED CAMX SENSORMODULE VERIFIED ===")
    print(f"File: {sm_out} ({len(sm)} B, {len(sm_modes)} modes)")
    for idx, m in enumerate(sm_modes):
        print(
            f"  Mode {idx} ({m['label']:16s}): RDI=({m['rdi_w']}, {m['rdi_h']}) "
            f"opClk={m['opclk']/1e6:6.1f}MHz settle={m['settle']} ({m['settle']*5}ns) fps=30.0"
        )
    print(f"  ParserCRC64              : 0x{new_crc:016x}")

    # ==========================================================================
    # 3. Build Patched CHI UsecaseSelector (TargetRange maxWidth -> 8192)
    # ==========================================================================
    chi_out = os.path.join(out_dir, "com.qti.chiusecaseselector_uw.so")
    patched_chi, chi_patch_count = patch_chi_usecase_selector(stock_chi_path, chi_out, new_max_width=8192)
    print("\n=== 3. PATCHED CHI USECASE SELECTOR VERIFIED ===")
    print(f"File: {chi_out} ({len(patched_chi):,} B) | patched {chi_patch_count} TargetRange maxWidth entries -> 8192")

    # ==========================================================================
    # 3b. Patch CamX Overrides (maxRAWSizes=8) for 6-mode Preset C
    # ==========================================================================
    patched_ovr = None
    if preset == "C":
        assert stock_ovr_path and os.path.exists(stock_ovr_path), (
            "Preset C requires stock camxoverridesettings.txt (pass --pull or --stock-ovr)"
        )
        ovr_out = os.path.join(out_dir, "camxoverridesettings_uw.txt")
        patched_ovr = patch_camx_overrides(stock_ovr_path, ovr_out, max_raw_sizes=8)
        print("\n=== 3b. PATCHED CAMX OVERRIDES VERIFIED ===")
        print(f"File: {ovr_out} ({len(patched_ovr)} B) | maxRAWSizes=8")

    # ==========================================================================
    # 4. Package KernelSU v3.3.1 Module (xreal_dpin_ultrawide.zip)
    # ==========================================================================
    module_prop = (
        "id=xreal_dpin_ultrawide\n"
        "name=XREAL Aura DP-In Ultrawide, 4K60, 16:10 & 90Hz\n"
        "version=v2.0.1\n"
        "versionCode=201\n"
        "author=AuraHacks\n"
        f"description=Preset {preset}: {preset_summary}. Zero-brick KernelSU bind-mount + "
        "1-command stock recovery (dpin-edid).\n"
    )

    customize_sh = f"""#!/system/bin/sh
ui_print "**************************************************"
ui_print " XREAL Aura DP-In Suite v2.0 (Preset {preset})"
ui_print " {preset_summary}"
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
if [ ! -f /data/adb/dpin_ultrawide_backup/stock_camxoverridesettings.txt ] && [ -f /vendor/etc/camera/camxoverridesettings.txt ]; then
  cp -f /vendor/etc/camera/camxoverridesettings.txt /data/adb/dpin_ultrawide_backup/stock_camxoverridesettings.txt
  ui_print "- Saved stock CamX override settings backup"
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

  # 3. Bind-mount patched CHI UsecaseSelector (raises TargetRange maxWidth -> 8192 for UW/4K RDI)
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

  # 4. Bind-mount patched CamX overrides (maxRAWSizes=8 for 6-mode Preset C)
  OVR_SRC="$MODDIR/files/camxoverridesettings.txt"
  OVR_STG="$STAGE/camxoverridesettings.txt"
  OVR_DST="/vendor/etc/camera/camxoverridesettings.txt"
  if [ -f "$OVR_SRC" ] && [ -f "$OVR_DST" ]; then
    cp -f "$OVR_SRC" "$OVR_STG"
    chown 0:0 "$OVR_STG"
    chmod 0644 "$OVR_STG"
    chcon u:object_r:vendor_configs_file:s0 "$OVR_STG"
    mount --bind "$OVR_STG" "$OVR_DST"
    echo "Bind-mounted $OVR_STG -> $OVR_DST (rc=$?)"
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
  echo "=== Live Stream & DP Link Info ==="
  cat "$SYS_DIR/lt7911_stream_info" 2>/dev/null || true
  cat "$SYS_DIR/lt7911_dp_traning" 2>/dev/null | head -n 6 || true
  echo "=== Camera 5 RAW Stream Sizes ==="
  # Dump to temp file first — never pipe dumpsys media.camera into head (SIGPIPE kills camera provider!)
  dumpsys media.camera >/data/local/tmp/_dpin_cam_dump.txt 2>/dev/null || true
  grep -E "opaqueRawSize|availableRawSizes|\\[36 (3840|5120|6880|7680)" /data/local/tmp/_dpin_cam_dump.txt | head -n 20 || true
  rm -f /data/local/tmp/_dpin_cam_dump.txt
}}

do_sharpen() {{
  # Resize WiredMirrorGen3 Home Space task bounds to match native DP-In resolution (up to 3408x2396)
  # so SpaceFlinger PrecompositedPanelController renders at ~1:1 native pixels instead of blurry 0.55x.
  W=0
  H=0
  if [ -r "$SYS_DIR/lt7911_stream_info" ]; then
    W=$(awk -F= '/^WIDTH=/{{print $2}}' "$SYS_DIR/lt7911_stream_info" 2>/dev/null || echo 0)
    H=$(awk -F= '/^HEIGHT=/{{print $2}}' "$SYS_DIR/lt7911_stream_info" 2>/dev/null || echo 0)
  fi
  [ "$W" -le 0 ] 2>/dev/null && W=3440
  [ "$H" -le 0 ] 2>/dev/null && H=1440

  TASK_ID=$(am stack list 2>/dev/null | grep -E "com\\.google\\.android\\.apps\\.vr\\.wiredmirror" | sed -n 's/.*taskId=\\([0-9][0-9]*\\).*/\\1/p' | head -n 1 || true)
  if [ -z "$TASK_ID" ]; then
    echo "WiredMirrorGen3 task not running."
    exit 1
  fi

  MAX_W=3408
  MAX_H=2364
  TW="$W"
  TH="$H"
  if [ "$TW" -gt "$MAX_W" ]; then
    TH=$(( (TH * MAX_W + TW / 2) / TW ))
    TW="$MAX_W"
  fi
  if [ "$TH" -gt "$MAX_H" ]; then
    TW=$(( (TW * MAX_H + TH / 2) / TH ))
    TH="$MAX_H"
  fi
  TOP=32
  BOTTOM=$(( TOP + TH ))
  echo "Resizing WiredMirrorGen3 task #$TASK_ID for ${{W}}x${{H}} -> 0 $TOP $TW $BOTTOM (${{TW}}x${{TH}} active)"
  am task resize "$TASK_ID" 0 "$TOP" "$TW" "$BOTTOM"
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
  sharpen)
    do_sharpen
    ;;
  flash-uw)
    if ! cmp -s "$MOD_DIR/files/lt7911_fw.bin" "$FW_DST" 2>/dev/null; then
      umount "$FW_DST" 2>/dev/null || true
      mkdir -p "$STAGE"
      mount -o remount,rw "$STAGE" 2>/dev/null || true
      cp -f "$MOD_DIR/files/lt7911_fw.bin" "$STAGE/lt7911_fw.bin"
      chown 0:0 "$STAGE/lt7911_fw.bin"
      chmod 0644 "$STAGE/lt7911_fw.bin"
      chcon u:object_r:vendor_firmware_file:s0 "$STAGE/lt7911_fw.bin"
      mount --bind "$STAGE/lt7911_fw.bin" "$FW_DST"
      mount -o remount,ro "$STAGE" 2>/dev/null || true
    fi
    do_flash "Preset {preset}: {preset_summary}"
    ;;
  restore-stock)
    echo "=== Restoring 100% Stock LT7911UXC Firmware & CamX SensorModule ==="
    umount "$FW_DST" 2>/dev/null || true
    umount /vendor/lib64/camera/com.qti.sensormodule.longxunlt7911uxc.bin 2>/dev/null || true
    umount /vendor/lib64/com.qti.chiusecaseselector.so 2>/dev/null || true
    umount /vendor/etc/camera/camxoverridesettings.txt 2>/dev/null || true
    touch "$MOD_DIR/disable" 2>/dev/null || true
    do_flash "STOCK 1920x1080@60/72Hz"
    echo "Stock firmware restored! Reboot Puck to restore stock CamX sensormodule."
    ;;
  *)
    echo "Usage: dpin-edid <status | sharpen | flash-uw | restore-stock>"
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
        if patched_ovr is not None:
            zf.writestr("files/camxoverridesettings.txt", patched_ovr)

    print("\n=== 4. PACKAGED KERNELSU MODULE ===")
    print(f"Module ZIP : {zip_path} ({os.path.getsize(zip_path):,} B)")
    print(f"SHA-256 FW : {hashlib.sha256(patched_fw).hexdigest()}")
    print(f"SHA-256 SM : {hashlib.sha256(sm).hexdigest()}")
    print(f"SHA-256 CHI: {hashlib.sha256(patched_chi).hexdigest()}")
    if patched_ovr is not None:
        print(f"SHA-256 OVR: {hashlib.sha256(patched_ovr).hexdigest()}")
    print("ALL_BUILD_ASSERTIONS_PASSED")
    return zip_path


def main():
    ap = argparse.ArgumentParser(description="Build zero-brick XREAL Aura DP-In Ultrawide/4K/16:10 KernelSU module")
    ap.add_argument(
        "--preset",
        choices=["A", "B", "C", "a", "b", "c"],
        default="C",
        help=(
            "C (default) = 4-lane HBR2 + 6-mode CamX (3440x1440@60/90, 4K@60/30, 2560x1600@60, 1920x1200@90/60, 3840x1080@60, 1080p@90/60); "
            "B = 2-lane HBR2 (3440x1440 + 3840x1080 + 1080p90); "
            "A = 2-lane HBR2 (2560x1080 + 3840x1080 + 1080p90)"
        ),
    )
    ap.add_argument(
        "--pull",
        action="store_true",
        help="Pull stock vendor firmware, sensormodule, CHI selector & CamX overrides from connected rooted Puck",
    )
    ap.add_argument(
        "--stock-fw",
        default=os.path.join(REPO_ROOT, "research_dump/lt7911_fw.bin"),
        help="Path to unmodified stock lt7911_fw.bin",
    )
    ap.add_argument(
        "--stock-sm",
        default=os.path.join(REPO_ROOT, "research_dump/com.qti.sensormodule.longxunlt7911uxc.bin"),
        help="Path to unmodified stock com.qti.sensormodule.longxunlt7911uxc.bin",
    )
    ap.add_argument(
        "--stock-chi",
        default=os.path.join(REPO_ROOT, "research_dump/com.qti.chiusecaseselector.so"),
        help="Path to unmodified stock com.qti.chiusecaseselector.so",
    )
    ap.add_argument(
        "--stock-ovr",
        default=os.path.join(REPO_ROOT, "research_dump/camxoverridesettings.txt"),
        help="Path to unmodified stock camxoverridesettings.txt (required for Preset C)",
    )
    ap.add_argument("--serial", default=None, help="Specific ADB device serial (optional)")
    ap.add_argument("--install", action="store_true", help="Push & install module via KernelSU ksud after building")
    args = ap.parse_args()

    stock_fw = args.stock_fw
    stock_sm = args.stock_sm
    stock_chi = args.stock_chi
    stock_ovr = args.stock_ovr
    serial = None

    need_ovr = args.preset.upper() == "C" and not os.path.exists(stock_ovr)
    if args.pull or not os.path.exists(stock_fw) or not os.path.exists(stock_sm) or not os.path.exists(stock_chi) or need_ovr:
        serial = detect_puck_serial(args.serial)
        print(f"=== Pulling stock vendor binaries from Puck ({serial}) ===")
        stock_fw, stock_sm, stock_chi, stock_ovr = pull_stock_from_puck(serial, os.path.join(REPO_ROOT, "research_dump"))

    zip_path = build_module(
        stock_fw,
        stock_sm,
        stock_chi,
        SCRIPT_DIR,
        args.preset,
        stock_ovr_path=stock_ovr if args.preset.upper() == "C" else None,
    )

    if args.install:
        serial = serial or detect_puck_serial(args.serial)
        adb = ["adb", "-s", serial]
        print(f"\n=== Installing {os.path.basename(zip_path)} on Puck ({serial}) ===")
        subprocess.check_call(adb + ["push", zip_path, "/data/local/tmp/xreal_dpin_ultrawide.zip"])
        subprocess.check_call(
            adb
            + [
                "shell",
                'su -c "/data/adb/ksud module install /data/local/tmp/xreal_dpin_ultrawide.zip '
                '&& chmod 755 /data/adb/modules_update/xreal_dpin_ultrawide/system/bin/dpin-edid"',
            ]
        )
        print(
            "Installed! Reboot Puck, then run 'adb shell su -c \"dpin-edid flash-uw\"' over Wireless ADB with USB-C DP cable unplugged."
        )


if __name__ == "__main__":
    main()
