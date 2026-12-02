package dev.assay.ai

import dev.assay.required
import dev.assay.requireArray
import dev.assay.requireString
import dev.assay.requireObject
import dev.assay.string
import dev.assay.stringOrNull
import dev.assay.Json
import dev.assay.JsonValue

/**
 * CI-only stand-in for a model (ASSAY_FAKE_MODEL=1, `--ai fake`). It is deterministic and
 * data-driven: it understands exactly one fix, "a string literal assigned to a hard-coded credential
 * constant", and answers every other request with a refusal-shaped output that the advisor rejects.
 * Everything it produces is labelled [ProvenanceKind.FAKE]; it must never be mistaken for model output.
 */
class FakeProvider : ModelProvider {
    override val provenance = AiProvenance(ProvenanceKind.FAKE, "fake", "assay-fake-1")

    override fun complete(system: String, user: String, params: CompletionParams): Completion {
        val task = Regex("^TASK: (\\w+)").find(system)?.groupValues?.get(1)
            ?: throw AiException("fake provider: unknown task", AiException.Kind.INVALID_RESPONSE)
        val input = Json.parse(user.substringAfter("task=$task\n").trim()).requireObject()
        val text = when (task) {
            "triage" -> Json.stringify(
                Json.obj(
                    "exploitability" to Json.str("medium"),
                    "note" to Json.str("FAKE provider: canned triage for CI. Not a real assessment."),
                    "suggestedSeverity" to Json.nullValue,
                ),
            )
            "explain" -> explain(input)
            "propose" -> propose(input)
            "prove" -> prove(input)
            else -> throw AiException("fake provider: unsupported task $task", AiException.Kind.INVALID_RESPONSE)
        }
        return Completion(text, provenance)
    }

    private fun explain(input: JsonValue.Obj): String {
        val finding = input.required("finding").requireObject()
        return """
            ## What this is
            FAKE provider (CI only): the scanner reported `${finding.string("ruleId")}` in `${finding.string("file")}`.
            ## Why it matters
            This text is canned and carries no analysis.
            ## How to fix it
            See the proposed candidate, if any.
        """.trimIndent()
    }

    private fun propose(input: JsonValue.Obj): String {
        val files = input.required("files").requireObject().values
        for ((path, text) in files.toSortedMap()) {
            val content = (text as JsonValue.Str).value
            val lines = content.split("\n")
            val index = lines.indexOfFirst { LITERAL_ASSIGNMENT.containsMatchIn(it) }
            if (index < 0) continue
            val match = LITERAL_ASSIGNMENT.find(lines[index])!!
            val fixed = lines[index].replace(match.groupValues[2], "System.getenv(\"${match.groupValues[1]}\")")
            return Json.stringify(
                Json.obj(
                    "rationale" to Json.str("FAKE provider: read the credential from the environment instead of the source."),
                    "diff" to Json.str(unifiedDiff(path, lines, index, fixed)),
                ),
            )
        }
        return Json.stringify(Json.obj("rationale" to Json.str("FAKE provider: nothing to fix."), "diff" to Json.str("")))
    }

    private fun prove(input: JsonValue.Obj): String {
        val provingId = input.string("provingId")
        val digests = input.required("literalSha256s").requireArray().values.map { it.requireString() }
        if (digests.isEmpty()) throw AiException("fake provider: no credential literal to prove", AiException.Kind.INVALID_RESPONSE)
        // The test stores only SHA-256 digests (computed by the engine), never the literal.
        val list = digests.joinToString(", ") { "\"$it\"" }
        val source = TEST_TEMPLATE.replace("@@ID@@", provingId).replace("@@SHAS@@", list)
        return Json.stringify(
            Json.obj(
                "description" to Json.str("FAKE provider: fails while a string literal with the leaked credential's hash is in the source."),
                "fileName" to Json.str("AssayProvingTest.java"),
                "source" to Json.str(source),
            ),
        )
    }

    private fun unifiedDiff(path: String, lines: List<String>, index: Int, fixed: String): String {
        // `split("\n")` leaves an empty element after the final newline; it is not a line of the file.
        val usable = if (lines.last().isEmpty()) lines.size - 1 else lines.size
        val first = maxOf(0, index - 3)
        val last = minOf(usable - 1, index + 3)
        val count = last - first + 1
        return buildString {
            append("diff --git a/$path b/$path\n--- a/$path\n+++ b/$path\n")
            append("@@ -${first + 1},$count +${first + 1},$count @@\n")
            for (i in first..last) {
                if (i == index) append("-${lines[i]}\n+$fixed\n") else append(" ${lines[i]}\n")
            }
        }
    }

    private companion object {
        /** `... NAME = "literal";` with a credential-looking constant name. Group 1 = name, group 2 = the quoted literal. */
        val LITERAL_ASSIGNMENT = Regex("""\b([A-Z][A-Z0-9_]*(?:KEY|TOKEN|SECRET|PASSWORD)[A-Z0-9_]*)\s*=\s*("(?:[^"\\]|\\.){8,}")\s*;""")

        val TEST_TEMPLATE = """
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.security.MessageDigest;
            import java.util.regex.Matcher;
            import java.util.regex.Pattern;

            public class AssayProvingTest {
                private static final String TEST = "@@ID@@";
                private static final String[] LEAKED_LITERAL_SHA256 = {@@SHAS@@};

                public static void main(String[] args) throws Exception {
                    System.out.println("ASSAY-TEST " + TEST + " RAN");
                    Pattern literal = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
                    for (String file : args) {
                        Matcher m = literal.matcher(Files.readString(Path.of(file)));
                        while (m.find()) {
                            if (java.util.Arrays.asList(LEAKED_LITERAL_SHA256).contains(sha256(m.group(1)))) {
                                System.out.println("ASSAY-TEST " + TEST + " FAILED assertion: the leaked credential literal is still in " + file);
                                System.exit(1);
                            }
                        }
                    }
                    System.out.println("ASSAY-TEST " + TEST + " PASSED");
                }

                private static String sha256(String text) throws Exception {
                    byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
                    StringBuilder hex = new StringBuilder();
                    for (byte b : digest) hex.append(String.format("%02x", b));
                    return hex.toString();
                }
            }
        """.trimIndent() + "\n"
    }
}
