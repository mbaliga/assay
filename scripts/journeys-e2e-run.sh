#!/usr/bin/env bash
# Runs inside the emulator step of .github/workflows/journeys-e2e.yml: install the fixture APK and run its Maestro
# flows with `assay journeys-run`. The fixture has a deliberately failing flow, so exit 1 is the expected result; the
# exit code is recorded for the assertion step instead of failing here.
set -uo pipefail
adb="${ANDROID_HOME:-$ANDROID_SDK_ROOT}/platform-tools/adb"
"$adb" wait-for-device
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
