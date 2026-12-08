#!/usr/bin/env bash
# Runs on a booted emulator: full instrumented test on the debug build, then a smoke test of the
# shrunk release build. Everything worth looking at is collected in ./emulator-results.
set -u
OUT=emulator-results
PKG=com.aivision.analyzer
rm -rf "$OUT" && mkdir -p "$OUT"
status=0

adb logcat -c
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk || exit 1
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || exit 1
# The log is streamed and every step has a time limit, so that a stall still leaves evidence behind.
adb logcat -v time > "$OUT/logcat-full.txt" &
logger=$!
timeout 900 adb shell am instrument -w -e timeout_msec 420000 "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 |
  tee "$OUT/instrumentation.txt"
if ! grep -q "^OK (" "$OUT/instrumentation.txt"; then
  status=1
  adb exec-out screencap -p > "$OUT/at-failure.png"
fi
kill "$logger" 2>/dev/null
grep -E "E2E|AndroidRuntime|FATAL|AnalysisController|Inference|LiveDetection|TestRunner|ANR in|aivision| E/" \
  "$OUT/logcat-full.txt" | tail -600 > "$OUT/logcat-debug.txt"
rm "$OUT/logcat-full.txt"
timeout 120 adb exec-out run-as "$PKG" tar c -C files results | tar x -C "$OUT" || echo "no result files"

# Release build: code shrinking can break native libraries, so run both of them once.
adb uninstall "$PKG.test" >/dev/null; adb uninstall "$PKG" >/dev/null
adb install -r app/build/outputs/apk/release/app-x86_64-release.apk || exit 1
adb shell pm grant "$PKG" android.permission.CAMERA
adb logcat -c
adb shell am start -W -n "$PKG/.MainActivity"
sleep 8

dump() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb shell cat /sdcard/ui.xml | tr '>' '\n'
}

tap_text() {
  for _ in 1 2 3 4 5; do
    point=$(dump | grep -F "text=\"$1\"" | head -1 |
      sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    if [ -n "$point" ]; then
      read -r x1 y1 x2 y2 <<< "$point"
      adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
      return 0
    fi
    adb shell input swipe 540 1600 540 1000 400
    sleep 3
  done
  echo "release smoke test: '$1' not found" | tee -a "$OUT/release.txt"
  return 1
}

# Model benchmark: real ONNX Runtime inference in the shrunk build.
tap_text "AI Model Settings" || status=1
sleep 3
tap_text "Benchmark" || status=1
sleep 25
result=$(dump | grep -o 'text="CPU [0-9]* ms/frame[^"]*"' | head -1)
if [ -n "$result" ]; then
  echo "benchmark: $result" >> "$OUT/release.txt"
else
  echo "release smoke test: benchmark produced no result" >> "$OUT/release.txt"; status=1
fi
adb exec-out screencap -p > "$OUT/18-release-models.png"
adb shell input keyevent 4
sleep 3

# Live camera (not on the Android 9 image, whose emulated camera crashes the emulator).
sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
if [ "$sdk" -ge 29 ]; then
  tap_text "Live Camera Detection" || status=1
  sleep 30
  adb exec-out screencap -p > "$OUT/19-release-live.png"
fi
adb logcat -d -v time > "$OUT/logcat-release-full.txt"
grep -E "LiveDetection|AndroidRuntime|FATAL| E " "$OUT/logcat-release-full.txt" | tail -200 > "$OUT/logcat-release.txt"
if [ "$sdk" -ge 29 ]; then
  if grep -q "First live frame processed" "$OUT/logcat-release.txt"; then
    grep "First live frame processed" "$OUT/logcat-release.txt" >> "$OUT/release.txt"
  else
    echo "release smoke test: live detection produced no frame" >> "$OUT/release.txt"; status=1
  fi
fi
if grep -q "FATAL EXCEPTION" "$OUT/logcat-release-full.txt"; then
  echo "release smoke test: crash" >> "$OUT/release.txt"; status=1
fi
rm "$OUT/logcat-release-full.txt"

echo "status=$status" | tee "$OUT/status.txt"
exit $status
