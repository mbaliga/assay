package dev.assay

/**
 * The release check, as the console shows it: one answer per app to "is anything here that should stop this build from
 * shipping?" (docs/RELEASE-CHECK.md). It is computed only from what the engine published and the console has read; it
 * never creates, drops or re-scores a finding. A check that could not run, or that this phone has not read, is never
 * Ready.
 */
enum class Verdict(val label: String) {
    READY("Ready"),
    NOT_READY("Not ready"),
    NOT_CHECKED("Not checked"),
}

/** What a person can do next about a verdict. The UI turns each into one labelled button. */
enum class NextStep(val label: String) {
    LOAD("Check now"),
    CONNECT("Connect GitHub"),
    RECONNECT("Reconnect GitHub"),
    ADD_WORKFLOW("Add the workflow"),
    RUN_CHECK("Run a release check"),
    UPDATE_WORKFLOW("Update the workflow"),
    RETRY("Try again"),
    UPGRADE("Unlock with Pro"),
}

data class AcceptedItem(val finding: AuditFinding, val entry: AcceptedRiskEntry)

data class ReleaseCheckResult(
    val verdict: Verdict,
    /** One sentence that says why, in plain words. */
    val reason: String,
    /** Unaccepted SEV1 and SEV2 findings, worst first. Any one of them makes the app Not ready. */
    val blocking: List<AuditFinding> = emptyList(),
    /** Unaccepted SEV3 and SEV4 findings: worth a look, never blocking. */
    val toReview: List<AuditFinding> = emptyList(),
    /** Findings with a live acceptance: still reported, not blocking. */
    val accepted: List<AcceptedItem> = emptyList(),
    /** What the engine says it could not check, one line per scanner or gap. */
    val notChecked: List<String> = emptyList(),
    val nextStep: NextStep? = null,
    val runId: String? = null,
    val sourceCommit: String? = null,
    val finishedAt: String? = null,
    /** Findings whose acceptance has expired, so they count as open again. */
    val expired: Int = 0,
    /** Set when the engine ignored the repository's accepted-risk file. */
    val riskFileProblem: String? = null,
    /** A note about a newer run than the one this verdict is about (running, or failed before publishing). */
    val runNote: String? = null,
    /** Set when the default branch has moved past [sourceCommit]: the result is for an older commit. */
    val staleFor: BranchHead? = null,
)

/** Why the free version does not check an app. Pro removes both. */
enum class ProLock(val text: String) {
    PRIVATE("Private repositories are part of Assay Pro."),
    MORE_APPS("The free version checks one app. Assay Pro checks all of them."),
}

object ReleaseVerdicts {
    /**
     * The oldest engine whose results can read Ready: the one [ConsoleViewModel.ASSAY_REF] runs. An older engine
     * misses checks this app's verdict relies on (secrets on one line, Semgrep's skipped files, unscanned APKs), so
     * its Ready is never taken at its word.
     */
    const val MIN_ENGINE_VERSION = "1.16.0"

    /** The oldest a result can be and still read Ready: the caller workflow checks weekly, plus a day. */
    const val MAX_READY_AGE_DAYS = 8L

    fun engineIsCurrent(version: String?): Boolean {
        fun parts(v: String): List<Int>? {
            val numbers = v.substringBefore('-').substringBefore('+').split('.').map { it.toIntOrNull() }
            return if (numbers.isEmpty() || numbers.any { it == null }) null else numbers.filterNotNull()
        }
        val have = version?.let(::parts) ?: return false
        val need = parts(MIN_ENGINE_VERSION) ?: return false
        for (i in 0 until maxOf(have.size, need.size)) {
            val a = have.getOrElse(i) { 0 }; val b = need.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return true
    }

    private val BLOCKING = setOf("SEV1", "SEV2")
    private val SCANNER_WORDS = Regex("^(gitleaks|semgrep|osv|mobsf)\\b")

    /** The verdict for one published run. */
    fun of(snapshot: FindingsSnapshot, today: java.time.LocalDate = todayUtc()): ReleaseCheckResult {
        val index = snapshot.index
        // The engine judged expiry on the run's date. An acceptance that has expired since then counts as open from
        // the day it expires, whatever the last published run said, so it blocks again on time.
        fun live(entry: AcceptedRiskEntry) = runCatching { java.time.LocalDate.parse(entry.expires).isAfter(today) }.getOrDefault(false)
        val accepted = snapshot.findings.mapNotNull { f ->
            // A secret is accepted only when a person marked a low-confidence match "not a secret"; a provider-format
            // key never is. The engine refuses the rest, and so does this.
            snapshot.acceptanceFor(f)?.takeIf { live(it) && (!f.isSecret || (f.canBeMarkedNotASecret && it.notASecret)) }?.let { AcceptedItem(f, it) }
        }
        val expiredSinceRun = snapshot.findings.count { f -> snapshot.acceptanceFor(f)?.let { !live(it) } == true }
        val acceptedPrints = accepted.mapTo(HashSet()) { it.finding.fingerprint }
        val open = snapshot.findings.filter { it.fingerprint !in acceptedPrints }
        // A secret blocks whatever severity it carries: runs from before the engine floored Gitleaks at SEV1/SEV2
        // published secrets as SEV3, and an unaccepted secret must never let a build read as ready.
        val blocking = open.filter { it.severity in BLOCKING || it.isSecret }.sortedWith(WORST_FIRST)
        val toReview = open.filter { it.severity !in BLOCKING && !it.isSecret }.sortedWith(WORST_FIRST)
        // Ready needs every one of the four scanners to have run, as the run itself records. A run that left one out,
        // or does not say, is Not checked, so "every scanner ran" is only ever said when it is true.
        val coverage = snapshot.scanners
        val engineComplete = index.completeness == "COMPLETE"
        val complete = engineComplete && coverage != null && coverage.notRun.isEmpty()
        val gaps = (if (engineComplete) emptyList() else explanationLines(index.explanation)) +
            when {
                coverage == null -> listOf("this run does not record which scanners ran, so it cannot be called ready; run the check again")
                else -> coverage.notRequested.map { "$it was not part of this check" }
            }
        val engineCurrent = engineIsCurrent(index.toolVersion)
        // Advisories are published every day, and OSV only saw those published by the day of the run. A result older
        // than a week (the workflow's schedule) is not taken as Ready, even if the code has not moved.
        val ageDays = runCatching {
            java.time.temporal.ChronoUnit.DAYS.between(java.time.Instant.parse(index.finishedAt).atZone(java.time.ZoneOffset.UTC).toLocalDate(), today)
        }.getOrNull()
        val fresh = ageDays != null && ageDays <= MAX_READY_AGE_DAYS
        val verdict = when {
            blocking.isNotEmpty() -> Verdict.NOT_READY
            !complete -> Verdict.NOT_CHECKED
            !engineCurrent -> Verdict.NOT_CHECKED
            !fresh -> Verdict.NOT_CHECKED
            else -> Verdict.READY
        }
        val reason = when (verdict) {
            Verdict.NOT_READY -> {
                val first = blocking.first()
                "${count(blocking.size, "blocking finding")}, the worst a ${first.severity} ${first.scanner} finding (${first.ruleId})." +
                    if (!complete) " Part of the check also did not run." else ""
            }
            Verdict.NOT_CHECKED -> if (complete && engineCurrent && !fresh) {
                "This check ran ${if (ageDays == null) "on an unknown date" else "$ageDays days ago"}, and advisories published since then " +
                    "were not checked, so this build cannot be called ready. Run a release check."
            } else if (complete && !engineCurrent) {
                "This result came from an older Assay workflow (engine ${index.toolVersion ?: "of unknown version"}), which misses " +
                    "checks this app relies on, so it cannot be called ready. Update the workflow, then run the check again."
            } else {
                "Part of the check did not run, so this build cannot be called ready: ${gaps.firstOrNull() ?: "the engine gave no detail"}."
            }
            Verdict.READY -> buildString {
                append("All four scanners ran and nothing blocks this release.")
                if (toReview.isNotEmpty()) append(" ${count(toReview.size, "finding")} to review.")
                if (accepted.isNotEmpty()) append(" ${count(accepted.size, "accepted risk")}.")
            }
        }
        return ReleaseCheckResult(
            verdict = verdict,
            reason = reason,
            blocking = blocking,
            toReview = toReview,
            accepted = accepted,
            notChecked = gaps,
            nextStep = when {
                verdict == Verdict.NOT_CHECKED && !engineCurrent -> NextStep.UPDATE_WORKFLOW
                verdict == Verdict.NOT_CHECKED -> NextStep.RUN_CHECK
                else -> null
            },
            runId = index.runId,
            sourceCommit = index.sourceCommit,
            finishedAt = index.finishedAt,
            expired = snapshot.findings.count { snapshot.expiredFor(it) != null } + expiredSinceRun,
            riskFileProblem = snapshot.risk.error,
        )
    }

    /**
     * The verdict for one app, from everything the console holds about it. [lock] is set when the free version does not
     * check this app; [connection] says whether the last attempt to reach GitHub worked.
     */
    fun todayUtc(): java.time.LocalDate = java.time.LocalDate.now(java.time.ZoneOffset.UTC)

    fun forTarget(
        t: TargetState,
        lock: ProLock? = null,
        tokenSaved: Boolean = true,
        connection: Connection = Connection.Unknown,
        today: java.time.LocalDate = todayUtc(),
        nowMillis: Long? = null,
    ): ReleaseCheckResult {
        if (lock != null) return ReleaseCheckResult(Verdict.NOT_CHECKED, lock.text, nextStep = NextStep.UPGRADE)
        if (!tokenSaved && t.findings == null) {
            return ReleaseCheckResult(Verdict.NOT_CHECKED, "Connect GitHub so Assay can read this app's results.", nextStep = NextStep.CONNECT)
        }
        if (t.hasWorkflow == false) {
            return ReleaseCheckResult(
                Verdict.NOT_CHECKED,
                "The Assay workflow is not on ${t.target.repo.slug}'s default branch yet. Add it, merge the pull request, then run a release check.",
                nextStep = NextStep.ADD_WORKFLOW,
            )
        }
        val base = when (val load = t.findings) {
            null -> ReleaseCheckResult(
                Verdict.NOT_CHECKED,
                if (connection is Connection.TokenRejected) "GitHub rejected the token, so this app's results could not be read."
                else "This phone has not read this app's results yet.",
                nextStep = if (connection is Connection.TokenRejected) NextStep.RECONNECT else NextStep.LOAD,
            )
            is FindingsLoad.NoOutput -> ReleaseCheckResult(
                Verdict.NOT_CHECKED,
                "No release check has published results yet. ${load.reason}",
                nextStep = NextStep.RUN_CHECK,
            )
            is FindingsLoad.Rejected -> ReleaseCheckResult(
                Verdict.NOT_CHECKED,
                "The published results failed Assay's integrity checks, so none are trusted: ${load.reason}",
                nextStep = NextStep.RUN_CHECK,
            )
            is FindingsLoad.EngineFailed -> ReleaseCheckResult(
                Verdict.NOT_CHECKED,
                "The last check failed before any scanner finished.",
                notChecked = explanationLines(load.index.explanation),
                nextStep = NextStep.RUN_CHECK,
                runId = load.index.runId,
                sourceCommit = load.index.sourceCommit,
                finishedAt = load.index.finishedAt,
            )
            is FindingsLoad.Ready -> of(load.snapshot, today)
        }
        return withReadAge(withSourceHead(withLatestRun(base, t), t), t, nowMillis)
    }

    /** How long a read stays current in a session. Code can be pushed while the app stays open. */
    const val READ_FRESH_FOR_MS = 30 * 60 * 1000L

    /**
     * A Ready read earlier in this session ages too: after [READ_FRESH_FOR_MS] the branch may have moved, and a failed
     * refresh keeps the old read. It reads Not checked until it is read again.
     */
    fun withReadAge(base: ReleaseCheckResult, t: TargetState, nowMillis: Long?): ReleaseCheckResult {
        val at = t.loadedAt ?: return base
        if (nowMillis == null || base.verdict != Verdict.READY || nowMillis - at <= READ_FRESH_FOR_MS) return base
        val minutes = (nowMillis - at) / 60_000
        val ago = if (minutes < 120) "$minutes minutes ago" else "${minutes / 60} hours ago"
        return base.copy(
            verdict = Verdict.NOT_CHECKED,
            reason = "These results were read $ago, and the code may have moved since. Check now before you ship. The last read said: Ready.",
            notChecked = listOf("the results were last read $ago") + base.notChecked,
            nextStep = NextStep.LOAD,
        )
    }

    /**
     * A result is for one commit. When the default branch has moved on, the result is said to be for an older commit,
     * and Ready becomes Not checked: the code that would ship now has not been checked (strict review M3).
     */
    fun withSourceHead(base: ReleaseCheckResult, t: TargetState): ReleaseCheckResult {
        // A result kept on this phone from an earlier session says nothing about where the branch is now: the code
        // may have moved since. It never reads Ready until it is read again in this session.
        if (t.fromCache && base.verdict == Verdict.READY && base.sourceCommit != null) {
            return base.copy(
                verdict = Verdict.NOT_CHECKED,
                reason = "This is the result kept on this phone from an earlier visit, for commit ${base.sourceCommit.take(7)}. " +
                    "Check now to see whether the code has moved since. That commit read: Ready.",
                notChecked = listOf("the result was not read again since the app was opened") + base.notChecked,
                nextStep = NextStep.LOAD,
            )
        }
        val head = t.sourceHead ?: return if (t.headUnconfirmed && base.verdict == Verdict.READY && base.sourceCommit != null) {
            base.copy(
                verdict = Verdict.NOT_CHECKED,
                reason = "Assay could not confirm where the default branch is now, so this result for commit ${base.sourceCommit.take(7)} " +
                    "may be for older code. Check again when GitHub can be reached. That commit read: Ready.",
                notChecked = listOf("the default branch's current commit could not be read") + base.notChecked,
                nextStep = NextStep.LOAD,
            )
        } else {
            base
        }
        val checked = base.sourceCommit ?: return base
        if (head.sha.equals(checked, ignoreCase = true)) return base
        val note = "This check is for commit ${checked.take(7)}, and ${head.branch} is now at ${head.sha.take(7)}, so the newer code has not been checked."
        return if (base.verdict == Verdict.READY) {
            base.copy(
                verdict = Verdict.NOT_CHECKED,
                reason = "$note Run a release check before you ship. The older commit read: Ready.",
                notChecked = listOf("${head.branch} has moved to ${head.sha.take(7)} since the check") + base.notChecked,
                nextStep = NextStep.RUN_CHECK,
                staleFor = head,
            )
        } else {
            base.copy(staleFor = head, runNote = listOfNotNull(base.runNote, note).joinToString(" "))
        }
    }

    /** A newer run than the published one changes what can be claimed: running is noted, failed is Not checked. */
    private fun withLatestRun(base: ReleaseCheckResult, t: TargetState): ReleaseCheckResult {
        val run = t.latestRun ?: return base
        if (base.sourceCommit != null && run.headSha == base.sourceCommit && run.status == "completed") {
            // A newer check of the same commit that failed may not have published anything: say so, so a weekly
            // check that keeps failing is not invisible.
            val newer = runCatching { java.time.Instant.parse(run.createdAt) > java.time.Instant.parse(base.finishedAt ?: "") }.getOrDefault(true)
            return if (run.conclusion != "success" && newer) {
                base.copy(runNote = listOfNotNull(base.runNote, "The latest check of this commit (run #${run.runNumber}) ${conclusionWords(run.conclusion)}; this result is from an earlier run.").joinToString(" "))
            } else {
                base
            }
        }
        // A newer check finished on another commit (run, then Refresh): the results on this phone are for the older one,
        // and the newer run may have found something. Ready waits until its results are read.
        if (base.sourceCommit != null && run.status == "completed" && run.conclusion == "success" &&
            !run.headSha.equals(base.sourceCommit, ignoreCase = true) && base.verdict == Verdict.READY
        ) {
            val newer = runCatching { java.time.Instant.parse(run.createdAt) > java.time.Instant.parse(base.finishedAt ?: "") }.getOrDefault(true)
            if (newer) {
                return base.copy(
                    verdict = Verdict.NOT_CHECKED,
                    reason = "A newer check (run #${run.runNumber}) finished for commit ${run.headSha.take(7)}, and its results have not been read on this phone yet. " +
                        "Load them before you ship. The result shown here, for commit ${base.sourceCommit.take(7)}, read: Ready.",
                    notChecked = listOf("the results of run #${run.runNumber} have not been read") + base.notChecked,
                    nextStep = NextStep.LOAD,
                )
            }
        }
        return when (run.status) {
            "queued", "waiting", "requested", "pending", "in_progress" ->
                base.copy(runNote = "A new check is running (run #${run.runNumber}). This is the last published result.")
            "completed" -> if (run.conclusion == "success" || base.sourceCommit == null) {
                base
            } else {
                // The newest check did not publish results for its commit; the last published result is for an older one.
                ReleaseCheckResult(
                    Verdict.NOT_CHECKED,
                    "The latest check (run #${run.runNumber}) ${conclusionWords(run.conclusion)} before publishing results, so the commit it was checking is not checked." +
                        " The previous published result said: ${base.verdict.label}.",
                    blocking = base.blocking,
                    toReview = base.toReview,
                    accepted = base.accepted,
                    notChecked = listOf("run #${run.runNumber} ${conclusionWords(run.conclusion)}; open it on GitHub to see why") + base.notChecked,
                    nextStep = NextStep.RUN_CHECK,
                    runId = base.runId,
                    sourceCommit = base.sourceCommit,
                    finishedAt = base.finishedAt,
                    expired = base.expired,
                    riskFileProblem = base.riskFileProblem,
                )
            }
            else -> base
        }
    }

    private fun conclusionWords(conclusion: String?) = when (conclusion) {
        "failure" -> "failed"
        "cancelled" -> "was cancelled"
        "timed_out" -> "timed out"
        null -> "stopped"
        else -> "ended ($conclusion)"
    }

    /** The engine joins one line per scanner or gap with "; ". A part that does not start with a scanner belongs to the one before. */
    fun explanationLines(explanation: String?): List<String> {
        if (explanation.isNullOrBlank()) return emptyList()
        val out = ArrayList<String>()
        for (part in explanation.split("; ")) {
            val text = part.trim()
            if (text.isEmpty()) continue
            if (out.isEmpty() || SCANNER_WORDS.containsMatchIn(text)) out += text else out[out.lastIndex] = out.last() + "; " + text
        }
        return out
    }

    /** Severity first, then secrets before the rest, then scanner, rule and place: a fixed order, never a guess. */
    private val WORST_FIRST: Comparator<AuditFinding> = compareBy<AuditFinding>(
        { AuditFinding.SEVERITIES.indexOf(it.severity) },
        { if (it.isSecret) 0 else 1 },
        { it.scanner },
        { it.ruleId },
        { it.file },
        { it.startLine },
    )

    private fun count(n: Int, noun: String) = "$n $noun${if (n == 1) "" else "s"}"
}

/** The free tier: one public app in the release check. Pro checks every app, private ones included. */
object ProGate {
    /** The app the free version checks: the first one in the list not known to be private. */
    fun freeKey(targets: List<TargetState>): String? = targets.firstOrNull { it.isPrivate != true }?.target?.key

    fun lock(target: TargetState, targets: List<TargetState>, pro: Boolean): ProLock? = when {
        pro -> null
        target.isPrivate == true -> ProLock.PRIVATE
        target.target.key != freeKey(targets) -> ProLock.MORE_APPS
        else -> null
    }
}

/** One past check of one app, newest first in a list. */
data class HistoryEntry(
    val runId: String?,
    val sourceCommit: String?,
    /** When it finished (index) or started (an Actions run that published nothing). ISO-8601, so it sorts as text. */
    val at: String,
    val verdict: Verdict,
    val reason: String,
    val blocking: Int = 0,
    val toReview: Int = 0,
    val runNumber: Int? = null,
    val runUrl: String? = null,
)

object ReleaseHistory {
    const val LIMIT = 10

    fun entryOf(snapshot: FindingsSnapshot): HistoryEntry {
        // A past check is judged as of the day it finished, so its history line never changes afterwards.
        val runDay = runCatching { java.time.LocalDate.parse(snapshot.index.finishedAt.take(10)) }.getOrNull()
        val r = if (runDay != null) ReleaseVerdicts.of(snapshot, runDay) else ReleaseVerdicts.of(snapshot)
        return HistoryEntry(snapshot.index.runId, snapshot.index.sourceCommit, snapshot.index.finishedAt, r.verdict, r.reason, r.blocking.size, r.toReview.size)
    }

    /**
     * Published runs, plus Actions runs that finished without publishing anything for their commit (those are Not
     * checked: a check that could not run never reads as ready). Newest first, at most [LIMIT].
     */
    fun merge(published: List<HistoryEntry>, runs: List<WorkflowRun>): List<HistoryEntry> {
        val commits = published.mapNotNull { it.sourceCommit }.toSet()
        val unpublished = runs.filter { it.status == "completed" && it.conclusion != "success" && it.headSha !in commits }.map { run ->
            HistoryEntry(
                runId = null, sourceCommit = run.headSha, at = run.createdAt, verdict = Verdict.NOT_CHECKED,
                reason = "Run #${run.runNumber} ended without publishing results (${run.conclusion ?: "no conclusion"}).",
                runNumber = run.runNumber, runUrl = run.htmlUrl,
            )
        }
        return (published.distinctBy { it.runId } + unpublished).sortedByDescending { it.at }.take(LIMIT)
    }
}
