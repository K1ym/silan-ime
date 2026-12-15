#!/usr/bin/env bash
# Runs a smoke check of the debug APK on an Android device (typically a tablet over VPN).
#
# Usage: bash scripts/device-check.sh <device-serial> [apk-path]
# Example: bash scripts/device-check.sh 10.144.144.10:5555
#
# Environment overrides (useful over slow VPN links):
#   INSTALL_TIMEOUT=600   # seconds to wait for `adb install` (default: 600; VPN takes ~5 min)
#   ADB_TIMEOUT=120       # seconds for normal adb shell/pull commands (default: 120)
#   IME_WARMUP_SEC=6      # seconds after opening TestInputActivity before capture (default: 6)
set -euo pipefail

if [ $# -lt 1 ]; then
  echo "Usage: bash scripts/device-check.sh <device-serial> [apk-path]" >&2
  exit 2
fi

SERIAL="$1"
ROOT=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
APK="${2:-$ROOT/build/colab/app-debug.apk}"
INSTALL_TIMEOUT="${INSTALL_TIMEOUT:-600}"
ADB_TIMEOUT="${ADB_TIMEOUT:-120}"
IME_WARMUP_SEC="${IME_WARMUP_SEC:-6}"
IME_ID="io.silan.ime/.SilanImeService"
TEST_ACTIVITY="io.silan.ime/.TestInputActivity"
OUT_DIR="$ROOT/build/device"
TS=$(date +%Y%m%d-%H%M%S)

command -v adb >/dev/null 2>&1 || { echo "[device-check] adb not found in PATH" >&2; exit 1; }
[ -f "$APK" ] || { echo "[device-check] APK not found: $APK" >&2; exit 1; }

log() { printf '[device-check %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
adb_t() { local s=$1; shift; timeout -k 15 "$s" adb -s "$SERIAL" "$@"; }

ensure_connected() {
  if [[ "$SERIAL" == *:* ]]; then
    local state
    state=$(timeout 15 adb -s "$SERIAL" get-state 2>/dev/null || true)
    if [ "$state" != "device" ]; then
      log "connecting to $SERIAL..."
      local attempt
      for attempt in 1 2 3; do
        timeout 30 adb connect "$SERIAL" >/dev/null 2>&1 || true
        state=$(timeout 15 adb -s "$SERIAL" get-state 2>/dev/null || true)
        [ "$state" = "device" ] && break
        sleep 5
      done
    fi
  fi
  log "waiting for device $SERIAL..."
  timeout "$ADB_TIMEOUT" adb -s "$SERIAL" wait-for-device
}

capture_screen() {
  local dest="$1"
  local remote="/data/local/tmp/silan-device-cap.png"
  adb_t "$ADB_TIMEOUT" shell screencap -p "$remote"
  adb_t "$ADB_TIMEOUT" pull "$remote" "$dest" >/dev/null
  adb_t "$ADB_TIMEOUT" shell rm -f "$remote" || true
  log "saved screenshot: $dest ($(du -h "$dest" | cut -f1))"
}

mkdir -p "$OUT_DIR"
ensure_connected

log "installing $APK ($(du -h "$APK" | cut -f1); timeout=${INSTALL_TIMEOUT}s, VPN may take ~5 min)..."
t0=$(date +%s)
install_ok=0
for attempt in 1 2; do
  if adb_t "$INSTALL_TIMEOUT" install -r -t "$APK"; then
    install_ok=1
    break
  fi
  [ "$attempt" = 2 ] && break
  log "install attempt $attempt failed, reconnecting and retrying..."
  ensure_connected
  sleep 5
done
[ "$install_ok" = 1 ] || { log "APK install failed after retries"; exit 1; }
log "install finished in $(( $(date +%s) - t0 ))s"

log "enabling and selecting IME: $IME_ID"
adb_t "$ADB_TIMEOUT" shell ime enable "$IME_ID"
adb_t "$ADB_TIMEOUT" shell ime set "$IME_ID"
sleep 2
active_ime=$(adb_t "$ADB_TIMEOUT" shell settings get secure default_input_method | tr -d '\r')
log "active default_input_method=$active_ime"

log "clearing logcat buffer before typing test"
adb_t "$ADB_TIMEOUT" logcat -c || true

log "waking screen and launching $TEST_ACTIVITY"
adb_t "$ADB_TIMEOUT" shell input keyevent KEYCODE_WAKEUP || true
adb_t "$ADB_TIMEOUT" shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb_t "$ADB_TIMEOUT" shell am start -W -n "$TEST_ACTIVITY"

log "waiting ${IME_WARMUP_SEC}s for IME view and Rime warmup..."
sleep "$IME_WARMUP_SEC"
capture_screen "$OUT_DIR/${TS}-01-idle.png"

log "sending pinyin + space input sequence via adb shell input text"
for word in nihao shijie zhongwen shurufa; do
  adb_t "$ADB_TIMEOUT" shell input text "$word"
  sleep 1
  adb_t "$ADB_TIMEOUT" shell input keyevent KEYCODE_SPACE
  sleep 1
done
sleep 2
capture_screen "$OUT_DIR/${TS}-02-typed.png"

PERF_LOG="$OUT_DIR/${TS}-silan-perf.log"
log "collecting SilanPerf logcat to $PERF_LOG"
adb_t "$ADB_TIMEOUT" logcat -d -s SilanPerf > "$PERF_LOG"
log "done. outputs:"
log "  $OUT_DIR/${TS}-01-idle.png"
log "  $OUT_DIR/${TS}-02-typed.png"
log "  $PERF_LOG ($(wc -l < "$PERF_LOG") lines)"
