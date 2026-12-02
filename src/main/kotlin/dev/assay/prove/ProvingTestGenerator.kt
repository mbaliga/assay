package dev.assay.prove

import dev.assay.Fingerprints
import dev.assay.ai.AiAssistant
import dev.assay.ai.AiException
import dev.assay.ai.AiFindingInput
import dev.assay.ai.TestKind
import java.nio.file.Path

/** A model-written proving test, placed where the repository's own test runner will find it. */
data class GeneratedTest(
    val provingId: String,
    val target: TestTarget,
    val source: String,
    val testDigest: String,
    val kind: TestKind,
)

object ProvingTestGenerator {
    /**
     * Asks the model for one regression test for [input], in the layout [TestTargets.detect] chose. The
     * model never chooses the path or the class name: those come from the finding's fingerprint.
     */
    fun generate(assistant: AiAssistant, input: AiFindingInput, repo: Path, kind: TestKind = TestKind.REGRESSION): GeneratedTest {
        val target = TestTargets.detect(repo, input.file, input.fingerprint)
        val written = assistant.generateProvingTest(input, kind, target.language, target.constraints)
        val source = written.source
        val cls = ProvingIds.className(input.fingerprint)
        when (target.language) {
            "python" -> if (!Regex("(?m)^def test_").containsMatchIn(source)) throw AiException("The proving test has no test function")
            else -> {
                if (!source.contains("package assayproving")) throw AiException("The proving test is not in package assayproving")
                if (!Regex("class\\s+$cls\\b").containsMatchIn(source)) throw AiException("The proving test class is not named $cls")
                if (!source.contains("@Test")) throw AiException("The proving test has no @Test method")
            }
        }
        val digest = Fingerprints.sha256(source.toByteArray(Charsets.UTF_8))
        return GeneratedTest(ProvingIds.derive(input.scanner.wireName, input.ruleId, input.fingerprint), target, source, digest, written.kind)
    }
}
