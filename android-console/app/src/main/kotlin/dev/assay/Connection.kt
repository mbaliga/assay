package dev.assay

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * What the last attempt to reach GitHub said. Every state except [Ok] and [Unknown] is shown on the release check with
 * what to do next; none of them empties the list or hides results already read.
 */
sealed interface Connection {
    /** Nothing has been tried since the app started. */
    data object Unknown : Connection

    data object Ok : Connection

    data object NoToken : Connection

    /** 401: the token expired, was revoked or is wrong. */
    data object TokenRejected : Connection

    /** 403 that is not a rate limit: the token lacks a permission for what was asked. */
    data class MissingPermission(val detail: String) : Connection

    /** 403 or 429 with rate-limit headers. [resetEpochSeconds] when GitHub said when it resets. */
    data class RateLimited(val resetEpochSeconds: Long?, val retryAfterSeconds: Long?) : Connection

    /** The phone could not reach GitHub at all. */
    data class Offline(val detail: String) : Connection

    /** GitHub answered with a 5xx. */
    data class GitHubDown(val code: Int) : Connection

    companion object {
        /** The state an error puts the app in, or null when the error is about one request, not the connection. */
        fun from(e: GitHubException): Connection? = when (e) {
            is GitHubException.NoToken -> NoToken
            is GitHubException.Unauthorized -> TokenRejected
            is GitHubException.RateLimited -> RateLimited(e.resetEpochSeconds, e.retryAfterSeconds)
            is GitHubException.Forbidden -> MissingPermission(e.message.orEmpty())
            is GitHubException.Network -> Offline(e.message.orEmpty())
            is GitHubException.ServerError -> GitHubDown(e.statusCode ?: 500)
            else -> null
        }
    }
}

/** Plain words for a connection problem, and the one thing to do about it. Null for [Connection.Ok] and [Connection.Unknown]. */
object ConnectionText {
    data class Problem(val title: String, val body: String, val action: NextStep)

    fun of(c: Connection): Problem? = when (c) {
        Connection.Ok, Connection.Unknown -> null
        Connection.NoToken -> Problem(
            "GitHub is not connected",
            "Assay reads your apps' results from GitHub with a token you create. Results already on this phone stay visible.",
            NextStep.CONNECT,
        )
        Connection.TokenRejected -> Problem(
            "GitHub rejected your token",
            "It has expired, been revoked or was mistyped (HTTP 401). Make a new one and paste it here. Results already on this phone stay visible.",
            NextStep.RECONNECT,
        )
        is Connection.MissingPermission -> Problem(
            "Your token is missing a permission",
            "GitHub refused a request (HTTP 403). Edit the token on GitHub so it has every permission listed under Connect GitHub, or make a new one.",
            NextStep.RECONNECT,
        )
        is Connection.RateLimited -> Problem(
            "GitHub's rate limit was reached",
            "GitHub limits how many requests a token makes each hour. " + when {
                c.retryAfterSeconds != null -> "It asks to wait ${c.retryAfterSeconds} seconds."
                c.resetEpochSeconds != null -> "It resets at ${LoadedAt.format(c.resetEpochSeconds * 1000)}."
                else -> "Wait a few minutes."
            } + " Nothing is lost; results already on this phone stay visible.",
            NextStep.RETRY,
        )
        is Connection.Offline -> Problem(
            "Offline",
            "This phone could not reach GitHub. Showing the results loaded earlier, each with when it was loaded.",
            NextStep.RETRY,
        )
        is Connection.GitHubDown -> Problem(
            "GitHub is having trouble",
            "GitHub answered HTTP ${c.code}. This is on GitHub's side. Showing the results loaded earlier.",
            NextStep.RETRY,
        )
    }
}

/** When something was read, in the phone's time zone. */
object LoadedAt {
    private val FORMAT = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", java.util.Locale.ENGLISH)

    fun format(epochMillis: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
        FORMAT.format(java.time.Instant.ofEpochMilli(epochMillis).atZone(zone))

    /** When this app's results were read, said plainly, and whether GitHub could be reached since. */
    fun line(t: TargetState, connection: Connection): String {
        val at = t.loadedAt ?: return "Not read on this phone yet."
        val time = format(at)
        return when {
            connection is Connection.Offline || connection is Connection.GitHubDown || connection is Connection.RateLimited ->
                "Showing results loaded $time. GitHub could not be reached since."
            t.fromCache -> "Loaded $time, kept on this phone."
            else -> "Loaded $time."
        }
    }
}

/** One app's last successfully read results, kept so the release check still shows them offline or after a restart. */
data class CachedResult(
    val loadedAt: Long,
    val findings: FindingsLoad,
    val latestRun: WorkflowRun?,
    val isPrivate: Boolean?,
    val hasWorkflow: Boolean?,
    /** Where the default branch pointed when this was read; null if that could not be read. */
    val sourceHead: BranchHead? = null,
)

/** Results kept on this phone only (never backed up). A cache that cannot be read is treated as empty, never as clean. */
interface ResultCache {
    fun load(key: String): CachedResult?
    fun save(key: String, result: CachedResult)
    fun remove(key: String)
}

class InMemoryResultCache : ResultCache {
    private val items = HashMap<String, CachedResult>()
    override fun load(key: String): CachedResult? = items[key]
    override fun save(key: String, result: CachedResult) { items[key] = result }
    override fun remove(key: String) { items.remove(key) }
}

/** One JSON file per app in [dir] (the app's no-backup files directory), written atomically. */
class FileResultCache(private val dir: File) : ResultCache {
    private fun file(key: String): File {
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return File(dir, "$name.json")
    }

    override fun load(key: String): CachedResult? = runCatching {
        val f = file(key)
        if (!f.isFile || f.length() > MAX_BYTES) null else CachedResultCodec.decode(f.readText(Charsets.UTF_8), key)
    }.getOrNull()

    override fun save(key: String, result: CachedResult) {
        runCatching {
            dir.mkdirs()
            val text = CachedResultCodec.encode(key, result)
            if (text.length > MAX_BYTES) return
            val target = file(key)
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    override fun remove(key: String) {
        runCatching { file(key).delete() }
    }

    private companion object {
        const val MAX_BYTES = 24L * 1024 * 1024
    }
}

/**
 * The cache file's shape. It holds what was read and validated (digests, schema) at [CachedResult.loadedAt]; decoding
 * is strict, and any surprise makes the whole entry unreadable, so a damaged cache can never show fewer findings.
 */
object CachedResultCodec {
    private const val VERSION = 1

    fun encode(key: String, r: CachedResult): String {
        val root = JSONObject()
            .put("version", VERSION)
            .put("key", key)
            .put("loadedAt", r.loadedAt)
            .put("isPrivate", r.isPrivate ?: JSONObject.NULL)
            .put("hasWorkflow", r.hasWorkflow ?: JSONObject.NULL)
            .put("latestRun", r.latestRun?.let(::run) ?: JSONObject.NULL)
            .put("sourceHead", r.sourceHead?.let { JSONObject().put("branch", it.branch).put("sha", it.sha) } ?: JSONObject.NULL)
        when (val load = r.findings) {
            is FindingsLoad.Ready -> root.put("kind", "ready").put("snapshot", snapshot(load.snapshot))
            is FindingsLoad.NoOutput -> root.put("kind", "noOutput").put("reason", load.reason)
            is FindingsLoad.Rejected -> root.put("kind", "rejected").put("reason", load.reason)
            is FindingsLoad.EngineFailed -> root.put("kind", "engineFailed").put("index", index(load.index))
        }
        return root.toString()
    }

    fun decode(text: String, key: String): CachedResult? = try {
        val root = JSONObject(text)
        require(root.getInt("version") == VERSION && root.getString("key") == key)
        val load = when (root.getString("kind")) {
            "ready" -> FindingsLoad.Ready(snapshot(root.getJSONObject("snapshot")))
            "noOutput" -> FindingsLoad.NoOutput(root.getString("reason"))
            "rejected" -> FindingsLoad.Rejected(root.getString("reason"))
            "engineFailed" -> FindingsLoad.EngineFailed(index(root.getJSONObject("index")))
            else -> throw IllegalArgumentException("kind")
        }
        CachedResult(
            loadedAt = root.getLong("loadedAt"),
            findings = load,
            latestRun = if (root.isNull("latestRun")) null else run(root.getJSONObject("latestRun")),
            isPrivate = if (root.isNull("isPrivate")) null else root.getBoolean("isPrivate"),
            hasWorkflow = if (root.isNull("hasWorkflow")) null else root.getBoolean("hasWorkflow"),
            sourceHead = root.optJSONObject("sourceHead")?.let { h ->
                BranchHead(h.getString("branch"), h.getString("sha").also { require(it.matches(Regex("[0-9a-f]{40}"))) })
            },
        )
    } catch (e: JSONException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun run(r: WorkflowRun) = JSONObject().put("id", r.id).put("status", r.status).put("conclusion", r.conclusion ?: JSONObject.NULL)
        .put("htmlUrl", r.htmlUrl).put("headSha", r.headSha).put("createdAt", r.createdAt).put("runNumber", r.runNumber)

    private fun run(o: JSONObject) = WorkflowRun(
        o.getLong("id"), o.getString("status"), if (o.isNull("conclusion")) null else o.getString("conclusion"),
        o.getString("htmlUrl"), o.getString("headSha"), o.getString("createdAt"), o.getInt("runNumber"),
    )

    private fun index(i: FindingsIndex) = JSONObject().put("runId", i.runId).put("sourceCommit", i.sourceCommit).put("completeness", i.completeness)
        .put("explanation", i.explanation ?: JSONObject.NULL).put("finishedAt", i.finishedAt)
        .put("findingsPath", i.findingsPath ?: JSONObject.NULL).put("findingsSha256", i.findingsSha256 ?: JSONObject.NULL).put("findingsCount", i.findingsCount)
        .put("toolVersion", i.toolVersion ?: JSONObject.NULL)

    private fun index(o: JSONObject): FindingsIndex {
        val completeness = o.getString("completeness")
        require(completeness in setOf("COMPLETE", "PARTIAL", "FAILED"))
        return FindingsIndex(
            o.getString("runId"), o.getString("sourceCommit"), completeness,
            if (o.isNull("explanation")) null else o.getString("explanation"), o.getString("finishedAt"),
            if (o.isNull("findingsPath")) null else o.getString("findingsPath"),
            if (o.isNull("findingsSha256")) null else o.getString("findingsSha256"), o.getInt("findingsCount"),
            // Absent in caches written before the app read the engine version: unknown, so not Ready until reloaded.
            toolVersion = if (!o.has("toolVersion") || o.isNull("toolVersion")) null else o.getString("toolVersion"),
        )
    }

    private fun finding(f: AuditFinding) = JSONObject().put("fingerprint", f.fingerprint).put("scanner", f.scanner).put("ruleId", f.ruleId)
        .put("severity", f.severity).put("message", f.message).put("file", f.file).put("startLine", f.startLine).put("endLine", f.endLine)
        .put("snippet", f.snippet).put("properties", JSONObject().also { o -> f.properties.forEach { (k, v) -> o.put(k, v) } })

    private fun finding(o: JSONObject): AuditFinding {
        val severity = o.getString("severity")
        val scanner = o.getString("scanner")
        require(severity in AuditFinding.SEVERITIES && scanner in AuditFinding.SCANNERS)
        val props = o.getJSONObject("properties")
        return AuditFinding(
            o.getString("fingerprint"), scanner, o.getString("ruleId"), severity, o.getString("message"), o.getString("file"),
            o.getInt("startLine"), o.getInt("endLine"), o.getString("snippet"),
            props.keys().asSequence().filter { it in AuditFinding.RELEASE_PROPERTIES }.toList().associateWith { props.getString(it) },
        )
    }

    private fun entry(e: AcceptedRiskEntry) = JSONObject().put("fingerprint", e.fingerprint).put("reason", e.reason)
        .put("acceptedBy", e.acceptedBy).put("acceptedAt", e.acceptedAt).put("expires", e.expires).put("notASecret", e.notASecret)

    private fun entry(o: JSONObject) = AcceptedRiskEntry(
        o.getString("fingerprint"), o.getString("reason"), o.getString("acceptedBy"), o.getString("acceptedAt"), o.getString("expires"),
        o.optBoolean("notASecret", false),
    )

    private fun entries(m: Map<String, AcceptedRiskEntry>) = JSONArray().also { a -> m.values.forEach { a.put(entry(it)) } }

    private fun entries(a: JSONArray): Map<String, AcceptedRiskEntry> =
        (0 until a.length()).map { entry(a.getJSONObject(it)) }.associateBy { it.fingerprint }

    private fun snapshot(s: FindingsSnapshot): JSONObject {
        val o = JSONObject()
            .put("index", index(s.index))
            .put("findings", JSONArray().also { a -> s.findings.forEach { a.put(finding(it)) } })
            .put("diffNote", s.diffNote ?: JSONObject.NULL)
            .put("ref", s.ref)
            .put("risk", JSONObject().put("accepted", entries(s.risk.accepted)).put("expired", entries(s.risk.expired))
                .put("error", s.risk.error ?: JSONObject.NULL).put("present", s.risk.present))
        s.scanners?.let { c -> o.put("scanners", JSONObject(c.states as Map<*, *>)) }
        s.diff?.let { d ->
            o.put("diff", JSONObject().put("previousRunId", d.previousRunId).put("new", JSONArray(d.newFingerprints.toList()))
                .put("resolved", d.resolvedCount ?: JSONObject.NULL))
        }
        return o
    }

    private fun snapshot(o: JSONObject): FindingsSnapshot {
        val findingsArray = o.getJSONArray("findings")
        val findings = (0 until findingsArray.length()).map { finding(findingsArray.getJSONObject(it)) }
        val index = index(o.getJSONObject("index"))
        require(findings.size == index.findingsCount)
        val risk = o.getJSONObject("risk")
        val diff = o.optJSONObject("diff")?.let { d ->
            val fresh = d.getJSONArray("new")
            FindingsDiff(
                d.getString("previousRunId"),
                (0 until fresh.length()).map { fresh.getString(it) }.toSet(),
                if (d.isNull("resolved")) null else d.getInt("resolved"),
            )
        }
        return FindingsSnapshot(
            index = index,
            findings = findings,
            diff = diff,
            diffNote = if (o.isNull("diffNote")) null else o.getString("diffNote"),
            ref = o.getString("ref"),
            risk = AcceptedRiskReport(
                entries(risk.getJSONArray("accepted")), entries(risk.getJSONArray("expired")),
                if (risk.isNull("error")) null else risk.getString("error"), risk.getBoolean("present"),
            ),
            scanners = o.optJSONObject("scanners")?.let { c -> ScannerCoverage(c.keys().asSequence().associateWith { c.getString(it) }) },
        )
    }
}
