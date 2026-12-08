# Journeys: scripted user-journey testing

Assay can install an Android app on a device, run scripted user journeys against it, and report which journeys
passed, where a failing one broke, and what the screen looked like. Stage J1 (this document) is the engine command and
an emulator proof in CI. Physical phones, the console room and Play Store export come in later stages (see the plan
at the end).

## What a journey is

A journey is a [Maestro](https://github.com/mobile-dev-inc/maestro) flow: a YAML file of steps such as `launchApp`,
`tapOn`, `inputText`, `assertVisible` and `takeScreenshot`. Maestro drives the app from the outside, so the app needs
no test code. Example (`fixtures/journey-app/.maestro/greet.yaml`):

```yaml
appId: dev.assayjourney
---
- launchApp: { clearState: true }
- assertVisible: "Welcome"
- takeScreenshot: welcome
- tapOn: "Your name"
- inputText: "Ada"
- tapOn: "Continue"
- assertVisible: "Hello, Ada"
- takeScreenshot: greeted
```

Put a repository's journeys in one folder (Maestro's convention is `.maestro/`). Every `*.yaml` there except
`config.yaml` is one journey. Flows in subfolders are not run on their own, so shared steps (for example `common/launch.yaml`, used with `runFlow`) go there.

## Running

```text
assay journeys-run --apk app-debug.apk --app-id com.example.app --flows .maestro --out journeys-out \
  [--device SERIAL] [--run-id ID] [--maestro PATH] [--adb PATH] [--source-commit SHA] [--timeout-seconds N]
```

It installs the APK with adb, checks the app id is installed, then runs each flow in its own Maestro process. Exit 0:
every journey passed. Exit 1: at least one failed. Exit 2: at least one could not be run. The report is written in
every case.

## What decides pass or fail

**Maestro's exit code, and nothing else** (the same rule as proofs, CLAUDE.md rule 2). The step log and screenshots
explain what happened; they never change the result. If the step log disagrees with the exit code the report says so
(`stepsDisagreeWithExitCode`). A flow Maestro could not start, or one that ran past its timeout, is `ERROR`: Assay
claims neither pass nor fail for it.

A journey is never a Finding. Only the four scanners create Findings (rule 1).

## The report (an Assay-owned contract, version 1.0.0)

```text
journeys/runs/<run-id>/<device-key>/
  journey-report.v1.json        <- schemas/journeys/journey-report.v1.schema.json
  <journey-id>/screenshots/*.png  the flow's takeScreenshot shots, then the step screenshots Maestro took (source "failure" for the failed step)
  <journey-id>/maestro/           Maestro's raw output (logs, step log, view hierarchy); kept in CI artifacts only
```

This is a **third, separate contract**: not the ratified `.assay/` output Fonebrew Core reads and not the internal bus
(rule 10). It lives under `journeys/` on its own output branch (`assay/sample-journeys` for the fixture) and is
validated against its schema before it is written.

The report records the app id and APK digest, the device (manufacturer, model, Android release and SDK, screen size
and density, emulator or physical), each journey's steps with their status, the failing step and its message, and each
screenshot's digest, size and whether it is ready for a Google Play phone listing as it is.

**Device serials are never written.** A device is named by its model and a short hash of its serial; the serial is
also removed from every message Maestro wrote. Maestro's raw logs are not scrubbed, so they are not published to the
output branch.

**Play Store readiness** is a check, not a conversion. It flags a side under 320 px or over 3,840 px, a long side more
than twice the short one, and an alpha channel (Android screenshots are usually RGBA PNGs; Play wants 24-bit PNG or
JPEG). These limits are Assay's reading of Google Play's published rules; check the Play Console help before relying
on them. Most modern phones are taller than 2:1, so their raw screenshots will be flagged; the export stage will crop
or letterbox them.

## Network and telemetry (rule 5)

Maestro ships anonymous analytics, an update check and an error reporter. Assay turns them off for every Maestro call:
`MAESTRO_CLI_NO_ANALYTICS=1`, `MAESTRO_DISABLE_UPDATE_CHECK=true`, `MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED=true`,
and Maestro's API (which receives its error reports) is pointed at a closed local port with `MAESTRO_API_URL` and
`--api-url http://127.0.0.1:9`. Read from Maestro 2.13.0's source; re-check when the pin moves. Maestro is downloaded
once, pinned by version and SHA-256, like the scanners.

## Trust

A flow can run JavaScript inside Maestro (`runScript`, `evalScript`), so flows from a repository are as trusted as
that repository's code. They run in the CI job or on the device host, never inside the Assay core process (rule 4),
and the app under test is built in a separate job.

## Plan

| Stage | What | State |
|---|---|---|
| J1 | Engine command, report contract, emulator proof in CI, fixture app | this change |
| J2 | Reusable `assay-journeys.yml` for any repository; self-hosted device-host runner (an always-on computer with a USB hub, adb and Maestro) running every connected phone; publishing to the repository's journeys branch | next |
| J3 | Console Journeys room: runs by device, pass/fail in words and shapes, the failing step and its screenshot | |
| J4 | Play Store export: per-device sets cropped or letterboxed to Play's limits, alpha flattened, in fastlane's `metadata/android/<locale>/images/phoneScreenshots` layout | |
| J5 | Drafting journeys with a model: proposals a person reviews; a draft never counts until it runs and passes | |
