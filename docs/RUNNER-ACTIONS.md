# Hosted runner: GitHub Actions (runner v1)

Status: `verified` on a GitHub-hosted runner by the sample end-to-end run recorded in [STATUS.md](STATUS.md). The self-hosted path is not verified.

[RUNNER-DECISION.md](RUNNER-DECISION.md) requires a one-shot Kotlin/JVM process on an isolated
Linux host. A GitHub-hosted `ubuntu-latest` job is that process: a fresh VM per job, destroyed at
the end. The self-hosted Dell path ([RUNNER-OPERATIONS.md](RUNNER-OPERATIONS.md)) stays valid and
uses the same CLI and artifacts; nothing here assumes it.

## How a caller uses it

```bash
assay init-actions --repo .          # writes .github/workflows/assay.yml
git add .github/workflows/assay.yml && git commit -m "Add Assay audit" && git push
```

The generated workflow is a `workflow_dispatch` caller of
`mbaliga/assay/.github/workflows/assay-audit.yml@<ref>`. (The reusable workflow lives under
`.github/workflows/` because GitHub only resolves reusable workflows from there.) Pin `<ref>` to a
commit SHA; `main` is accepted but unpinned.

Inputs: `output_branch`, `scanners` (subset of `gitleaks,semgrep,osv,mobsf`), `build_apk`,
`target_dir`, `source_ref`, `assay_ref`, `semgrep_config`, `ai` (`off`, `fake`, or `cloud:<anthropic|openai|deepseek|grok|gemini>`; cloud needs the optional `ASSAY_MODEL_KEY` secret and an optional `ai_model`). With AI on, the worst 20 non-secret findings get `evidence/<fingerprint>.explanation.md` under the run, headed by a provenance line so a reader can label it AI-generated. Secret findings are never sent to a model. A missing key or unreachable model skips the pass and never changes the run's completeness.

## Conformance to the runner decision

| Requirement | How the job meets it |
|---|---|
| One-shot process | One job; `assay audit` runs once and exits 0, 2 or 3. |
| Isolated, ephemeral Linux host | Fresh GitHub-hosted VM per job; nothing persists. |
| Immutable source commit | `actions/checkout` at `source_ref`; `assay audit` refuses to run unless `--commit` equals the worktree `HEAD`. |
| Pinned tools | Gitleaks and OSV-Scanner are downloaded by SHA-256; Semgrep by exact version; the tool lock records the SHA-256 of each executable and `ScannerOrchestrator` re-checks digest and reported version before every run. MobSF is pulled by image digest. |
| No inherited shell configuration | Scanner subprocesses start with a cleared environment (`JvmCommandRunner`). |
| Network per step | See below. |
| Credentials only after validation | See below. |
| Cleanup on success, failure, cancel | An `if: always()` step removes the MobSF container, firewall rule, network and secrets; the VM is destroyed regardless. |
| Redacted, validated artifacts only | Output is redacted, scanned twice for secrets, and JSON-Schema validated before it is staged. |

### Network discipline per step

| Step | Network |
|---|---|
| Checkout, tool downloads, `pip install semgrep`, `docker pull` | Open (these are the only places pinned artifacts enter). |
| Target `./gradlew` builds (optional: lockfiles, APK) | Open for dependency resolution. Runs in a separate `build` job with no token permissions, no secrets and no Gradle cache; only lockfiles, the dependency report and APKs go on to the `audit` job, as untrusted files. |
| MobSF analysis | Container alone on an internal container network, which has no route out; no sudo or firewall rule is needed. A relay container (the same pinned image, running only a port forwarder to MobSF) publishes the API on `127.0.0.1` only. The job then tries to open a connection from inside the MobSF container and fails if it succeeds. |
| Gitleaks, Semgrep | Local only (Semgrep uses a pinned local rules file, metrics and version checks off). |
| OSV-Scanner | `--online` is explicit in the workflow because a hosted runner has no preloaded advisory database. This is the one scanner step with outbound access; it sends dependency coordinates to osv.dev. |
| `git push` of `.assay/` | Open to the caller's remote only. |

### Credential handling

The target checkout uses `persist-credentials: false`. The repository token reaches the job only
as an environment variable of the `assay audit` step, is turned into a git `http.extraheader` for
that process's `git` children, and is unset from the shell first. Scanners and MobSF never see it
because the JVM starts them with a cleared environment. The token has `contents: write` only.

## What the hosted runner cannot guarantee

- **Host kernel and hypervisor.** We do not control them. A malicious target could attack the VM;
  the blast radius is one ephemeral VM with a repo-scoped token that exists only in the audit step.
- **The optional APK build runs the target's Gradle build.** That is arbitrary code from the
  scanned repository, on the same VM as the later steps. It runs without credentials and before
  MobSF starts, but it is not sandboxed from the VM. Leave `build_apk` off for repositories you do
  not trust, or build the APK in your own workflow and scan it.
- **MobSF image trust rests on the digest pin.** The pinned digest was read from Docker Hub for tag
  `v4.5.1`; its contents were not independently audited. MobSF is treated as untrusted code.
- **JADX is provisioned by the runner.** MobSF 4.5.1 downloads JADX 1.5.0 at first start; with its network denied the job instead downloads the release zip, checks it against a SHA-256 recorded when it was first fetched (trust on first use, not an independently published digest), and places it where MobSF looks.
- **Semgrep binary integrity.** It is installed by pinned version from PyPI, not by SHA-256 of a
  release artifact, so the lock records the digest of what was installed rather than verifying it
  against an independent value.
- **OSV egress.** See above.
- **Branch protection.** The job can push to the output branch; GitHub branch rules on that branch
  can reject it, which fails the audit.


## Proving a candidate (`prove.yml`, WP4b)

`assay remediate --repo R --source-commit SHA --source-repo owner/repo --assay-output DIR --fingerprint FP --store DIR --ai fake|asom|cloud:<provider>` turns one published, non-secret finding into a `proposed` candidate: the model proposes a patch and a proving test, the engine combines them into the canonical patch on `assay/fix/<id>` and records the candidate. The test's path, class name and proving id come from the finding's fingerprint and the repository's layout, never from the model.

`.github/workflows/prove.yml` then runs, in isolation: the originating scanner on the audited source and on the fix (two `assay-audit.yml` calls with `push: false`), and the proving test twice on each tree with the network off. Dependencies are fetched with the network on only for the audited tree's own build (with the proving test added). The fix tree is never built online: it warms offline from the audited tree's cache, so a proposed fix's build, wrapper or plugins never run with the network on, and a dependency the fix added fails the proof. The proving test must sit where Assay plans it (`src/test/<kotlin|java>/assayproving/` or `tests/proving/`). Everything from the fix (its Gradle or pip set-up and the test) runs as the unprivileged user `assay-test` through `scripts/prove-isolated.sh`: no sudo, a cleared environment, a fresh network namespace for the test (the step fails if the network is reachable), and no write access to the attempts directory or Assay's scripts. The job's own user runs `scripts/prove-run-tests.sh` and records each exit code; CI's `proof-isolation` job runs a test that tries to forge its result and checks that it cannot. The nested workflows are called with `$/` (`$/.github/workflows/prove.yml`, `$/.github/workflows/assay-audit.yml`), which GitHub resolves to the same commit as the calling workflow, so a caller pinned to a commit runs that commit's proof and audit, never `main`. (Checked on GitHub on 2026-12-25 with a probe workflow in this repository: a `$/` call ran the calling commit's file.) `assay prove-assemble` reads the exit codes, the structured JUnit XML (assertion failure vs crash vs skipped vs not run) and the scanner replays, and writes `proof.json`. It decides nothing: `assay candidate-proof` runs `ProofGate` on that file and is the only thing that can record `proof_passed`. A replay that was not COMPLETE can never claim a finding was cleared.

Known limits: Gradle and pytest layouts only; the `unshare` isolation needs a GitHub-hosted (or equivalent) Linux runner with `sudo`.


## The hosted candidate pipeline (`assay-propose.yml`, WP5b)

Console: finding detail, "Propose a fix", confirm. The generated caller's `propose` job calls `assay-propose.yml` with the finding's fingerprint, the output branch and the model (`fake` or `cloud:<provider>`; the cloud key is the repository secret `ASSAY_MODEL_KEY`). The run proposes a patch and a proving test, pushes `assay/fix/<id>`, proves it in isolation (`prove.yml`), records the proof (`candidate-proof`, ProofGate), and publishes the candidate and `console.json` to `assay/candidates`. It needs a COMPLETE audit first (the internal bus `assay/audit` must exist). A fix is proposed only for a Semgrep finding in a Kotlin or Java file of a module without product flavours, where a unit test can prove it; anything else is refused before the model is called. Nothing is approved or applied: a person decides afterwards with `assay-decide.yml`. Try `ai: fake` first: it needs no key and exercises the whole chain with a placeholder patch.

Known limits: fixes are proposed only for Semgrep (code) findings: proving a dependency fix would mean building the AI-written change on the runner before anyone reviewed it; only Gradle and pytest layouts; `prove.yml` is called with `$/` from the same commit as `assay-propose.yml`.
