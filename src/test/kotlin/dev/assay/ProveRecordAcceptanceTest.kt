package dev.assay

import dev.assay.ai.RunnerKind
import dev.assay.prove.ProveRecord
import dev.assay.prove.RecordedRun
import dev.assay.prove.TestOutcome
import java.time.Instant

/** `prove-record` only records what an isolated job reported. These cases show it cannot be talked into proof. */
fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) {
        body()
        passed++
        println("PASS $name")
    }

    val finding = Finding(
        scanner = Scanner.GITLEAKS, ruleId = "generic-api-key", message = "key", location = Location("a/B.java", 3),
        context = "REDACTED", level = SarifLevel.ERROR,
    )
    val provingId = "pt1-gitleaks-generic-api-key-${finding.fingerprint.take(16)}"
    val testBytes = "test source".toByteArray()
    val identity = CandidateIdentity.create(
        sourceRepo = "octo/sample", sourceCommit = "1".repeat(40), findingFingerprint = finding.fingerprint,
        provingId = provingId, patchDigest = Fingerprints.sha256("patch".toByteArray()), testDigest = Fingerprints.sha256(testBytes),
    )
    val record = CandidateLedger.create(identity, "system:assay", Instant.parse("2026-11-04T01:00:00Z")).snapshot()
    val fail = RecordedRun(1, "ASSAY-TEST $provingId RAN\nASSAY-TEST $provingId FAILED assertion: literal present\n")
    val pass = RecordedRun(0, "ASSAY-TEST $provingId RAN\nASSAY-TEST $provingId PASSED\n")
    fun build(before: List<RecordedRun>, after: List<RecordedRun>, replayBefore: List<Finding> = listOf(finding), replayAfter: List<Finding> = emptyList()) =
        ProveRecord.build(record, RunnerKind.PLAIN_JVM, testBytes, "2".repeat(40), before, after, replayBefore, replayAfter, Fingerprints.sha256(ByteArray(0)), "javac 17")

    fun outcome(exit: Int, output: String) = TestOutcome.parse(RunnerKind.PLAIN_JVM, provingId, exit, output)

    test("an assertion failure, a pass, a compile error and a crash are told apart by exit code and protocol") {
        val failed = outcome(fail.exitCode, fail.output)
        check(failed.namedTestRan && failed.assertionFailure)
        val ok = outcome(pass.exitCode, pass.output)
        check(ok.namedTestRan && !ok.assertionFailure)
        val compileError = outcome(1, "AssayProvingTest.java:3: error: cannot find symbol\n")
        check(!compileError.namedTestRan && !compileError.assertionFailure)
        val crash = outcome(1, "ASSAY-TEST $provingId RAN\nException in thread \"main\" java.lang.NullPointerException\n")
        check(crash.namedTestRan && !crash.assertionFailure) { "a crash must not count as an assertion failure" }
    }

    test("a test cannot lie: PASSED with a failing exit code, or FAILED with exit 0, is not a clean result") {
        check(!outcome(1, pass.output).assertionFailure)
        check(!outcome(0, fail.output).assertionFailure)
        check(outcome(0, fail.output).resultDigest != outcome(0, pass.output).resultDigest)
    }

    test("lines for another proving id and unrelated noise are ignored; the digest is stable across runs") {
        val noisy = "build took 3123 ms\nASSAY-TEST pt1-other-x-${"a".repeat(16)} PASSED\n" + fail.output + "done in 9 ms\n"
        check(outcome(1, noisy).resultDigest == outcome(1, fail.output).resultDigest)
        check(outcome(1, noisy).assertionFailure)
        check(outcome(1, fail.output.replace("literal present", "other reason")).resultDigest != outcome(1, fail.output).resultDigest)
    }

    test("fail-twice then pass-twice with the finding found before and cleared after satisfies the gate") {
        val evidence = build(listOf(fail, fail), listOf(pass, pass))
        check(ProofGate.validate(evidence).isSuccess && evidence.passed)
        check(evidence.scannerReplayBeforeDigest != evidence.scannerReplayAfterDigest)
        check(evidence.beforeTreeRef == identity.sourceCommit && evidence.afterTreeRef == "2".repeat(40))
    }

    test("one attempt, a flaky result, or an unchanged result cannot satisfy the gate") {
        check(ProofGate.validate(build(listOf(fail), listOf(pass))).isFailure)
        val flaky = fail.copy(output = fail.output.replace("literal present", "something else"))
        check(ProofGate.validate(build(listOf(fail, flaky), listOf(pass, pass))).exceptionOrNull()?.message?.contains("flaky") == true)
        check(ProofGate.validate(build(listOf(pass, pass), listOf(pass, pass))).isFailure) { "a test that passes before the fix proves nothing" }
        check(ProofGate.validate(build(listOf(fail, fail), listOf(fail, fail))).isFailure)
    }

    test("the scanner replay must find the finding before and clear it after") {
        check(ProofGate.validate(build(listOf(fail, fail), listOf(pass, pass), replayBefore = emptyList())).isFailure)
        check(ProofGate.validate(build(listOf(fail, fail), listOf(pass, pass), replayAfter = listOf(finding))).isFailure)
    }

    test("the executed test must be the candidate's, and a toolchain description is required") {
        check(runCatching { ProveRecord.build(record, RunnerKind.PLAIN_JVM, "other".toByteArray(), "2".repeat(40), listOf(fail, fail), listOf(pass, pass), listOf(finding), emptyList(), Fingerprints.sha256(ByteArray(0)), "x") }.isFailure)
        check(runCatching { ProveRecord.build(record, RunnerKind.PLAIN_JVM, testBytes, "2".repeat(40), listOf(fail, fail), listOf(pass, pass), listOf(finding), emptyList(), Fingerprints.sha256(ByteArray(0)), " ") }.isFailure)
    }

    println("$passed prove-record assertions passed")
}
