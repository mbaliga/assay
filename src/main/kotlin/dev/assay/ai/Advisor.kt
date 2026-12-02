package dev.assay.ai

import dev.assay.required
import dev.assay.requireObject
import dev.assay.string
import dev.assay.stringOrNull
import dev.assay.Finding
import dev.assay.Fingerprints
import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.ProvingTestKindV1
import dev.assay.Redaction
import dev.assay.Severity

/** A versioned prompt loaded from `src/main/resources/prompts`. */
data class Prompt(val name: String, val version: String, val system: String, val userTemplate: String, val sha256: String) {
    fun user(inputJson: String): String = userTemplate.replace("{{input}}", inputJson)
}

object PromptCatalog {
    private const val SPLIT = "\n=====USER=====\n"

    fun load(name: String): Prompt {
        require(name.matches(Regex("[a-z]{3,16}"))) { "invalid prompt name" }
        val resource = "/prompts/$name.v1.txt"
        val text = PromptCatalog::class.java.getResourceAsStream(resource)?.use { it.readAllBytes().toString(Charsets.UTF_8) }
            ?: error("prompt resource $resource is not bundled")
        val parts = text.split(SPLIT)
        require(parts.size == 2) { "prompt $name is malformed" }
        return Prompt(name, "$name.v1", parts[0].trimEnd(), parts[1], Fingerprints.sha256(text.toByteArray()))
    }
}

/** Who and what produced an AI artifact. Recorded in every artifact's JSON and header. */
data class AiMeta(val provenance: AiProvenance, val promptVersion: String, val promptSha256: String)

/**
 * Immutable, read-only description of a finding that ALREADY exists. Built from a scanner-created
 * [Finding]; nothing in this package can construct a [Finding] (see AiCannotOriginateFindingsTest).
 */
data class FindingView(
    val scanner: String,
    val ruleId: String,
    val message: String,
    val file: String,
    val startLine: Int,
    val endLine: Int,
    val severity: Severity,
    val fingerprint: String,
    val context: String,
) {
    companion object {
        fun of(finding: Finding) = FindingView(
            scanner = finding.scanner.wireName,
            ruleId = finding.ruleId,
            message = Redaction.sanitize(finding.message),
            file = finding.location.file,
            startLine = finding.location.startLine,
            endLine = finding.location.endLine,
            severity = finding.severity,
            fingerprint = finding.fingerprint,
            context = Redaction.sanitize(finding.context).take(2_000),
        )
    }

    internal fun toJson(): JsonValue.Obj = Json.obj(
        "scanner" to Json.str(scanner),
        "ruleId" to Json.str(ruleId),
        "message" to Json.str(message),
        "file" to Json.str(file),
        "startLine" to Json.num(startLine),
        "endLine" to Json.num(endLine),
        "severity" to Json.str(severity.name),
        "context" to Json.str(context),
    )
}

/** Plain data; deliberately no field of type [Finding]. */
data class Triage(
    val exploitability: String,
    val note: String,
    val suggestedSeverity: Severity?,
    /** Never less severe than the scanner-derived severity: AI cannot lower the floor. */
    val effectiveSeverity: Severity,
    val meta: AiMeta,
)

data class Explanation(val markdown: String, val meta: AiMeta)

data class PatchProposal(val diff: String, val files: List<String>, val rationale: String, val meta: AiMeta)

enum class RunnerKind(val wireName: String, val extension: String, val fileName: String) {
    PLAIN_JVM("plain-jvm", "java", "AssayProvingTest.java"),
    PYTHON("python", "py", "assay_proving_test.py");

    companion object {
        fun fromWireName(value: String): RunnerKind = entries.firstOrNull { it.wireName == value }
            ?: throw AiException("unsupported runner '$value'", AiException.Kind.INVALID_RESPONSE)
    }
}

data class ProvingTestSource(
    val runner: RunnerKind,
    val fileName: String,
    val source: String,
    val description: String,
    val meta: AiMeta,
)

/**
 * The only things AI may do, each for a finding that already exists. Every output is validated and
 * redacted; an invalid output is a typed [AiException], never a silent retry.
 */
class AiAdvisor(private val provider: ModelProvider) {
    fun triage(view: FindingView): Triage {
        val prompt = PromptCatalog.load("triage")
        val (root, meta) = askJson(prompt, Json.obj("finding" to view.toJson()))
        val exploitability = root.string("exploitability")
        if (exploitability !in setOf("low", "medium", "high", "unknown")) invalid("triage exploitability")
        val suggested = root.stringOrNull("suggestedSeverity")?.takeIf { it != "null" }?.let { name ->
            Severity.entries.firstOrNull { it.name == name } ?: invalid("triage suggestedSeverity")
        }
        val effective = if (suggested != null && suggested.ordinal < view.severity.ordinal) suggested else view.severity
        return Triage(exploitability, clean(root.string("note"), 600), suggested, effective, meta)
    }

    fun explain(view: FindingView): Explanation {
        val prompt = PromptCatalog.load("explain")
        val (text, meta) = ask(prompt, Json.obj("finding" to view.toJson()))
        val markdown = text.trim().take(4_000)
        val headings = listOf("## What this is", "## Why it matters", "## How to fix it")
        if (headings.any { it !in markdown }) invalid("explanation is missing a required heading")
        return Explanation(markdown, meta)
    }

    /** [files] are the repository files the model may change, path to full text. */
    fun proposePatch(view: FindingView, files: Map<String, String>): PatchProposal {
        val prompt = PromptCatalog.load("propose")
        val input = Json.obj("finding" to view.toJson(), "files" to Json.obj(*files.map { it.key to Json.str(it.value) }.toTypedArray()))
        val (root, meta) = askJson(prompt, input)
        val diff = root.string("diff")
        val touched = DiffValidator.validate(diff, files.keys)
        return PatchProposal(if (diff.endsWith("\n")) diff else diff + "\n", touched, clean(root.stringOrNull("rationale").orEmpty(), 500), meta)
    }

    fun generateProvingTest(
        view: FindingView,
        provingId: String,
        files: Map<String, String>,
        patchDiff: String,
        kind: ProvingTestKindV1,
        runner: RunnerKind,
        literalSha256s: List<String> = emptyList(),
        targetFiles: List<String> = files.keys.sorted(),
    ): ProvingTestSource {
        val prompt = PromptCatalog.load("prove")
        val input = Json.obj(
            "finding" to view.toJson(),
            "provingId" to Json.str(provingId),
            "runner" to Json.str(runner.wireName),
            "testKind" to Json.str(kind.name),
            "targetFiles" to Json.arr(targetFiles.map { Json.str(it) }),
            "files" to Json.obj(*files.map { it.key to Json.str(it.value) }.toTypedArray()),
            "patch" to Json.str(patchDiff),
            // Computed by the engine: the model never sees the secret itself, only masked placeholders.
            "literalSha256s" to Json.arr(literalSha256s.map { Json.str(it) }),
        )
        val (root, meta) = askJson(prompt, input)
        val source = root.string("source")
        val fileName = root.string("fileName")
        TestSourceValidator.validate(runner, fileName, source, provingId)
        return ProvingTestSource(runner, fileName, if (source.endsWith("\n")) source else source + "\n", clean(root.stringOrNull("description").orEmpty(), 300), meta)
    }

    private fun ask(prompt: Prompt, input: JsonValue.Obj): Pair<String, AiMeta> {
        val completion = provider.complete(prompt.system, prompt.user("task=${prompt.name}\n" + Json.stringify(input)))
        // A model that emits something secret-shaped is a policy failure, not something to store.
        if (Redaction.containsLiteralSecret(completion.text)) {
            throw AiException("model output contained secret-like text and was discarded", AiException.Kind.POLICY)
        }
        return completion.text to AiMeta(completion.provenance, prompt.version, prompt.sha256)
    }

    private fun askJson(prompt: Prompt, input: JsonValue.Obj): Pair<JsonValue.Obj, AiMeta> {
        val (text, meta) = ask(prompt, input)
        val body = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val root = try {
            Json.parse(body).requireObject()
        } catch (e: Exception) {
            invalid("output is not a JSON object")
        }
        return root to meta
    }

    // AI text is never rewritten (that would corrupt code); a secret-shaped literal was already rejected in [ask].
    private fun clean(text: String, max: Int): String = text.trim().take(max)

    private fun invalid(what: String): Nothing =
        throw AiException("model output rejected: $what", AiException.Kind.INVALID_RESPONSE)
}

enum class DiffLineKind { HEADER, HUNK_HEADER, CONTEXT, REMOVED, ADDED, NO_NEWLINE }

data class DiffLine(val kind: DiffLineKind, val text: String)

/**
 * Classifies every line of a unified diff by its position, using the hunk headers' line counts. Looking
 * only at a line's first characters is wrong: a removed line whose text starts with `-- ` is `--- ...` and an
 * added line whose text starts with `++` is `+++ ...`, neither of which is a file header.
 */
object DiffParser {
    private val HUNK = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")

    fun parse(diff: String): List<DiffLine> {
        fun bad(why: String): Nothing = throw AiException("patch rejected: $why", AiException.Kind.INVALID_RESPONSE)
        val raw = diff.split("\n")
        val lines = if (raw.isNotEmpty() && raw.last().isEmpty()) raw.dropLast(1) else raw
        val out = mutableListOf<DiffLine>()
        var oldLeft = 0
        var newLeft = 0
        for (line in lines) {
            if (line.startsWith("\\")) {
                out += DiffLine(DiffLineKind.NO_NEWLINE, line)
                continue
            }
            if (oldLeft > 0 || newLeft > 0) {
                when {
                    line.startsWith("+") -> { if (newLeft == 0) bad("hunk has more added lines than its header says"); newLeft--; out += DiffLine(DiffLineKind.ADDED, line) }
                    line.startsWith("-") -> { if (oldLeft == 0) bad("hunk has more removed lines than its header says"); oldLeft--; out += DiffLine(DiffLineKind.REMOVED, line) }
                    line.startsWith(" ") || line.isEmpty() -> {
                        if (oldLeft == 0 || newLeft == 0) bad("hunk has more context lines than its header says")
                        oldLeft--; newLeft--; out += DiffLine(DiffLineKind.CONTEXT, line)
                    }
                    else -> bad("a hunk line does not start with space, + or -")
                }
                continue
            }
            val hunk = HUNK.find(line)
            if (hunk != null) {
                oldLeft = hunk.groupValues[2].ifEmpty { "1" }.toInt()
                newLeft = hunk.groupValues[4].ifEmpty { "1" }.toInt()
                out += DiffLine(DiffLineKind.HUNK_HEADER, line)
            } else {
                out += DiffLine(DiffLineKind.HEADER, line)
            }
        }
        if (oldLeft != 0 || newLeft != 0) bad("a hunk is shorter than its header says")
        return out
    }
}

/** Strict checks on a model-written unified diff. It may only edit files it was shown. */
object DiffValidator {
    private const val MAX_BYTES = 64 * 1024
    private const val MAX_FILES = 5
    private val PATH = Regex("[A-Za-z0-9_./@+-]{1,300}")
    private val FORBIDDEN_HEADERS = listOf(
        "new file mode", "deleted file mode", "old mode", "new mode", "rename ", "copy ",
        "similarity index", "GIT binary patch", "Binary files",
    )

    /** Returns the files the diff touches, or throws. */
    fun validate(diff: String, allowed: Set<String>): List<String> {
        fun bad(why: String): Nothing = throw AiException("patch rejected: $why", AiException.Kind.INVALID_RESPONSE)
        if (diff.isBlank()) bad("the diff is empty")
        if (diff.toByteArray().size > MAX_BYTES) bad("the diff is larger than 64 KiB")
        val files = linkedSetOf<String>()
        var hunks = 0
        for ((kind, line) in DiffParser.parse(diff)) {
            when (kind) {
                DiffLineKind.HUNK_HEADER -> hunks++
                DiffLineKind.HEADER -> when {
                    FORBIDDEN_HEADERS.any { line.startsWith(it) } -> bad("only in-place edits of existing files are allowed")
                    line.startsWith("diff --git ") -> {
                        val match = Regex("^diff --git a/(\\S+) b/(\\S+)$").find(line) ?: bad("malformed diff header")
                        if (match.groupValues[1] != match.groupValues[2]) bad("renames are not allowed")
                        files += checkPath(match.groupValues[1], allowed)
                    }
                    line.startsWith("--- ") || line.startsWith("+++ ") -> {
                        val target = line.substring(4)
                        if (target.startsWith("/dev/null")) bad("creating or deleting files is not allowed")
                        val prefix = if (line.startsWith("---")) "a/" else "b/"
                        if (!target.startsWith(prefix)) bad("malformed file header")
                        checkPath(target.removePrefix(prefix), allowed)
                    }
                    line.startsWith("index ") -> Unit
                    else -> bad("unexpected line outside a hunk")
                }
                else -> Unit
            }
        }
        if (files.isEmpty() || hunks == 0) bad("no hunks")
        if (files.size > MAX_FILES) bad("too many files")
        return files.toList()
    }

    private fun checkPath(path: String, allowed: Set<String>): String {
        fun bad(why: String): Nothing = throw AiException("patch rejected: $why", AiException.Kind.INVALID_RESPONSE)
        if (!PATH.matches(path) || path.startsWith("/") || path.split('/').any { it == ".." || it == "." || it.isEmpty() }) bad("unsafe path")
        if (path.startsWith(".git/") || path.startsWith(".github/") || path.endsWith(".gradle") || path.endsWith(".gradle.kts")) {
            bad("CI and build files are off limits")
        }
        if (path !in allowed) bad("the diff edits a file that was not shown to the model")
        return path
    }
}

/** Defence in depth: tests also run with no network, but a generated test must not even ask for one. */
object TestSourceValidator {
    private const val MAX_BYTES = 32 * 1024
    private val FORBIDDEN = mapOf(
        RunnerKind.PLAIN_JVM to listOf("java.net", "ProcessBuilder", "Runtime.getRuntime", "javax.net", "FileWriter", "Files.write", "Files.delete"),
        RunnerKind.PYTHON to listOf("socket", "subprocess", "urllib", "requests", "os.system", "os.remove", "shutil"),
    )

    fun validate(runner: RunnerKind, fileName: String, source: String, provingId: String) {
        fun bad(why: String): Nothing = throw AiException("proving test rejected: $why", AiException.Kind.INVALID_RESPONSE)
        if (fileName != runner.fileName) bad("file name must be ${runner.fileName}")
        if (source.toByteArray().size > MAX_BYTES) bad("larger than 32 KiB")
        if (runner == RunnerKind.PLAIN_JVM && "class AssayProvingTest" !in source) bad("class AssayProvingTest is required")
        if ("ASSAY-TEST" !in source || provingId !in source) bad("the test must print the ASSAY-TEST protocol lines for its proving id")
        FORBIDDEN.getValue(runner).firstOrNull { it in source }?.let { bad("uses $it") }
        if (Redaction.containsLiteralSecret(source)) bad("contains a secret-like literal")
    }
}
