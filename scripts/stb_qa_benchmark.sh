#!/usr/bin/env bash
# VelvetTV v5.2.3 — Dedicated Jio STB (1080p @ 50Hz / 2GB RAM) QA Benchmark Script
# Measures:
#   1. Cold-start timing (am start -W)
#   2. 100-key D-pad stress loop across Home, Hero, Dock, and All Apps
#   3. Frame-time percentiles (P50 / P90 / P95 / P99) & jank % via dumpsys gfxinfo framestats
#   4. Memory footprint (TOTAL PSS, Java Heap, Native Heap, Graphics) via dumpsys meminfo
#   5. 30-second idle CPU utilization via top
#   6. Optional APK manifest audit (verifies PlayProtectSafe vs JioSTB-HomeOverride manifest contract)

set -euo pipefail

PKG="${VELVET_PKG:-com.auratv.launcher}"
ACTIVITY="${VELVET_ACTIVITY:-${PKG}/com.auratv.launcher.MainActivity}"
JIO_APK="${1:-}"

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: adb not found in PATH. Install Android platform-tools first." >&2
  exit 1
fi

echo "================================================================"
echo " VelvetTV v5.2.3 Jio STB QA Benchmark — Target: $PKG"
echo "================================================================"

DEVICE_MODEL="$(adb shell getprop ro.product.model | tr -d '\r')"
ANDROID_VER="$(adb shell getprop ro.build.version.release | tr -d '\r')"
SDK_INT="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
echo "Device: ${DEVICE_MODEL} (Android ${ANDROID_VER}, API ${SDK_INT})"

echo ""
echo "[1/6] Cold-Start Timing (am force-stop + am start -W)"
adb shell am force-stop "$PKG"
sleep 1
START_OUT="$(adb shell am start -W -n "$ACTIVITY" | tr -d '\r')"
echo "$START_OUT"
TOTAL_MS="$(echo "$START_OUT" | awk -F': ' '/TotalTime/ {print $2}' | head -n1)"
echo "-> Cold Start TotalTime: ${TOTAL_MS:-unknown} ms (Target: < 900 ms on 2GB STB)"

sleep 2

echo ""
echo "[2/6] Resetting gfxinfo & Running 100-Key D-Pad Stress Loop"
adb shell dumpsys gfxinfo "$PKG" reset >/dev/null

# Navigate Dock right/left, Hero carousel, Top Bar, All Apps grid, and back to Home
KEY_SEQ=(
  22 22 22 22 22 21 21 21 21 21
  19 22 22 21 21 20 22 22 21 21
  19 19 22 22 22 23
  20 22 22 20 21 21 20 22 21 4
  22 22 22 21 21 21 19 22 21 20
  22 22 22 21 21 21 19 22 21 20
  22 22 22 22 21 21 21 21 19 20
  22 22 21 21 19 22 22 21 21 20
  22 22 22 21 21 21 19 20 22 21
  22 22 21 21 19 19 21 21 20 20
  22 21 22 21
)

COUNT=0
for KEY in "${KEY_SEQ[@]}"; do
  adb shell input keyevent "$KEY"
  COUNT=$((COUNT + 1))
done
echo "-> Dispatched ${COUNT} D-pad/navigation keyevents."

sleep 1

echo ""
echo "[3/6] Frame Timings & Jank Analysis (dumpsys gfxinfo framestats)"
GFX_OUT="$(adb shell dumpsys gfxinfo "$PKG" framestats | tr -d '\r')"
echo "$GFX_OUT" | grep -E 'Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile' || true

echo ""
echo "[4/6] Memory Footprint (dumpsys meminfo)"
MEM_OUT="$(adb shell dumpsys meminfo "$PKG" | tr -d '\r')"
echo "$MEM_OUT" | grep -E 'Java Heap:|Native Heap:|Graphics:|TOTAL PSS:|TOTAL:' | head -n 10 || true

echo ""
echo "[5/6] 30-Second Idle CPU Sampling"
echo "Waiting 30s in foreground idle to verify zero runaway polling/animations..."
CPU_SAMPLES=()
for i in 1 2 3 4 5 6; do
  sleep 5
  PID="$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)"
  SAMPLE=""
  if [ -n "$PID" ]; then
    SAMPLE="$(adb shell top -b -n 1 -p "$PID" -o %CPU 2>/dev/null | tr -d '\r' | awk '/^[[:space:]]*[0-9]+(\.[0-9]+)?%?[[:space:]]*$/ {gsub(/%/, "", $1); v=$1} END {print v}' || true)"
  fi
  if [ -z "$SAMPLE" ]; then
    TOP_OUT="$(adb shell top -n 1 2>/dev/null | tr -d '\r' || true)"
    if [ -n "$PID" ]; then
      SAMPLE="$(printf '%s\n' "$TOP_OUT" | awk -v pid="$PID" '$1 == pid {for (j=2; j<=NF; j++) if ($j ~ /^[0-9]+(\.[0-9]+)?%$/) {sub(/%$/, "", $j); print $j; exit}}' || true)"
    fi
    if [ -z "$SAMPLE" ]; then
      SAMPLE="$(printf '%s\n' "$TOP_OUT" | grep -F -- "$PKG" | head -n1 | awk '{for (j=2; j<=NF; j++) if ($j ~ /^[0-9]+(\.[0-9]+)?%$/) {sub(/%$/, "", $j); print $j; exit}}' || true)"
    fi
  fi
  CPU_SAMPLES+=("${SAMPLE:-0.0}")
  echo "  t=$((i * 5))s -> CPU%: ${SAMPLE:-0.0}%"
done
echo "-> Idle CPU samples (%): ${CPU_SAMPLES[*]} (Target: < 2.0% steady-state)"

echo ""
echo "[6/6] Jio STB Release Manifest Audit"
if [ -n "$JIO_APK" ] && [ -f "$JIO_APK" ]; then
  MANIFEST_DUMP=""
  if command -v aapt2 >/dev/null 2>&1; then
    MANIFEST_DUMP="$(aapt2 dump xmltree "$JIO_APK" --file AndroidManifest.xml)"
  elif command -v apkanalyzer >/dev/null 2>&1; then
    MANIFEST_DUMP="$(apkanalyzer manifest print "$JIO_APK")"
  fi
  if [ -n "$MANIFEST_DUMP" ]; then
    case "$(basename "$JIO_APK")" in
      *PlayProtectSafe*|*standard*)
        if printf '%s\n' "$MANIFEST_DUMP" | grep -Eq 'BIND_ACCESSIBILITY_SERVICE|AuraHomeAccessibilityService|BIND_NOTIFICATION_LISTENER_SERVICE|READ_SMS|RECEIVE_SMS'; then
          echo "FAIL: PlayProtectSafe APK contains a Play Protect Enhanced Fraud Protection trigger!" >&2
          exit 1
        else
          echo "PASS: PlayProtectSafe APK is free of Play Protect Enhanced Fraud Protection triggers."
        fi
        ;;
      *)
        if printf '%s\n' "$MANIFEST_DUMP" | grep -q 'AuraHomeAccessibilityService'; then
          echo "PASS: JioSTB-HomeOverride APK declares AuraHomeAccessibilityService."
        else
          echo "FAIL: JioSTB-HomeOverride APK is missing AuraHomeAccessibilityService!" >&2
          exit 1
        fi
        ;;
    esac
  else
    echo "SKIP: Neither aapt2 nor apkanalyzer found locally; pass APK to CI manifest gate."
  fi
else
  echo "SKIP: Pass path to VelvetTV-v5.2.3-PlayProtectSafe.apk as \$1 to run offline manifest audit."
fi

echo ""
echo "================================================================"
echo " VelvetTV v5.2.3 Jio STB QA Benchmark Complete."
echo "================================================================"
