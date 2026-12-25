package dev.assay.ai

import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.Redaction
import dev.assay.requireObject
import dev.assay.stringOrNull

/**
 * The four things a model may do, each about a finding a scanner already produced. Every output is
 * untrusted text: patches are structurally validated before anything applies them, and nothing here
 * decides proof (ProofGate does, from exit codes).
 */
class AiAssistant(private val provider: ModelProvider) {
    val provenance: Provenance get() = provider.provenance

    fun explain(input: AiFindingInput): Explanation {
        val completion = provider.complete(SYSTEM, "TASK: explain\n${describe(input)}\nExplain in plain language, in under 200 words, what this means, why it matters on Android and how to fix it. No code blocks longer than 10 lines.", 700)
        val text = Redaction.sanitize(completion.text.trim())
        if (text.isBlank()) throw AiException("The model returned an empty explanation")
        return Explanation(text.take(MAX_EXPLANATION), completion.provenance)
    }

    fun triage(input: AiFindingInput): Triage {
        val completion = provider.complete(SYSTEM, "TASK: triage\n${describe(input)}\nAnswer with one JSON object: {\"exploitability\":\"LIKELY|UNLIKELY|UNKNOWN\",\"agrees\":true|false,\"note\":\"one or two sentences\"}", 300)
        val root = try {
            Json.parse(extractJson(completion.text)).requireObject()
        } catch (e: Exception) {
            throw AiException("The triage answer was not valid JSON")
        }
        val exploitability = runCatching { Exploitability.valueOf(root.values["exploitability"]?.stringOrNull().orEmpty()) }
            .getOrElse { throw AiException("The triage answer had an unknown exploitability") }
        val agrees = (root.values["agrees"] as? JsonValue.Bool)?.value ?: throw AiException("The triage answer had no agreement flag")
        val note = Redaction.sanitize(root.values["note"]?.stringOrNull().orEmpty()).take(600)
        return Triage(exploitability, agrees, note, completion.provenance)
    }

    fun proposePatch(input: AiFindingInput, fileContents: String): PatchProposal {
        val completion = provider.complete(
            SYSTEM,
            "TASK: patch\n${describe(input)}\nFile ${input.file}:\n```\n${Redaction.sanitize(fileContents).take(MAX_FILE)}\n```\nReply with one unified diff in a ```diff block, then one sentence of rationale.",
            2048,
        )
        val diff = fenced(completion.text, "diff") ?: throw AiException("The model did not return a diff block")
        PatchValidator.validate(diff)
        val rationale = completion.text.substringAfterLast("```", "").trim().take(600)
        return PatchProposal(diff, Redaction.sanitize(rationale), completion.provenance)
    }

    fun generateProvingTest(input: AiFindingInput, kind: TestKind, language: String, constraints: String = ""): ProvingTestSource {
        require(language in LANGUAGES) { "unsupported test language" }
        val completion = provider.complete(
            SYSTEM,
            "TASK: test\n${describe(input)}\nWrite one ${kind.name.lowercase().replace('_', ' ')} test in $language that FAILS on the code as it is and PASSES once this finding is fixed. One file, no network, deterministic. Use real assertions (assertEquals, assertTrue, fail), not exceptions thrown by check() or error(). $constraints Reply with one fenced code block.",
            2048,
        )
        val source = fenced(completion.text, null) ?: throw AiException("The model did not return a code block")
        if (source.isBlank() || source.length > MAX_TEST) throw AiException("The proving test is empty or too large")
        return ProvingTestSource(kind, language, source, completion.provenance)
    }

    private fun describe(input: AiFindingInput) = buildString {
        appendLine("Scanner: ${input.scanner.wireName}")
        appendLine("Rule: ${input.ruleId}")
        appendLine("Severity (authoritative, from Assay's fixed policy): ${input.severity}")
        appendLine("Location: ${input.file}:${input.line}")
        appendLine("Message: ${input.message}")
        if (input.snippet.isNotBlank()) appendLine("Snippet: ${input.snippet}")
    }

    private fun extractJson(text: String): String {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        require(start in 0 until end) { "no JSON object" }
        return text.substring(start, end + 1)
    }

    /** The body of the first fenced block (optionally of language [lang]). */
    private fun fenced(text: String, lang: String?): String? {
        val pattern = Regex("```" + (lang ?: "[A-Za-z0-9+-]*") + "[ \\t]*\\n([\\s\\S]*?)\\n```")
        return pattern.find(text)?.groupValues?.get(1)
    }

    companion object {
        const val MAX_EXPLANATION = 6_000
        const val MAX_FILE = 12_000
        const val MAX_TEST = 32_000
        val LANGUAGES = setOf("kotlin", "java", "python", "javascript")
        private const val SYSTEM =
            "You are a security engineer helping fix a finding from an automated scanner. You do not discover " +
                "findings and you do not change their severity. Be concise and concrete. Never include secrets."
    }
}

/**
 * A model-written diff is applied to a branch by a person-approved flow, so it is checked first:
 * relative paths only, nothing under .git or .github (a patch must not edit CI), bounded size and
 * file count, text only. It may not touch what decides how the audit sees the repository either:
 * the accepted-risk file, scanner ignore and config files, lockfiles and verification metadata,
 * the Gradle settings, wrapper and init scripts, gradle.properties, .gitmodules or .gitattributes.
 * The proof replays one scanner, so such a change (an acceptance added in someone's name, a module
 * dropped from settings) would pass it unnoticed.
 */
object PatchValidator {
    private const val MAX_BYTES = 64 * 1024
    private const val MAX_FILES = 5

    fun validate(diff: String) {
        if (diff.length > MAX_BYTES) throw AiException("The patch is larger than 64 KB")
        if (diff.contains('\u0000') || diff.contains("GIT binary patch")) throw AiException("The patch is not plain text")
        // Git quotes a path with unusual characters ("a/x\303\251.kt"); such a header would slip past the checks below
        // and still apply, so a quoted path, or a tab or backslash in one, is refused.
        if (diff.lineSequence().any { line ->
                (line.startsWith("+++ ") || line.startsWith("--- ") || line.startsWith("diff --git ") || MOVE_LINE.containsMatchIn(line)) &&
                    (line.contains('"') || line.contains('\\'))
            }
        ) throw AiException("The patch names a path in quotes or with escapes, which is not allowed")
        val headerPaths = diff.lineSequence().filter { it.startsWith("+++ ") || it.startsWith("--- ") }
            .map { it.drop(4).substringBefore('\t').trim() }
        // A rename or copy names its paths on lines of their own, and a diff --git line names both sides.
        val movePaths = diff.lineSequence().mapNotNull { line ->
            MOVE_LINE.find(line)?.groupValues?.get(2)?.trim()
        }
        val gitPaths = diff.lineSequence().filter { it.startsWith("diff --git ") }
            .flatMap { line -> line.removePrefix("diff --git ").split(' ').filter { it.isNotBlank() } }
        val files = (headerPaths + movePaths + gitPaths).filter { it != "/dev/null" }
            .map { it.removePrefix("a/").removePrefix("b/") }.toSet()
        if (files.isEmpty()) throw AiException("The patch changes no files")
        if (files.size > MAX_FILES) throw AiException("The patch touches more than $MAX_FILES files")
        files.forEach { path ->
            val parts = path.split('/')
            if (path.startsWith("/") || parts.any { it == ".." || it.isEmpty() }) throw AiException("The patch uses an unsafe path")
            if (parts.any { it == ".git" || it == ".github" }) throw AiException("The patch edits .git or .github, which is not allowed")
            val name = parts.last().lowercase()
            if (name in CONTROL_FILES || name.startsWith(".gitleaks") || name.endsWith(".lockfile") ||
                (parts.size >= 2 && parts[parts.size - 2] == "wrapper" && parts.dropLast(1).contains("gradle")) ||
                parts.first() == ".assay" || name.endsWith(".init.gradle") || name.endsWith(".init.gradle.kts")
            ) {
                throw AiException("The patch edits $path, which decides how Assay sees the repository, so it is not allowed")
            }
        }
        if (!diff.lineSequence().any { it.startsWith("@@") }) throw AiException("The patch has no hunks")
    }

    private val MOVE_LINE = Regex("""^(rename|copy) (?:from|to) (.+)$""")
    private val CONTROL_FILES = setOf(
        ".assay-accepted-risk.json", ".semgrepignore", "osv-scanner.toml", "verification-metadata.xml",
        "settings.gradle", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat",
        "init.gradle", "init.gradle.kts", ".gitmodules", ".gitattributes", ".gitignore",
    )
}
