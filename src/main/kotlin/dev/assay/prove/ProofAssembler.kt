package dev.assay.prove

import dev.assay.Fingerprints
import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.ProofCodec
import dev.assay.ProofEvidence
import dev.assay.TestAttemptEvidence
import dev.assay.requireArray
import dev.assay.requireObject
import dev.assay.string
import java.nio.file.Files
import java.nio.file.Path

/**
 * Turns what the isolated proving job produced into a [ProofEvidence] document. It reads exit codes
 * and structured test results and compares scanner fingerprints; it decides nothing. `ProofGate`
 * (via `candidate-proof`) is the only arbiter of whether the evidence proves a fix.
 *
 * Layout of the attempts directory: `before-1`, `before-2`, ... and `after-1`, `after-2`, ..., each with
 * an `exit` file (the test command's exit code) and a `junit/` directory of result XML.
 */
object ProofAssembler {
    private val SHA1 = Regex("[0-9a-f]{40}")

    data class Meta(
        val provingId: String,
        val findingFingerprint: String,
        val sourceCommit: String,
        val afterTreeRef: String,
        val patchDigest: String,
        val testDigest: String,
        val testName: String,
        val scannerConfigDigest: String,
        val toolchainDigest: String,
    )

    fun parseMeta(text: String): Meta {
        val root = Json.parse(text).requireObject()
        return Meta(
            root.string("provingId"), root.string("findingFingerprint"), root.string("sourceCommit"), root.string("afterTreeRef"),
            root.string("patchDigest"), root.string("testDigest"), root.string("testName"),
            root.string("scannerConfigDigest"), root.string("toolchainDigest"),
        )
    }

    fun assemble(meta: Meta, attemptsDir: Path, beforeAudit: Path, afterAudit: Path): ProofEvidence {
        require(meta.sourceCommit.matches(SHA1) && meta.afterTreeRef.matches(SHA1)) { "invalid tree refs" }
        val before = attempts(attemptsDir, "before", meta.testName)
        val after = attempts(attemptsDir, "after", meta.testName)
        val beforeReplay = Replay.read(beforeAudit)
        val afterReplay = Replay.read(afterAudit)
        return ProofEvidence(
            provingId = meta.provingId,
            findingFingerprint = meta.findingFingerprint,
            sourceCommit = meta.sourceCommit,
            beforeTreeRef = meta.sourceCommit,
            afterTreeRef = meta.afterTreeRef,
            patchDigest = meta.patchDigest,
            testDigest = meta.testDigest,
            scannerConfigDigest = meta.scannerConfigDigest,
            toolchainDigest = meta.toolchainDigest,
            testName = meta.testName,
            beforeAttempts = before,
            afterAttempts = after,
            scannerReplayBeforeDigest = beforeReplay.digest,
            scannerReplayAfterDigest = afterReplay.digest,
            // Found before: the scanner reported this very fingerprint on the unpatched tree.
            replayFoundBefore = meta.findingFingerprint in beforeReplay.fingerprints,
            // Cleared after: only a COMPLETE replay may claim a finding is gone; a scanner that failed to
            // run would otherwise look like a fix.
            // A fingerprint includes the line, so moving the code by one line gives a new one for the same problem. Cleared
            // therefore also means: no finding of the same rule is left in that file, and the fix brought no finding
            // (by rule and file) that was not there before.
            replayClearedAfter = afterReplay.complete && meta.findingFingerprint !in afterReplay.fingerprints &&
                beforeReplay.places[meta.findingFingerprint].let { place -> place == null || place !in afterReplay.places.values } &&
                (afterReplay.places.values.toSet() - beforeReplay.places.values.toSet()).isEmpty(),
        )
    }

    fun encode(evidence: ProofEvidence): String = ProofCodec.encode(evidence)

    private fun attempts(root: Path, phase: String, testName: String): List<TestAttemptEvidence> {
        val dirs = Files.list(root).use { s -> s.filter { it.fileName.toString().matches(Regex("$phase-[0-9]+")) }.sorted().toList() }
        require(dirs.isNotEmpty()) { "no $phase attempts found" }
        return dirs.map { dir ->
            val exit = Files.readString(dir.resolve("exit")).trim().toIntOrNull() ?: error("${dir.fileName}: exit file is not a number")
            val outcome = JUnitResults.analyze(dir.resolve("junit"), testName)
            TestAttemptEvidence(exit, outcome.resultDigest, outcome.namedTestRan, outcome.assertionFailure)
        }
    }

    /** The findings a scanner replay reported, read from the replay's ratified `.assay` output tree. */
    /** [places]: each finding's scanner rule and file, by fingerprint, which does not change when lines move. */
    data class Replay(val fingerprints: Set<String>, val complete: Boolean, val digest: String, val places: Map<String, Pair<String, String>> = emptyMap()) {
        companion object {
            fun read(auditOutput: Path): Replay {
                val index = Json.parse(Files.readString(auditOutput.resolve(".assay/assay-index.v1.json"))).requireObject()
                val runId = index.string("runId")
                require(runId.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "invalid run id in replay" }
                val files = index.values["findingFiles"]?.requireArray("$.findingFiles")?.values.orEmpty()
                val fingerprints = sortedSetOf<String>()
                val places = linkedMapOf<String, Pair<String, String>>()
                for (file in files) {
                    val entry = file.requireObject()
                    val path = entry.string("path")
                    require(path.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "invalid findings path in replay" }
                    val bytes = Files.readAllBytes(auditOutput.resolve(".assay/runs/$runId/$path"))
                    require(Fingerprints.sha256(bytes) == entry.string("sha256")) { "replay findings do not match their digest" }
                    val root = Json.parse(bytes.toString(Charsets.UTF_8)).requireObject()
                    for (run in root.values["runs"]?.requireArray("$.runs")?.values.orEmpty()) {
                        for (result in run.requireObject().values["results"]?.requireArray("$.results")?.values.orEmpty()) {
                            val obj = result.requireObject()
                            val partial = obj.values["partialFingerprints"] as? JsonValue.Obj ?: continue
                            val print = (partial.values["assayFingerprint/v1"] as? JsonValue.Str)?.value ?: continue
                            fingerprints += print
                            val rule = (obj.values["ruleId"] as? JsonValue.Str)?.value.orEmpty()
                            val uri = ((((obj.values["locations"] as? JsonValue.Arr)?.values?.firstOrNull() as? JsonValue.Obj)
                                ?.values?.get("physicalLocation") as? JsonValue.Obj)?.values?.get("artifactLocation") as? JsonValue.Obj)
                                ?.values?.get("uri")?.let { (it as? JsonValue.Str)?.value }.orEmpty()
                            places[print] = rule to uri
                        }
                    }
                }
                val digest = Fingerprints.sha256(fingerprints.joinToString("\n").toByteArray(Charsets.UTF_8))
                return Replay(fingerprints, index.string("completeness") == "COMPLETE", digest, places)
            }
        }
    }
}
