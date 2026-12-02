# AI layer

AI in Assay is advisory and downstream. It works only on a finding a scanner already reported, and it can
never create a finding, record proof, approve, reject or apply (BUILD-SPEC rules 1-3). If no model is
configured every audit still completes; nothing in the audit imports the AI package.

## What AI may do

| Task | Input | Output | Stored at |
|---|---|---|---|
| `triage` | one finding | exploitability note, optional suggested severity | `.assay/runs/<run>/evidence/<fp>.triage.json` |
| `explain` | one finding | Markdown with three fixed headings | `.assay/runs/<run>/evidence/<fp>.explanation.md` |
| `propose` | one finding + the file it names | a unified diff (a candidate fix) and a proving test | fix branch `assay/fix/<candidate>`; test and plan under `.assay/tests/proving/`; `<fp>.proposal.json` |

The result types (`Triage`, `Explanation`, `PatchProposal`, `ProvingTestSource`) have no field that can hold a `Finding`. `AiCannotOriginateFindingsTest` fails the build if any code outside the scanner normalisers constructs a `Finding`, if an AI result type carries one, or if anything other than `candidate-proof` records proof.

Triage can *raise* severity as a suggestion but the effective severity never goes below the scanner-derived floor (`SeverityPolicy`).

## Providers

`ModelProvider.complete(system, user)` is the only seam. Implementations use `java.net.http` and no vendor SDK:

- `OpenAiCompatProvider`: ASOM at `http://127.0.0.1:11435/v1` (local), OpenAI, DeepSeek, Grok, Gemini's compatible endpoint (cloud).
- `AnthropicProvider`: the Messages API (cloud).
- `FakeProvider`: CI only, `ASSAY_FAKE_MODEL=1` and `--ai fake`. Deterministic and offline; it understands exactly one fix (a hard-coded credential constant) and labels everything `FAKE`.

`--ai off|asom|cloud:<anthropic|openai|deepseek|grok|gemini>|fake`. A cloud key comes from `ASSAY_MODEL_KEY`, the model from `ASSAY_MODEL`; both exist only in the step that asks the model. A key is sent only to its own provider's host (checked on every request), redirects are never followed, responses are size-bounded, errors are typed (`NOT_CONFIGURED`, `NETWORK`, `HTTP`, `INVALID_RESPONSE`, `POLICY`), and there is no retry and no fallback to another provider.

## Provenance

Every AI artifact records `provenance` (`LOCAL`, `CLOUD` or `FAKE`), provider, model, `promptVersion` and the SHA-256 of the prompt, and says in plain words that it is advisory. A candidate's ledger shows who proposed it: `system:assay-ai` for a model, `system:assay-ai-fake` for the CI fake. Prompts are versioned resources under `src/main/resources/prompts/` (`<task>.v1.txt`).

## What a model is shown, and what it may return

- **Secrets are masked.** Only secret *values* are replaced with `{{ASSAY_MASKED_n}}`, so the source stays valid. The model's diff is un-masked locally so it applies to the real file; a diff that writes a placeholder onto an added line is rejected. The SHA-256 hints a leaked-credential test needs are computed by the engine, so the model never sees the secret.
- **Repository text is untrusted.** Finding messages, file contents and diffs are treated as data. Nothing a model returns is executed by the engine, and a candidate still needs passing proof and a person's approval.
- **A diff may only edit the file it was shown**: no creation, deletion, rename, mode change, binary patch, path escape, CI or build file, more than 5 files, or more than 64 KiB. It must also apply to the audited commit.
- **A proving test** is one file (`AssayProvingTest.java` or `assay_proving_test.py`), no network or process use, no secret-shaped literal, and must print the `ASSAY-TEST <provingId> RAN|PASSED|FAILED assertion` protocol.
- **AI text is never rewritten.** The core `Redaction.sanitize` would turn `API_KEY = System.getenv(...)` into `API_KEY=[REDACTED]...` and corrupt code, and the test's digest is part of the candidate's identity. AI output is therefore rejected, not edited, if it contains a secret-shaped *literal* (`Redaction.containsLiteralSecret`).

## Proof

The test is written to `.assay/tests/proving/<provingId>.<ext>` on the output branch, not onto the fix branch: the candidate identity digests the fix branch's canonical diff, which must contain only the fix. `assay-prove.yml` runs it twice on the audited commit (must fail on an assertion) and twice on the fix commit (must pass), in a network-less sandbox that is proven offline first (unprivileged uid, read-only `/tmp` copies, cleared environment), replays the originating scanner on both trees, and passes the results to `prove-record`, which only records them. `candidate-proof` then lets `ProofGate` decide. See [CANDIDATE-LIFECYCLE.md](CANDIDATE-LIFECYCLE.md).

## Limits of this release

- Runners: a plain JVM test (needs only a JDK) and a Python script. A Gradle/JUnit runner is not implemented; JVM repositories get the plain-JVM test, which reads source text. That is a real regression test for hard-coded credentials and similar source patterns, and weak for behavioural bugs.
- Only findings with a file path the repository contains and under 64 KiB can be proposed for.
- The real-model path (cloud or ASOM) is covered by unit tests with a mock HTTP server, not by a run against a live model.
- MobSF findings have no proving-test replay on a hosted runner.


## Known limitation: proof is not weakness-specific

`ProofGate` accepts any test that fails twice before, passes twice after, with a cleared scanner replay. Nothing ties the AI-written assertion to the finding's weakness, so the human approver must read the test source (under `.assay/tests/proving/`) before approving. Candidate workflows are serialised per bus branch by a concurrency group; a stale lease still fails closed.
