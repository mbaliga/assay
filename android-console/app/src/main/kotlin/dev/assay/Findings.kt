package dev.assay

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest

/**
 * One finding as published by the engine in `findings.sarif`. The console only DISPLAYS these
 * (CLAUDE.md rule 1, amended by the execution brief): it never creates, edits or re-scores one.
 */
data class AuditFinding(
    val fingerprint: String,
    val scanner: String,
    val ruleId: String,
    val severity: String,
    val message: String,
    val file: String,
    val startLine: Int,
    val endLine: Int,
    /** Snippet exactly as the engine redacted it; may be empty. */
    val snippet: String,
) {
    val isSecret: Boolean get() = scanner == SCANNER_GITLEAKS

    /** MobSF reports against its own analysis sections, not repository files. */
    val isRepositoryFile: Boolean get() = scanner != SCANNER_MOBSF

    companion object {
        const val SCANNER_GITLEAKS = "Gitleaks"
        const val SCANNER_MOBSF = "MobSF"
        val SCANNERS = listOf("Gitleaks", "Semgrep", "OSV-Scanner", "MobSF")
        val SEVERITIES = listOf("SEV1", "SEV2", "SEV3", "SEV4")
    }
}

/** What the index says about the findings file of one run. */
data class FindingsIndex(
    val runId: String,
    val sourceCommit: String,
    val completeness: String,
    val explanation: String?,
    val finishedAt: String,
    val findingsPath: String?,
    val findingsSha256: String?,
    val findingsCount: Int,
) {
    /** `.assay/runs/<runId>/<path>` on the output branch. */
    val findingsFile: String? get() = findingsPath?.let { ".assay/runs/$runId/$it" }
}

/** The engine's integrity or schema rules were not met. Always fail closed: no findings are shown. */
class FindingsFormatException(message: String) : Exception(message)

object FindingsParser {
    const val INDEX_PATH = ".assay/assay-index.v1.json"
    const val MAX_BYTES = 8 * 1024 * 1024

    private val sha256 = Regex("[0-9a-f]{64}")
    private val sha1 = Regex("[0-9a-f]{40}")
    private val runId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")
    private val fileName = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")

    fun parseIndex(text: String): FindingsIndex = guarded("index") {
        require(text.length in 2..2 * 1024 * 1024) { "size rejected" }
        val root = JSONObject(text)
        val completeness = root.getString("completeness")
        require(completeness in setOf("COMPLETE", "PARTIAL", "FAILED")) { "unknown completeness" }
        val id = root.getString("runId")
        require(runId.matches(id)) { "invalid run id" }
        val source = root.getString("sourceCommit")
        require(sha1.matches(source)) { "invalid source commit" }
        val explanation = if (root.isNull("explanation")) null else root.optString("explanation").ifBlank { null }
        require(completeness == "COMPLETE" || explanation != null) { "$completeness without an explanation" }
        val files = root.getJSONArray("findingFiles")
        require(files.length() <= 1) { "more than one findings file" }
        var path: String? = null
        var digest: String? = null
        var count = 0
        if (files.length() == 1) {
            val file = files.getJSONObject(0)
            path = file.getString("path")
            require(fileName.matches(path) && !path.contains("..")) { "invalid findings path" }
            digest = file.getString("sha256")
            require(sha256.matches(digest)) { "invalid findings digest" }
            count = file.getInt("count")
            require(count in 0..100_000) { "invalid findings count" }
        }
        FindingsIndex(id, source, completeness, explanation, root.getString("finishedAt"), path, digest, count)
    }

    /**
     * Parses `findings.sarif` for [index]. The bytes must match the index's SHA-256 and count, the
     * document must be SARIF 2.1.0 with one run, and every result must carry every field the engine
     * writes. Anything else throws [FindingsFormatException].
     */
    fun parseFindings(text: String, index: FindingsIndex): List<AuditFinding> = guarded("findings") {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size in 2..MAX_BYTES) { "size rejected" }
        val expected = requireNotNull(index.findingsSha256) { "the index lists no findings file" }
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(actual == expected) { "SHA-256 does not match the index" }
        val root = JSONObject(text)
        require(root.getString("version") == "2.1.0") { "not SARIF 2.1.0" }
        val runs = root.getJSONArray("runs")
        require(runs.length() == 1) { "expected exactly one run" }
        val results = runs.getJSONObject(0).getJSONArray("results")
        require(results.length() == index.findingsCount) { "finding count does not match the index" }
        val seen = HashSet<String>()
        val findings = ArrayList<AuditFinding>(results.length())
        for (position in 0 until results.length()) {
            val finding = parseResult(results.getJSONObject(position), position)
            require(seen.add(finding.fingerprint)) { "duplicate fingerprint at result $position" }
            findings += finding
        }
        findings
    }

    private fun parseResult(result: JSONObject, position: Int): AuditFinding {
        val where = "result $position"
        val props = result.getJSONObject("properties")
        val fingerprint = result.getJSONObject("partialFingerprints").getString("assayFingerprint/v1")
        require(sha256.matches(fingerprint)) { "$where: invalid fingerprint" }
        val scanner = props.getString("scannerName")
        require(scanner in AuditFinding.SCANNERS) { "$where: unknown scanner" }
        val severity = props.getString("assaySeverity")
        require(severity in AuditFinding.SEVERITIES) { "$where: unknown severity" }
        val ruleId = result.getString("ruleId")
        require(ruleId.isNotBlank() && ruleId.length <= 300) { "$where: invalid rule id" }
        val locations = result.getJSONArray("locations")
        require(locations.length() >= 1) { "$where: no location" }
        val physical = locations.getJSONObject(0).getJSONObject("physicalLocation")
        val file = physical.getJSONObject("artifactLocation").getString("uri")
        require(file.isNotBlank() && !file.startsWith("/") && !file.split('/').contains("..")) { "$where: invalid file path" }
        val region = physical.getJSONObject("region")
        val start = region.getInt("startLine")
        val end = region.optInt("endLine", start)
        require(start >= 1 && end >= start) { "$where: invalid line range" }
        return AuditFinding(
            fingerprint = fingerprint,
            scanner = scanner,
            ruleId = ruleId,
            severity = severity,
            message = result.getJSONObject("message").getString("text").take(4000),
            file = file,
            startLine = start,
            endLine = end,
            snippet = region.optJSONObject("snippet")?.optString("text").orEmpty().take(2000),
        )
    }

    private fun <T> guarded(what: String, block: () -> T): T = try {
        block()
    } catch (e: FindingsFormatException) {
        throw e
    } catch (e: JSONException) {
        throw FindingsFormatException("The $what file is not in the expected shape (${e.message?.take(120)}).")
    } catch (e: IllegalArgumentException) {
        throw FindingsFormatException("The $what file failed validation: ${e.message}.")
    }
}

/** Comparison of the displayed run against the latest older COMPLETE run. */
data class FindingsDiff(
    val previousRunId: String,
    val newFingerprints: Set<String>,
    /** Null when either run was not COMPLETE: a scanner that did not run would make findings look fixed. */
    val resolvedCount: Int?,
)

object FindingsComparer {
    fun compare(current: List<AuditFinding>, currentComplete: Boolean, previousRunId: String, previous: List<AuditFinding>): FindingsDiff {
        val before = previous.mapTo(HashSet()) { it.fingerprint }
        val now = current.mapTo(HashSet()) { it.fingerprint }
        return FindingsDiff(
            previousRunId = previousRunId,
            newFingerprints = now - before,
            resolvedCount = if (currentComplete) (before - now).size else null,
        )
    }
}

/** Everything the findings screens need for one repository. */
data class FindingsSnapshot(
    val index: FindingsIndex,
    val findings: List<AuditFinding>,
    /** Null: no earlier COMPLETE run could be read, so "new since last run" is unavailable (never "everything is new"). */
    val diff: FindingsDiff?,
    val diffNote: String?,
    /** The branch-head commit every read for this snapshot was pinned to; explanations are read at it too. */
    val ref: String = "",
) {
    fun isNew(finding: AuditFinding): Boolean = diff?.newFingerprints?.contains(finding.fingerprint) == true

    fun countBySeverity(items: List<AuditFinding> = findings): Map<String, Int> =
        AuditFinding.SEVERITIES.associateWith { sev -> items.count { it.severity == sev } }
}

/** "Hide on this device" state. Local only; the engine is never told. */
interface HiddenStore {
    fun hidden(repo: String): Set<String>
    fun hide(repo: String, fingerprint: String)
    fun unhide(repo: String, fingerprint: String)
}

class InMemoryHiddenStore : HiddenStore {
    private val items = HashMap<String, Set<String>>()
    override fun hidden(repo: String): Set<String> = items[repo].orEmpty()
    override fun hide(repo: String, fingerprint: String) { items[repo] = hidden(repo) + fingerprint }
    override fun unhide(repo: String, fingerprint: String) { items[repo] = hidden(repo) - fingerprint }
}

class PreferencesHiddenStore(context: android.content.Context) : HiddenStore {
    private val prefs = context.applicationContext.getSharedPreferences("assay_hidden", android.content.Context.MODE_PRIVATE)

    override fun hidden(repo: String): Set<String> =
        runCatching { JSONArray(prefs.getString(repo, "[]")).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }
            .getOrDefault(emptySet())

    override fun hide(repo: String, fingerprint: String) = save(repo, hidden(repo) + fingerprint)
    override fun unhide(repo: String, fingerprint: String) = save(repo, hidden(repo) - fingerprint)

    private fun save(repo: String, items: Set<String>) {
        prefs.edit().putString(repo, JSONArray(items.toList()).toString()).apply()
    }
}

/** Links back to the audited commit on GitHub. */
object FindingLinks {
    fun blob(repo: RepoRef, commit: String, finding: AuditFinding): String {
        val path = finding.file.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val lines = if (finding.endLine > finding.startLine) "#L${finding.startLine}-L${finding.endLine}" else "#L${finding.startLine}"
        return "https://github.com/${repo.slug}/blob/$commit/$path$lines"
    }
}

/** Issue text for a NON-secret finding. Secret findings never get one (see [AuditFinding.isSecret]). */
object IssueText {
    fun title(finding: AuditFinding): String = "[Assay ${finding.severity}] ${finding.ruleId} in ${finding.file}".take(200)

    fun body(repo: RepoRef, index: FindingsIndex, finding: AuditFinding): String = buildString {
        appendLine("Reported by Assay (${finding.scanner}) from run `${index.runId}` at commit `${index.sourceCommit}`.")
        appendLine()
        appendLine("- Severity: ${finding.severity}")
        appendLine("- Rule: `${finding.ruleId}`")
        appendLine("- Location: ${FindingLinks.blob(repo, index.sourceCommit, finding)}")
        appendLine()
        appendLine(finding.message.take(2000))
    }
}

data class FindingsFilter(val scanner: String? = null, val onlyNew: Boolean = false, val showHidden: Boolean = false)

data class IssueDraft(val fingerprint: String, val title: String, val body: String, val isPublic: Boolean)

/** Which repository's findings are open, the filter, the open detail and any issue awaiting confirmation. */
data class FindingsView(
    val key: String,
    val filter: FindingsFilter = FindingsFilter(),
    val detail: String? = null,
    val issueDraft: IssueDraft? = null,
    val busy: Boolean = false,
    val message: UiMessage? = null,
    val explanation: ExplanationState = ExplanationState.None,
    /** True while the "propose a fix" confirmation is showing. */
    val proposeAsk: Boolean = false,
)

/** An AI-written explanation published beside the evidence. Always shown as AI output, never as a finding. */
data class AiExplanation(val kind: String, val provider: String, val model: String, val text: String) {
    val isCloud: Boolean get() = kind == "CLOUD"
    val isFake: Boolean get() = kind == "FAKE"

    fun label(): String = when (kind) {
        "LOCAL" -> "on-device model ($provider, $model)"
        "CLOUD" -> "cloud model ($provider, $model)"
        else -> "FAKE test provider, not a real model"
    }

    companion object {
        private val HEADER = Regex("^<!-- assay-ai v1 kind=(LOCAL|CLOUD|FAKE) provider=([a-z0-9][a-z0-9._-]{0,63}) model=([A-Za-z0-9._:/-]{1,128}) -->\n")
        const val MAX_CHARS = 8_000

        fun path(runId: String, fingerprint: String) = ".assay/runs/$runId/evidence/$fingerprint.explanation.md"

        /** Strict: without the engine's header line the text is not shown at all. */
        fun parse(raw: String): AiExplanation {
            if (raw.length > MAX_CHARS + 600) throw FindingsFormatException("The explanation is larger than expected.")
            val header = HEADER.find(raw) ?: throw FindingsFormatException("The explanation has no valid AI header, so it is not shown.")
            val body = raw.substring(header.range.last + 1).trim()
            if (body.isEmpty()) throw FindingsFormatException("The explanation is empty.")
            return AiExplanation(header.groupValues[1], header.groupValues[2], header.groupValues[3], body.take(MAX_CHARS))
        }
    }
}

sealed interface ExplanationState {
    data object None : ExplanationState
    data object Loading : ExplanationState
    data object Missing : ExplanationState
    data class Ready(val explanation: AiExplanation) : ExplanationState
    data class Rejected(val reason: String) : ExplanationState
}
