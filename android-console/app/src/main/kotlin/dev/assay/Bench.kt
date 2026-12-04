package dev.assay

/** Where a Bench line takes you when tapped. */
enum class BenchDestination { CANDIDATES, RUNS, FINDINGS, SETTINGS }

/** What a line's mark is, so the UI can pick a glyph and the label always says it in words. */
enum class BenchMark { READY, FAILED, PARTIAL, NEW_FINDINGS, RUNNING, STALE, TOKEN, RECENT }

data class BenchItem(
    val mark: BenchMark,
    val text: String,
    val destination: BenchDestination,
    val targetKey: String?,
    /** Set on lines a person may snooze until the next run; null on lines that must always show. */
    val snoozeKey: String? = null,
    val snoozeMarker: String = "",
)

/**
 * The Bench is a to-do list of what needs a person, computed from what the console has already read. It is
 * ordered by urgency the engine can compute (a fixed order of kinds, then repository name), never by AI.
 * Nothing here touches the network: it only reads state.
 */
object Bench {
    const val RECENT_LIMIT = 3

    /** The marker a snooze is tied to: the latest run, so a new run brings a snoozed line back. */
    fun marker(t: TargetState): String = t.latestRun?.id?.toString().orEmpty()

    /** What needs you and has not been snoozed. */
    fun needsYou(targets: List<TargetState>, tokenSaved: Boolean, account: String?, marks: LocalMarks = LocalMarks()): List<BenchItem> =
        allNeedsYou(targets, tokenSaved, account).filterNot { it.snoozeKey != null && marks.isSnoozed(it.snoozeKey, it.snoozeMarker) }

    /** Lines snoozed until the next run, so they can be brought back by hand. */
    fun snoozed(targets: List<TargetState>, tokenSaved: Boolean, account: String?, marks: LocalMarks): List<BenchItem> =
        allNeedsYou(targets, tokenSaved, account).filter { it.snoozeKey != null && marks.isSnoozed(it.snoozeKey, it.snoozeMarker) }

    private fun allNeedsYou(targets: List<TargetState>, tokenSaved: Boolean, account: String?): List<BenchItem> {
        val items = ArrayList<BenchItem>()
        for (t in targets.sortedBy { it.target.repo.slug }) {
            val slug = t.target.repo.slug
            val ready = t.candidates?.candidates?.count { it.lifecycle == "proof_passed" } ?: 0
            if (ready > 0) items += BenchItem(BenchMark.READY, "$slug: $ready candidate${plural(ready)} ready for your decision", BenchDestination.CANDIDATES, t.target.key, "$slug|ready", marker(t))
        }
        for (t in targets.sortedBy { it.target.repo.slug }) {
            if (t.display == RunDisplay.FAILED) items += BenchItem(BenchMark.FAILED, "${t.target.repo.slug}: the last audit failed", BenchDestination.RUNS, t.target.key, "${t.target.repo.slug}|failed", marker(t))
        }
        for (t in targets.sortedBy { it.target.repo.slug }) {
            if (t.display == RunDisplay.PARTIAL) items += BenchItem(BenchMark.PARTIAL, "${t.target.repo.slug}: the last audit was partial", BenchDestination.RUNS, t.target.key, "${t.target.repo.slug}|partial", marker(t))
        }
        for (t in targets.sortedBy { it.target.repo.slug }) {
            val snapshot = (t.findings as? FindingsLoad.Ready)?.snapshot ?: continue
            val diff = snapshot.diff ?: continue
            val fresh = snapshot.findings.count {
                it.fingerprint in diff.newFingerprints && it.fingerprint !in t.hidden && snapshot.acceptanceFor(it) == null
            }
            if (fresh > 0) items += BenchItem(BenchMark.NEW_FINDINGS, "${t.target.repo.slug}: $fresh new finding${plural(fresh)} since the last run", BenchDestination.FINDINGS, t.target.key, "${t.target.repo.slug}|new", marker(t))
        }
        for (t in targets.sortedBy { it.target.repo.slug }) {
            val stale = t.candidates?.candidates?.count { it.lifecycle == "stale" } ?: 0
            if (stale > 0) items += BenchItem(BenchMark.STALE, "${t.target.repo.slug}: $stale stale candidate${plural(stale)}", BenchDestination.CANDIDATES, t.target.key, "${t.target.repo.slug}|stale", marker(t))
        }
        if (tokenSaved && account == null) {
            items += BenchItem(BenchMark.TOKEN, "Your GitHub token has not been checked", BenchDestination.SETTINGS, null)
        }
        return items
    }

    fun running(targets: List<TargetState>): List<BenchItem> = targets.sortedBy { it.target.repo.slug }
        .filter { it.display == RunDisplay.QUEUED || it.display == RunDisplay.RUNNING }
        .map { BenchItem(BenchMark.RUNNING, "${it.target.repo.slug}: ${it.display.label.lowercase()}", BenchDestination.RUNS, it.target.key) }

    /** The last few runs that have finished, newest first. */
    fun recent(targets: List<TargetState>): List<BenchItem> = targets
        .filter { it.display == RunDisplay.COMPLETE || it.display == RunDisplay.PARTIAL || it.display == RunDisplay.FAILED }
        .mapNotNull { t -> (t.index?.finishedAt ?: t.latestRun?.createdAt)?.let { whenText -> Triple(t, whenText, t.display) } }
        .sortedByDescending { it.second }
        .take(RECENT_LIMIT)
        .map { (t, whenText, display) -> BenchItem(BenchMark.RECENT, "${t.target.repo.slug}: ${display.label.lowercase()}, $whenText", BenchDestination.RUNS, t.target.key) }

    private fun plural(n: Int) = if (n == 1) "" else "s"
}

/** The Open / Decided / Stale split of the candidate list. */
enum class CandidateShelf(val label: String, val lifecycles: Set<String>) {
    OPEN("Open", setOf("detected", "proposed", "proof_passed", "proof_failed")),
    DECIDED("Decided", setOf("approved", "rejected", "applied")),
    STALE("Stale", setOf("stale", "superseded", "withdrawn", "obsolete")),
}

/** One repository as a cell in the Portfolio overview: its last-run state and how many candidates await a person. */
data class PortfolioCell(val key: String, val slug: String, val display: RunDisplay, val readyCandidates: Int, val openCandidates: Int, val findings: Int?)

object Portfolio {
    /** Every repository, by name. Counts come only from what has already been read; unknown stays unknown (null), never zero. */
    fun cells(targets: List<TargetState>): List<PortfolioCell> = targets.sortedBy { it.target.repo.slug }.map { t ->
        val candidates = t.candidates?.candidates.orEmpty()
        PortfolioCell(
            key = t.target.key,
            slug = t.target.repo.slug,
            display = t.display,
            readyCandidates = candidates.count { it.lifecycle == "proof_passed" },
            openCandidates = candidates.count { it.lifecycle in CandidateShelf.OPEN.lifecycles },
            findings = t.index?.findingCount,
        )
    }

    /** With one repository the Bench already is the portfolio, so zooming out has nothing more to show. */
    fun hasOverview(targets: List<TargetState>) = targets.size > 1
}
