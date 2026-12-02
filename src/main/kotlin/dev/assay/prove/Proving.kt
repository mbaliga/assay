package dev.assay.prove

import dev.assay.CandidateRecord
import dev.assay.Finding
import dev.assay.Fingerprints
import dev.assay.Json
import dev.assay.Lifecycle
import dev.assay.ProvingTestEntryV1
import dev.assay.ProvingTestKindV1
import dev.assay.ProvingTestStatusV1
import dev.assay.ai.RunnerKind
import dev.assay.required
import dev.assay.requireArray
import dev.assay.requireObject
import dev.assay.requireString
import dev.assay.string
import java.nio.file.Files
import java.nio.file.Path

/** `pt1-<scanner>-<rule slug>-<first 16 hex of the finding fingerprint>`, the existing proving-id format. */
object ProvingId {
    fun of(finding: Finding): String {
        val slug = finding.ruleId.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-').ifEmpty { "rule" }
        return "pt1-${finding.scanner.wireName}-$slug-${finding.fingerprint.take(16)}"
    }
}

/**
 * How a proving test is run. Stored next to the test source under `.assay/tests/proving/` (the
 * candidate ledger's schema is fixed). Execution itself is never done by this JVM process: the
 * isolated CI job runs the command and hands exit codes and output to `prove-record`.
 */
data class ProvingPlan(
    val provingId: String,
    val candidateId: String,
    val runner: RunnerKind,
    val testKind: ProvingTestKindV1,
    val targetFiles: List<String>,
    val testFile: String,
    val description: String,
    val provenance: String,
    val model: String,
    val promptVersion: String,
) {
    fun toJson(): String = Json.stringify(
        Json.obj(
            "schemaVersion" to Json.str("1.0.0"),
            "provingId" to Json.str(provingId),
            "candidateId" to Json.str(candidateId),
            "runner" to Json.str(runner.wireName),
            "testKind" to Json.str(testKind.name),
            "targetFiles" to Json.arr(targetFiles.map { Json.str(it) }),
            "testFile" to Json.str(testFile),
            "description" to Json.str(description),
            "provenance" to Json.str(provenance),
            "model" to Json.str(model),
            "promptVersion" to Json.str(promptVersion),
        ),
        pretty = true,
    ) + "\n"

    companion object {
        fun parse(text: String): ProvingPlan {
            val root = Json.parse(text).requireObject()
            require(root.string("schemaVersion") == "1.0.0") { "unsupported proving plan version" }
            return ProvingPlan(
                provingId = root.string("provingId"),
                candidateId = root.string("candidateId"),
                runner = RunnerKind.fromWireName(root.string("runner")),
                testKind = ProvingTestKindV1.valueOf(root.string("testKind")),
                targetFiles = root.required("targetFiles").requireArray().values.map { it.requireString() },
                testFile = root.string("testFile"),
                description = root.string("description"),
                provenance = root.string("provenance"),
                model = root.string("model"),
                promptVersion = root.string("promptVersion"),
            )
        }
    }
}

object RunnerDetector {
    /** The runner a repository's tests can use here. JVM sources get a plain-JVM test; otherwise Python. */
    fun detect(root: Path): RunnerKind {
        var java = false
        var python = false
        Files.walk(root, 8).use { stream ->
            stream.filter { Files.isRegularFile(it) && !it.toString().contains("/.git/") && !it.toString().contains("/build/") }.limit(20_000).forEach {
                when (it.fileName.toString().substringAfterLast('.', "")) {
                    "java", "kt" -> java = true
                    "py" -> python = true
                }
            }
        }
        return when {
            java -> RunnerKind.PLAIN_JVM
            python -> RunnerKind.PYTHON
            else -> throw IllegalArgumentException("no supported test runner for this repository (needs JVM or Python sources)")
        }
    }
}

/** What a proving-test run showed, derived only from its exit code and the protocol lines it printed. */
data class TestOutcome(val namedTestRan: Boolean, val assertionFailure: Boolean, val resultDigest: String) {
    companion object {
        private val LINE = Regex("^ASSAY-TEST (\\S+) (RAN|PASSED|FAILED assertion(?:: (.*))?)$")

        fun parse(runner: RunnerKind, provingId: String, exitCode: Int, output: String): TestOutcome {
            val mine = output.lines().mapNotNull { LINE.matchEntire(it.trim()) }.filter { it.groupValues[1] == provingId }
            val ran = mine.any { it.groupValues[2] == "RAN" }
            val failed = mine.firstOrNull { it.groupValues[2].startsWith("FAILED") }
            val passed = mine.any { it.groupValues[2] == "PASSED" }
            // Only a run that announced itself AND reported the matching verdict counts.
            val assertionFailure = ran && failed != null && exitCode != 0 && !passed
            val status = when {
                !ran -> "did-not-run"
                assertionFailure -> "assertion-failed"
                passed && exitCode == 0 -> "passed"
                else -> "error"
            }
            val reason = failed?.groupValues?.get(3).orEmpty()
            val digest = Fingerprints.sha256(
                listOf("assay-test-result-v1", runner.wireName, provingId, status, reason, exitCode.toString())
                    .joinToString("\u001f").toByteArray(),
            )
            return TestOutcome(ran, assertionFailure, digest)
        }
    }
}

/** Builds the `proving-tests.v1.json` entries from real candidate ledgers, never from typed-in text. */
object ProvingTestsBuilder {
    fun entries(
        candidates: List<CandidateRecord>,
        findings: List<Finding>,
        plans: Map<String, ProvingPlan>,
    ): List<ProvingTestEntryV1> = candidates.sortedBy { it.identity.candidateId }.mapNotNull { record ->
        val plan = plans[record.identity.provingId] ?: return@mapNotNull null
        val position = findings.indexOfFirst { it.fingerprint == record.identity.findingFingerprint }
        if (position < 0) return@mapNotNull null
        val lastProof = record.events.lastOrNull { it.state == Lifecycle.PROOF_PASSED || it.state == Lifecycle.PROOF_FAILED }
        val status = when (lastProof?.state) {
            Lifecycle.PROOF_PASSED -> ProvingTestStatusV1.PASSING
            Lifecycle.PROOF_FAILED -> ProvingTestStatusV1.FAILING
            else -> ProvingTestStatusV1.NOT_RUN
        }
        ProvingTestEntryV1(
            testId = record.identity.provingId,
            targetFindingRef = "findings.sarif#/runs/0/results/$position",
            testKind = plan.testKind,
            sourcePath = "tests/proving/${record.identity.provingId}.${plan.runner.extension}",
            status = status,
            description = plan.description.ifBlank { null },
            lastRunAtUtc = if (status == ProvingTestStatusV1.NOT_RUN) null else lastProof?.occurredAt,
        )
    }
}
