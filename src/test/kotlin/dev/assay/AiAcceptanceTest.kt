package dev.assay

import dev.assay.ai.AiAdvisor
import dev.assay.ai.AiCli
import dev.assay.ai.AiException
import dev.assay.ai.AiMeta
import dev.assay.ai.AiProvenance
import dev.assay.ai.Completion
import dev.assay.ai.CompletionParams
import dev.assay.ai.DiffValidator
import dev.assay.ai.FakeProvider
import dev.assay.ai.FindingView
import dev.assay.ai.ModelProvider
import dev.assay.ai.PromptCatalog
import dev.assay.ai.ProvenanceKind
import dev.assay.ai.RunnerKind
import dev.assay.ai.TestSourceValidator
import dev.assay.prove.OutputAmender
import dev.assay.prove.ProveRecord
import dev.assay.prove.ProvingId
import dev.assay.prove.RecordedRun
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * AI layer end to end, with no network: the CI fake model proposes a fix and a proving test for a
 * scanner finding; the test is then REALLY compiled and run before and after the fix; the exit codes
 * go through `prove-record` and `candidate-proof`; and the AI is shown to be unable to approve or
 * record proof. Also covers what a hostile or broken model output can and cannot do.
 */
fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) {
        body()
        passed++
        println("PASS $name")
    }

    val base = Files.createTempDirectory("assay-ai-test-")
    val at = "2026-11-04T01:00:00Z"
    val env = mapOf("ASSAY_FAKE_MODEL" to "1")
    val sampleSource = Files.readString(Path.of("fixtures/sample-repo/app/src/main/java/dev/assaysample/MainActivity.java"))
    val relative = "app/src/main/java/dev/assaysample/MainActivity.java"
    val secretLiteral = Regex("API_KEY = \"([^\"]+)\"").find(sampleSource)!!.groupValues[1]
    val keyLine = sampleSource.lines().indexOfFirst { "API_KEY = \"" in it } + 1

    fun newRepo(name: String): Pair<Path, String> {
        val repo = Files.createDirectories(base.resolve(name))
        git(repo, "init", "-q", "-b", "main")
        Files.createDirectories(repo.resolve(relative).parent)
        Files.writeString(repo.resolve(relative), sampleSource)
        git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "add", "-A")
        git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "init")
        return repo to git(repo, "rev-parse", "HEAD")
    }

    fun newAssayDir(name: String, commit: String): Pair<Path, Finding> {
        val dir = Files.createDirectories(base.resolve(name))
        val finding = Finding(
            scanner = Scanner.GITLEAKS, ruleId = "generic-api-key", message = "Detected a Generic API Key",
            location = Location(relative, keyLine), context = "REDACTED", level = SarifLevel.ERROR,
        )
        AssayOutputWriterV1(dir).write(
            runId = "20261104T010000Z-${commit.take(7)}",
            projectRef = AssayProjectRefV1("https://github.com/octo/sample.git"),
            sourceCommit = commit,
            assayCommitPlaceholder = AssayOutputWriterV1.ASSAY_COMMIT_PLACEHOLDER,
            tool = AssayToolRefV1("assay", "1.1.0"),
            startedAt = Instant.parse(at), finishedAt = Instant.parse(at),
            findings = listOf(finding), completeness = AssayCompletenessV1.COMPLETE,
        )
        return dir to finding
    }

    fun propose(repo: Path, assay: Path, store: Path, finding: Finding, provider: ModelProvider? = null, ai: String = "fake") =
        AiCli.run(
            arrayOf(
                "propose", "--repo", repo.toString(), "--assay-dir", assay.toString(), "--store", store.toString(),
                "--source-repo", "octo/sample", "--finding", finding.fingerprint, "--ai", ai, "--at", at,
            ),
            env, provider,
        )

    // ---- the happy path, end to end -------------------------------------------------------

    val (repo, commit) = newRepo("repo")
    val (assay, finding) = newAssayDir("assay", commit)
    val store = base.resolve("store")
    val prompts = mutableListOf<String>()
    val recording = object : ModelProvider {
        private val inner = FakeProvider()
        override val provenance = inner.provenance
        override fun complete(system: String, user: String, params: CompletionParams): Completion {
            prompts += system + "\n" + user
            return inner.complete(system, user, params)
        }
    }
    propose(repo, assay, store, finding, recording)
    val candidate = CandidateStore(store).list().single()
    val identity = candidate.identity

    test("propose creates an inert candidate on its own fix branch, proposed by the AI actor, not approved") {
        check(candidate.lifecycle == Lifecycle.PROPOSED && candidate.revision == 2)
        check(candidate.events.map { it.actor } == listOf("system:assay", "system:assay-ai-fake")) { candidate.events.map { it.actor }.toString() }
        check(candidate.approval == null && candidate.proofDigest == null)
        check(identity.provingId == ProvingId.of(finding) && identity.fixBranch == "assay/fix/${identity.candidateId}")
        check(git(repo, "rev-parse", "--abbrev-ref", "HEAD") == identity.fixBranch)
        // The fix commit's canonical diff is exactly the digest the candidate is bound to.
        check(CandidateGitWorkspace(repo).verifiedHead(identity) == git(repo, "rev-parse", "HEAD"))
        val fixed = Files.readString(repo.resolve(relative))
        check(secretLiteral !in fixed && "System.getenv(\"API_KEY\")" in fixed) { "the fix did not remove the credential literal" }
    }

    test("the model was never shown the secret, only a masked placeholder") {
        check(prompts.isNotEmpty())
        prompts.forEach { check(secretLiteral !in it) { "a prompt contained the secret" } }
        check(prompts.any { "{{ASSAY_MASKED_1}}" in it })
    }

    test("the proving test and plan land under .assay/tests/proving and carry no secret") {
        val dir = assay.resolve(".assay/tests/proving")
        val testFile = dir.resolve("${identity.provingId}.java")
        check(Files.isRegularFile(testFile) && Files.isRegularFile(dir.resolve("${identity.provingId}.plan.json")))
        check(Fingerprints.sha256(Files.readAllBytes(testFile)) == identity.testDigest)
        Files.walk(assay).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { check(secretLiteral !in Files.readString(it)) { "secret in ${it.fileName}" } }
        }
        val plan = OutputAmender.loadPlans(assay).getValue(identity.provingId)
        check(plan.runner == RunnerKind.PLAIN_JVM && plan.provenance == "FAKE" && plan.promptVersion == "prove.v1")
    }

    test("proving-tests.v1.json is generated from the real candidate and the SARIF and index agree with it") {
        val index = OutputAmender.readIndex(assay)
        check(index.assayCommit == AssayOutputWriterV1.ASSAY_COMMIT_PLACEHOLDER && index.provingTests.count == 1)
        val runDir = assay.resolve(".assay/runs/${index.runId}")
        val sarifText = Files.readString(runDir.resolve("findings.sarif"))
        check(index.findingFiles.single().sha256 == Fingerprints.sha256(sarifText.toByteArray()))
        IntegrationSchemas.validate(IntegrationSchemas.PROVING_TESTS, Files.readString(runDir.resolve("proving-tests.v1.json")))
        val entry = ProvingTestsV1Codec.decode(Files.readString(runDir.resolve("proving-tests.v1.json"))).tests.single()
        check(entry.testId == identity.provingId && entry.status == ProvingTestStatusV1.NOT_RUN && entry.lastRunAtUtc == null)
        check(entry.sourcePath == "tests/proving/${identity.provingId}.java" && entry.testKind == ProvingTestKindV1.REGRESSION)
        check("\"provingTestRef\"" in sarifText && identity.provingId in sarifText)
    }

    test("every AI artifact names its provenance, model and prompt version, and says it is advisory") {
        val evidence = assay.resolve(".assay/runs/${OutputAmender.readIndex(assay).runId}/evidence")
        val proposal = Files.readString(evidence.resolve("${finding.fingerprint}.proposal.json"))
        listOf("\"provenance\": \"FAKE\"", "\"model\": \"assay-fake-1\"", "\"promptVersion\": \"propose.v1\"", "Advisory only").forEach {
            check(it in proposal) { "proposal evidence lacks $it" }
        }
        AiCli.run(arrayOf("explain", "--assay-dir", assay.toString(), "--finding", finding.fingerprint, "--ai", "fake"), env, FakeProvider())
        AiCli.run(arrayOf("triage", "--assay-dir", assay.toString(), "--finding", finding.fingerprint, "--ai", "fake"), env, FakeProvider())
        val explanation = Files.readString(evidence.resolve("${finding.fingerprint}.explanation.md"))
        check("assay-ai-artifact provenance=FAKE" in explanation && "promptVersion=explain.v1" in explanation && "did not create, change or re-score" in explanation)
        val triage = Files.readString(evidence.resolve("${finding.fingerprint}.triage.json"))
        check("\"promptVersion\": \"triage.v1\"" in triage && "\"scannerSeverity\"" in triage)
    }

    // ---- really run the generated test: fail x2 before, pass x2 after --------------------

    val testDir = Files.createDirectories(base.resolve("run"))
    val testSource = assay.resolve(".assay/tests/proving/${identity.provingId}.java")
    Files.copy(testSource, testDir.resolve("AssayProvingTest.java"))
    check(exec(testDir, "javac", "-d", testDir.resolve("out").toString(), "AssayProvingTest.java").first == 0) { "the generated test does not compile" }
    val beforeFile = testDir.resolve("before.java").also { Files.writeString(it, git(repo, "show", "${identity.sourceCommit}:$relative", trim = false)) }
    val afterFile = repo.resolve(relative)
    fun runTest(file: Path): RecordedRun {
        val (code, out) = exec(testDir, "java", "-cp", testDir.resolve("out").toString(), "AssayProvingTest", file.toString())
        return RecordedRun(code, out)
    }
    val before = listOf(runTest(beforeFile), runTest(beforeFile))
    val after = listOf(runTest(afterFile), runTest(afterFile))

    test("the real test fails twice on the original code and passes twice on the fix, by exit code") {
        check(before.all { it.exitCode == 1 && "FAILED assertion" in it.output }) { before.toString() }
        check(after.all { it.exitCode == 0 && "PASSED" in it.output }) { after.toString() }
    }

    val record = CandidateStore(store).list().single()
    val fixCommit = git(repo, "rev-parse", "HEAD")
    val findings = Sarif.decodeCanonical(Files.readString(assay.resolve(".assay/runs/${OutputAmender.readIndex(assay).runId}/findings.sarif")))
    fun proofFile(name: String, afterRuns: List<RecordedRun>, replayAfter: List<Finding>): Path {
        val evidence = ProveRecord.build(
            record, RunnerKind.PLAIN_JVM, Files.readAllBytes(testSource), fixCommit, before, afterRuns,
            replayBefore = findings, replayAfter = replayAfter,
            scannerConfigDigest = Fingerprints.sha256(ByteArray(0)), toolchain = "javac+java 17; gitleaks 8.30.1",
        )
        return base.resolve(name).also { Files.writeString(it, ProofCodec.encode(evidence)) }
    }

    test("a proof where the test still fails after the fix is rejected by the gate and changes nothing") {
        val bad = proofFile("bad-proof.json", before, replayAfter = emptyList())
        val failure = runCatching {
            CandidateCli.run(arrayOf("candidate-proof", "--store", store.toString(), "--candidate", identity.candidateId, "--revision", "2", "--repo", repo.toString(), "--proof", bad.toString(), "--at", at))
        }.exceptionOrNull()
        check(failure != null) { "the gate must reject it" }
        check(CandidateStore(store).read(identity.candidateId).revision == 2)
    }

    test("a proof of the wrong test is rejected: the executed test must be the candidate's") {
        val failure = runCatching {
            ProveRecord.build(
                record, RunnerKind.PLAIN_JVM, "something else".toByteArray(), fixCommit, before, after,
                findings, emptyList(), Fingerprints.sha256(ByteArray(0)), "x",
            )
        }.exceptionOrNull()
        check(failure != null && failure.message!!.contains("not the candidate's proving test"))
    }

    test("recorded exit codes pass the proof gate and candidate-proof moves the candidate to proof_passed") {
        val good = proofFile("good-proof.json", after, replayAfter = emptyList())
        CandidateCli.run(arrayOf("candidate-proof", "--store", store.toString(), "--candidate", identity.candidateId, "--revision", "2", "--repo", repo.toString(), "--proof", good.toString(), "--at", at))
        val proved = CandidateStore(store).read(identity.candidateId)
        check(proved.lifecycle == Lifecycle.PROOF_PASSED && proved.events.last().actor == "system:proof-runner")
    }

    test("proving-refresh then reports the test as PASSING with a real last-run time") {
        AiCli.run(arrayOf("proving-refresh", "--assay-dir", assay.toString(), "--store", store.toString(), "--at", at), env)
        val index = OutputAmender.readIndex(assay)
        val entry = ProvingTestsV1Codec.decode(Files.readString(assay.resolve(".assay/runs/${index.runId}/proving-tests.v1.json"))).tests.single()
        check(entry.status == ProvingTestStatusV1.PASSING && entry.lastRunAtUtc != null)
        IntegrationSchemas.validate(IntegrationSchemas.ASSAY_INDEX, Files.readString(assay.resolve(".assay/assay-index.v1.json")))
    }

    test("the AI actor cannot record proof, approve or apply; only a human can approve") {
        val proved = CandidateStore(store).read(identity.candidateId)
        val ledger = CandidateLedger.restore(proved)
        listOf("system:assay-ai", "system:assay-ai-fake", "human").forEach { actor ->
            check(runCatching { ledger.approve(proved.revision, actor, Instant.parse(at)) }.isFailure) { "$actor approved" }
        }
        check(runCatching { ledger.recordProof(proved.revision, "system:assay-ai", Instant.parse(at), "a".repeat(64), true) }.isFailure)
        check(runCatching { ledger.apply(proved.revision, "system:assay-ai", Instant.parse(at), identity.sourceCommit, fixCommit, identity.fixBranch) }.isFailure)
    }

    // ---- hostile or broken model output ---------------------------------------------------

    val view = FindingView.of(finding)
    fun scripted(vararg replies: String) = object : ModelProvider {
        private var next = 0
        override val provenance = AiProvenance(ProvenanceKind.CLOUD, "scripted", "scripted-1")
        override fun complete(system: String, user: String, params: CompletionParams) =
            Completion(replies[next++ % replies.size], provenance)
    }
    fun rejected(kind: AiException.Kind, body: () -> Unit) {
        val failure = runCatching(body).exceptionOrNull()
        check(failure is AiException && failure.kind == kind) { "expected $kind, got $failure" }
    }
    val shown = mapOf(relative to "line one\nline two\nline three\n")
    fun diff(header: String, hunk: String = "@@ -1,1 +1,1 @@\n-line one\n+line 1\n") = "$header\n$hunk"

    test("DiffValidator accepts an in-place edit and rejects creation, deletion, renames, escapes, CI files and unseen files") {
        check(DiffValidator.validate(diff("diff --git a/$relative b/$relative\n--- a/$relative\n+++ b/$relative"), shown.keys) == listOf(relative))
        val bad = listOf(
            "diff --git a/$relative b/$relative\nnew file mode 100644\n--- /dev/null\n+++ b/$relative",
            "diff --git a/$relative b/$relative\ndeleted file mode 100644\n--- a/$relative\n+++ /dev/null",
            "diff --git a/$relative b/other.java\nrename from $relative\nrename to other.java\n--- a/$relative\n+++ b/other.java",
            "diff --git a/../x b/../x\n--- a/../x\n+++ b/../x",
            "diff --git a/.github/workflows/x.yml b/.github/workflows/x.yml\n--- a/.github/workflows/x.yml\n+++ b/.github/workflows/x.yml",
            "diff --git a/app/build.gradle b/app/build.gradle\n--- a/app/build.gradle\n+++ b/app/build.gradle",
            "diff --git a/unseen.java b/unseen.java\n--- a/unseen.java\n+++ b/unseen.java",
        )
        bad.forEach { header -> rejected(AiException.Kind.INVALID_RESPONSE) { DiffValidator.validate(diff(header), shown.keys) } }
        rejected(AiException.Kind.INVALID_RESPONSE) { DiffValidator.validate("", shown.keys) }
        rejected(AiException.Kind.INVALID_RESPONSE) { DiffValidator.validate("not a diff at all", shown.keys) }
    }

    test("TestSourceValidator rejects a generated test that uses the network, runs processes, or embeds a secret") {
        val id = identity.provingId
        val ok = "public class AssayProvingTest { void m() { System.out.println(\"ASSAY-TEST $id RAN\"); } }"
        TestSourceValidator.validate(RunnerKind.PLAIN_JVM, "AssayProvingTest.java", ok, id)
        listOf(
            ok.replace("void m()", "void m() { new java.net.URL(\"http://x\"); }"),
            ok.replace("void m()", "void m() { new ProcessBuilder(\"ls\"); }"),
            ok.replace("RAN", "RAN\"); String API_KEY = \"abcdefgh12345678"),
            ok.replace(id, "pt1-other"),
            ok.replace("class AssayProvingTest", "class Other"),
        ).forEach { source -> rejected(AiException.Kind.INVALID_RESPONSE) { TestSourceValidator.validate(RunnerKind.PLAIN_JVM, "AssayProvingTest.java", source, id) } }
        rejected(AiException.Kind.INVALID_RESPONSE) { TestSourceValidator.validate(RunnerKind.PLAIN_JVM, "Evil.java", ok, id) }
    }

    test("triage can raise but never lower the scanner severity floor") {
        val floor = view.severity
        val lower = Severity.entries.first { it.ordinal > floor.ordinal }
        val lowered = AiAdvisor(scripted("""{"exploitability":"low","note":"fine","suggestedSeverity":"${lower.name}"}""")).triage(view)
        check(lowered.effectiveSeverity == floor && lowered.suggestedSeverity == lower)
        val higher = Severity.entries.firstOrNull { it.ordinal < floor.ordinal }
        if (higher != null) check(AiAdvisor(scripted("""{"exploitability":"high","note":"x","suggestedSeverity":"${higher.name}"}""")).triage(view).effectiveSeverity == higher)
    }

    test("malformed, empty, secret-bearing and non-applying model output fail with typed errors and never retry") {
        rejected(AiException.Kind.INVALID_RESPONSE) { AiAdvisor(scripted("sorry, I cannot help")).triage(view) }
        rejected(AiException.Kind.INVALID_RESPONSE) { AiAdvisor(scripted("""{"exploitability":"critical","note":"x"}""")).triage(view) }
        rejected(AiException.Kind.INVALID_RESPONSE) { AiAdvisor(scripted("no headings here")).explain(view) }
        rejected(AiException.Kind.POLICY) { AiAdvisor(scripted("## What this is\ntoken = ghp_abcdefghijklmnopqrstuvwxyz0123456789")).explain(view) }
        rejected(AiException.Kind.INVALID_RESPONSE) { AiAdvisor(scripted("""{"rationale":"x","diff":""}""")).proposePatch(view, shown) }
        // A diff that is well formed but does not apply must leave the repository exactly as it was.
        val (repo2, commit2) = newRepo("repo2")
        val (assay2, finding2) = newAssayDir("assay2", commit2)
        val bogus = Json.stringify(
            Json.obj(
                "rationale" to Json.str("x"),
                "diff" to Json.str("diff --git a/$relative b/$relative\n--- a/$relative\n+++ b/$relative\n@@ -1,1 +1,1 @@\n-this line does not exist\n+x\n"),
            ),
        )
        rejected(AiException.Kind.INVALID_RESPONSE) { propose(repo2, assay2, base.resolve("store2"), finding2, scripted(bogus)) }
        check(git(repo2, "status", "--porcelain").isBlank() && git(repo2, "rev-parse", "--abbrev-ref", "HEAD") == "main")
        check(CandidateStore(base.resolve("store2")).list().isEmpty()) { "a rejected proposal must not leave a candidate" }
    }

    test("a diff that writes a masked secret back onto an added line is rejected") {
        val (repo3, commit3) = newRepo("repo3")
        val (assay3, finding3) = newAssayDir("assay3", commit3)
        val keep = Json.stringify(
            Json.obj(
                "rationale" to Json.str("x"),
                "diff" to Json.str("diff --git a/$relative b/$relative\n--- a/$relative\n+++ b/$relative\n@@ -1,1 +1,1 @@\n-package dev.assaysample;\n+String K = \"{{ASSAY_MASKED_1}}\";\n"),
            ),
        )
        rejected(AiException.Kind.INVALID_RESPONSE) { propose(repo3, assay3, base.resolve("store3"), finding3, scripted(keep)) }
        check(git(repo3, "status", "--porcelain").isBlank())
    }

    test("--ai off cannot propose, and EXPLOIT_POC is refused for a secret finding") {
        val (repo4, commit4) = newRepo("repo4")
        val (assay4, finding4) = newAssayDir("assay4", commit4)
        rejected(AiException.Kind.NOT_CONFIGURED) { propose(repo4, assay4, base.resolve("store4"), finding4, null, ai = "off") }
        val failure = runCatching {
            AiCli.run(
                arrayOf("propose", "--repo", repo4.toString(), "--assay-dir", assay4.toString(), "--store", base.resolve("store4").toString(),
                    "--source-repo", "octo/sample", "--finding", finding4.fingerprint, "--ai", "fake", "--test-kind", "EXPLOIT_POC"),
                env, FakeProvider(),
            )
        }.exceptionOrNull()
        check(failure != null && failure.message!!.contains("EXPLOIT_POC"))
    }

    test("the work tree must be at the audited commit and clean") {
        val (repo5, commit5) = newRepo("repo5")
        val (assay5, finding5) = newAssayDir("assay5", commit5)
        Files.writeString(repo5.resolve("dirty.txt"), "x")
        check(runCatching { propose(repo5, assay5, base.resolve("store5"), finding5, FakeProvider()) }.exceptionOrNull()?.message?.contains("clean") == true)
        Files.delete(repo5.resolve("dirty.txt"))
        git(repo5, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "--allow-empty", "-m", "later")
        check(runCatching { propose(repo5, assay5, base.resolve("store5"), finding5, FakeProvider()) }.exceptionOrNull()?.message?.contains("audit was for") == true)
    }

    test("prompts are versioned resources with a stable hash") {
        listOf("triage", "explain", "propose", "prove").forEach { name ->
            val prompt = PromptCatalog.load(name)
            check(prompt.version == "$name.v1" && prompt.system.startsWith("TASK: $name") && "{{input}}" in prompt.userTemplate)
            check(prompt.sha256 == PromptCatalog.load(name).sha256)
        }
        check(AiMeta(AiProvenance(ProvenanceKind.LOCAL, "asom", "m"), "x", "y").provenance.kind == ProvenanceKind.LOCAL)
    }

    test("publish-output-git refuses typed-in proving tests unless --legacy is passed") {
        val sarif = assay.resolve(".assay/runs/${OutputAmender.readIndex(assay).runId}/findings.sarif")
        val failure = runCatching {
            AssayOutputCli.run(
                arrayOf(
                    "publish-output-git", "--run-id", "r1", "--source-commit", "a".repeat(40), "--findings-sarif", sarif.toString(),
                    "--proving-test", "t1|findings.sarif#/runs/0/results/0|REGRESSION|tests/proving/t1.java|PASSING|2026-11-04T01:00:00Z",
                ),
            )
        }.exceptionOrNull()
        check(failure != null && failure.message!!.contains("legacy-only")) { "got $failure" }
    }

    // ---- review fixes ---------------------------------------------------------------------

    fun assayDirFor(name: String, commit: String, file: String, line: Int): Pair<Path, Finding> {
        val dir = Files.createDirectories(base.resolve(name))
        val f = Finding(
            scanner = Scanner.GITLEAKS, ruleId = "generic-api-key", message = "Detected a Generic API Key",
            location = Location(file, line), context = "REDACTED", level = SarifLevel.ERROR,
        )
        AssayOutputWriterV1(dir).write(
            runId = "20261104T010000Z-${commit.take(7)}",
            projectRef = AssayProjectRefV1("https://github.com/octo/sample.git"),
            sourceCommit = commit, assayCommitPlaceholder = AssayOutputWriterV1.ASSAY_COMMIT_PLACEHOLDER,
            tool = AssayToolRefV1("assay", "1.1.0"), startedAt = Instant.parse(at), finishedAt = Instant.parse(at),
            findings = listOf(f), completeness = AssayCompletenessV1.COMPLETE,
        )
        return dir to f
    }
    fun commitAll(repo: Path) {
        git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "add", "-A")
        git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "init")
    }
    fun cloudKind(inner: ModelProvider, log: MutableList<String>) = object : ModelProvider {
        override val provenance = AiProvenance(ProvenanceKind.CLOUD, "scripted-cloud", "scripted-1")
        override fun complete(system: String, user: String, params: CompletionParams): Completion {
            log += system + "\n" + user
            return Completion(inner.complete(system, user, params).text, provenance)
        }
    }

    test("a removed line that starts with '-- ' is a content line, not a file header; hunk counts are enforced") {
        val sql = mapOf("q.sql" to "-- old comment\nSELECT 1;\n")
        val ok = "diff --git a/q.sql b/q.sql\n--- a/q.sql\n+++ b/q.sql\n@@ -1,2 +1,1 @@\n--- old comment\n SELECT 1;\n"
        check(DiffValidator.validate(ok, sql.keys) == listOf("q.sql"))
        val tooMany = "diff --git a/q.sql b/q.sql\n--- a/q.sql\n+++ b/q.sql\n@@ -1,1 +1,1 @@\n-one\n-two\n+x\n"
        rejected(AiException.Kind.INVALID_RESPONSE) { DiffValidator.validate(tooMany, sql.keys) }
        val tooFew = "diff --git a/q.sql b/q.sql\n--- a/q.sql\n+++ b/q.sql\n@@ -1,3 +1,3 @@\n-one\n+x\n"
        rejected(AiException.Kind.INVALID_RESPONSE) { DiffValidator.validate(tooFew, sql.keys) }
    }

    test("an added line starting with '++' that carries a masked placeholder is still rejected") {
        val (repo6, commit6) = newRepo("repo6")
        val (assay6, finding6) = newAssayDir("assay6", commit6)
        val sneaky = Json.stringify(
            Json.obj(
                "rationale" to Json.str("x"),
                "diff" to Json.str("diff --git a/$relative b/$relative\n--- a/$relative\n+++ b/$relative\n@@ -1,1 +1,1 @@\n-package dev.assaysample;\n+++x = \"{{ASSAY_MASKED_1}}\";\n"),
            ),
        )
        rejected(AiException.Kind.INVALID_RESPONSE) { propose(repo6, assay6, base.resolve("store6"), finding6, scripted(sneaky)) }
        check(git(repo6, "status", "--porcelain").isBlank())
    }

    test("a path that goes through a symlinked directory is refused, never read") {
        val outside = Files.createDirectories(base.resolve("outside"))
        Files.writeString(outside.resolve("x.java"), "class X { String K = \"ordinary text\"; }\n")
        val repo7 = Files.createDirectories(base.resolve("repo7"))
        git(repo7, "init", "-q", "-b", "main")
        Files.createSymbolicLink(repo7.resolve("link"), outside)
        Files.writeString(repo7.resolve("README.md"), "x")
        commitAll(repo7)
        val (assay7, finding7) = assayDirFor("assay7", git(repo7, "rev-parse", "HEAD"), "link/x.java", 1)
        val failure = runCatching { propose(repo7, assay7, base.resolve("store7"), finding7, FakeProvider()) }.exceptionOrNull()
        check(failure != null && failure.message!!.contains("symlink")) { "got $failure" }
    }

    test("a secret Redaction does not recognise is still masked from a cloud model, and the test gets its hash") {
        val repo8 = Files.createDirectories(base.resolve("repo8"))
        git(repo8, "init", "-q", "-b", "main")
        val file = "app/Billing.java"
        Files.createDirectories(repo8.resolve("app"))
        val leaked = "sk_live_51HabcdefGHIJKLMNOP"
        Files.writeString(repo8.resolve(file), "package app;\n\npublic class Billing {\n    private static final String STRIPE_KEY = \"$leaked\";\n    int other = 1;\n}\n")
        commitAll(repo8)
        val (assay8, finding8) = assayDirFor("assay8", git(repo8, "rev-parse", "HEAD"), file, 4)
        val log = mutableListOf<String>()
        propose(repo8, assay8, base.resolve("store8"), finding8, cloudKind(FakeProvider(), log))
        check(log.isNotEmpty() && log.none { leaked in it }) { "the leaked value reached the cloud provider" }
        check(leaked !in Files.readString(repo8.resolve(file)))
        val generated = Files.readString(assay8.resolve(".assay/tests/proving/${ProvingId.of(finding8)}.java"))
        check(Fingerprints.sha256(leaked.toByteArray()) in generated) { "the engine-computed hash is in the test" }
        check(leaked !in generated)
        // A secret finding whose line has nothing the engine can isolate is not sent to a cloud provider at all.
        val repo9 = Files.createDirectories(base.resolve("repo9"))
        git(repo9, "init", "-q", "-b", "main")
        Files.writeString(repo9.resolve("A.java"), "class A {\n    int x = 5;\n}\n")
        commitAll(repo9)
        val (assay9, finding9) = assayDirFor("assay9", git(repo9, "rev-parse", "HEAD"), "A.java", 2)
        val sent = mutableListOf<String>()
        rejected(AiException.Kind.POLICY) { propose(repo9, assay9, base.resolve("store9"), finding9, cloudKind(FakeProvider(), sent)) }
        check(sent.isEmpty()) { "nothing may be sent when the value cannot be isolated" }
    }

    test("a failing commit leaves no candidate, no fix branch, and the repository as it was") {
        val (repo10, commit10) = newRepo("repo10")
        val (assay10, finding10) = newAssayDir("assay10", commit10)
        val hook = repo10.resolve(".git/hooks/pre-commit")
        Files.writeString(hook, "#!/bin/sh\nexit 1\n")
        hook.toFile().setExecutable(true)
        check(runCatching { propose(repo10, assay10, base.resolve("store10"), finding10, FakeProvider()) }.isFailure)
        check(CandidateStore(base.resolve("store10")).list().isEmpty()) { "no candidate may be recorded for a fix that does not exist" }
        check(git(repo10, "branch", "--list", "assay/fix/*").isBlank())
        check(git(repo10, "rev-parse", "--abbrev-ref", "HEAD") == "main" && git(repo10, "status", "--porcelain").isBlank())
    }

    test("--scan-dir: finding paths are relative to the scanned directory, diffs and git use root-relative paths") {
        val repo11 = Files.createDirectories(base.resolve("repo11"))
        git(repo11, "init", "-q", "-b", "main")
        val mono = "mono/$relative"
        Files.createDirectories(repo11.resolve(mono).parent)
        Files.writeString(repo11.resolve(mono), sampleSource)
        commitAll(repo11)
        val (assay11, finding11) = assayDirFor("assay11", git(repo11, "rev-parse", "HEAD"), relative, keyLine)
        AiCli.run(
            arrayOf(
                "propose", "--repo", repo11.toString(), "--assay-dir", assay11.toString(), "--store", base.resolve("store11").toString(),
                "--source-repo", "octo/sample", "--scan-dir", "mono", "--finding", finding11.fingerprint, "--ai", "fake", "--at", at,
            ),
            env, FakeProvider(),
        )
        val record11 = CandidateStore(base.resolve("store11")).list().single()
        check(secretLiteral !in Files.readString(repo11.resolve(mono)))
        check(CandidateGitWorkspace(repo11).verifiedHead(record11.identity).isNotBlank())
        check(OutputAmender.loadPlans(assay11).getValue(record11.identity.provingId).targetFiles == listOf(relative))
        check(runCatching {
            AiCli.run(arrayOf("propose", "--repo", repo11.toString(), "--assay-dir", assay11.toString(), "--store", base.resolve("s12").toString(),
                "--source-repo", "octo/sample", "--scan-dir", "../x", "--finding", finding11.fingerprint, "--ai", "fake"), env, FakeProvider())
        }.exceptionOrNull()?.message?.contains("--scan-dir") == true)
    }

    test("refreshing with no entries drops a stale provingTestRef from the SARIF") {
        OutputAmender.refreshProving(assay, emptyList())
        val run = assay.resolve(".assay/runs/${OutputAmender.readIndex(assay).runId}")
        check("\"provingTestRef\"" !in Files.readString(run.resolve("findings.sarif")))
        check(OutputAmender.readIndex(assay).provingTests.count == 0)
    }

    println("$passed AI assertions passed")
}

private fun git(dir: Path, vararg args: String, trim: Boolean = true): String {
    val (code, out) = exec(dir, "git", "-C", dir.toString(), *args)
    check(code == 0) { "git ${args.toList()} failed: $out" }
    return if (trim) out.trim() else out
}

private fun exec(dir: Path, vararg command: String): Pair<Int, String> {
    val process = ProcessBuilder(*command).directory(dir.toFile()).redirectErrorStream(true).start()
    val output = process.inputStream.use { it.readAllBytes() }.toString(Charsets.UTF_8)
    check(process.waitFor(120, TimeUnit.SECONDS)) { "${command.toList()} timed out" }
    return process.exitValue() to output
}
