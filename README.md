# Assay

Assay is a standalone deterministic security-audit, proof and remediation-control system for Android repositories. It converts scanner evidence into integrity-checked SARIF, publishes a disconnected audit history, verifies proposed fixes, requires explicit human decisions and exposes read-only projections to the Fonebrew constellation.

AI is optional and downstream. It cannot originate findings, record proof, approve candidates, apply fixes or publish audit evidence.

## Quick start (phone): the release check

Assay answers one question per Android app before you ship: **is there anything here that should stop this build?**
Each app gets **Ready**, **Not ready** or **Not checked** (a shape and a word, never colour alone), with the reason.

1. **Install.** Google Play (when published), or the debug APK from the latest run of the **Android console**
   workflow (artifact `assay-android-console-debug`; see "Installing a CI debug build" below).
2. **First run (three screens).** What Assay checks before you release; connect GitHub with a fine-grained token
   (the app opens GitHub's form with the exact permissions chosen); pick your apps. Assay opens one pull request per
   app that adds `.github/workflows/assay.yml`. Review and merge it on GitHub. Not ready to connect? **Explore the
   sample** (a release check of three made-up apps) and **Scan an APK** work without GitHub.
3. **Run the first check.** Tap **Run the first check** (or **Run a release check** later). It runs in the app's
   own GitHub Actions: Gitleaks, Semgrep (49 Android rules: 23 for Kotlin, 11 for Java, 15 for build, manifest and config files) and OSV-Scanner (Gradle dependencies resolved even
   without a lockfile) on the source, MobSF on the release APK built with a throwaway key. About ten minutes.
4. **Read the answer.** On the release check tap **Check my app** (or **Check all apps**). Tap an app for what blocks
   it (SEV1/SEV2), what to review (SEV3/SEV4), accepted risks (who, why, until when) and what could not be checked.
5. **Decide.** Fix what blocks, or open a finding and **Accept this risk**: a pull request that records an expiring
   acceptance with your reason (a committed secret can never be accepted; a low-confidence match can be marked not a secret). Check again before you ship.

Before every release build of your own apps: open Assay, **Check all apps**, ship only what says **Ready**.

A rejected or expired token, a missing permission, a rate limit, GitHub being down or no network each show a plain
message with one way forward; the results already read stay, labelled with when they were read.

**Free and Pro.** Free: one public app in the release check, the sample and Scan an APK. **Assay Pro** (one purchase
through Google Play, `assay_pro`): every app, private repositories and the history of its last 10 checks per app. The app shows
Google Play's own price; there is no server and no subscription.

Developer gates: `LANG=C.UTF-8 gradle check --no-daemon` (engine) and `git submodule update --init && gradle -p
android-console :app:assembleDebug :app:lintDebug :app:testDebugUnitTest :app:verifyRoborazziDebug --no-daemon`
(console). What is verified and what is not: `docs/STATUS.md`. How the verdict is computed: `docs/RELEASE-CHECK.md`.

## Android app: works without GitHub too

- **Explore the sample**: a release check of three made-up apps (Ready, Not ready, Not checked), clearly labelled as a
  sample, and a sample proposed fix with its proof.
- **Scan an APK**: select an APK on the phone for a deterministic, offline package-level quick check (package flags,
  permissions, exported components, signing metadata, native libraries) without uploading the file. It is labelled
  **Local quick check** and is never shown as equivalent to the scanners' release check.
- **Open verified audit**: import the strict JSON projection produced by the trusted Assay runner.

The app declares `INTERNET` (GitHub, only on a tap) and, through the Google Play Billing Library, `BILLING`. No
telemetry. See `docs/ANDROID-CONSOLE.md` for the trust boundary and APK handling rules.

### Installing a CI debug build

GitHub Actions debug APKs use a CI-generated debug signing key. If Android reports a signature conflict while upgrading from an earlier downloaded build, uninstall the earlier Assay debug app and install the new APK again. This limitation applies to CI debug distribution; production distribution requires a stable release-signing key (`docs/RELEASE.md`).

## v1 capabilities

### Deterministic audit engine

- pinned Gitleaks, Semgrep and OSV-Scanner execution;
- executable SHA-256 and reported-version verification;
- MobSF API upload, scan, JSON-report retrieval, cleanup and report normalization;
- immutable MobSF container-image pins and least-privilege container command generation;
- noninteractive execution, Semgrep telemetry disabled and OSV offline by default;
- deterministic multi-scanner SARIF 2.1.0 normalization and merge;
- stable SHA-256 finding identities and versioned severity mapping;
- redaction, staged-bus secret scanning, manifests, gates, size limits and atomic local publication;
- fail-closed bus states, cross-file validation, tamper detection, source-drift rejection and ownership checks.

### Audit publication

- disconnected canonical branch `assay/audit`;
- first audit commit has no source-history parent;
- subsequent audit commits preserve only audit history;
- explicit compare-and-swap `--force-with-lease` publication;
- remote ref verification and stale-lease rejection;
- no worktree checkout or source-branch mutation required for publication.

### Remediation candidates

- immutable candidate identity bound to source, finding, patch and proving test;
- dedicated `assay/fix/<candidate-id>` branches;
- strict JSON persistence, per-candidate locks and optimistic revisions;
- append-only hash-chained lifecycle events;
- exact Git patch, branch, ancestry and clean-worktree checks;
- repeated fail-before/pass-after proof and scanner replay requirements;
- human-only approval and rejection;
- deterministic executor-only application records;
- stale-source transitions instead of silent application;
- no automatic merge path.

### Product and constellation surfaces

- offline Android APK quick check;
- strict read-only console snapshot export and import;
- standalone Android review app under `android-console/`;
- Fonebrew proposal gateway constrained to existing verified findings;
- Orrery health/status projection;
- optional read-only ASOM explanation boundary;
- executable Dell/self-hosted runner preflight and systemd hardening package.

## Product definition and v2 direction

The repository includes a product and experience layer in addition to the implementation contracts:

- a product promise, object model, language and scope;
- provisional personas grounded in the current workflows;
- human role and machine-actor authority boundaries;
- current v1 and target v2 information architecture;
- end-to-end main, failure and recovery journeys;
- a phased v2 roadmap beginning with deployment certification and multi-project visibility.

These documents are product hypotheses until validated through user research. They do not override the normative security and lifecycle contracts.

## Verification

```bash
./scripts/test.sh
# or
gradle check --no-daemon
```

The JVM check runs the core, candidate, persistence, Git-worktree, remote-audit, MobSF, integration and runner-preflight acceptance suites. Separate GitHub workflows exercise real Gitleaks/Semgrep/OSV binaries and build/lint the Android APK.

See `docs/VERIFICATION.md` for the mechanical evidence and the remaining environment-certification boundary.

## Quick start: one command

`assay audit` runs the pinned scanners, builds the fail-closed bundle, and writes **both** trees:
the ratified `.assay/` output Fonebrew Core reads, and Assay's internal trust-engine bus.

```bash
assay audit \
  --repo /path/to/scanned-repo --commit "$(git -C /path/to/scanned-repo rev-parse HEAD)" \
  --remote https://github.com/OWNER/REPO.git --output-branch assay/output \
  --tool-lock tool-lock.json --tools /opt/assay/tools \
  --semgrep-config rules.yml \
  [--scanners gitleaks,semgrep,osv,mobsf] [--apk app.apk --mobsf-image IMAGE@sha256:DIGEST --mobsf-base-uri http://127.0.0.1:8000/api/v1 --mobsf-api-key-file KEYFILE] \
  [--online] [--push]
```

Exit codes: `0` complete, `2` partial (a scanner failed; `completeness=PARTIAL` with an explanation,
internal bus not written), `3` failed. `--push` is off by default. `--ai` accepts only `off` until the
AI layer ships. Output is JSON-Schema-validated against the ratified schemas before it is staged.

## Common CLI flows

### Run a pinned local scanner

```bash
assay run-scanner \
  --scanner gitleaks \
  --tool /opt/assay/tools/gitleaks \
  --tool-lock /opt/assay/tool-lock.json \
  --target /work/source \
  --raw-output /work/evidence/gitleaks.sarif \
  --canonical-output /work/evidence/gitleaks.canonical.sarif
```

### Run MobSF

```bash
assay run-mobsf \
  --base-uri http://127.0.0.1:8000/api/v1 \
  --api-key-file /var/lib/assay/mobsf/api-key \
  --application /work/app.apk \
  --source-root /work/source \
  --version <version> \
  --image <repository>@sha256:<digest> \
  --raw-output /work/evidence/mobsf.json \
  --canonical-output /work/evidence/mobsf.sarif
```

### Publish the audit bus

```bash
assay publish-bus-git \
  --repo /work/source \
  --bus /work/audit \
  --source-commit <source-sha> \
  --expected-remote absent \
  --remote origin
```

Use the last observed `assay/audit` commit instead of `absent` for subsequent publications.

### Candidate lifecycle

```bash
assay candidate-create \
  --store /var/lib/assay/candidates \
  --source-repo owner/repo \
  --source-commit <source-sha> \
  --finding-fingerprint <sha256> \
  --proving-id <pt1-id> \
  --patch-digest <sha256> \
  --test-digest <sha256>

assay candidate-propose \
  --store /var/lib/assay/candidates \
  --candidate <candidate-id> \
  --revision 1 \
  --actor system:assay
```

The remaining `candidate-prepare`, `candidate-proof`, `candidate-approve`, `candidate-reject`, `candidate-apply` and `candidate-stale` commands are documented in `docs/CANDIDATE-LIFECYCLE.md`.

### Console and constellation projections

```bash
assay console-snapshot \
  --bus /var/lib/assay/audit \
  --candidates /var/lib/assay/candidates \
  --expected-source-commit <source-sha> \
  --output /var/lib/assay/status/console.json

assay orrery-status \
  --bus /var/lib/assay/audit \
  --candidates /var/lib/assay/candidates \
  --expected-source-commit <source-sha> \
  --output /var/lib/assay/status/orrery.json
```

### Runner preflight

```bash
assay runner-preflight \
  --work-root /var/lib/assay/work \
  --tool-lock /opt/assay/tool-lock.json \
  --gitleaks /opt/assay/tools/gitleaks \
  --semgrep /opt/assay/tools/semgrep \
  --osv /opt/assay/tools/osv-scanner \
  --git /usr/bin/git \
  --container-runtime /usr/bin/podman
```

## Documentation

### Product and experience

- `docs/PRODUCT-EXPERIENCE.md` — product promise, object model, principles, scope and language
- `docs/PERSONAS-AND-ROLES.md` — provisional personas, permissions and machine actors
- `docs/INFORMATION-ARCHITECTURE.md` — current v1 and target v2 IA
- `docs/USER-JOURNEYS.md` — main, failure and recovery journeys
- `docs/V2-ROADMAP.md` — deployment certification, v2 phases and v3 horizon

### Trust, implementation and operations

- `docs/CONTRACT.md` — normative audit-bus and trust contract
- `docs/THREAT-MODEL.md` — threats and fail-closed controls
- `docs/TOOLCHAIN.md` — scanner pins and execution assumptions
- `docs/CANDIDATE-LIFECYCLE.md` — remediation state machine and CLI
- `docs/INTEGRATIONS.md` — Fonebrew, Orrery and ASOM boundaries
- `docs/RUNNER-OPERATIONS.md` — Dell/self-hosted runner deployment
- `docs/ANDROID-CONSOLE.md` — Android start paths, local APK checks, verified evidence and trust labels
- `docs/VERIFICATION.md` — verified versus environment-certified capabilities

## Certification boundary

The repository can mechanically verify the implementation against local Git remotes, fake MobSF endpoints, real scanner binaries and an Android build environment. It cannot truthfully certify hardware or connected services it cannot access. Final deployment certification therefore requires the actual Dell runner, pinned MobSF image and APK, live repository remote, and installed Fonebrew/Orrery/optional ASOM environments.

Status ceiling: `ready-for-human-review`. Nothing auto-merges.
