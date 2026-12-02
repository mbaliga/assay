package dev.assay.prove

import dev.assay.CandidateRecord
import dev.assay.CandidateStore
import dev.assay.Finding
import dev.assay.Fingerprints
import dev.assay.ProofCodec
import dev.assay.ProofEvidence
import dev.assay.Redaction
import dev.assay.Sarif
import dev.assay.TestAttemptEvidence
import dev.assay.ai.RunnerKind
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** What the isolated job handed over for one test execution. */
data class RecordedRun(val exitCode: Int, val output: String)

/**
 * Turns the exit codes, output and scanner replays that an isolated CI job produced into the proof
 * document `candidate-proof` consumes. It executes nothing and decides nothing: [dev.assay.ProofGate]
 * remains the only arbiter, and a document that does not prove fail-before/pass-after is rejected there.
 */
object ProveRecord {
    fun build(
        record: CandidateRecord,
        runner: RunnerKind,
        testBytes: ByteArray,
        afterRef: String,
        before: List<RecordedRun>,
        after: List<RecordedRun>,
        replayBefore: List<Finding>,
        replayAfter: List<Finding>,
        scannerConfigDigest: String,
        toolchain: String,
    ): ProofEvidence {
        val identity = record.identity
        require(Fingerprints.sha256(testBytes) == identity.testDigest) { "the executed test is not the candidate's proving test" }
        require(toolchain.isNotBlank()) { "a toolchain description is required" }
        fun attempt(run: RecordedRun): TestAttemptEvidence {
            val outcome = TestOutcome.parse(runner, identity.provingId, run.exitCode, run.output)
            return TestAttemptEvidence(run.exitCode, outcome.resultDigest, outcome.namedTestRan, outcome.assertionFailure)
        }
        fun replayDigest(findings: List<Finding>) = Fingerprints.sha256(
            Sarif.encode(findings.filter { identity.provingId.startsWith("pt1-${it.scanner.wireName}-") }).toByteArray(),
        )
        return ProofEvidence(
            provingId = identity.provingId,
            findingFingerprint = identity.findingFingerprint,
            sourceCommit = identity.sourceCommit,
            beforeTreeRef = identity.sourceCommit,
            afterTreeRef = afterRef,
            patchDigest = identity.patchDigest,
            testDigest = identity.testDigest,
            scannerConfigDigest = scannerConfigDigest,
            toolchainDigest = Fingerprints.sha256(toolchain.toByteArray()),
            testName = identity.provingId,
            beforeAttempts = before.map(::attempt),
            afterAttempts = after.map(::attempt),
            scannerReplayBeforeDigest = replayDigest(replayBefore),
            scannerReplayAfterDigest = replayDigest(replayAfter),
            replayFoundBefore = replayBefore.any { it.fingerprint == identity.findingFingerprint },
            replayClearedAfter = replayAfter.none { it.fingerprint == identity.findingFingerprint },
        )
    }
}

object ProveRecordCli {
    private const val COMMAND = "prove-record"
    fun handles(command: String?): Boolean = command == COMMAND

    fun run(args: Array<String>) {
        val options = Opts(args.drop(1))
        val record = CandidateStore(Path.of(options.one("--store"))).read(options.one("--candidate"))
        val runner = RunnerKind.fromWireName(options.one("--runner"))
        fun runs(prefix: String): List<RecordedRun> {
            val exits = options.many("$prefix-exit")
            val outputs = options.many("$prefix-output")
            require(exits.size == outputs.size && exits.isNotEmpty()) { "$prefix needs the same number of -exit and -output options" }
            return exits.indices.map { RecordedRun(exits[it].toInt(), Redaction.sanitize(readFile(Path.of(outputs[it]), 4_194_304))) }
        }
        val evidence = ProveRecord.build(
            record = record,
            runner = runner,
            testBytes = Files.readAllBytes(Path.of(options.one("--test-file"))),
            afterRef = options.one("--after-ref"),
            before = runs("--before"),
            after = runs("--after"),
            replayBefore = Sarif.decodeCanonical(readFile(Path.of(options.one("--replay-before")), 33_554_432)),
            replayAfter = Sarif.decodeCanonical(readFile(Path.of(options.one("--replay-after")), 33_554_432)),
            scannerConfigDigest = options.one("--scanner-config-digest"),
            toolchain = options.one("--toolchain"),
        )
        val output = Path.of(options.one("--output")).toAbsolutePath().normalize()
        Files.createDirectories(output.parent)
        Files.writeString(output, ProofCodec.encode(evidence))
        println("wrote ${output.fileName} (gate ${if (evidence.passed) "passed" else "failed"}; candidate-proof decides)")
    }

    private fun readFile(path: Path, max: Long): String {
        val p = path.toAbsolutePath().normalize()
        require(Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(p)) { "not a regular file: $p" }
        require(Files.size(p) in 0..max) { "file size rejected: $p" }
        return Files.readString(p)
    }

    private class Opts(args: List<String>) {
        private val all = mutableListOf<Pair<String, String>>()
        init {
            var i = 0
            while (i < args.size) {
                require(args[i].startsWith("--")) { "unexpected argument '${args[i]}'" }
                require(i + 1 < args.size && !args[i + 1].startsWith("--")) { "missing value for ${args[i]}" }
                all += args[i] to args[i + 1]
                i += 2
            }
        }
        fun many(name: String): List<String> = all.filter { it.first == name }.map { it.second }
        fun one(name: String): String = many(name).singleOrNull() ?: error("expected exactly one $name")
    }
}
