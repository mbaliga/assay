# Assay — Execution Brief (functional readiness)

Repository: `mbaliga/assay`. Assessed 29 Nov 2026 from every remote branch. Existing spec: `BUILD-SPEC.md` (WP0–WP7) on the head branch. This brief re-orders that spec around one goal and adds two things it lacks. Commit it as `docs/EXECUTION_BRIEF.md`.

## 1. Goal

The owner can audit every one of his repositories from his phone and see the glaring security problems in each, this month, without a desktop. In practice:

1. Open Assay, connect GitHub once, pick repositories from a list.
2. Assay adds its workflow to each picked repository by pull request.
3. Tap Run (or let the weekly schedule run). Watch queued → running → complete.
4. Read the findings on the phone, worst first, with what changed since the last run.
5. Install a signed build that upgrades in place.

AI explanations, generated fixes and proving tests come after this works.

## 2. Where the code actually is

- `main` holds only `LICENSE` and a cleanup workflow. The product is on `ccr-4d4cf4bc-rvt28h` (4 Nov, 169 files, about 10.8k lines of Kotlin, 20 of 64 Kotlin files are tests).
- **Engine (JVM, `src/`): verified on CI.** `assay audit` runs pinned Gitleaks, Semgrep and OSV-Scanner end to end; the reusable hosted-runner workflow also runs MobSF and published 70 findings for the sample repo to `assay/sample-output`. SARIF merge, fingerprints, redaction, fail-closed bus, `--force-with-lease` publication and the candidate state machine are in place with acceptance harnesses.
- **Console (`android-console/`): code-complete, never on a phone.** Compose, Keystore PAT, `GitHubClient`, Repos and Runs screens, caller-workflow PR, offline APK quick check, crash-recovery. `versionName 1.2.0-wp3`, `applicationId dev.assay`.
- **Not started:** WP4 (AI layer, proving tests, `prove.yml`/`approve.yml`), WP5 (candidate approve/reject UI), WP6 (hardening, release), WP7 (Linux CLI tarball).
- **Missing from the spec itself:** the console cannot show findings (WP3 replaced the list with counts, expecting Fonebrew's Audit tab to be the reader), there is no first-run explanation, and repositories are typed in by hand one at a time.
- **Stale shared-library wiring:** `android-console/shared-libraries` is pinned to an old commit and the build depends on `dev.aarso:crash-recovery`. The shared repo has since moved every module to group and package `com.asystemofcells` with no shim.
- `docs/design/2026-11/` (rooms UX, on-device intelligence, model catalogue) lives only on `design/four-lens-review`, whose engine is older than the head.

## 3. Rules that stay

All eleven rules in `CLAUDE.md` stand, with one amendment to how rule 1 is read: only the four scanners create a `Finding`, and the console may now **display** findings read-only. It still never creates, edits or re-scores one.

Also: every network call originates from a tap (keep `NetworkPolicyTest`); no telemetry; colour never carries state alone; report with the ladder `code-complete` / `verified` / `ready-for-owner-review`; device behaviour is `NEEDS-DEVICE-VALIDATION` until the owner reports. Do not rename the app, package or `applicationId`, and do not touch `LICENSE` — both are owner decisions listed in section 6.

## 4. Stages

**Stage 0 — one trunk.** Open `ccr-4d4cf4bc-rvt28h → main` and merge it once CI is green. Point every workflow trigger at `main` and pull requests. Bring over `docs/design/2026-11/` from `design/four-lens-review` (docs only; do not take its older engine files). Bump the shared-libraries submodule to current `main` and move the dependency and imports to `com.asystemofcells:crash-recovery`; check the crash-recovery 1.6–1.8 changelog for behaviour changes (relaunch, salvage, reset policy) and keep the default. Add a `README.md` quick start.
Done when: `gradle check` and the console's `assembleDebug lintDebug` and unit tests pass on `main` in CI.

**Stage 1 — fleet setup.** Repos screen gets "Add from GitHub": list the signed-in user's repositories (paginated, searchable, shows private/public and whether the caller workflow exists), multi-select, then open one caller-workflow PR per selected repo with a visible per-repo result. Extend `InitActions`/the caller template with: a weekly `schedule` plus `workflow_dispatch`; a `scanners` input defaulting to `gitleaks,semgrep,osv` (MobSF and `build_apk` off by default because they are slow and cost minutes); and a `runs_on` input so private repositories can target a self-hosted runner. Pin the reusable workflow by commit SHA.
Done when: MockWebServer tests cover pagination, an already-present workflow, a failed PR on one repo not stopping the others, and 401/403/404 handling.

**Stage 2 — findings on the phone.** Read the published `.assay/` output for a repo's output branch through the contents API (the same path Stage 0's console already uses for the index) and add:
- Fleet home: one row per repo with last-run state and time, counts by severity, and the change since the previous complete run.
- Findings list per repo: grouped by severity, then rule; filter by scanner and by "new since last run" (compare fingerprints across the two latest complete runs).
- Finding detail: scanner, rule id, severity, file and line, message as redacted by the engine, first-seen run, and "Open on GitHub" at the audited commit.
- "Hide on this device" with a visible count of hidden items. No engine-level suppression yet.
- "Create issue" is allowed only for non-secret findings, and never for any finding on a public repository's public tracker without a confirmation that states the issue will be public. Gitleaks findings never offer it.
Parse strictly, fail closed on integrity or schema errors exactly as the import path does, and show the engine's own partial/failed states rather than an empty list.
Done when: Robolectric tests cover a 70-finding fixture, a partial run, a tampered index and the new-since-last-run diff; Roborazzi screenshots exist for home, list and detail in light, dark and 200 % font.

**Stage 3 — first run.** A fresh install opens on a three-step path instead of Home: what Assay does (scanners run in your repo's GitHub Actions, results land on a branch, you read them here); connect GitHub (fine-grained PAT, with the exact permissions listed and a link that pre-fills them); pick repositories. "Scan an APK" and the sample project stay reachable from that screen for people who are not ready to connect. Every empty state says what to do next.
Done when: a test proves a fresh install routes to first run and a configured install does not.

**Stage 4 — release lane (WP6 items 1, 3, 5).** TalkBack labels on every control; minified release build signed from environment variables; debug APK on every `main` push and a release APK on tags when secrets exist; `versionName 1.3.0`. Keep WP6's rule that secrets never enter the repo.
Done when: a tagged CI run produces a signed APK when secrets are present and a clear skipped step when they are not.

**Later, in this order:** WP4 (AI layer and proving tests, fake provider on CI), WP5 (candidate approve/reject/apply), engine-level accepted-risk file, a Models screen that points at ASOM rather than bundling a runtime, rooms layout per `04-ROOMS-UX.md`, WP7 CLI tarball.

## 5. Owner checks (add to `docs/VERIFICATION.md`)

1. Install the debug APK on the phone; first-run screen appears.
2. Paste a fine-grained PAT; your login shows.
3. "Add from GitHub" lists your repos; pick two public ones; two PRs appear on GitHub.
4. Merge one PR, tap Run; state moves queued → running → complete.
5. Fleet home shows counts; open the list; open one finding; "Open on GitHub" lands on the right line.
6. Run again; "new since last run" is empty.
7. Rotate, background and return mid-run; state is still correct.
8. Force-stop and reopen; token and repos persist.

## 6. Owner decisions (do not act on these without an answer)

- **D1 application ID.** `dev.assay` versus `com.asystemofcells.assay`. It cannot change after the first public release; Stage 4's release tag waits on it.
- **D2 licence.** Apache-2.0 (current) versus the PolyForm branch `claude/asystemofcells-redesign-s6yv4c`.
- **D3 private repositories.** GitHub-hosted minutes versus a self-hosted runner. Stage 1 supports both; the default for private repos is the owner's call.
- **D4 branch cleanup.** `apk-testbuild`, `agent/*`, `claude/github-storage-cleanup-*`, `claude/repo-status-overview-2c0rgm` and, after Stage 0, `ccr-4d4cf4bc-rvt28h`, `claude/fonebrew-development-clzu43`, `feat/fonebrew-execution-contract`, `design/four-lens-review` are superseded.

## 7. Session protocol

One stage per session, one PR per stage into `main`. Gates: `LANG=C.UTF-8 gradle check --no-daemon` and `gradle -p android-console :app:assembleDebug :app:lintDebug :app:testDebugUnitTest --no-daemon`. Append a row to `docs/STATUS.md` with the ladder level and the CI run URL. Do not stop between stages to ask whether to continue; stop only for a section 6 decision, a new dependency outside the permissive-licence rule, or a gate that fails three times for a reason you cannot explain.

Kickoff: *"Read `docs/EXECUTION_BRIEF.md`, `CLAUDE.md` and `docs/STATUS.md`. Do Stage 0 and open its PR; if CI is green continue to Stage 1."*
