package dev.assay.prove

import dev.assay.CandidateStore
import dev.assay.Json
import dev.assay.ProofGate
import dev.assay.ai.AiAssistant
import dev.assay.ai.AiConfig
import java.nio.file.Files
import java.nio.file.Path

/**
 * `assay remediate` turns a published finding into a proposed candidate (patch plus proving test).
 * `assay prove-assemble` turns an isolated proving job's outputs into proof evidence for `candidate-proof`.
 */
object ProveCli {
    private val commands = setOf("remediate", "prove-assemble")

    fun handles(command: String?): Boolean = command in commands

    /** Exit code: 0 success (and, for prove-assemble, the evidence passes the gate), 4 evidence written but not passing. */
    fun run(args: Array<String>): Int {
        val options = parse(args.drop(1))
        return when (args[0]) {
            "remediate" -> remediate(options)
            else -> assemble(options)
        }
    }

    private fun remediate(o: Map<String, String>): Int {
        val provider = AiConfig.resolve(o["--ai"] ?: "fake", System.getenv())
            ?: error("remediate needs a model: --ai fake|asom|cloud:<provider>")
        val result = Remediate.run(
            repo = Path.of(req(o, "--repo")),
            sourceCommit = req(o, "--source-commit"),
            sourceRepo = req(o, "--source-repo"),
            assayOutput = Path.of(req(o, "--assay-output")),
            fingerprint = req(o, "--fingerprint"),
            store = CandidateStore(Path.of(req(o, "--store"))),
            assistant = AiAssistant(provider),
        )
        println(
            Json.stringify(
                Json.obj(
                    "candidateId" to Json.str(result.candidateId),
                    "fixBranch" to Json.str(result.fixBranch),
                    "fixCommit" to Json.str(result.fixCommit),
                    "provingId" to Json.str(result.provingId),
                    "testPath" to Json.str(result.testPath),
                    "testName" to Json.str(result.testName),
                    "testCommand" to Json.arr(result.testCommand.map { Json.str(it) }),
                    "junitDir" to Json.str(result.junitDir),
                    "revision" to Json.num(result.revision),
                    "patchDigest" to Json.str(result.patchDigest),
                    "testDigest" to Json.str(result.testDigest),
                    "provenance" to Json.str(result.provenance),
                    "rationale" to Json.str(result.rationale),
                ),
                pretty = true,
            ),
        )
        return 0
    }

    private fun assemble(o: Map<String, String>): Int {
        val meta = ProofAssembler.parseMeta(Files.readString(Path.of(req(o, "--meta"))))
        val evidence = ProofAssembler.assemble(meta, Path.of(req(o, "--attempts")), Path.of(req(o, "--before-audit")), Path.of(req(o, "--after-audit")))
        Files.writeString(Path.of(req(o, "--out")), ProofAssembler.encode(evidence))
        val verdict = ProofGate.validate(evidence)
        // Reported only: candidate-proof runs the gate again and is the only thing that records a result.
        println(if (verdict.isSuccess) "proof evidence assembled: the gate accepts it" else "proof evidence assembled: the gate does not accept it (${verdict.exceptionOrNull()?.message})")
        return if (verdict.isSuccess) 0 else 4
    }

    private fun req(o: Map<String, String>, name: String) = o[name] ?: error("missing $name")

    private fun parse(args: List<String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        var i = 0
        while (i < args.size) {
            val key = args[i]
            require(key.startsWith("--")) { "unexpected argument '$key'" }
            out[key] = args.getOrNull(i + 1) ?: error("missing value for $key")
            i += 2
        }
        return out
    }
}
