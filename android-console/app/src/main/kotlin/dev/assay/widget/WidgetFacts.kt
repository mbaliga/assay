package dev.assay.widget

import dev.assay.AuditFinding
import dev.assay.Bench
import dev.assay.BenchMark
import dev.assay.ConsoleUiState
import dev.assay.FindingsLoad
import dev.assay.ReleaseVerdicts
import dev.assay.RunDisplay
import dev.assay.TargetState
import dev.assay.Verdict
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What a widget may say about one app's release check. There is no "ready": a widget is read later than it is drawn, so
 * it can only say what was true of the commit that was checked (docs/RELEASE-CHECK.md; ReleaseVerdicts.withReadAge).
 */
enum class WidgetVerdict { NOT_READY, NOT_CHECKED, WAS_READY, UNREAD }

/** The kinds of Bench line a widget repeats, in the Bench's own order. The token line is about one session, so it stays out. */
enum class WidgetNeed { DECIDE, FAILED, PARTIAL, NEW, STALE }

/** One app, as counts and states. No finding, rule, file or message is in here. */
data class AppFacts(
    val name: String,
    val verdict: WidgetVerdict,
    val blocking: Int = 0,
    /** Open findings by severity, SEV1 first. Null when no result this app trusts has been read. */
    val open: List<Int>? = null,
    /** All four scanners ran, with the engine this app relies on. Anything less and a zero proves little. */
    val complete: Boolean = false,
    /** New since the previous complete run; null when there is nothing to compare with. */
    val fresh: Int? = null,
    /** Resolved since then; null when either run was not complete. */
    val resolved: Int? = null,
    /** When the results were read from GitHub (epoch ms), 0 for never. */
    val readAt: Long = 0,
    /** When the run behind them finished, which can be long before. */
    val checkedAt: Long = 0,
    val run: RunDisplay = RunDisplay.UNKNOWN,
    val runId: Long = 0,
    /** When [run] was last known to be true (epoch ms). */
    val runAt: Long = 0,
)

data class NeedFacts(val kind: WidgetNeed, val name: String)

/** Everything the widgets draw from: what the console has already read, and nothing it has not. */
data class WidgetFacts(val apps: List<AppFacts>, val needs: List<NeedFacts>) {

    fun encode(): String = JSONObject()
        .put("version", VERSION)
        .put("apps", JSONArray().also { all ->
            apps.forEach { a ->
                all.put(
                    JSONObject().put("name", a.name).put("verdict", a.verdict.name).put("blocking", a.blocking)
                        .put("open", a.open?.let { JSONArray(it) } ?: JSONObject.NULL).put("complete", a.complete)
                        .put("fresh", a.fresh ?: JSONObject.NULL).put("resolved", a.resolved ?: JSONObject.NULL)
                        .put("readAt", a.readAt).put("checkedAt", a.checkedAt).put("run", a.run.name).put("runId", a.runId).put("runAt", a.runAt),
                )
            }
        })
        .put("needs", JSONArray().also { all -> needs.forEach { all.put(JSONObject().put("kind", it.kind.name).put("name", it.name)) } })
        .toString()

    companion object {
        private const val VERSION = 1

        /** Strict: anything unexpected reads as nothing, so a damaged file can never show fewer findings than there are. */
        fun decode(root: JSONObject?): WidgetFacts? = try {
            if (root == null || root.getInt("version") != VERSION) null
            else WidgetFacts(objects(root.getJSONArray("apps")).map(::app), objects(root.getJSONArray("needs")).map { NeedFacts(WidgetNeed.valueOf(it.getString("kind")), it.getString("name")) })
        } catch (e: JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }

        private fun objects(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }

        private fun app(o: JSONObject): AppFacts {
            val open = if (o.isNull("open")) null else o.getJSONArray("open").let { a -> (0 until a.length()).map { a.getInt(it) } }
            require(open == null || open.size == 4)
            return AppFacts(
                o.getString("name"), WidgetVerdict.valueOf(o.getString("verdict")), o.getInt("blocking"), open, o.getBoolean("complete"),
                if (o.isNull("fresh")) null else o.getInt("fresh"), if (o.isNull("resolved")) null else o.getInt("resolved"),
                o.getLong("readAt"), o.getLong("checkedAt"), RunDisplay.valueOf(o.getString("run")), o.getLong("runId"), o.getLong("runAt"),
            )
        }

        /**
         * The facts in [ui]. [before] is what this same session last said, which is how a run that has not changed keeps
         * the time it was seen. The verdicts are the console's own; nothing is scored here.
         */
        fun of(ui: ConsoleUiState, now: Long, before: WidgetFacts? = null): WidgetFacts {
            val short = ui.targets.groupingBy { it.target.repo.repo }.eachCount()
            val names = ui.targets.associate { it.target.key to if (short[it.target.repo.repo] == 1) it.target.repo.repo else it.target.repo.slug }
            val apps = ui.targets.map { t -> facts(ui, t, names.getValue(t.target.key), now, before) }
            val needs = Bench.needsYou(ui.targets, ui.tokenSaved, ui.account, ui.marks).mapNotNull { item ->
                val kind = when (item.mark) {
                    BenchMark.READY -> WidgetNeed.DECIDE
                    BenchMark.FAILED -> WidgetNeed.FAILED
                    BenchMark.PARTIAL -> WidgetNeed.PARTIAL
                    BenchMark.NEW_FINDINGS -> WidgetNeed.NEW
                    BenchMark.STALE -> WidgetNeed.STALE
                    BenchMark.RUNNING, BenchMark.TOKEN, BenchMark.RECENT -> null
                }
                val name = names[item.targetKey]
                if (kind == null || name == null) null else NeedFacts(kind, name)
            }
            return WidgetFacts(apps, needs)
        }

        private fun facts(ui: ConsoleUiState, t: TargetState, name: String, now: Long, before: WidgetFacts?): AppFacts {
            val locked = ui.lockFor(t) != null
            val snapshot = (t.findings as? FindingsLoad.Ready)?.snapshot
            // Judged as the console judges a result it has just read. What that read said is all a widget repeats, in the
            // past tense, so the console's "read again before you ship" rules for an old read need not apply twice.
            val asRead = t.copy(fromCache = false, headUnconfirmed = snapshot != null && t.sourceHead == null)
            val today = ui.today ?: ReleaseVerdicts.todayUtc()
            val check = ReleaseVerdicts.forTarget(asRead, ui.lockFor(t), ui.tokenSaved, ui.connection, today)
            val counted = if (locked) null else snapshot
            // From the results themselves: a verdict given for another reason (no workflow, say) lists no findings.
            val counts = counted?.let { ReleaseVerdicts.of(it, today) }
            val diff = counted?.diff
            val verdict = when {
                t.findings == null && !locked -> WidgetVerdict.UNREAD
                check.verdict == Verdict.READY -> WidgetVerdict.WAS_READY
                check.verdict == Verdict.NOT_READY -> WidgetVerdict.NOT_READY
                else -> WidgetVerdict.NOT_CHECKED
            }
            val runId = t.latestRun?.id ?: 0
            val last = before?.apps?.firstOrNull { it.name == name }
            val runAt = when {
                t.display == RunDisplay.UNKNOWN -> 0
                last == null -> t.loadedAt ?: now
                last.run == t.display && last.runId == runId -> maxOf(last.runAt, t.loadedAt ?: 0)
                else -> now
            }
            return AppFacts(
                name = name,
                verdict = verdict,
                blocking = counts?.blocking?.size ?: 0,
                open = counts?.let { r -> AuditFinding.SEVERITIES.map { sev -> (r.blocking + r.toReview).count { it.severity == sev } } },
                complete = counted != null && counted.index.completeness == "COMPLETE" && counted.scanners?.notRun?.isEmpty() == true &&
                    ReleaseVerdicts.engineIsCurrent(counted.index.toolVersion),
                fresh = diff?.let { d -> counted.findings.count { it.fingerprint in d.newFingerprints && it.fingerprint !in t.hidden && counted.acceptanceFor(it) == null } },
                resolved = diff?.resolvedCount,
                readAt = if (t.findings == null) 0 else t.loadedAt ?: 0,
                checkedAt = counted?.let { runCatching { java.time.Instant.parse(it.index.finishedAt).toEpochMilli() }.getOrDefault(0) } ?: 0,
                run = t.display,
                runId = runId,
                runAt = runAt,
            )
        }
    }
}
