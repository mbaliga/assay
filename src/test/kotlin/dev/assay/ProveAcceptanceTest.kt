package dev.assay

import dev.assay.ai.AiAssistant
import dev.assay.ai.AiException
import dev.assay.ai.AiRefusal
import dev.assay.ai.Completion
import dev.assay.ai.FakeProvider
import dev.assay.ai.ModelProvider
import dev.assay.ai.Provenance
import dev.assay.ai.ProviderKind
import dev.assay.prove.JUnitResults
import dev.assay.prove.ProofAssembler
import dev.assay.prove.ProvingIds
import dev.assay.prove.ProvingUnsupported
import dev.assay.prove.Remediate
import dev.assay.prove.TestTargets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** The proving pipeline: structured results in, evidence out, and the gate (not this code) decides. */
fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) {
        body()
        passed++
        println("PASS $name")
    }
    fun fails(body: () -> Unit) = runCatching(body).isFailure
    val base = Files.createTempDirectory("assay-prove-test-")
    var counter = 0
    fun dir(name: String): Path = Files.createDirectories(base.resolve("$name-${counter++}"))

    val fp = "c".repeat(64)
    val named = "assayproving.ProvingTest${fp.take(16)}"

    fun xml(testName: String, status: String, type: String = "java.lang.AssertionError", time: String = "0.01"): String {
        val inner = when (status) {
            "assertion" -> "<failure message=\"expected\" type=\"$type\">stack</failure>"
            "error" -> "<error message=\"boom\" type=\"$type\">stack</error>"
            "skipped" -> "<skipped/>"
            else -> ""
        }
        return "<?xml version=\"1.0\"?><testsuite name=\"$testName\" tests=\"1\"><testcase classname=\"$testName\" name=\"t\" time=\"$time\">$inner</testcase></testsuite>"
    }
    fun attempt(root: Path, phase: String, n: Int, exit: Int, xmlText: String?) {
        val d = Files.createDirectories(root.resolve("$phase-$n/junit"))
        Files.writeString(d.parent.resolve("exit"), "$exit\n")
        if (xmlText != null) Files.writeString(d.resolve("TEST.xml"), xmlText)
    }

    test("results are read from structured XML: assertion vs crash vs skipped vs not run, with stable digests") {
        fun analyze(text: String?): TestOutcome4 {
            val d = dir("junit")
            if (text != null) Files.writeString(d.resolve("a.xml"), text)
            val o = JUnitResults.analyze(d, named)
            return TestOutcome4(o.namedTestRan, o.assertionFailure, o.resultDigest)
        }
        val assertion = analyze(xml(named, "assertion"))
        check(assertion.ran && assertion.assertion)
        check(analyze(xml(named, "assertion", "org.opentest4j.AssertionFailedError")).assertion)
        val crash = analyze(xml(named, "error", "java.lang.IllegalStateException"))
        check(crash.ran && !crash.assertion) { "a crash is not an assertion failure" }
        check(analyze(xml(named, "failure-other-type").replace("<testcase", "<testcase")).let { it.ran && !it.assertion })
        check(!analyze(xml(named, "skipped")).ran) { "a skipped test did not run" }
        check(!analyze(xml("some.OtherTest", "assertion")).ran) { "another class's result is not the named test" }
        check(!analyze(null).ran)
        val pass = analyze(xml(named, "pass"))
        check(pass.ran && !pass.assertion)
        // Timings do not change the digest; a different outcome does.
        check(analyze(xml(named, "pass", time = "9.99")).digest == pass.digest)
        check(pass.digest != assertion.digest)
    }

    test("result XML with a DTD or external entity is rejected") {
        val d = dir("xxe")
        Files.writeString(d.resolve("a.xml"), "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><testsuite>&e;</testsuite>")
        check(fails { JUnitResults.analyze(d, named) })
    }

    test("proving ids and test layouts come from the finding, never from the model") {
        check(ProvingIds.derive("semgrep", "assay.android.webview-javascript-enabled", fp) == "pt1-semgrep-assay-android-webview-javascript-enab-cccccccccccccccc" ||
            ProvingIds.derive("semgrep", "assay.android.webview-javascript-enabled", fp).matches(ContractValidator.PROVING_ID))
        check(ProvingIds.derive("osv", "CVE-2019-12086", fp).matches(ContractValidator.PROVING_ID))
        check(ProvingIds.derive("osv", "!!!", fp).startsWith("pt1-osv-rule-"))
        check(fails { ProvingIds.derive("osv", "r", "short") })

        val android = dir("android")
        Files.writeString(android.resolve("settings.gradle.kts"), "include(\":app\")\n")
        Files.createDirectories(android.resolve("app"))
        Files.writeString(android.resolve("app/build.gradle.kts"), "plugins { id(\"com.android.application\") }\n")
        val a = TestTargets.detect(android, "app/src/main/kotlin/Web.kt", fp)
        check(a.testPath == "app/src/test/kotlin/assayproving/ProvingTest${fp.take(16)}.kt" && a.testName == named) { a.testPath }
        check(a.command.take(2) == listOf("./gradlew", ":app:testDebugUnitTest") && "--offline" in a.command)
        check(a.junitDir == "app/build/test-results/testDebugUnitTest")
        val jvm = dir("jvm")
        Files.writeString(jvm.resolve("settings.gradle.kts"), "include(\":lib\")\n")
        Files.createDirectories(jvm.resolve("lib"))
        Files.writeString(jvm.resolve("lib/build.gradle.kts"), "plugins { kotlin(\"jvm\") }\n")
        check(TestTargets.detect(jvm, "lib/src/main/java/A.java", fp).let { it.language == "java" && it.command[1] == ":lib:test" })
        val py = TestTargets.detect(dir("py"), "svc/app.py", fp)
        check(py.language == "python" && py.testPath == "tests/proving/test_${fp.take(16)}.py" && py.junitDir == "junit")
        check(runCatching { TestTargets.detect(dir("go"), "main.go", fp) }.exceptionOrNull() is ProvingUnsupported)
    }

    // ---- scanner replay trees ----
    fun audit(fingerprints: List<String>, completeness: String = "COMPLETE", tamper: Boolean = false, files: Map<String, String> = emptyMap()): Path {
        val root = dir("audit")
        val runDir = Files.createDirectories(root.resolve(".assay/runs/run-1"))
        val results = fingerprints.joinToString(",") {
            val file = files[it] ?: "src/${it.take(8)}.kt"
            """{"ruleId":"r","locations":[{"physicalLocation":{"artifactLocation":{"uri":"$file"}}}],"partialFingerprints":{"assayFingerprint/v1":"$it"}}"""
        }
        val sarif = """{"version":"2.1.0","runs":[{"results":[$results]}]}"""
        Files.writeString(runDir.resolve("findings.sarif"), sarif)
        val digest = if (tamper) "0".repeat(64) else Fingerprints.sha256(sarif.toByteArray())
        Files.writeString(
            root.resolve(".assay/assay-index.v1.json"),
            """{"runId":"run-1","completeness":"$completeness","findingFiles":[{"path":"findings.sarif","sha256":"$digest","count":${fingerprints.size}}]}""",
        )
        return root
    }
    val src = "a".repeat(40)
    val fix = "b".repeat(40)
    val meta = ProofAssembler.Meta(
        "pt1-semgrep-r-${fp.take(16)}", fp, src, fix, "1".repeat(64), "2".repeat(64), named, "3".repeat(64), "4".repeat(64),
    )
    fun attempts(
        beforeExit: Int = 1, beforeXml: String? = xml(named, "assertion"), afterExit: Int = 0, afterXml: String? = xml(named, "pass"),
        flaky: Boolean = false,
    ): Path {
        val root = dir("attempts")
        attempt(root, "before", 1, beforeExit, beforeXml)
        attempt(root, "before", 2, beforeExit, if (flaky) xml(named, "pass") else beforeXml)
        attempt(root, "after", 1, afterExit, afterXml)
        attempt(root, "after", 2, afterExit, afterXml)
        return root
    }

    test("a real fail-before, pass-after proof with scanner clearance is accepted by the gate and round-trips") {
        val evidence = ProofAssembler.assemble(meta, attempts(), audit(listOf(fp, "d".repeat(64))), audit(listOf("d".repeat(64))))
        check(evidence.passed && evidence.replayFoundBefore && evidence.replayClearedAfter)
        check(ProofGate.validate(evidence).isSuccess) { ProofGate.validate(evidence).exceptionOrNull()?.message.orEmpty() }
        check(ProofDocument.decode(ProofAssembler.encode(evidence)).passed)
    }

    test("evidence that does not establish a fix is assembled honestly and the gate refuses it") {
        fun verdict(attempts: Path, before: Path = audit(listOf(fp)), after: Path = audit(emptyList())) =
            ProofGate.validate(ProofAssembler.assemble(meta, attempts, before, after))
        check(verdict(attempts()).isSuccess)
        check(verdict(attempts(beforeXml = xml(named, "error", "java.lang.IllegalStateException"))).isFailure) { "a crash before is not a failing assertion" }
        check(verdict(attempts(beforeXml = null)).isFailure) { "the named test did not run before" }
        check(verdict(attempts(afterXml = xml(named, "assertion"), afterExit = 1)).isFailure) { "still failing after" }
        check(verdict(attempts(flaky = true)).isFailure) { "flaky before" }
        check(verdict(attempts(), after = audit(emptyList(), completeness = "PARTIAL")).isFailure) { "a partial replay cannot claim clearance" }
        check(verdict(attempts(), after = audit(listOf(fp))).isFailure) { "the scanner still reports it after" }
        check(verdict(attempts(), before = audit(listOf("d".repeat(64)))).isFailure) { "the scanner never reported it before" }
        // Moving the problem by a line gives a new fingerprint for the same rule in the same file: not a fix.
        val moved = "e".repeat(64)
        check(verdict(attempts(), before = audit(listOf(fp), files = mapOf(fp to "app/Tls.kt")), after = audit(listOf(moved), files = mapOf(moved to "app/Tls.kt"))).isFailure) { "a moved finding is not cleared" }
        // A fix that brings a new finding elsewhere is not clean either.
        check(verdict(attempts(), before = audit(listOf(fp)), after = audit(listOf(moved), files = mapOf(moved to "app/Other.kt"))).isFailure) { "a new finding after the fix" }
    }

    test("tampered replay findings and missing attempts are rejected, not assembled") {
        check(fails { ProofAssembler.assemble(meta, attempts(), audit(listOf(fp), tamper = true), audit(emptyList())) })
        check(fails { ProofAssembler.assemble(meta, dir("empty-attempts"), audit(listOf(fp)), audit(emptyList())) })
        check(fails { ProofAssembler.assemble(meta.copy(afterTreeRef = "nope"), attempts(), audit(listOf(fp)), audit(emptyList())) })
    }

    test("the runner script records each attempt's exit code and result XML, clearing stale results") {
        val work = dir("script")
        val attemptsDir = dir("script-attempts")
        // A command that fails the first time and passes the second, writing XML into ./out.
        val fakeScript = """
            #!/bin/sh
            n=§(cat count 2>/dev/null || echo 0); n=§((n+1)); echo §n > count
            mkdir -p out
            if [ "§n" = 1 ]; then echo '<testsuite/>' > out/a.xml; exit 1; else echo '<testsuite name="two"/>' > out/b.xml; exit 0; fi
        """.trimIndent().replace("§", "$") + "\n"
        Files.writeString(work.resolve("fake.sh"), fakeScript)
        work.resolve("fake.sh").toFile().setExecutable(true)
        val process = ProcessBuilder("bash", Path.of("scripts/prove-run-tests.sh").toAbsolutePath().toString(), "before", attemptsDir.toString(), "2", "out", "--", "./fake.sh")
            .directory(work.toFile()).redirectErrorStream(true).start()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { process.inputStream.readAllBytes().toString(Charsets.UTF_8) }
        check(Files.readString(attemptsDir.resolve("before-1/exit")).trim() == "1")
        check(Files.readString(attemptsDir.resolve("before-2/exit")).trim() == "0")
        check(Files.exists(attemptsDir.resolve("before-1/junit/a.xml")) && !Files.exists(attemptsDir.resolve("before-2/junit/a.xml")))
        check(Files.exists(attemptsDir.resolve("before-2/junit/b.xml")))
        fun bad(vararg a: String) = ProcessBuilder("bash", Path.of("scripts/prove-run-tests.sh").toAbsolutePath().toString(), *a).directory(work.toFile()).redirectErrorStream(true).start().also { it.waitFor(30, TimeUnit.SECONDS) }.exitValue()
        check(bad("before", attemptsDir.toString(), "1", "out", "--", "true") != 0) { "one attempt is not a proof" }
        check(bad("before", attemptsDir.toString(), "2", "../out", "--", "true") != 0)
        check(bad("sideways", attemptsDir.toString(), "2", "out", "--", "true") != 0)
    }

    // ---- remediate, end to end in a real git repository ----
    fun sh(dir: Path, vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).directory(dir.toFile()).redirectErrorStream(true).start()
        val out = p.inputStream.readAllBytes().toString(Charsets.UTF_8)
        check(p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0) { "${cmd.joinToString(" ")}: $out" }
        return out.trim()
    }
    fun newRepo(): Pair<Path, String> {
        val r = dir("repo")
        sh(r, "git", "init", "-q", "-b", "main")
        Files.writeString(r.resolve("README.md"), "x\n")
        Files.writeString(r.resolve("settings.gradle.kts"), "include(\":app\")\n")
        Files.createDirectories(r.resolve("app/src/main/kotlin"))
        Files.writeString(r.resolve("app/build.gradle.kts"), "plugins { id(\"com.android.application\") }\n")
        Files.writeString(r.resolve("app/src/main/kotlin/Web.kt"), "val js = true\n")
        sh(r, "git", "add", "-A")
        sh(r, "git", "-c", "user.name=t", "-c", "user.email=t@e.invalid", "commit", "-q", "-m", "init")
        return r to sh(r, "git", "rev-parse", "HEAD")
    }
    fun publish(scanner: String, rule: String, file: String, alsoSecretInFile: Boolean = false, sourceCommit: String, completeness: String = "COMPLETE"): Path {
        val root = dir("published")
        val runDir = Files.createDirectories(root.resolve(".assay/runs/run-1"))
        val sarif = """{"version":"2.1.0","runs":[{"results":[{"ruleId":"$rule","level":"warning","message":{"text":"message"},
            "locations":[{"physicalLocation":{"artifactLocation":{"uri":"$file"},"region":{"startLine":1,"snippet":{"text":"val js = true"}}}}],
            "partialFingerprints":{"assayFingerprint/v1":"$fp"},
            "properties":{"originatingScanner":"$scanner","scannerName":"X","assaySeverity":"SEV3","ruleId":"$rule"}}""" +
            (if (alsoSecretInFile) """,{"ruleId":"sendgrid-api-token","level":"error","message":{"text":"secret"},
            "locations":[{"physicalLocation":{"artifactLocation":{"uri":"$file"},"region":{"startLine":2,"snippet":{"text":"REDACTED"}}}}],
            "partialFingerprints":{"assayFingerprint/v1":"${"9".repeat(64)}"},
            "properties":{"originatingScanner":"gitleaks","scannerName":"Gitleaks","assaySeverity":"SEV1","ruleId":"sendgrid-api-token"}}""" else "") + "]}]}"
        Files.writeString(runDir.resolve("findings.sarif"), sarif)
        Files.writeString(
            root.resolve(".assay/assay-index.v1.json"),
            """{"runId":"run-1","sourceCommit":"$sourceCommit","completeness":"$completeness","findingFiles":[{"path":"findings.sarif","sha256":"${Fingerprints.sha256(sarif.toByteArray())}","count":${if (alsoSecretInFile) 2 else 1}}]}""",
        )
        return root
    }

    test("remediate turns a published finding into a proposed candidate: patch plus proving test on a fix branch") {
        val (repo, commit) = newRepo()
        val store = CandidateStore(dir("store"))
        val result = Remediate.run(repo, commit, "owner/sample", publish("semgrep", "webview-js", "app/src/main/kotlin/Web.kt", sourceCommit = commit), fp, store, AiAssistant(FakeProvider()))
        val record = store.read(result.candidateId)
        check(record.lifecycle == Lifecycle.PROPOSED) { "lifecycle ${record.lifecycle}" }
        check(result.fixBranch == "assay/fix/${result.candidateId}")
        check(sh(repo, "git", "rev-parse", "--abbrev-ref", "HEAD") == result.fixBranch)
        check(sh(repo, "git", "rev-parse", "HEAD") == result.fixCommit && result.fixCommit != commit)
        check(Files.readString(repo.resolve("README.md")).contains("fake patch"))
        check(Files.exists(repo.resolve(result.testPath)) && result.testPath.endsWith("ProvingTest${fp.take(16)}.kt"))
        check(result.testCommand.contains(":app:testDebugUnitTest") && result.provenance.contains("FAKE"))
        check(result.junitDir == "app/build/test-results/testDebugUnitTest") { result.junitDir }
        check(result.revision == record.revision) { "revision ${result.revision} vs ${record.revision}" }
        check(record.lifecycle == Lifecycle.PROPOSED && record.revision == 2)
        // The fix commit is exactly the candidate's canonical patch (the engine's own check).
        check(CandidateGitWorkspace(repo).verifiedHead(record.identity) == result.fixCommit)
        check(record.identity.patchDigest == result.patchDigest && record.identity.testDigest == result.testDigest)
        check(result.provingId.matches(ContractValidator.PROVING_ID))
    }

    test("a secret finding, a bad patch, a dirty tree or a wrong commit never create a candidate") {
        val (repo, commit) = newRepo()
        val store = CandidateStore(dir("store"))
        val secret = runCatching { Remediate.run(repo, commit, "owner/sample", publish("gitleaks", "generic-api-key", "app/src/main/kotlin/Web.kt", sourceCommit = commit), fp, store, AiAssistant(FakeProvider())) }
        check(secret.exceptionOrNull() is AiRefusal)
        // A file the audit found a secret in is never sent to a model, whatever finding the fix is for.
        val sameFile = runCatching { Remediate.run(repo, commit, "owner/sample", publish("semgrep", "webview-js", "app/src/main/kotlin/Web.kt", alsoSecretInFile = true, sourceCommit = commit), fp, store, AiAssistant(FakeProvider())) }
        check(sameFile.exceptionOrNull()?.message.orEmpty().contains("holds a secret")) { sameFile.toString() }
        val evil = object : ModelProvider {
            override val provenance = Provenance(ProviderKind.LOCAL, "evil", "e1")
            override fun complete(system: String, user: String, maxTokens: Int) = Completion(
                "```diff\n--- a/.github/workflows/assay.yml\n+++ b/.github/workflows/assay.yml\n@@ -0,0 +1 @@\n+x\n```\nrationale", provenance,
            )
        }
        check(runCatching { Remediate.run(repo, commit, "owner/sample", publish("semgrep", "r", "app/src/main/kotlin/Web.kt", sourceCommit = commit), fp, store, AiAssistant(evil)) }.exceptionOrNull() is AiException)
        check(runCatching { Remediate.run(repo, "f".repeat(40), "owner/sample", publish("semgrep", "r", "app/src/main/kotlin/Web.kt", sourceCommit = commit), fp, store, AiAssistant(FakeProvider())) }.isFailure)
        Files.writeString(repo.resolve("dirty.txt"), "d")
        check(runCatching { Remediate.run(repo, commit, "owner/sample", publish("semgrep", "r", "app/src/main/kotlin/Web.kt", sourceCommit = commit), fp, store, AiAssistant(FakeProvider())) }.isFailure)
        sh(repo, "rm", "-f", "dirty.txt")
        // Only a complete audit of this very commit: never a partial one, never another commit's.
        check(runCatching { Remediate.run(repo, commit, "owner/sample", publish("semgrep", "r", "app/src/main/kotlin/Web.kt", sourceCommit = commit, completeness = "PARTIAL"), fp, store, AiAssistant(FakeProvider())) }.exceptionOrNull()?.message.orEmpty().contains("not complete"))
        check(runCatching { Remediate.run(repo, commit, "owner/sample", publish("semgrep", "r", "app/src/main/kotlin/Web.kt", sourceCommit = "e".repeat(40)), fp, store, AiAssistant(FakeProvider())) }.exceptionOrNull()?.message.orEmpty().contains("another commit"))
        check(store.list().isEmpty()) { "no candidate may exist after a refused remediation" }
        check(sh(repo, "git", "rev-parse", "HEAD") == commit)
        check(sh(repo, "git", "worktree", "list").lines().size == 1) { "no scratch worktree is left behind" }
    }

    println("$passed proving assertions passed")
}

private data class TestOutcome4(val ran: Boolean, val assertion: Boolean, val digest: String)
