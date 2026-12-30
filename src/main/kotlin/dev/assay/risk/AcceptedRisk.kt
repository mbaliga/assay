package dev.assay.risk

import dev.assay.CredentialRules
import dev.assay.Finding
import dev.assay.Fingerprints
import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.Scanner
import dev.assay.SeverityPolicy
import dev.assay.requireArray
import dev.assay.requireObject
import dev.assay.string
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/** The accepted-risk file is malformed. A bad file never hides a finding: it is reported and ignored. */
class AcceptedRiskException(message: String) : Exception(message)

/** One person's dated decision to live with one finding for a while. */
data class AcceptedEntry(
    val fingerprint: String,
    val reason: String,
    val acceptedBy: String,
    val acceptedAt: LocalDate,
    val expires: LocalDate,
    /**
     * The person says this match is not a secret at all (a placeholder, a public identifier, a false alarm). It is the
     * only way a Gitleaks finding can carry an acceptance, and only for a low-confidence rule
     * ([dev.assay.SeverityPolicy.LOW_CONFIDENCE_SECRET_RULES]); a real secret must be rotated.
     */
    val notASecret: Boolean = false,
)

/**
 * `.assay-accepted-risk.json` in the scanned repository. It is DATA, never an instruction: it cannot remove,
 * edit or re-score a finding. The engine only reads it, matches fingerprints, and reports which findings carry
 * a live acceptance. Acceptance always expires, and a committed secret cannot be accepted at all (it must be
 * rotated).
 */
object AcceptedRiskFile {
    const val NAME = ".assay-accepted-risk.json"
    const val MAX_BYTES = 512 * 1024
    const val MAX_ENTRIES = 1_000
    const val MAX_DAYS = 366L
    private val SHA256 = Regex("[0-9a-f]{64}")

    fun parse(text: String): List<AcceptedEntry> {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) throw AcceptedRiskException("the file is larger than 512 KB")
        val root = try { Json.parse(text).requireObject() } catch (e: Exception) { throw AcceptedRiskException("the file is not valid JSON") }
        val extra = root.values.keys - setOf("schemaVersion", "accepted")
        if (extra.isNotEmpty()) throw AcceptedRiskException("unknown field '${extra.first()}'")
        if (root.values["schemaVersion"]?.let { (it as? JsonValue.Str)?.value } != "1.0.0") throw AcceptedRiskException("schemaVersion must be 1.0.0")
        val items = try { root.values["accepted"]!!.requireArray("$.accepted").values } catch (e: Exception) { throw AcceptedRiskException("accepted must be an array") }
        if (items.size > MAX_ENTRIES) throw AcceptedRiskException("more than $MAX_ENTRIES entries")
        val seen = HashSet<String>()
        return items.mapIndexed { index, item ->
            val where = "accepted[$index]"
            val obj = try { item.requireObject() } catch (e: Exception) { throw AcceptedRiskException("$where is not an object") }
            val unknown = obj.values.keys - setOf("fingerprint", "reason", "acceptedBy", "acceptedAt", "expires", "notASecret")
            if (unknown.isNotEmpty()) throw AcceptedRiskException("$where has unknown field '${unknown.first()}'")
            fun field(name: String) = try { obj.string(name) } catch (e: Exception) { throw AcceptedRiskException("$where.$name is missing or not text") }
            val fingerprint = field("fingerprint")
            if (!SHA256.matches(fingerprint)) throw AcceptedRiskException("$where.fingerprint is not a 64-character hex fingerprint")
            if (!seen.add(fingerprint)) throw AcceptedRiskException("$where repeats a fingerprint")
            val reason = field("reason").trim()
            if (reason.length !in 10..500) throw AcceptedRiskException("$where.reason must be 10 to 500 characters: say why this is acceptable")
            val by = field("acceptedBy").trim()
            if (by.isEmpty() || by.length > 64 || by.any { it.isISOControl() }) throw AcceptedRiskException("$where.acceptedBy must name a person (1 to 64 characters)")
            val at = date(field("acceptedAt"), "$where.acceptedAt")
            val expires = date(field("expires"), "$where.expires")
            if (!expires.isAfter(at)) throw AcceptedRiskException("$where.expires must be after acceptedAt")
            if (ChronoUnit.DAYS.between(at, expires) > MAX_DAYS) throw AcceptedRiskException("$where is accepted for more than a year: acceptance must expire sooner")
            val notASecret = when (val v = obj.values["notASecret"]) {
                null -> false
                is JsonValue.Bool -> v.value
                else -> throw AcceptedRiskException("$where.notASecret must be true or false")
            }
            AcceptedEntry(fingerprint, reason, by, at, expires, notASecret)
        }
    }

    /** Canonical text, sorted by fingerprint, so two people adding entries produce a minimal diff. */
    fun encode(entries: List<AcceptedEntry>): String = Json.stringify(
        Json.obj(
            "schemaVersion" to Json.str("1.0.0"),
            "accepted" to Json.arr(
                entries.sortedBy { it.fingerprint }.map(::entryJson),
            ),
        ),
        pretty = true,
    ) + "\n"

    /** One entry as JSON; `notASecret` is written only when true, so older files and readers are unchanged. */
    fun entryJson(e: AcceptedEntry): JsonValue {
        val fields = mutableListOf<Pair<String, JsonValue>>(
            "fingerprint" to Json.str(e.fingerprint), "reason" to Json.str(e.reason), "acceptedBy" to Json.str(e.acceptedBy),
            "acceptedAt" to Json.str(e.acceptedAt.toString()), "expires" to Json.str(e.expires.toString()),
        )
        if (e.notASecret) fields += "notASecret" to Json.bool(true)
        return Json.obj(*fields.toTypedArray())
    }

    private fun date(text: String, where: String): LocalDate = try {
        LocalDate.parse(text)
    } catch (e: DateTimeParseException) {
        throw AcceptedRiskException("$where is not a date (YYYY-MM-DD)")
    }
}

/** What reading the file from a repository found. */
sealed interface AcceptedRiskSource {
    data object Missing : AcceptedRiskSource
    data class Loaded(val entries: List<AcceptedEntry>, val sha256: String) : AcceptedRiskSource
    data class Invalid(val reason: String) : AcceptedRiskSource
}

data class RiskEvaluation(
    val accepted: List<AcceptedEntry>,
    val expired: List<AcceptedEntry>,
    /** Entries whose finding is not in this run: the finding is gone, so the entry can be removed. */
    val unmatched: List<AcceptedEntry>,
    val refused: List<Pair<AcceptedEntry, String>>,
)

object AcceptedRisk {
    fun load(repo: Path): AcceptedRiskSource {
        val file = repo.resolve(AcceptedRiskFile.NAME)
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return AcceptedRiskSource.Missing
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return AcceptedRiskSource.Invalid("the accepted-risk file is not a regular file")
        if (Files.size(file) > AcceptedRiskFile.MAX_BYTES) return AcceptedRiskSource.Invalid("the file is larger than 512 KB")
        val bytes = Files.readAllBytes(file)
        return try {
            AcceptedRiskSource.Loaded(AcceptedRiskFile.parse(bytes.toString(Charsets.UTF_8)), Fingerprints.sha256(bytes))
        } catch (e: AcceptedRiskException) {
            AcceptedRiskSource.Invalid(e.message.orEmpty())
        }
    }

    /** [today] is the run's date; it is a parameter so tests (and replays) are deterministic. */
    fun evaluate(entries: List<AcceptedEntry>, findings: List<Finding>, today: LocalDate): RiskEvaluation {
        val byFingerprint = findings.associateBy { it.fingerprint }
        val accepted = mutableListOf<AcceptedEntry>()
        val expired = mutableListOf<AcceptedEntry>()
        val unmatched = mutableListOf<AcceptedEntry>()
        val refused = mutableListOf<Pair<AcceptedEntry, String>>()
        for (entry in entries) {
            val finding = byFingerprint[entry.fingerprint]
            when {
                finding == null -> unmatched += entry
                finding.scanner == Scanner.GITLEAKS && !entry.notASecret -> refused += entry to "a committed secret must be rotated, not accepted"
                finding.scanner == Scanner.GITLEAKS && !SeverityPolicy.isLowConfidenceSecret(finding) ->
                    refused += entry to "${finding.ruleId} matches a provider's own key format: rotate it; only a low-confidence match can be marked not a secret"
                CredentialRules.isCommittedCredential(finding.scanner, finding.ruleId) ->
                    refused += entry to "${finding.ruleId} is a committed password or key: remove and rotate it, it cannot be accepted"
                finding.scanner != Scanner.GITLEAKS && entry.notASecret -> refused += entry to "notASecret applies only to a secret-scanner finding"
                entry.acceptedAt.isAfter(today) -> refused += entry to "acceptedAt is in the future"
                !entry.expires.isAfter(today) -> expired += entry
                else -> accepted += entry
            }
        }
        return RiskEvaluation(accepted, expired, unmatched, refused)
    }

    /** The sidecar published beside a run's evidence. Findings are untouched; this only says which carry a live acceptance. */
    fun report(source: AcceptedRiskSource, evaluation: RiskEvaluation?, today: LocalDate): String {
        fun entry(e: AcceptedEntry) = AcceptedRiskFile.entryJson(e)
        val e = evaluation
        return Json.stringify(
            Json.obj(
                "schemaVersion" to Json.str("1.0.0"),
                "evaluatedOn" to Json.str(today.toString()),
                "source" to when (source) {
                    AcceptedRiskSource.Missing -> Json.obj("file" to Json.str(AcceptedRiskFile.NAME), "present" to Json.bool(false))
                    is AcceptedRiskSource.Loaded -> Json.obj("file" to Json.str(AcceptedRiskFile.NAME), "present" to Json.bool(true), "sha256" to Json.str(source.sha256))
                    is AcceptedRiskSource.Invalid -> Json.obj("file" to Json.str(AcceptedRiskFile.NAME), "present" to Json.bool(true), "error" to Json.str(source.reason))
                },
                "accepted" to Json.arr(e?.accepted.orEmpty().sortedBy { it.fingerprint }.map(::entry)),
                "expired" to Json.arr(e?.expired.orEmpty().sortedBy { it.fingerprint }.map(::entry)),
                "unmatched" to Json.arr(e?.unmatched.orEmpty().map { Json.str(it.fingerprint) }.sortedBy { (it as JsonValue.Str).value }),
                "refused" to Json.arr(
                    e?.refused.orEmpty().sortedBy { it.first.fingerprint }
                        .map { (en, why) -> Json.obj("fingerprint" to Json.str(en.fingerprint), "why" to Json.str(why)) },
                ),
            ),
            pretty = true,
        ) + "\n"
    }
}

/** What an audit reports about the accepted-risk file. [error] means the file was ignored. */
data class RiskSummary(val accepted: Int, val expired: Int, val unmatched: Int, val refused: Int, val error: String?)
