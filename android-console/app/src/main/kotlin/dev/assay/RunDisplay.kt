package dev.assay

import org.json.JSONObject

/** What the Runs screen shows for one target. `UNKNOWN` is never rendered as success or zero. */
enum class RunDisplay(val label: String) {
    QUEUED("Queued"),
    RUNNING("Running"),
    COMPLETE("Complete"),
    PARTIAL("Partial"),
    FAILED("Failed"),

    /** The run finished but its output could not be matched to it, so success is not claimed. */
    UNVERIFIED("Unverified"),
    UNKNOWN("No run yet"),
}

/** The few fields of `.assay/assay-index.v1.json` the console shows. Counts only: never findings. */
data class IndexSummary(
    val runId: String,
    val sourceCommit: String,
    val completeness: String,
    val explanation: String?,
    val finishedAt: String,
    val findingCount: Int,
    val provingTestCount: Int,
    /** The finding files the index lists for this run: path, count and digest. */
    val files: List<IndexFile> = emptyList(),
    val startedAt: String? = null,
    val toolName: String? = null,
    val toolVersion: String? = null,
)

data class IndexFile(val path: String, val count: Int, val sha256: String)

object IndexSummaryParser {
    fun parse(text: String): IndexSummary {
        require(text.length <= 2 * 1024 * 1024) { "Index is too large" }
        val root = JSONObject(text)
        val completeness = root.getString("completeness")
        require(completeness in setOf("COMPLETE", "PARTIAL", "FAILED")) { "Unknown completeness" }
        val files = root.getJSONArray("findingFiles")
        var total = 0
        for (index in 0 until files.length()) total += files.getJSONObject(index).getInt("count")
        return IndexSummary(
            runId = root.getString("runId"),
            sourceCommit = root.getString("sourceCommit"),
            completeness = completeness,
            explanation = if (root.isNull("explanation")) null else root.optString("explanation").ifBlank { null },
            finishedAt = root.getString("finishedAt"),
            findingCount = total,
            provingTestCount = root.getJSONObject("provingTests").getInt("count"),
            files = (0 until files.length()).map { i ->
                val f = files.getJSONObject(i)
                IndexFile(f.optString("path").take(120), f.optInt("count"), f.optString("sha256").take(64))
            },
            startedAt = root.optString("startedAt").ifBlank { null },
            toolName = root.optJSONObject("tool")?.optString("name")?.ifBlank { null },
            toolVersion = root.optJSONObject("tool")?.optString("version")?.ifBlank { null },
        )
    }
}

object RunDisplayMapper {
    /**
     * Combines the Actions run with the ratified index on the output branch.
     *
     * The audit workflow deliberately fails (exit 2) when a scanner failed, so an Actions
     * conclusion of "failure" alone cannot tell PARTIAL from FAILED. The index can, but only when
     * it describes this run's source commit; a stale index from an earlier run is ignored.
     */
    fun map(run: WorkflowRun?, index: IndexSummary?): RunDisplay {
        if (run == null) return RunDisplay.UNKNOWN
        val matching = index?.takeIf { it.sourceCommit == run.headSha }
        return when (run.status) {
            "queued", "waiting", "requested", "pending" -> RunDisplay.QUEUED
            "in_progress" -> RunDisplay.RUNNING
            "completed" -> when (run.conclusion) {
                // Complete is claimed only when the output branch's index says so for this commit.
                "success" -> when (matching?.completeness) {
                    "COMPLETE" -> RunDisplay.COMPLETE
                    "PARTIAL" -> RunDisplay.PARTIAL
                    "FAILED" -> RunDisplay.FAILED
                    else -> RunDisplay.UNVERIFIED
                }
                "failure" -> if (matching?.completeness == "PARTIAL") RunDisplay.PARTIAL else RunDisplay.FAILED
                else -> RunDisplay.FAILED
            }
            else -> RunDisplay.UNKNOWN
        }
    }
}

/**
 * The text handed to other apps through the share sheet. Plain text only, built from what has already been read:
 * nothing here is fetched, and it never contains a token, a finding's message or a path inside the repository.
 */
object HandOff {
    /** What to do in Fonebrew Audit to look at this repository's output branch. */
    fun fonebrew(state: TargetState): String =
        "Assay audit output for ${state.target.repo.slug}: in Fonebrew Audit choose this repository, then Check branch " +
            "\u201c${state.target.outputBranch}\u201d."

    /** A short status line for Orrery. Says "no run read yet" rather than guessing. */
    fun orrery(state: TargetState): String {
        val slug = state.target.repo.slug
        val run = state.latestRun ?: return "Assay status for $slug: no run has been read yet."
        val counts = state.index?.let { "; ${it.findingCount} finding(s), completeness ${it.completeness}" }.orEmpty()
        return "Assay status for $slug: ${state.display.label}, run #${run.runNumber} (${run.createdAt})$counts."
    }
}
