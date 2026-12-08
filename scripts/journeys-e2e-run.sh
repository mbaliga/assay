#!/usr/bin/env bash
# Runs inside the emulator step of .github/workflows/journeys-e2e.yml: install the fixture APK and run its Maestro
# flows with `assay journeys-run`. The fixture has a deliberately failing flow, so exit 1 is the expected result; the
# exit code is recorded for the assertion step instead of failing here.
set -uo pipefail
adb="${ANDROID_HOME:-$ANDROID_SDK_ROOT}/platform-tools/adb"
"$adb" wait-for-device
# CI emulator only (never done to a user's phone): a cold-booted emulator often shows "Pixel Launcher isn't responding"
# over the app (seen on run 48020257226). Wait for boot to finish and the launcher to settle, hide system error
# dialogs, and close any that are already up.
for i in $(seq 1 60); do
  [ "$("$adb" shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
  sleep 2
done
"$adb" shell settings put global hide_error_dialogs 1 || true
"$adb" shell input keyevent KEYCODE_WAKEUP || true
"$adb" shell wm dismiss-keyguard || true
sleep 20
"$adb" shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null || true
assay-engine/build/install/assay/bin/assay journeys-run \
  --apk fixture-apk/app-debug.apk \
  --app-id dev.assayjourney \
  --flows assay-engine/fixtures/journey-app/.maestro \
  --out journeys-out \
  --run-id "${RUN_ID}" \
  --maestro "${MAESTRO_HOME}/bin/maestro" \
  --adb "$adb" \
  --source-commit "${SOURCE_COMMIT}" \
  --timeout-seconds 600
echo $? > journeys-exit-code
exit 0
