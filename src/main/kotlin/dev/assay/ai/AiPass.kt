package dev.assay.ai

import dev.assay.Finding
import dev.assay.Scanner
import dev.assay.Severity
import java.nio.file.Files
import java.nio.file.Path

/** What the optional AI pass did. Failures here never change a run's completeness. */
data class AiPassResult(val provenance: Provenance, val attempted: Int, val written: Int, val refused: Int, val failed: Int)

/**
 * Writes `evidence/<fingerprint>.explanation.md` for the worst findings of a run. The first line is a
 * machine-readable header naming the provenance, so a reader can label the text as AI-generated and
 * show which model wrote it. A finding that cannot be explained (secret, model error) is skipped.
 */
object AiPass {
    const val MAX_EXPLANATIONS = 20
    const val HEADER_PREFIX = "<!-- assay-ai v1 "

    fun run(assistant: AiAssistant, findings: List<Finding>, evidenceDir: Path): AiPassResult {
        Files.createDirectories(evidenceDir)
        var attempted = 0
        var written = 0
        var refused = 0
        var failed = 0
        val ordered = findings.sortedWith(compareBy<Finding> { it.severity }.thenBy { it.fingerprint })
        for (finding in ordered) {
            if (attempted >= MAX_EXPLANATIONS) break
            val input = try {
                AiFindingInput.of(
                    finding.fingerprint, finding.scanner, finding.ruleId, finding.severity, finding.message,
                    finding.location.file, finding.location.startLine, finding.context,
                )
            } catch (e: AiRefusal) {
                refused++
                continue
            }
            attempted++
            try {
                val explanation = assistant.explain(input)
                Files.writeString(evidenceDir.resolve("${finding.fingerprint}.explanation.md"), render(explanation))
                written++
            } catch (e: AiException) {
                failed++
            }
        }
        return AiPassResult(assistant.provenance, attempted, written, refused, failed)
    }

    fun render(explanation: Explanation): String {
        val p = explanation.provenance
        return "${HEADER_PREFIX}kind=${p.kind.name} provider=${p.providerId} model=${p.model} -->\n" +
            "AI-generated explanation, not a scanner result. Source: ${p.label()}.\n\n${explanation.text}\n"
    }
}
