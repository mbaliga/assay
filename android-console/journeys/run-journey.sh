#!/usr/bin/env bash
# Runs inside the emulator step of console-journey.yml: installs the console's debug APK, walks the journey with Maestro
# and collects its screenshots. The app gets no token, so it never talks to GitHub here.
set -euo pipefail
apk="$(ls console-apk/*.apk | head -n 1)"
adb install -r "$apk"
mkdir -p journey-out
cd journey-out
"$MAESTRO_HOME/bin/maestro" test ../assay/android-console/journeys/first-run.yaml --format junit --output report.xml
ls -1 *.png
