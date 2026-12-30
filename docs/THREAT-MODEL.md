# Assay v1 threat model

## Trust boundaries

The audited repository, scanner binaries and containers, scanner configuration and rule packs, AI adapter, runner host, SSH transport, GitHub credential, repository bus, and every bus consumer are separate trust boundaries.

## Execution

Assay assumes every audited repository is malicious. Scanner and build execution must occur in an ephemeral unprivileged outer sandbox with no host SSH agent, Docker socket, home directory, cloud credentials, or network by default. The Kotlin core does not execute repository build scripts. A production runner introduces a scoped push credential only after evidence validation.

**Limit: the build's own output is believed.** The release APK, the dependency lockfiles and the Gradle dependency report come from the target's build, which runs the repository's own build scripts and plugins in a separate job with no write token. That job cannot touch the audit, its token or the published result, but what it hands over is what Assay checks: a build script or Gradle plugin written to lie (a made-up lockfile, an APK built from other code) can hide a dependency or code from the APK and dependency passes. The source passes (Gitleaks, Semgrep, OSV on committed lockfiles) read the repository itself and are not affected. Assay protects a developer from their own mistakes and from what a dependency's code does at run time, not from a build pipeline that is itself compromised.

A tool-lock claim is not sufficient by itself. Local scanner execution verifies the executable SHA-256 and probes the scanner-reported version before scanning. Semgrep uses a pinned local rule configuration with metrics and version checks disabled. OSV is offline by default. MobSF must be pinned by immutable image digest and isolated as untrusted execution.

## Journeys

- Maestro flows can run JavaScript (`runScript`, `evalScript`); a repository's flows are as trusted as its code. They run only in the CI job or on the device host, never in the Assay core process, and the app under test is built in a separate job.
- Maestro's analytics, update check and error reporting are disabled for every call and its API is pointed at a closed local port (docs/JOURNEYS.md).
- Device serials never enter a published report; Maestro's raw logs, which can name the device, stay in workflow artifacts.

## Evidence

Scanner output, deleted patch lines, logs, snippets, and model prompts may contain credentials or host paths. Reports are redacted immediately after capture and rewritten in redacted form. Publication performs a second secret scan over the complete staged bus. Raw unredacted evidence must not be committed to the public audit branch.

The bus is hostile input to every reader. Readers reject unsupported schemas, source-repository or source-commit mismatches, traversal, absolute paths, symlinks, missing or extra files, digest mismatch, forged summaries, contradictory gates, stale evidence, failed runs, and size-limit violations. `Unavailable` and `Invalid` never mean zero findings.

## AI and fixes

AI receives immutable deterministic finding views and cannot construct findings. Proposed patches remain inert until repeated mechanical proof passes and a human approves a dedicated fix branch. Rejection commits nothing. Nothing auto-merges.
