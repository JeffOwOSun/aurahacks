#!/usr/bin/env bash
# AuraHacks v4 — 1-command Apple Silicon ARM64 Android XR Emulator manager.
#
# Uses the official Google Android 34 XR ARM64 system image:
#   system-images;android-34;google-xr;arm64-v8a
#
# SAFETY INVARIANT:
#   Every ADB operation in this script targets ONLY `emulator-<port>` and
#   verifies `ro.product.device != axrpuck` and `ro.kernel.qemu == 1`.
#   It NEVER touches the physical XREAL Aura Puck or any USB Android device.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

AVD_NAME="${XR_VM_AVD:-aurahacks_xr_api34}"
SYSIMG="${XR_VM_SYSIMG:-system-images;android-34;google-xr;arm64-v8a}"
DEVICE_PROFILE="${XR_VM_DEVICE:-xr_headset_device}"
PORT="${XR_VM_PORT:-5554}"
GPU_MODE="${XR_VM_GPU:-host}"
RAM_MB="${XR_VM_RAM_MB:-4096}"
HEAP_MB="${XR_VM_HEAP_MB:-512}"
CORES="${XR_VM_CORES:-4}"
BOOT_TIMEOUT_S="${XR_VM_BOOT_TIMEOUT:-180}"
HEADLESS=1
WAIT_BOOT=1
COLD_BOOT=0
DELETE_AVD=0

detect_sdk() {
  if [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME" ]; then
    echo "$ANDROID_HOME"
  elif [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -d "$ANDROID_SDK_ROOT" ]; then
    echo "$ANDROID_SDK_ROOT"
  elif [ -d "/opt/homebrew/share/android-commandlinetools" ]; then
    echo "/opt/homebrew/share/android-commandlinetools"
  elif [ -d "$HOME/Library/Android/sdk" ]; then
    echo "$HOME/Library/Android/sdk"
  elif [ -d "$HOME/Android/Sdk" ]; then
    echo "$HOME/Android/Sdk"
  else
    echo ""
  fi
}

find_sdk_bin() {
  local sdk="$1"
  local name="$2"
  for cand in \
    "$sdk/cmdline-tools/latest/bin/$name" \
    "$sdk/cmdline-tools/bin/$name" \
    "$sdk/emulator/$name" \
    "$sdk/platform-tools/$name"; do
    if [ -x "$cand" ]; then
      echo "$cand"
      return 0
    fi
  done
  if command -v "$name" >/dev/null 2>&1; then
    command -v "$name"
    return 0
  fi
  return 1
}

assert_emulator_serial() {
  local serial="$1"
  if [[ ! "$serial" =~ ^emulator-[0-9]+$ ]]; then
    echo "SAFETY ABORT: Refusing non-emulator serial '$serial' (must match emulator-<port>)." >&2
    exit 99
  fi
}

assert_safe_emulator_online() {
  local adb_bin="$1"
  local serial="$2"
  assert_emulator_serial "$serial"
  local dev qemu
  dev="$("$adb_bin" -s "$serial" shell getprop ro.product.device 2>/dev/null | tr -d '\r\n' || true)"
  qemu="$("$adb_bin" -s "$serial" shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r\n' || true)"
  if [ "$dev" = "axrpuck" ]; then
    echo "SAFETY ABORT: Target $serial reports ro.product.device=axrpuck (physical Puck)!" >&2
    exit 99
  fi
  if [ -n "$qemu" ] && [ "$qemu" != "1" ]; then
    echo "SAFETY ABORT: Target $serial reports ro.kernel.qemu='$qemu' (expected 1)." >&2
    exit 99
  fi
}

is_emulator_listed() {
  local adb_bin="$1"
  local serial="$2"
  "$adb_bin" devices 2>/dev/null | awk -v s="$serial" '$1 == s && ($2 == "device" || $2 == "offline") { found=1 } END { exit !found }'
}

configure_avd_ini() {
  local cfg="$HOME/.android/avd/${AVD_NAME}.avd/config.ini"
  if [ ! -f "$cfg" ]; then
    echo "ERROR: AVD config not found at $cfg" >&2
    exit 1
  fi
  python3 - "$cfg" "$GPU_MODE" "$RAM_MB" "$HEAP_MB" "$CORES" <<'PY'
import sys
cfg_path, gpu_mode, ram_mb, heap_mb, cores = sys.argv[1:6]
with open(cfg_path, "r", encoding="utf-8") as f:
    lines = f.read().splitlines()
updates = {
    "hw.gpu.enabled": "yes",
    "hw.gpu.mode": gpu_mode,
    "hw.ramSize": ram_mb,
    "vm.heapSize": heap_mb,
    "hw.cpu.ncore": cores,
    "hw.keyboard": "yes",
    "showDeviceFrame": "no",
}
out = []
seen = set()
for line in lines:
    if "=" in line:
        k = line.split("=", 1)[0].strip()
        if k in updates:
            out.append(f"{k}={updates[k]}")
            seen.add(k)
            continue
    out.append(line)
for k, v in updates.items():
    if k not in seen:
        out.append(f"{k}={v}")
with open(cfg_path, "w", encoding="utf-8") as f:
    f.write("\n".join(out) + "\n")
PY
}

cmd_setup() {
  local sdk sdkmgr avdmgr
  sdk="$(detect_sdk)"
  if [ -z "$sdk" ]; then
    echo "ERROR: Android SDK not found. Install android-commandlinetools or set ANDROID_HOME." >&2
    exit 1
  fi
  export ANDROID_HOME="$sdk"
  export ANDROID_SDK_ROOT="$sdk"
  sdkmgr="$(find_sdk_bin "$sdk" sdkmanager)"
  avdmgr="$(find_sdk_bin "$sdk" avdmanager)"

  echo "=== [1/3] Installing emulator + $SYSIMG into $sdk ==="
  yes | "$sdkmgr" --sdk_root="$sdk" --licenses >/dev/null 2>&1 || true
  "$sdkmgr" --sdk_root="$sdk" --install "emulator" "$SYSIMG"

  echo "=== [2/3] Creating AVD '$AVD_NAME' (device=$DEVICE_PROFILE) ==="
  echo "no" | "$avdmgr" create avd \
    --force \
    --name "$AVD_NAME" \
    --package "$SYSIMG" \
    --device "$DEVICE_PROFILE"

  echo "=== [3/3] Tuning AVD config.ini (GPU=$GPU_MODE, RAM=${RAM_MB}MB, cores=$CORES) ==="
  configure_avd_ini
  echo "Setup complete: AVD '$AVD_NAME' ready."
}

wait_for_boot() {
  local adb_bin="$1"
  local serial="$2"
  local deadline=$(( $(date +%s) + BOOT_TIMEOUT_S ))
  echo "Waiting for $serial to complete Android XR boot (timeout ${BOOT_TIMEOUT_S}s)..."
  while [ "$(date +%s)" -lt "$deadline" ]; do
    if "$adb_bin" -s "$serial" get-state >/dev/null 2>&1; then
      local boot
      boot="$("$adb_bin" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n' || true)"
      if [ "$boot" = "1" ]; then
        assert_safe_emulator_online "$adb_bin" "$serial"
        echo "Boot complete on $serial!"
        return 0
      fi
    fi
    sleep 2
  done
  echo "ERROR: Timed out waiting for $serial to reach sys.boot_completed=1" >&2
  return 1
}

cmd_start() {
  local sdk emu_bin adb_bin serial pid_file log_file
  sdk="$(detect_sdk)"
  if [ -z "$sdk" ]; then
    echo "ERROR: Android SDK not found." >&2
    exit 1
  fi
  export ANDROID_HOME="$sdk"
  export ANDROID_SDK_ROOT="$sdk"
  emu_bin="$(find_sdk_bin "$sdk" emulator)"
  adb_bin="$(find_sdk_bin "$sdk" adb)"
  serial="emulator-${PORT}"
  assert_emulator_serial "$serial"

  if [ ! -d "$HOME/.android/avd/${AVD_NAME}.avd" ]; then
    echo "AVD '$AVD_NAME' not found; running setup first..."
    cmd_setup
  fi

  if is_emulator_listed "$adb_bin" "$serial"; then
    assert_safe_emulator_online "$adb_bin" "$serial"
    echo "$serial is already running."
    if [ "$WAIT_BOOT" = "1" ]; then
      wait_for_boot "$adb_bin" "$serial"
    fi
    return 0
  fi

  pid_file="${TMPDIR:-/tmp}/aurahacks_xr_vm_${PORT}.pid"
  log_file="${TMPDIR:-/tmp}/aurahacks_xr_vm_${PORT}.log"

  local args=(
    -avd "$AVD_NAME"
    -port "$PORT"
    -no-audio
    -no-boot-anim
    -no-snapshot-save
    -gpu "$GPU_MODE"
  )
  if [ "$HEADLESS" = "1" ]; then
    args+=(-no-window)
  fi
  if [ "$COLD_BOOT" = "1" ]; then
    args+=(-no-snapshot-load)
  fi

  echo "Starting AVD '$AVD_NAME' on $serial (headless=$HEADLESS, gpu=$GPU_MODE)..."
  echo "Log: $log_file"
  nohup "$emu_bin" "${args[@]}" </dev/null >"$log_file" 2>&1 &
  local pid=$!
  echo "$pid" > "$pid_file"
  echo "Launched emulator PID=$pid"

  if [ "$WAIT_BOOT" = "1" ]; then
    wait_for_boot "$adb_bin" "$serial"
  fi
}

cmd_status() {
  local sdk adb_bin serial
  sdk="$(detect_sdk)"
  adb_bin="$(find_sdk_bin "${sdk:-/usr}" adb)"
  serial="emulator-${PORT}"
  assert_emulator_serial "$serial"

  if ! is_emulator_listed "$adb_bin" "$serial"; then
    echo "status=STOPPED serial=$serial avd=$AVD_NAME"
    return 1
  fi
  assert_safe_emulator_online "$adb_bin" "$serial"
  local dev qemu abi boot build spf
  dev="$("$adb_bin" -s "$serial" shell getprop ro.product.device | tr -d '\r\n')"
  qemu="$("$adb_bin" -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r\n')"
  abi="$("$adb_bin" -s "$serial" shell getprop ro.product.cpu.abi | tr -d '\r\n')"
  boot="$("$adb_bin" -s "$serial" shell getprop sys.boot_completed | tr -d '\r\n')"
  build="$("$adb_bin" -s "$serial" shell getprop ro.build.display.id | tr -d '\r\n')"
  spf="$("$adb_bin" -s "$serial" shell 'pidof com.android.systemui 2>/dev/null || true' | tr -d '\r\n')"
  echo "status=RUNNING serial=$serial device=$dev qemu=$qemu abi=$abi boot_completed=$boot systemui_pid=${spf:-none}"
  echo "build=$build"
}

cmd_stop() {
  local sdk adb_bin serial pid_file
  sdk="$(detect_sdk)"
  adb_bin="$(find_sdk_bin "${sdk:-/usr}" adb)"
  serial="emulator-${PORT}"
  assert_emulator_serial "$serial"
  pid_file="${TMPDIR:-/tmp}/aurahacks_xr_vm_${PORT}.pid"

  if is_emulator_listed "$adb_bin" "$serial"; then
    assert_safe_emulator_online "$adb_bin" "$serial"
    echo "Stopping $serial via adb emu kill..."
    "$adb_bin" -s "$serial" emu kill >/dev/null 2>&1 || true
    for _ in $(seq 1 20); do
      if ! is_emulator_listed "$adb_bin" "$serial"; then
        break
      fi
      sleep 1
    done
  fi

  if [ -f "$pid_file" ]; then
    local pid
    pid="$(cat "$pid_file" 2>/dev/null || true)"
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      echo "Sending SIGTERM to emulator PID $pid..."
      kill "$pid" 2>/dev/null || true
      sleep 2
      kill -9 "$pid" 2>/dev/null || true
    fi
    rm -f "$pid_file"
  fi
  echo "Stopped $serial cleanly."
}

cmd_cleanup() {
  cmd_stop
  rm -f "${TMPDIR:-/tmp}/aurahacks_xr_vm_${PORT}.log" "${TMPDIR:-/tmp}/aurahacks_xr_vm_${PORT}.pid"
  if [ "$DELETE_AVD" = "1" ]; then
    local sdk avdmgr
    sdk="$(detect_sdk)"
    if [ -n "$sdk" ]; then
      export ANDROID_HOME="$sdk"
      export ANDROID_SDK_ROOT="$sdk"
      avdmgr="$(find_sdk_bin "$sdk" avdmanager)"
      "$avdmgr" delete avd -n "$AVD_NAME" || true
      echo "Deleted AVD '$AVD_NAME'."
    fi
  fi
}

usage() {
  cat <<EOF
Usage: $(basename "$0") <command> [options]

Commands:
  setup      Install Android Emulator + Android 34 XR ARM64 image & create AVD '$AVD_NAME'
  start      Launch AVD on emulator-<port> (headless Metal/Vulkan host GPU by default)
  status     Show emulator-<port> boot/device/SystemUI status
  stop       Cleanly shut down emulator-<port> (adb -s emulator-<port> emu kill)
  cleanup    Stop emulator, remove temp logs/pids (pass --delete-avd to delete AVD)
  validate   Run tests/vm/validate_vm.py against emulator-<port>

Options:
  --gui                        Launch with GUI window instead of -no-window
  --gpu <mode>                 GPU mode: host (default), swiftshader_indirect, auto
  --port <port>                Emulator console port (default: 5554 -> emulator-5554)
  --avd <name>                 AVD name (default: aurahacks_xr_api34)
  --no-wait                    Return immediately after starting emulator
  --cold                       Force cold boot (-no-snapshot-load)
  --delete-avd                 With cleanup: delete the AVD definition & userdata
EOF
}

if [ $# -lt 1 ]; then
  usage
  exit 1
fi

CMD="$1"
shift

PASS_ARGS=()
while [ $# -gt 0 ]; do
  case "$1" in
    --gui) HEADLESS=0; shift ;;
    --gpu) GPU_MODE="$2"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    --avd) AVD_NAME="$2"; shift 2 ;;
    --no-wait) WAIT_BOOT=0; shift ;;
    --cold) COLD_BOOT=1; shift ;;
    --delete-avd) DELETE_AVD=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) PASS_ARGS+=("$1"); shift ;;
  esac
done

case "$CMD" in
  setup) cmd_setup ;;
  start) cmd_start ;;
  status) cmd_status ;;
  stop) cmd_stop ;;
  cleanup) cmd_cleanup ;;
  validate)
    cmd_start
    python3 "$REPO_ROOT/tests/vm/validate_vm.py" --serial "emulator-${PORT}" "${PASS_ARGS[@]}"
    ;;
  *)
    echo "Unknown command: $CMD" >&2
    usage
    exit 1
    ;;
esac
