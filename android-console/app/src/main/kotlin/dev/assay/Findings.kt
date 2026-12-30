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
    /**
     * The release-check properties the engine added to this finding (docs/RELEASE-CHECK.md, "Reading the result"), keyed
     * by their SARIF names. Display only: none of them is computed here.
     */
    val properties: Map<String, String> = emptyMap(),
) {
    val isSecret: Boolean get() = scanner == SCANNER_GITLEAKS

    /**
     * A low-confidence secret match (a keyword plus a random-looking value). A person may mark it "not a secret"
     * with a reason; every provider-format key (AWS, GitHub, Stripe, private keys, ...) must be rotated instead.
     * Mirrors the engine's SeverityPolicy.LOW_CONFIDENCE_SECRET_RULES.
     */
    val canBeMarkedNotASecret: Boolean get() = isSecret &&
        (ruleId in LOW_CONFIDENCE_SECRET_RULES || ((ruleId == "gcp-api-key" || ruleId == "assay-android-gcp-api-key") && (file == "google-services.json" || file.endsWith("/google-services.json"))))

    /**
     * A finding whose evidence is a password or key: every secret, Assay's committed-password and admin-key rules, and
     * any rule whose id names one. It is never sent to a model. Mirrors the engine's CredentialRules.
     */
    val isCredential: Boolean get() = isSecret || ruleId in CREDENTIAL_RULES || CREDENTIAL_NAMED.containsMatchIn(ruleId)

    /** A committed password, key or keystore found by Semgrep or MobSF: removed and rotated, never accepted. */
    val isCommittedCredential: Boolean get() = ruleId in CREDENTIAL_RULES || (scanner == SCANNER_MOBSF && CREDENTIAL_NAMED.containsMatchIn(ruleId))

    /** `release` or `debug`: which APK MobSF scanned. Null for other scanners or older runs. */
    val apkVariant: String? get() = properties[PROP_APK_VARIANT]

    /** A MobSF finding every debug build raises, kept as SEV4 because the release build could not be scanned. */
    val expectedInDebugBuild: Boolean get() = properties[PROP_EXPECTED_IN_DEBUG_BUILD] == "true"

    /** Why the engine lowered this finding's severity, in its own words. */
    val severityReason: String? get() = properties[PROP_SEVERITY_REASON]

    /** Where an npm package was installed from, when that was not the npm registry. */
    val packageSource: String? get() = properties[PROP_PACKAGE_SOURCE]

    /** True when the installed version is past the advisory's stated range (the reason the severity was lowered). */
    val versionPastAdvisoryRange: Boolean get() = properties[PROP_VERSION_PAST_ADVISORY_RANGE] == "true"

    /** Why a non-registry package kept its severity. */
    val packageSourceNote: String? get() = properties[PROP_PACKAGE_SOURCE_NOTE]

    /** Plain-language notes from the release-check properties, in a fixed order. Empty when there are none. */
    fun releaseNotes(): List<String> = buildList {
        when (apkVariant) {
            "release" -> add("MobSF scanned the release APK.")
            "debug" -> add("MobSF scanned the debug APK: the release build could not be made, so this says nothing about the release build.")
        }
        if (expectedInDebugBuild) add("Expected in a debug build, so it does not block the release.")
        severityReason?.let { add(it) }
        packageSource?.let { add("Installed from $it, not the npm registry.") }
        if (versionPastAdvisoryRange) add("The installed version is past the advisory's affected range.")
        packageSourceNote?.let { add(it) }
    }

    /** MobSF reports against its own analysis sections, not repository files. */
    val isRepositoryFile: Boolean get() = scanner != SCANNER_MOBSF

    companion object {
        const val SCANNER_GITLEAKS = "Gitleaks"
        val LOW_CONFIDENCE_SECRET_RULES = setOf(
        "generic-api-key", "assay-android-xml-secret-string", "assay-android-buildconfig-secret", "assay-android-manifest-secret", "assay-android-manifest-secret-value-first", "assay-android-placeholder-secret", "assay-android-header-secret", "assay-android-typed-secret", "assay-android-pair-secret", "assay-android-auth-header-token", "assay-android-basic-credentials", "assay-supabase-anon-key", "assay-android-key-assignment", "assay-android-call-arg-secret", "assay-android-url-query-secret", "assay-android-password-assignment", "assay-android-pass-assignment", "assay-android-positional-password", "assay-android-app-password", "assay-android-xml-password", "assay-android-password-property", "assay-android-random-resource", "assay-android-short-key", "assay-android-buildconfig-value", "assay-android-xml-defaults-secret", "assay-android-basic-auth-literal", "assay-android-native-key", "assay-android-random-config-hex", "assay-android-random-config-value", "assay-android-named-value", "assay-android-secret-key-spec", "assay-android-key-line-value", "assay-android-key-getter-value", "assay-android-random-hex-literal", "assay-android-random-literal", "facebook-secret", "mapbox-api-token", "algolia-api-key", "assay-committed-truststore", "assay-committed-debug-keystore", "assay-url-credentials",
    )
        val CREDENTIAL_RULES = setOf(
            "assay.android.gradle.signing-password-committed",
            "assay.android.gradle.groovy-signing-password-committed",
            "assay.android.gradle-properties-signing-password",
            "assay.android.gradle.signing-password-fallback",
            "assay.backend.service-role-jwt",
            "assay.backend.service-account-key-file",
            "assay.backend.admin-key-in-client",
            "assay.backend.java.admin-key-in-client",
        )
        private val CREDENTIAL_NAMED = Regex("(?i)(secret|password|passwd|credential|api[_.-]?key|private[_.-]?key|token|hardcoded)")
        const val SCANNER_MOBSF = "MobSF"
        val SCANNERS = listOf("Gitleaks", "Semgrep", "OSV-Scanner", "MobSF")
        val SEVERITIES = listOf("SEV1", "SEV2", "SEV3", "SEV4")

        const val PROP_APK_VARIANT = "assay.apkVariant"
        const val PROP_EXPECTED_IN_DEBUG_BUILD = "assay.expectedInDebugBuild"
        const val PROP_SEVERITY_REASON = "assay.severityReason"
        const val PROP_PACKAGE_SOURCE = "assay.packageSource"
        const val PROP_VERSION_PAST_ADVISORY_RANGE = "assay.versionPastAdvisoryRange"
        const val PROP_PACKAGE_SOURCE_NOTE = "assay.packageSourceNote"

        /** The only properties the console reads besides the ratified ones; anything else is ignored. */
        val RELEASE_PROPERTIES = listOf(
            PROP_APK_VARIANT, PROP_EXPECTED_IN_DEBUG_BUILD, PROP_SEVERITY_REASON,
            PROP_PACKAGE_SOURCE, PROP_VERSION_PAST_ADVISORY_RANGE, PROP_PACKAGE_SOURCE_NOTE,
        )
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
    /** The engine version that made the run (tool.version); null when the index does not say. */
    val toolVersion: String? = null,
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
        val toolVersion = root.optJSONObject("tool")?.optString("version")?.takeIf { it.matches(Regex("[0-9A-Za-z.+-]{1,40}")) }
        FindingsIndex(id, source, completeness, explanation, root.getString("finishedAt"), path, digest, count, toolVersion)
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
            properties = releaseProperties(props, where),
        )
    }

    /**
     * The optional release-check properties. Each must be a string when present; `assay.apkVariant` must be release or
     * debug and the two flags must be "true" or "false", so a malformed value fails closed like any other field.
     */
    private fun releaseProperties(props: JSONObject, where: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (key in AuditFinding.RELEASE_PROPERTIES) {
            if (!props.has(key) || props.isNull(key)) continue
            val value = props.get(key) as? String ?: throw IllegalArgumentException("$where: $key is not text")
            if (value.isBlank()) continue
            when (key) {
                AuditFinding.PROP_APK_VARIANT -> require(value == "release" || value == "debug") { "$where: unknown APK variant" }
                AuditFinding.PROP_EXPECTED_IN_DEBUG_BUILD, AuditFinding.PROP_VERSION_PAST_ADVISORY_RANGE ->
                    require(value == "true" || value == "false") { "$where: $key must be true or false" }
            }
            out[key] = value.take(600)
        }
        return out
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
    /** What the audit published about the repository's accepted-risk file, if it has one. */
    val risk: AcceptedRiskReport = AcceptedRiskReport.NONE,
    /** Which scanners the audit says ran (runs/<id>/scanners.v1.json). Null: the run did not record it. */
    val scanners: ScannerCoverage? = null,
) {
    /** A live acceptance for [finding], as evaluated by the engine on the run's date. */
    fun acceptanceFor(finding: AuditFinding): AcceptedRiskEntry? = risk.accepted[finding.fingerprint]

    /** An acceptance that has run out: the finding counts as open again. */
    fun expiredFor(finding: AuditFinding): AcceptedRiskEntry? = risk.expired[finding.fingerprint]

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

data class FindingsFilter(
    val scanner: String? = null,
    val onlyNew: Boolean = false,
    val showHidden: Boolean = false,
    /** Accepted risks are listed only on request; the count of them is always shown. */
    val hideAccepted: Boolean = true,
)

/** The reason and period being typed into the "accept this risk" dialog. */
/** [notASecret]: the person is marking a low-confidence secret match as not a secret, rather than accepting a risk. */
data class AcceptDraft(val reason: String = "", val days: Int = 90, val notASecret: Boolean = false) {
    val valid: Boolean get() = reason.trim().length in 10..500 && days in AcceptDraft.PERIODS

    companion object {
        val PERIODS = listOf(30, 90, 180, 365)
    }
}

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
    /** Non-null while the "accept this risk" dialog is showing. */
    val acceptDraft: AcceptDraft? = null,
    /** Opened from the release check: Back from the finding returns there instead of to the list. */
    val fromRelease: Boolean = false,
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

/**
 * The engine's `scanners.v1.json` for a run: each of the four scanners and whether it ran. A release check reads
 * Ready only when all four ran. Display and verdict only: the console never changes it.
 */
data class ScannerCoverage(val states: Map<String, String>) {
    /** Display names of the scanners that did not run, in a fixed order. */
    val notRun: List<String> get() = WIRE.filter { states[it.first] != RAN }.map { it.second }

    /** Display names of the scanners the audit was not asked to run (a failed one is already in the explanation). */
    val notRequested: List<String> get() = WIRE.filter { states[it.first] == NOT_RUN }.map { it.second }

    companion object {
        const val MAX_BYTES = 16 * 1024
        const val RAN = "ran"
        const val NOT_RUN = "not-run"
        val ALL = ScannerCoverage(mapOf("gitleaks" to RAN, "semgrep" to RAN, "osv" to RAN, "mobsf" to RAN))
        private val WIRE = listOf("gitleaks" to "Gitleaks", "semgrep" to "Semgrep", "osv" to "OSV-Scanner", "mobsf" to "MobSF")
        private val STATES = setOf(RAN, "failed", "unavailable", NOT_RUN)

        fun path(runId: String) = ".assay/runs/$runId/scanners.v1.json"

        /** Strict: an unexpected shape throws, and the caller treats the run as not recording its scanners. */
        fun parse(text: String): ScannerCoverage {
            if (text.length > MAX_BYTES) throw FindingsFormatException("The scanner record is too large.")
            try {
                val root = JSONObject(text)
                require(root.getString("schemaVersion") == "1.0.0") { "unsupported version" }
                val o = root.getJSONObject("scanners")
                val states = WIRE.associate { (wire, _) -> wire to o.getString(wire).also { require(it in STATES) { "unknown state" } } }
                return ScannerCoverage(states)
            } catch (e: JSONException) {
                throw FindingsFormatException("The scanner record is not in the expected shape.")
            } catch (e: IllegalArgumentException) {
                throw FindingsFormatException("The scanner record failed validation: ${e.message}.")
            }
        }
    }
}

/** One accepted-risk entry, as the engine evaluated it. Display only: the console never writes this file's meaning. */
data class AcceptedRiskEntry(
    val fingerprint: String,
    val reason: String,
    val acceptedBy: String,
    val acceptedAt: String,
    val expires: String,
    /** The person marked a low-confidence secret match as not a secret at all. The only way a secret finding is accepted. */
    val notASecret: Boolean = false,
)

/** The engine's `accepted-risk.v1.json` for a run. Findings are never altered by it. */
data class AcceptedRiskReport(
    val accepted: Map<String, AcceptedRiskEntry>,
    val expired: Map<String, AcceptedRiskEntry>,
    /** Set when the file in the repository was malformed and the engine ignored it. */
    val error: String?,
    val present: Boolean,
) {
    companion object {
        val NONE = AcceptedRiskReport(emptyMap(), emptyMap(), null, present = false)
        const val MAX_BYTES = 512 * 1024
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

        fun path(runId: String) = ".assay/runs/$runId/accepted-risk.v1.json"

        /** Strict: anything unexpected makes the whole report untrusted (the caller shows no acceptances). */
        fun parse(text: String): AcceptedRiskReport {
            if (text.length > MAX_BYTES) throw FindingsFormatException("The accepted-risk report is too large.")
            try {
                val root = JSONObject(text)
                require(root.getString("schemaVersion") == "1.0.0") { "unsupported version" }
                val source = root.getJSONObject("source")
                return AcceptedRiskReport(
                    accepted = entries(root.getJSONArray("accepted")),
                    expired = entries(root.getJSONArray("expired")),
                    error = if (source.has("error")) source.getString("error").take(300) else null,
                    present = source.getBoolean("present"),
                )
            } catch (e: JSONException) {
                throw FindingsFormatException("The accepted-risk report is not in the expected shape.")
            } catch (e: IllegalArgumentException) {
                throw FindingsFormatException("The accepted-risk report failed validation: ${e.message}.")
            }
        }

        private fun entries(array: JSONArray): Map<String, AcceptedRiskEntry> {
            require(array.length() <= 1_000) { "too many entries" }
            val out = LinkedHashMap<String, AcceptedRiskEntry>()
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val fp = o.getString("fingerprint")
                require(SHA256.matches(fp)) { "invalid fingerprint" }
                val at = o.getString("acceptedAt")
                val expires = o.getString("expires")
                require(DATE.matches(at) && DATE.matches(expires)) { "invalid date" }
                out[fp] = AcceptedRiskEntry(fp, o.getString("reason").take(500), o.getString("acceptedBy").take(64), at, expires, o.optBoolean("notASecret", false))
            }
            return out
        }
    }
}

/**
 * Adds one entry to the repository's `.assay-accepted-risk.json` text, keeping the other entries and the engine's
 * rules (one entry per fingerprint, sorted). Throws when the existing file is not valid, so a broken file is never
 * silently replaced.
 */
object AcceptedRiskEdit {
    const val FILE = ".assay-accepted-risk.json"
    /** One branch for every decision made before the pull request is merged, so two decisions never conflict. */
    const val BRANCH = "assay/accepted-risk"
    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

    fun addEntry(existing: String?, entry: AcceptedRiskEntry): String {
        require(entry.reason.trim().length in 10..500) { "Say why this is acceptable, in 10 to 500 characters." }
        require(DATE.matches(entry.acceptedAt) && DATE.matches(entry.expires)) { "Invalid date." }
        val items = ArrayList<JSONObject>()
        if (existing != null) {
            try {
                val root = JSONObject(existing)
                require(root.getString("schemaVersion") == "1.0.0") { "The existing $FILE has an unsupported version." }
                val array = root.getJSONArray("accepted")
                for (i in 0 until array.length()) items += array.getJSONObject(i)
            } catch (e: JSONException) {
                throw IllegalArgumentException("The existing $FILE is not valid. Fix it on GitHub first.")
            }
        }
        val kept = items.filter { it.optString("fingerprint") != entry.fingerprint }
        val added = JSONObject().put("fingerprint", entry.fingerprint).put("reason", entry.reason.trim())
            .put("acceptedBy", entry.acceptedBy).put("acceptedAt", entry.acceptedAt).put("expires", entry.expires)
        if (entry.notASecret) added.put("notASecret", true)
        val sorted = (kept + added).sortedBy { it.optString("fingerprint") }
        val array = JSONArray()
        sorted.forEach { array.put(it) }
        return JSONObject().put("schemaVersion", "1.0.0").put("accepted", array).toString(2) + "\n"
    }
}
