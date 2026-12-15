#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
OUT_DIR="${OUT_DIR:-/tmp/v4_build}"
PATCHER="$OUT_DIR/aurahacks-patcher-host"
HOOKS_BIN="${HOOKS_BIN:-$OUT_DIR/sf_hooks_pic.bin}"

O5_SO="${O5_SO:-/tmp/wm_re/libspaceflinger_jni_vulkan.so}"
DEC_DIR="${DEC_DIR:-/tmp/ota_dec_inspect/extracted}"
if [ -z "${DEC_SO:-}" ]; then
  if [ -f "$DEC_DIR/system_ext__lib64__libspaceflinger_jni_vulkan.so" ]; then
    DEC_SO="$DEC_DIR/system_ext__lib64__libspaceflinger_jni_vulkan.so"
  elif [ -f "$HOME/.cache/aurahacks-ci-train/stock_libspaceflinger_jni_vulkan.so" ]; then
    DEC_SO="$HOME/.cache/aurahacks-ci-train/stock_libspaceflinger_jni_vulkan.so"
  else
    DEC_SO="$DEC_DIR/system_ext__lib64__libspaceflinger_jni_vulkan.so"
  fi
fi

# Locate llvm-readelf for independent ELF PHDR verification
LLVM_READELF=""
for base in \
  "${ANDROID_NDK_HOME:-}" \
  "${ANDROID_NDK_ROOT:-}" \
  "${ANDROID_HOME:-}/ndk/"* \
  "${ANDROID_SDK_ROOT:-}/ndk/"* \
  /opt/homebrew/share/android-commandlinetools/ndk/* \
  "$HOME/Library/Android/sdk/ndk/"* \
  "$HOME/Android/Sdk/ndk/"*; do
  for tool in "$base"/toolchains/llvm/prebuilt/*/bin/llvm-readelf; do
    if [ -x "$tool" ]; then
      LLVM_READELF="$tool"
      break 2
    fi
  done
done

echo "=== [1/7] Building unified aurahacks-patcher (host + ARM64) ==="
make -C "$SCRIPT_DIR" OUT_DIR="$OUT_DIR" all

TMP_WORK="$(mktemp -d "${TMPDIR:-/tmp}/sf_patcher_test.XXXXXX")"
trap 'rm -rf "$TMP_WORK"' EXIT

if [ -z "${HOOKS_BIN_EXPLICIT:-}" ] && [ "${HOOKS_BIN}" = "$OUT_DIR/sf_hooks_pic.bin" ]; then
  HOOKS_BIN="$TMP_WORK/sf_hooks_pic.bin"
  echo "=== Building fresh PIC hooks blob from current tree: $HOOKS_BIN ==="
  python3 "$REPO_ROOT/spaceflinger_mods/build_spaceflinger_mods.py" --build-pic "$HOOKS_BIN"
elif [ ! -f "$HOOKS_BIN" ]; then
  echo "=== Building PIC hooks blob: $HOOKS_BIN ==="
  python3 "$REPO_ROOT/spaceflinger_mods/build_spaceflinger_mods.py" --build-pic "$HOOKS_BIN"
fi

echo "=== [2/7] Verifying CLI version & help ==="
"$PATCHER" --version | grep -q "aurahacks-patcher 4.0.0"
"$PATCHER" --help >/dev/null 2>&1

if [ ! -f "$O5_SO" ] || [ ! -f "$DEC_SO" ]; then
  echo "SKIP: Stock SpaceFlinger binaries not present at $O5_SO / $DEC_SO (host binary compiled OK)."
  exit 0
fi

echo "=== [3/7] Patching Old O5 and Dec 14 OTA across ALL 3 modes (curved, input, curved,input) ==="
for mode in curved input "curved,input"; do
  tag="${mode//,/_}"
  "$PATCHER" sf --in "$O5_SO" --hooks "$HOOKS_BIN" --enable "$mode" \
    --out "$TMP_WORK/o5_${tag}.so" --json-out "$TMP_WORK/o5_${tag}.json" >/dev/null
  "$PATCHER" sf --in-so "$DEC_SO" --pic "$HOOKS_BIN" --enable "$mode" \
    --out-so "$TMP_WORK/dec_${tag}.so" --json-out "$TMP_WORK/dec_${tag}.json" >/dev/null
  if [ -n "$LLVM_READELF" ]; then
    "$LLVM_READELF" -l "$TMP_WORK/o5_${tag}.so" >/dev/null
    "$LLVM_READELF" -l "$TMP_WORK/dec_${tag}.so" >/dev/null
  fi
done

echo "=== [4/7] Deep independent ELF + ARM64 verification (all 3 modes x O5 & Dec OTA) ==="
python3 - "$REPO_ROOT" "$HOOKS_BIN" "$O5_SO" "$DEC_SO" "$TMP_WORK" << 'PY'
import hashlib, json, os, re, struct, sys

repo_root, hooks_path, o5_in, dec_in, work = sys.argv[1:6]

with open(hooks_path, "rb") as f:
    hooks_raw = f.read()

with open(os.path.join(repo_root, "spaceflinger_mods/sf_pic_manifest.h"), "r", encoding="utf-8") as f:
    mh = f.read()

MASK_VAL = {"SF_PLUGIN_CURVED": 1, "SF_PLUGIN_INPUT": 2, "SF_PLUGIN_ALL": 3}
tramp_defs = re.findall(r'X\((SF_TRAMP_\w+),\s*(\w+),\s*"([^"]+)",\s*([01]),\s*(SF_PLUGIN_\w+)\)', mh)
hook_defs  = re.findall(r'X\((SF_HOOK_\w+),\s*"([^"]+)",\s*(\w+),\s*(SF_PLUGIN_\w+)\)', mh)
exp_total_tramps = len(tramp_defs)
exp_total_hooks  = len(hook_defs)
assert exp_total_tramps == 57, f"Expected 57 tramp defs, got {exp_total_tramps}"
assert exp_total_hooks == 20, f"Expected 20 hook defs, got {exp_total_hooks}"

hdr_vals = struct.unpack_from(f"<8I{exp_total_hooks}I", hooks_raw, 0)
magic, ver, bss_delta, cave_alloc, tramp_off, num_tramps, num_entries, blob_sz = hdr_vals[:8]
entry_offs = hdr_vals[8:8 + exp_total_hooks]
assert magic == 0x34504653 and ver == 4
assert cave_alloc == 0x8000, f"Expected 32KB cave_alloc_size (0x8000), got {cave_alloc:#x}"
assert num_tramps == exp_total_tramps and num_entries == exp_total_hooks and blob_sz == len(hooks_raw)

O5_EXPECTED_HOOK_VAS = [
    0x486DD10, 0x495CC20, 0x48EEFE8, 0x495B6D4, 0x48AF638,
    0x48DE6B8, 0x4AA91F0, 0x4900928, 0x48C13A8, 0x48C1930,
    0x48AF644, 0x49CE358, 0x4A306C8, 0x4A36BD4, 0x480FBD0,
    0x4A36708, 0x4A35CAC, 0x4A48038, 0x48127D0, 0x4A2DF48,
]

def decode_b26(pc, insn, expected_op):
    assert (insn & 0xFC000000) == expected_op, f"pc={pc:#x}: expected op {expected_op:#x}, got {insn:#010x}"
    imm26 = insn & 0x03FFFFFF
    if imm26 & (1 << 25):
        imm26 -= (1 << 26)
    return pc + (imm26 << 2)

def parse_phdrs(buf):
    e_phoff = struct.unpack_from("<Q", buf, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", buf, 54)
    return [struct.unpack_from("<IIQQQQQQ", buf, e_phoff + i * e_phentsize) for i in range(e_phnum)]

def resolve_symbols_independently(buf):
    e_shoff = struct.unpack_from("<Q", buf, 40)[0]
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", buf, 58)
    shstr_off = struct.unpack_from("<Q", buf, e_shoff + e_shstrndx * e_shentsize + 24)[0]
    secs = {}
    for i in range(e_shnum):
        so = e_shoff + i * e_shentsize
        sh_name, sh_type, sh_flags, sh_addr, sh_offset, sh_size, sh_link, sh_info, sh_align, sh_ent = struct.unpack_from("<IIQQQQIIQQ", buf, so)
        name = buf[shstr_off + sh_name:buf.index(b"\x00", shstr_off + sh_name)].decode()
        secs[name] = (sh_addr, sh_offset, sh_size, sh_ent)
    _, ds_off, ds_sz, ds_ent = secs[".dynsym"]
    _, st_off, _, _ = secs[".dynstr"]
    syms, dynsym = [], {}
    for i in range(ds_sz // ds_ent):
        sn, si, so, ssh, sv, ssz = struct.unpack_from("<IBBHQQ", buf, ds_off + i * ds_ent)
        nm = buf[st_off + sn:buf.index(b"\x00", st_off + sn)].decode()
        syms.append(nm)
        if sv != 0 and nm not in dynsym:
            dynsym[nm] = (sv, ssz)
    _, rp_off, rp_sz, rp_ent = secs[".rela.plt"]
    got2sym = {}
    for i in range(rp_sz // rp_ent):
        ro, ri, _ = struct.unpack_from("<QQq", buf, rp_off + i * rp_ent)
        got2sym[ro] = syms[ri >> 32]
    plt_va, plt_off, plt_sz, _ = secs[".plt"]
    plt_map = {}
    for pos in range(32, plt_sz - 12, 4):
        i0, i1, i2, i3 = struct.unpack_from("<4I", buf, plt_off + pos)
        if (i0 & 0x9F00001F) == 0x90000010 and (i1 & 0xFFC003FF) == 0xF9400211 and (i2 & 0xFFC003FF) == 0x91000210 and i3 == 0xD61F0220:
            pc = plt_va + pos
            imm = (((i0 >> 5) & 0x7FFFF) << 2) | ((i0 >> 29) & 3)
            if imm & (1 << 20): imm -= (1 << 21)
            got = (pc & ~0xFFF) + (imm << 12) + (((i1 >> 10) & 0xFFF) * 8)
            if got in got2sym:
                va = pc - 4 if (pos >= 4 and struct.unpack_from("<I", buf, plt_off + pos - 4)[0] in (0xD503245F, 0xD50324DF)) else pc
                plt_map[got2sym[got]] = va
    return dynsym, plt_map

stocks = {}
for key, path in [("o5", o5_in), ("dec", dec_in)]:
    with open(path, "rb") as f:
        raw = f.read()
    stocks[key] = (raw, hashlib.sha256(raw).hexdigest(), *resolve_symbols_independently(raw))

MODE_EXPECT = {
    "curved":       (1, 40, 11, 11, 16, "ok",       "disabled"),
    "input":        (2, 29,  9,  5,  9, "disabled", "ok"),
    "curved,input": (3, 57, 20, 16, 25, "ok",       "ok"),
}

for bkey, blabel in [("o5", "Old O5"), ("dec", "Dec 14 OTA")]:
    stock, stock_sha, dynsym, plt_map = stocks[bkey]
    for mode, (mask, exp_tramps, exp_hooks, exp_abi, exp_words, exp_c_st, exp_i_st) in MODE_EXPECT.items():
        tag = mode.replace(",", "_")
        out_path = f"{work}/{bkey}_{tag}.so"
        json_path = f"{work}/{bkey}_{tag}.json"
        with open(json_path) as f:
            st = json.load(f)
        assert st["status"] == "ok", f"{blabel} [{mode}]: {st}"
        assert st["enabled"] == mode and st["active"] == mode
        assert st["callees_resolved"] == exp_tramps, f"{blabel} [{mode}]: callees={st['callees_resolved']} != {exp_tramps}"
        assert st["hooks_patched"] == exp_hooks, f"{blabel} [{mode}]: hooks={st['hooks_patched']} != {exp_hooks}"
        assert st["abi_checks"] == exp_abi and st["abi_checks_passed"] is True
        assert st["curved"]["status"] == exp_c_st
        assert st["input"]["status"] == exp_i_st
        assert st["elapsed_ms"] < 500.0, f"{blabel} [{mode}]: slow ({st['elapsed_ms']}ms)"
        assert st["stock_sha"] == stock_sha

        with open(out_path, "rb") as f:
            patched = f.read()
        assert hashlib.sha256(patched).hexdigest() == st["patched_sha"]

        phdrs = parse_phdrs(patched)
        loads = [p for p in phdrs if p[0] == 1]
        assert len(loads) == 5
        for a, b in zip(loads, loads[1:]):
            assert a[3] < b[3] and a[3] + a[6] <= b[3]
        rw_seg, rx_cave = loads[3], loads[4]
        bss_va = int(st["bss_va"], 16)
        cave_va = int(st["cave_va"], 16)
        assert rx_cave[1] == 5 and rx_cave[2] % 0x1000 == 0 and rx_cave[3] == cave_va and cave_va % 0x1000 == 0
        assert rx_cave[5] == cave_alloc and rx_cave[6] == cave_alloc
        assert cave_va - bss_va == bss_delta and rw_seg[3] + rw_seg[6] == cave_va
        cave_off = rx_cave[2]

        # Verify ONLY active trampolines are patched (`b <target>`) and unused stay `udf #0` (0x0)
        for idx, (enum_id, cname, elf_sym, is_local, pmask_s) in enumerate(tramp_defs):
            slot_va = cave_va + tramp_off + idx * 4
            insn = struct.unpack_from("<I", patched, cave_off + tramp_off + idx * 4)[0]
            if MASK_VAL[pmask_s] & mask:
                actual = decode_b26(slot_va, insn, 0x14000000)
                expect = dynsym[elf_sym][0] if is_local == "1" else plt_map[elf_sym]
                assert actual == expect, f"{blabel} [{mode}] tramp[{idx}] {cname}: {actual:#x} != {expect:#x}"
            else:
                assert insn == 0x00000000, f"{blabel} [{mode}] unused tramp[{idx}] {cname} modified: {insn:#010x}"

        # Verify all 17 entries start with BTI c and BSS ADRPs land in [bss_va, cave_va)
        for idx, eoff in enumerate(entry_offs):
            assert struct.unpack_from("<I", patched, cave_off + eoff)[0] == 0xD503245F
        bss_adrp = 0
        for off in range(tramp_off + num_tramps * 4, blob_sz, 4):
            insn = struct.unpack_from("<I", patched, cave_off + off)[0]
            if (insn & 0x9F000000) == 0x90000000:
                pc = cave_va + off
                imm = (((insn >> 5) & 0x7FFFF) << 2) | ((insn >> 29) & 3)
                if imm & (1 << 20): imm -= (1 << 21)
                page = (pc & ~0xFFF) + (imm << 12)
                if page < cave_va:
                    assert bss_va <= page < cave_va
                    bss_adrp += 1
        assert bss_adrp >= 50

        # Diff .text words -> verify exact word count & exact BL hook set for this plugin mask
        rx_orig = loads[1]
        changed = []
        for off in range(rx_orig[2], rx_orig[2] + rx_orig[5], 4):
            w0 = struct.unpack_from("<I", stock, off)[0]
            w1 = struct.unpack_from("<I", patched, off)[0]
            if w0 != w1:
                changed.append((rx_orig[3] + (off - rx_orig[2]), w0, w1))
        assert len(changed) == exp_words, f"{blabel} [{mode}]: expected {exp_words} changed .text words, got {len(changed)}"

        bl_sites = [(va, decode_b26(va, w1, 0x94000000)) for va, _, w1 in changed if (w1 & 0xFC000000) == 0x94000000]
        assert len(bl_sites) == exp_hooks
        exp_targets = sorted(cave_va + entry_offs[i] for i, hd in enumerate(hook_defs) if MASK_VAL[hd[3]] & mask)
        assert sorted(t for _, t in bl_sites) == exp_targets

        if bkey == "o5":
            exp_vas = sorted(
                (O5_EXPECTED_HOOK_VAS[i] + (8 if i == 0 else 0))
                for i, hd in enumerate(hook_defs) if MASK_VAL[hd[3]] & mask
            )
            assert sorted(v for v, _ in bl_sites) == exp_vas

        print(f"  [PASS] {blabel:10s} [{mode:12s}]: {exp_tramps:2d} tramps, {exp_hooks:2d} hooks, {exp_abi:2d} ABI, {st['elapsed_ms']:5.1f}ms, cave={cave_va:#x}")
PY

echo "=== [5/7] Single-plugin ABI-drift automatic fallback (O5 & Dec OTA) + fail-closed ==="
python3 - "$O5_SO" "$DEC_SO" "$TMP_WORK" << 'PY'
import struct, sys

o5_so, dec_so, work = sys.argv[1:4]
for key, path, hl_range, ms_range in [
    ("o5",  o5_so,  (0x4a30f00, 0x4a31100), (0x48b03b0, 0x48b0650)),
    ("dec", dec_so, (0x4a36700, 0x4a36900), (0x48b50a0, 0x48b5350)),
]:
    with open(path, "rb") as f:
        raw = f.read()
    # 1. Corrupt curved-only ABI: HighlightVisual::SetCurvatureRadiusMeters str s0,[x0,#0x4ec] -> #0x4f0
    b_hl = bytearray(raw)
    i_hl = b_hl.index(struct.pack("<I", 0xBD04EC00), hl_range[0], hl_range[1])
    b_hl[i_hl:i_hl+4] = struct.pack("<I", 0xBD04F000)
    with open(f"{work}/{key}_bad_curved.so", "wb") as f:
        f.write(b_hl)

    # 2. Corrupt input-only ABI: populateMouseSourceState strb w8,[x19,#0x2c] -> #0x30
    b_ms = bytearray(raw)
    i_ms = b_ms.index(struct.pack("<I", 0x3900B268), ms_range[0], ms_range[1])
    b_ms[i_ms:i_ms+4] = struct.pack("<I", 0x3900C268)
    with open(f"{work}/{key}_bad_input.so", "wb") as f:
        f.write(b_ms)

    # 3. Corrupt BOTH curved and input
    b_both = bytearray(b_hl)
    b_both[i_ms:i_ms+4] = struct.pack("<I", 0x3900C268)
    with open(f"{work}/{key}_bad_both.so", "wb") as f:
        f.write(b_both)

# 4. Section-header-stripped Dec OTA & future Abseil version drift
with open(dec_so, "rb") as f:
    dec_raw = f.read()
b_strip = bytearray(dec_raw)
struct.pack_into("<Q", b_strip, 40, 0)
struct.pack_into("<HH", b_strip, 60, 0, 0)
with open(f"{work}/dec_stripped.so", "wb") as f:
    f.write(b_strip)
with open(f"{work}/dec_absl_future.so", "wb") as f:
    f.write(dec_raw.replace(b"absl12lts_20250814", b"absl12lts_20260601"))
PY

for key in o5 dec; do
  # 5a. Curved drifted -> curved,input MUST automatically fall back to input (exit 0, partial, 8 hooks, 27 tramps)
  "$PATCHER" sf --in "$TMP_WORK/${key}_bad_curved.so" --hooks "$HOOKS_BIN" --enable curved,input \
    --out "$TMP_WORK/${key}_fb_input.so" --json-out "$TMP_WORK/${key}_fb_input.json" >/dev/null
  # 5b. Input drifted -> curved,input MUST automatically fall back to curved (exit 0, partial, 9 hooks, 26 tramps)
  "$PATCHER" sf --in "$TMP_WORK/${key}_bad_input.so" --hooks "$HOOKS_BIN" --enable curved,input \
    --out "$TMP_WORK/${key}_fb_curved.so" --json-out "$TMP_WORK/${key}_fb_curved.json" >/dev/null
  # 5c. Both drifted -> MUST fail closed (exit 1, no output)
  if "$PATCHER" sf --in "$TMP_WORK/${key}_bad_both.so" --hooks "$HOOKS_BIN" --enable curved,input \
    --out "$TMP_WORK/${key}_fb_none.so" --json-out "$TMP_WORK/${key}_fb_none.json" >/dev/null 2>&1; then
    echo "FAIL: ${key} both-drifted should have failed closed!" >&2; exit 1
  fi
  [ ! -f "$TMP_WORK/${key}_fb_none.so" ]
  # 5d. Single-plugin explicit mode on drifted plugin -> MUST fail closed (exit 1, no output)
  if "$PATCHER" sf --in "$TMP_WORK/${key}_bad_curved.so" --hooks "$HOOKS_BIN" --enable curved \
    --out "$TMP_WORK/${key}_only_c_fail.so" --json-out "$TMP_WORK/${key}_only_c_fail.json" >/dev/null 2>&1; then
    echo "FAIL: ${key} --enable curved on curved drift should fail!" >&2; exit 1
  fi
  [ ! -f "$TMP_WORK/${key}_only_c_fail.so" ]
  if "$PATCHER" sf --in "$TMP_WORK/${key}_bad_input.so" --hooks "$HOOKS_BIN" --enable input \
    --out "$TMP_WORK/${key}_only_i_fail.so" --json-out "$TMP_WORK/${key}_only_i_fail.json" >/dev/null 2>&1; then
    echo "FAIL: ${key} --enable input on input drift should fail!" >&2; exit 1
  fi
  [ ! -f "$TMP_WORK/${key}_only_i_fail.so" ]
done

python3 - "$TMP_WORK" << 'PY'
import json, os, sys
w = sys.argv[1]
for key in ("o5", "dec"):
    with open(f"{w}/{key}_fb_input.json") as f:
        d = json.load(f)
    assert d["status"] == "partial" and d["active"] == "input"
    assert d["callees_resolved"] == 29 and d["hooks_patched"] == 9 and d["abi_checks"] == 5
    assert d["curved"]["status"] == "failed" and "HighlightVisual+0x4ec" in d["curved"]["reason"]
    assert d["input"]["status"] == "ok" and d["input"]["hooks_patched"] == 9 and d["input"]["abi_checks_passed"] is True
    assert os.path.exists(f"{w}/{key}_fb_input.so")

    with open(f"{w}/{key}_fb_curved.json") as f:
        d = json.load(f)
    assert d["status"] == "partial" and d["active"] == "curved"
    assert d["callees_resolved"] == 40 and d["hooks_patched"] == 11 and d["abi_checks"] == 11
    assert d["curved"]["status"] == "ok" and d["curved"]["hooks_patched"] == 11 and d["curved"]["abi_checks_passed"] is True
    assert d["input"]["status"] == "failed" and "AxrifMouseSourceState" in d["input"]["reason"]
    assert os.path.exists(f"{w}/{key}_fb_curved.so")

    with open(f"{w}/{key}_fb_none.json") as f:
        d = json.load(f)
    assert d["status"] == "failed" and d["curved"]["status"] == "failed" and d["input"]["status"] == "failed"

    print(f"  [PASS] {key.upper():3s} single-plugin fallback: curved-drift->input (9 hooks/29 tramps), input-drift->curved (11 hooks/40 tramps), both->fail-closed")
PY

# Verify suite/post-fs-data.sh's exact sed JSON parsers work on our JSON output
_json_top() {
  sed 's/,"curved":{.*//; s/,"input":{.*//; s/,"files":{.*//' "$1" \
    | sed -n "s/.*\"$2\":\"\([^\"]*\)\".*/\1/p" | head -n 1
}
_json_nested() {
  sed -n "s/.*\"$2\":{\([^}]*\)}.*/\1/p" "$1" | head -n 1 \
    | sed -n "s/.*\"$3\":\"\([^\"]*\)\".*/\1/p" | head -n 1
}
[ "$(_json_top "$TMP_WORK/dec_fb_input.json" status)" = "partial" ]
[ "$(_json_nested "$TMP_WORK/dec_fb_input.json" curved status)" = "failed" ]
[ "$(_json_nested "$TMP_WORK/dec_fb_input.json" input status)" = "ok" ]
echo "  [PASS] post-fs-data.sh sed JSON parser compatibility verified"

echo "=== [6/7] Double-patch refusal (v4 & v3.4), stripped-ELF PT_DYNAMIC, & Abseil drift ==="
if "$PATCHER" sf --in "$TMP_WORK/dec_curved_input.so" --hooks "$HOOKS_BIN" --out "$TMP_WORK/dbl.so" --json-out "$TMP_WORK/dbl.json" >/dev/null 2>&1; then
  echo "FAIL: double-patch v4 should have failed!" >&2; exit 1
fi
[ ! -f "$TMP_WORK/dbl.so" ]
grep -q '"already_patched:' "$TMP_WORK/dbl.json"
echo "  [PASS] Double-patch refusal (v4)"

python3 - "$REPO_ROOT" "$O5_SO" "$TMP_WORK/o5_v34.so" << 'PY'
import sys
sys.path.insert(0, f"{sys.argv[1]}/spaceflinger_mods")
import build_spaceflinger_mods as bsm
bsm.patch_spaceflinger_so(sys.argv[2], sys.argv[3])
PY
if "$PATCHER" sf --in "$TMP_WORK/o5_v34.so" --hooks "$HOOKS_BIN" --out "$TMP_WORK/dbl34.so" --json-out "$TMP_WORK/dbl34.json" >/dev/null 2>&1; then
  echo "FAIL: double-patch v3.4 should have failed!" >&2; exit 1
fi
[ ! -f "$TMP_WORK/dbl34.so" ]
grep -q '"already_patched:' "$TMP_WORK/dbl34.json"
echo "  [PASS] Double-patch refusal (v3.4)"

"$PATCHER" sf --in "$TMP_WORK/dec_stripped.so" --hooks "$HOOKS_BIN" --out "$TMP_WORK/dec_stripped_out.so" --json-out "$TMP_WORK/dec_stripped.json" >/dev/null
grep -q '"callees_resolved":57,"hooks_patched":20,"abi_checks":16,"abi_checks_passed":true' "$TMP_WORK/dec_stripped.json"
echo "  [PASS] Section-stripped ELF PT_DYNAMIC fallback (57/57 callees, 20/20 hooks, 16/16 ABI)"

"$PATCHER" sf --in "$TMP_WORK/dec_absl_future.so" --hooks "$HOOKS_BIN" --out "$TMP_WORK/dec_absl_future_out.so" --json-out "$TMP_WORK/dec_absl_future.json" >/dev/null
grep -q '"callees_resolved":57,"hooks_patched":20,"abi_checks":16,"abi_checks_passed":true' "$TMP_WORK/dec_absl_future.json"
echo "  [PASS] Future Abseil lts_20260601 wildcard resolution"

echo "=== [7/7] Unified 'aurahacks-patcher all --modules ...' + Fail-Closed Isolation ==="
# 7a. Full 4-module run
"$PATCHER" all \
  --out-dir "$TMP_WORK/all_ok" \
  --modules hz,dpin,curved,input \
  --hooks "$HOOKS_BIN" \
  --preset C \
  --build-fp "XREAL/axrpuck/axrpuck:14/UXP4.261122.001.O5:user/release-keys" \
  --status-out "$TMP_WORK/all_ok_status.json" \
  --in-sf-so "$DEC_SO" \
  --in-fw "$DEC_DIR/vendor__firmware__lt7911_fw.bin" \
  --in-sm "$DEC_DIR/vendor__lib64__camera__com.qti.sensormodule.longxunlt7911uxc.bin" \
  --in-chi "$DEC_DIR/vendor__lib64__com.qti.chiusecaseselector.so" \
  --in-ovr "$DEC_DIR/vendor__etc__camera__camxoverridesettings.txt" \
  --in-sf-bin "$DEC_DIR/system__system__bin__surfaceflinger" \
  --in-libsf "$DEC_DIR/system__system__lib64__libsurfaceflinger.so" \
  --in-policy "$DEC_DIR/product__etc__xr__runtime_policy_config.json" >/dev/null

# 7b. Subset run (--modules hz,curved)
"$PATCHER" all \
  --out-dir "$TMP_WORK/all_sub" \
  --modules hz,curved \
  --hooks "$HOOKS_BIN" \
  --status-out "$TMP_WORK/all_sub_status.json" \
  --in-sf-so "$DEC_SO" \
  --in-sf-bin "$DEC_DIR/system__system__bin__surfaceflinger" \
  --in-libsf "$DEC_DIR/system__system__lib64__libsurfaceflinger.so" \
  --in-policy "$DEC_DIR/product__etc__xr__runtime_policy_config.json" >/dev/null

# 7c. Single-plugin fallback inside 'all' (curved drifted -> input stays active, hz+dpin ok, exit 0)
"$PATCHER" all \
  --out-dir "$TMP_WORK/all_fb" \
  --modules hz,dpin,curved,input \
  --hooks "$HOOKS_BIN" \
  --preset C \
  --status-out "$TMP_WORK/all_fb_status.json" \
  --in-sf-so "$TMP_WORK/dec_bad_curved.so" \
  --in-fw "$DEC_DIR/vendor__firmware__lt7911_fw.bin" \
  --in-sm "$DEC_DIR/vendor__lib64__camera__com.qti.sensormodule.longxunlt7911uxc.bin" \
  --in-chi "$DEC_DIR/vendor__lib64__com.qti.chiusecaseselector.so" \
  --in-ovr "$DEC_DIR/vendor__etc__camera__camxoverridesettings.txt" \
  --in-sf-bin "$DEC_DIR/system__system__bin__surfaceflinger" \
  --in-libsf "$DEC_DIR/system__system__lib64__libsurfaceflinger.so" \
  --in-policy "$DEC_DIR/product__etc__xr__runtime_policy_config.json" >/dev/null

# 7d. Total SF failure isolation (both SF plugins drifted -> dpin & hz STILL succeed!)
if "$PATCHER" all \
  --out-dir "$TMP_WORK/all_iso" \
  --modules hz,dpin,curved,input \
  --hooks "$HOOKS_BIN" \
  --preset C \
  --status-out "$TMP_WORK/all_iso_status.json" \
  --in-sf-so "$TMP_WORK/dec_bad_both.so" \
  --in-fw "$DEC_DIR/vendor__firmware__lt7911_fw.bin" \
  --in-sm "$DEC_DIR/vendor__lib64__camera__com.qti.sensormodule.longxunlt7911uxc.bin" \
  --in-chi "$DEC_DIR/vendor__lib64__com.qti.chiusecaseselector.so" \
  --in-ovr "$DEC_DIR/vendor__etc__camera__camxoverridesettings.txt" \
  --in-sf-bin "$DEC_DIR/system__system__bin__surfaceflinger" \
  --in-libsf "$DEC_DIR/system__system__lib64__libsurfaceflinger.so" \
  --in-policy "$DEC_DIR/product__etc__xr__runtime_policy_config.json" >/dev/null 2>&1; then
  echo "FAIL: 'all' should return non-zero when both sf plugins fail!" >&2; exit 1
fi

python3 - "$TMP_WORK" << 'PY'
import json, os, sys
w = sys.argv[1]

with open(f"{w}/all_ok_status.json") as f:
    d = json.load(f)
assert d["sf"]["status"] == "ok" and d["curved"]["status"] == "ok" and d["input"]["status"] == "ok"
assert d["dpin"]["status"] == "ok" and d["hz"]["status"] == "ok"
print("  [PASS] 'all --modules hz,dpin,curved,input': all 4 modules ok")

with open(f"{w}/all_sub_status.json") as f:
    d = json.load(f)
assert d["sf"]["status"] == "ok" and d["sf"]["active"] == "curved"
assert d["curved"]["status"] == "ok" and d["input"]["status"] == "disabled"
assert d["hz"]["status"] == "ok" and d["dpin"]["status"] == "disabled"
assert not os.path.exists(f"{w}/all_sub/dpin/lt7911_fw.bin")
print("  [PASS] 'all --modules hz,curved': subset patched cleanly (dpin/input disabled)")

with open(f"{w}/all_fb_status.json") as f:
    d = json.load(f)
assert d["sf"]["status"] == "partial" and d["sf"]["active"] == "input"
assert d["curved"]["status"] == "failed" and d["input"]["status"] == "ok"
assert d["dpin"]["status"] == "ok" and d["hz"]["status"] == "ok"
assert os.path.exists(f"{w}/all_fb/sf/libspaceflinger_jni_vulkan.so")
print("  [PASS] 'all' partial SF fallback: curved=failed, input+dpin+hz=ok")

with open(f"{w}/all_iso_status.json") as f:
    d = json.load(f)
assert d["sf"]["status"] == "failed" and d["curved"]["status"] == "failed" and d["input"]["status"] == "failed"
assert not os.path.exists(f"{w}/all_iso/sf/libspaceflinger_jni_vulkan.so")
assert d["dpin"]["status"] == "ok" and os.path.exists(f"{w}/all_iso/dpin/lt7911_fw.bin")
assert d["hz"]["status"] == "ok" and os.path.exists(f"{w}/all_iso/hz/surfaceflinger")
print("  [PASS] 'all' fail-closed isolation: both SF plugins failed, dpin+hz succeeded")
PY

echo "ALL_SF_PATCHER_C_TESTS_PASSED"
