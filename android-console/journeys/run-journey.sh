#!/usr/bin/env bash
# Runs inside the emulator step of console-journey.yml: installs the console's debug APK, walks the journey with Maestro
# and collects its screenshots. The app gets no token, so it never talks to GitHub here.
# When the journey fails, the screen's text and the app's crash log are printed into the job log, so the failure can be
# read without downloading the artifact.
set -euo pipefail
apk="$(ls console-apk/*.apk | head -n 1)"
adb install -r "$apk"
mkdir -p journey-out
cd journey-out
set +e
"$MAESTRO_HOME/bin/maestro" test ../assay/android-console/journeys/first-run.yaml --format junit --output report.xml
rc=$?
set -e
# Maestro versions differ in where takeScreenshot writes (the working directory, the flow's folder, or a test output
# folder), so look for the journey's numbered screenshots anywhere written during this job and collect them here.
find / -xdev \( -path /proc -o -path /sys \) -prune -o -type f -name '[0-9][0-9]-*.png' -mmin -60 -print 2>/dev/null \
  | grep -v "^$PWD/[^/]*$" | while read -r f; do echo "Found $f"; cp -f "$f" .; done || true
ls -1 *.png 2>/dev/null || echo "No screenshots found."
if [ "$rc" -ne 0 ]; then
  echo "::group::Screen text when the journey stopped"
  adb shell uiautomator dump /sdcard/assay-ui.xml >/dev/null 2>&1 || true
  adb shell cat /sdcard/assay-ui.xml 2>/dev/null | grep -oE '(text|content-desc|package)="[^"]+"' | head -n 120 || true
  echo "::endgroup::"
  echo "::group::Crash log"
  adb logcat -d -b crash | tail -n 120 || true
  adb logcat -d | grep -E "AndroidRuntime|com\.asoc\.assay|ActivityManager: (Start|Displayed|ANR)" | tail -n 80 || true
  echo "::endgroup::"
fi
exit "$rc"
