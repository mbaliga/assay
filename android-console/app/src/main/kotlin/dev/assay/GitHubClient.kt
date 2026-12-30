package dev.assay

import android.util.Base64
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/** `owner/repo`, validated so it can be placed in a URL path without escaping surprises. */
data class RepoRef(val owner: String, val repo: String) {
    init {
        require(PART.matches(owner) && PART.matches(repo) && owner !in DOTS && repo !in DOTS) {
            "Repository must look like owner/repo"
        }
    }

    val slug: String get() = "$owner/$repo"

    companion object {
        private val PART = Regex("[A-Za-z0-9_.-]{1,100}")

        // "." and ".." match the character class but would rewrite the API path.
        private val DOTS = setOf(".", "..")

        fun parse(text: String): RepoRef {
            val parts = text.trim().removeSuffix(".git").split('/')
            require(parts.size == 2) { "Repository must look like owner/repo" }
            return RepoRef(parts[0], parts[1])
        }
    }
}

data class GitHubUser(val login: String, val id: Long)

/** A repository the signed-in user can see, as listed by `GET /user/repos`. */
data class RepoSummary(
    val ref: RepoRef,
    val isPrivate: Boolean,
    val defaultBranch: String,
    val archived: Boolean,
    val canPush: Boolean,
    /** True/false when the caller workflow was looked up on the default branch; null when it could not be. */
    val hasWorkflow: Boolean?,
)

/** One page of [RepoSummary]; [nextPage] is null on the last page. */
data class RepoPage(val items: List<RepoSummary>, val nextPage: Int?)

/** What happened to one repository in a fleet setup. */
sealed interface FleetOutcome {
    data class Opened(val pullRequestUrl: String) : FleetOutcome
    data object AlreadyPresent : FleetOutcome
    data class Failed(val message: String, val statusCode: Int?) : FleetOutcome
    data class NotAttempted(val reason: String) : FleetOutcome
}

data class FleetRequest(val repo: RepoRef, val workflowText: String)
data class FleetResult(val repo: RepoRef, val outcome: FleetOutcome)

/** Result of reading a repository's published findings. */
sealed interface FindingsLoad {
    data class Ready(val snapshot: FindingsSnapshot) : FindingsLoad

    /** Nothing is published yet (no branch, no index). Not an error and not an empty list. */
    data class NoOutput(val reason: String) : FindingsLoad

    /** The engine itself reported the run FAILED; its own explanation is shown instead of a list. */
    data class EngineFailed(val index: FindingsIndex) : FindingsLoad

    /** Integrity or schema validation failed, so nothing is shown. */
    data class Rejected(val reason: String) : FindingsLoad
}

/** What a candidate's fix branch changes relative to the audited source commit, from GitHub's compare API. */
data class CompareSummary(val filesChanged: Int, val additions: Int, val deletions: Int, val files: List<String>, val truncated: Boolean)

data class CommitRef(val sha: String, val subject: String)
data class RepoInfo(val isPrivate: Boolean, val defaultBranch: String)

data class WorkflowRun(
    val id: Long,
    val status: String,
    val conclusion: String?,
    val htmlUrl: String,
    val headSha: String,
    val createdAt: String,
    val runNumber: Int,
)

/** Typed failures. Messages never contain the token or response bodies beyond GitHub's own message. */
sealed class GitHubException(message: String, val statusCode: Int? = null) : IOException(message) {
    class Unauthorized : GitHubException("GitHub rejected the token (HTTP 401): it has expired, been revoked or was mistyped. Reconnect GitHub with a new token.", 401)
    class Forbidden(detail: String) : GitHubException("GitHub refused the request (HTTP 403): $detail. The token may be missing a permission Assay needs.", 403)

    /**
     * GitHub's primary or secondary rate limit (403 or 429 with rate-limit headers). [resetEpochSeconds] is when the
     * primary limit resets; [retryAfterSeconds] is GitHub's own wait for a secondary limit. Either may be unknown.
     */
    class RateLimited(val resetEpochSeconds: Long?, val retryAfterSeconds: Long?, code: Int) : GitHubException(
        "GitHub's rate limit was reached (HTTP $code). " + when {
            retryAfterSeconds != null -> "GitHub asks to wait ${retryAfterSeconds}s before trying again."
            resetEpochSeconds != null -> "It resets at ${java.time.Instant.ofEpochSecond(resetEpochSeconds)}."
            else -> "Try again in a few minutes."
        },
        code,
    )

    /** GitHub itself failed (HTTP 5xx). Not the token's fault and not the app's. */
    class ServerError(code: Int) : GitHubException("GitHub is having trouble (HTTP $code). Try again later.", code)
    class NotFound(what: String) : GitHubException("$what was not found (HTTP 404).", 404)
    open class Validation(detail: String) : GitHubException("GitHub rejected the request (HTTP 422): $detail", 422)
    class AlreadyExists(path: String, branch: String) : Validation("$path already exists on $branch")
    class Http(code: Int, detail: String) : GitHubException("GitHub returned HTTP $code: $detail", code)
    class Network(detail: String) : GitHubException("Could not reach GitHub: $detail")
    class NoToken : GitHubException("No GitHub token is saved. Add one in Settings first.")
    class Unexpected(detail: String) : GitHubException("GitHub sent a response the console could not read ($detail).")
}

/**
 * Minimal GitHub REST client for the console's control-plane actions.
 *
 * - No SDK, no background work: every method is a blocking call the UI layer makes only in
 *   response to a user tap (see NetworkPolicyTest).
 * - The token is read through [tokenProvider] on each call and only ever sent to [baseUrl]'s host.
 * - [baseUrl] must be https, except loopback (used by tests).
 */
class GitHubClient(
    private val tokenProvider: () -> String?,
    baseUrl: String = DEFAULT_BASE_URL,
    private val userAgent: String = "Assay-Console/1.4.0",
) {
    private val base: String = baseUrl.trimEnd('/').also { url ->
        val uri = URI(url)
        val loopback = uri.host == "127.0.0.1" || uri.host == "localhost"
        require(uri.scheme == "https" || (uri.scheme == "http" && loopback)) {
            "GitHub base URL must use https"
        }
    }

    fun currentUser(): GitHubUser = parsing("account") {
        val json = JSONObject(request("GET", "/user", what = "Your GitHub account").body)
        GitHubUser(login = json.getString("login"), id = json.getLong("id"))
    }

    fun defaultBranch(repo: RepoRef): String = parsing("repository") {
        JSONObject(request("GET", "/repos/${repo.slug}", what = repo.slug).body).getString("default_branch")
    }

    /**
     * One page of the repositories the user can see, most recently updated first, each with whether
     * the caller workflow is already on its default branch. A failed lookup for one repository leaves
     * that repository's flag null; only a rejected token (401) stops the page.
     */
    fun listRepositories(page: Int = 1, perPage: Int = 30): RepoPage = parsing("repositories") {
        require(page >= 1 && perPage in 1..100) { "Invalid page" }
        val response = request(
            "GET",
            "/user/repos?per_page=$perPage&page=$page&sort=updated&affiliation=owner,collaborator,organization_member",
            what = "Your repositories",
        )
        val array = JSONArray(response.body)
        val items = mutableListOf<RepoSummary>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val ref = runCatching { RepoRef.parse(item.getString("full_name")) }.getOrNull() ?: continue
            val branch = item.optString("default_branch").ifBlank { "main" }
            val present = try {
                readFile(ref, CallerWorkflow.PATH, branch) != null
            } catch (e: GitHubException.Unauthorized) {
                throw e
            } catch (e: GitHubException) {
                null
            }
            items += RepoSummary(
                ref = ref,
                isPrivate = item.optBoolean("private", false),
                defaultBranch = branch,
                archived = item.optBoolean("archived", false),
                canPush = item.optJSONObject("permissions")?.optBoolean("push", false) ?: false,
                hasWorkflow = present,
            )
        }
        RepoPage(items, if (response.nextPath != null) page + 1 else null)
    }

    /**
     * Opens one caller-workflow pull request per request. A failure on one repository is recorded and
     * the rest still run. The exception is a rejected token (401): every later request would fail the
     * same way, so those are marked not attempted instead.
     */
    fun proposeFleet(requests: List<FleetRequest>): List<FleetResult> {
        val results = mutableListOf<FleetResult>()
        var tokenRejected = false
        for (request in requests) {
            if (tokenRejected) {
                results += FleetResult(request.repo, FleetOutcome.NotAttempted("GitHub rejected the token on an earlier repository."))
                continue
            }
            val outcome = try {
                FleetOutcome.Opened(proposeCallerWorkflow(request.repo, CallerWorkflow.PATH, request.workflowText))
            } catch (e: GitHubException.AlreadyExists) {
                FleetOutcome.AlreadyPresent
            } catch (e: GitHubException.Unauthorized) {
                tokenRejected = true
                FleetOutcome.Failed(e.message.orEmpty(), e.statusCode)
            } catch (e: GitHubException) {
                FleetOutcome.Failed(e.message.orEmpty(), e.statusCode)
            } catch (e: IllegalArgumentException) {
                FleetOutcome.Failed(e.message ?: "Invalid request.", null)
            }
            results += FleetResult(request.repo, outcome)
        }
        return results
    }

    /** Newest-first commits of [branch]. A missing branch is a [GitHubException.NotFound]. */
    fun listCommits(repo: RepoRef, branch: String, perPage: Int = 30): List<CommitRef> = parsing("commits") {
        require(perPage in 1..100) { "Invalid page size" }
        val array = JSONArray(
            request(
                "GET",
                "/repos/${repo.slug}/commits?sha=${URLEncoder.encode(branch, "UTF-8")}&per_page=$perPage",
                what = "Branch $branch of ${repo.slug}",
            ).body,
        )
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            CommitRef(item.getString("sha"), item.getJSONObject("commit").getString("message").lineSequence().first())
        }
    }

    /**
     * Reads the findings the engine published to [branch]. Every read is pinned to the head commit's
     * SHA, so a publication landing mid-read cannot mix two runs. The previous COMPLETE run is found
     * by walking the branch's corrected commits (each run is published as a provisional commit then a
     * corrected one); an earlier run that fails its own integrity check is skipped, never trusted.
     */
    fun loadFindings(repo: RepoRef, branch: String): FindingsLoad {
        val commits = try {
            listCommits(repo, branch)
        } catch (e: GitHubException.NotFound) {
            return FindingsLoad.NoOutput("The branch $branch does not exist yet. Run an audit first.")
        }
        val head = commits.firstOrNull()?.sha ?: return FindingsLoad.NoOutput("The branch $branch has no commits.")
        val indexText = readFile(repo, FindingsParser.INDEX_PATH, head)
            ?: return FindingsLoad.NoOutput("The branch $branch has no ${FindingsParser.INDEX_PATH}.")
        val index = try {
            FindingsParser.parseIndex(indexText)
        } catch (e: FindingsFormatException) {
            return FindingsLoad.Rejected(e.message.orEmpty())
        }
        if (index.completeness == "FAILED") return FindingsLoad.EngineFailed(index)
        val findings = try {
            readRunFindings(repo, head, index)
        } catch (e: FindingsFormatException) {
            return FindingsLoad.Rejected(e.message.orEmpty())
        }

        var diff: FindingsDiff? = null
        var note: String? = null
        var skipped = false
        val candidates = commits.drop(1).filterNot { it.subject.contains("(provisional") }.take(MAX_PREVIOUS_CANDIDATES)
        for (candidate in candidates) {
            try {
                val text = readFile(repo, FindingsParser.INDEX_PATH, candidate.sha) ?: continue
                val earlier = FindingsParser.parseIndex(text)
                if (earlier.runId == index.runId || earlier.completeness != "COMPLETE") continue
                diff = FindingsComparer.compare(findings, index.completeness == "COMPLETE", earlier.runId, readRunFindings(repo, candidate.sha, earlier))
                break
            } catch (e: FindingsFormatException) {
                skipped = true
            } catch (e: GitHubException.Unauthorized) {
                throw e
            } catch (e: GitHubException) {
                skipped = true
            }
        }
        if (diff == null) {
            note = "No earlier complete run could be read, so \"new since last run\" is unavailable." +
                if (skipped) " An earlier run was skipped because it failed validation or could not be read." else ""
        }
        val risk = try {
            readFile(repo, AcceptedRiskReport.path(index.runId), head, maxBytes = AcceptedRiskReport.MAX_BYTES)?.let { AcceptedRiskReport.parse(it) }
        } catch (e: FindingsFormatException) {
            null
        } catch (e: GitHubException.Unauthorized) {
            throw e
        } catch (e: GitHubException) {
            null
        } ?: AcceptedRiskReport.NONE
        return FindingsLoad.Ready(FindingsSnapshot(index, findings, diff, note, head, risk, readScannerCoverage(repo, index, head)))
    }

    /**
     * The release-check verdict of each of the last [limit] runs published to [branch], newest first, read the same way
     * as [loadFindings]: each run is pinned to its own commit, and a run whose files fail validation is listed as Not
     * checked rather than skipped, so history never looks cleaner than it was.
     */
    fun loadReleaseHistory(repo: RepoRef, branch: String, limit: Int = ReleaseHistory.LIMIT): List<HistoryEntry> {
        require(limit in 1..20) { "Invalid history size" }
        val commits = try {
            listCommits(repo, branch, perPage = 60)
        } catch (e: GitHubException.NotFound) {
            return emptyList()
        }
        val out = ArrayList<HistoryEntry>()
        val seen = HashSet<String>()
        for (commit in commits.filterNot { it.subject.contains("(provisional") }) {
            if (out.size >= limit) break
            val indexText = readFile(repo, FindingsParser.INDEX_PATH, commit.sha) ?: continue
            val index = try {
                FindingsParser.parseIndex(indexText)
            } catch (e: FindingsFormatException) {
                out += HistoryEntry(null, null, "", Verdict.NOT_CHECKED, "A published run failed validation: ${e.message}")
                continue
            }
            if (!seen.add(index.runId)) continue
            if (index.completeness == "FAILED") {
                out += HistoryEntry(index.runId, index.sourceCommit, index.finishedAt, Verdict.NOT_CHECKED, "The check failed: ${index.explanation.orEmpty()}")
                continue
            }
            out += try {
                val findings = readRunFindings(repo, commit.sha, index)
                val risk = try {
                    readFile(repo, AcceptedRiskReport.path(index.runId), commit.sha, maxBytes = AcceptedRiskReport.MAX_BYTES)?.let { AcceptedRiskReport.parse(it) }
                } catch (e: FindingsFormatException) {
                    null
                } ?: AcceptedRiskReport.NONE
                ReleaseHistory.entryOf(FindingsSnapshot(index, findings, null, null, commit.sha, risk, readScannerCoverage(repo, index, commit.sha)))
            } catch (e: FindingsFormatException) {
                HistoryEntry(index.runId, index.sourceCommit, index.finishedAt, Verdict.NOT_CHECKED, "This run's findings failed validation, so it is not trusted: ${e.message}")
            }
        }
        return out
    }

    /** Null when the run did not record its scanners or the record is unreadable: the release check is then Not checked. */
    private fun readScannerCoverage(repo: RepoRef, index: FindingsIndex, ref: String): ScannerCoverage? = try {
        readFile(repo, ScannerCoverage.path(index.runId), ref, maxBytes = ScannerCoverage.MAX_BYTES)?.let { ScannerCoverage.parse(it) }
    } catch (e: FindingsFormatException) {
        null
    } catch (e: GitHubException.Unauthorized) {
        throw e
    } catch (e: GitHubException) {
        null
    }

    private fun readRunFindings(repo: RepoRef, ref: String, index: FindingsIndex): List<AuditFinding> {
        val path = index.findingsFile ?: return emptyList<AuditFinding>().also {
            if (index.findingsCount != 0) throw FindingsFormatException("The index counts findings but lists no findings file.")
        }
        val text = readFile(repo, path, ref, maxBytes = FindingsParser.MAX_BYTES)
            ?: throw FindingsFormatException("The index lists $path but it is not on the branch.")
        return FindingsParser.parseFindings(text, index)
    }

    /** Files the fix branch changes versus [sourceCommit]. Read-only. */
    fun compareToFix(repo: RepoRef, sourceCommit: String, fixBranch: String): CompareSummary = parsing("comparison") {
        require(sourceCommit.matches(Regex("[0-9a-f]{40}"))) { "Invalid source commit" }
        require(fixBranch.matches(Regex("assay/fix/cand1-[0-9a-f]{20}"))) { "Invalid fix branch" }
        val json = JSONObject(
            request("GET", "/repos/${repo.slug}/compare/$sourceCommit...${encodeRef(fixBranch)}", what = "The fix branch of ${repo.slug}").body,
        )
        val files = json.getJSONArray("files")
        var additions = 0
        var deletions = 0
        val names = ArrayList<String>()
        for (index in 0 until files.length()) {
            val file = files.getJSONObject(index)
            additions += file.optInt("additions", 0)
            deletions += file.optInt("deletions", 0)
            if (names.size < MAX_LISTED_FILES) names += file.getString("filename")
        }
        CompareSummary(files.length(), additions, deletions, names, truncated = files.length() >= GITHUB_COMPARE_FILE_CAP)
    }

    /**
     * Opens a pull request from the candidate's fix branch into the default branch. Never merges. The
     * branch must exist: the ledger's "approved" says nothing about whether the branch was pushed.
     */
    fun openFixPullRequest(repo: RepoRef, fixBranch: String, title: String, body: String): String = parsing("pull request") {
        require(fixBranch.matches(Regex("assay/fix/cand1-[0-9a-f]{20}"))) { "Invalid fix branch" }
        request("GET", "/repos/${repo.slug}/git/ref/heads/${encodeRef(fixBranch)}", what = "Branch $fixBranch")
        val base = defaultBranch(repo)
        JSONObject(
            request(
                "POST",
                "/repos/${repo.slug}/pulls",
                body = JSONObject().put("title", title.take(200)).put("head", fixBranch).put("base", base).put("body", body.take(10_000)).toString(),
                what = "Pull request",
                expect = setOf(201),
            ).body,
        ).getString("html_url")
    }

    /** The commit [branch] points at now. */
    fun branchHead(repo: RepoRef, branch: String): String = parsing("branch") {
        JSONObject(request("GET", "/repos/${repo.slug}/git/ref/heads/${encodeRef(branch)}", what = "Branch $branch").body)
            .getJSONObject("object").getString("sha").also { if (!it.matches(Regex("[0-9a-f]{40}"))) throw GitHubException.Unexpected("branch") }
    }

    fun repoInfo(repo: RepoRef): RepoInfo = parsing("repository") {
        val json = JSONObject(request("GET", "/repos/${repo.slug}", what = repo.slug).body)
        RepoInfo(isPrivate = json.getBoolean("private"), defaultBranch = json.getString("default_branch"))
    }

    /** Opens an issue and returns its URL. The caller decides whether that is appropriate. */
    fun createIssue(repo: RepoRef, title: String, body: String): String = parsing("issue") {
        require(title.isNotBlank() && title.length <= 256) { "Invalid issue title" }
        JSONObject(
            request(
                "POST",
                "/repos/${repo.slug}/issues",
                body = JSONObject().put("title", title).put("body", body.take(60_000)).toString(),
                what = "Issues of ${repo.slug}",
                expect = setOf(201),
            ).body,
        ).getString("html_url")
    }

    /** Starts the caller workflow via `workflow_dispatch`. GitHub answers 204 with no body. */
    fun dispatchWorkflow(repo: RepoRef, workflowFile: String, ref: String, inputs: Map<String, String>) {
        require(workflowFile.matches(Regex("[A-Za-z0-9_.-]{1,100}\\.ya?ml"))) { "Invalid workflow file name" }
        require(ref.isNotBlank() && ref.length <= 255) { "Invalid ref" }
        val body = JSONObject()
            .put("ref", ref)
            .put("inputs", JSONObject().also { obj -> inputs.toSortedMap().forEach { (k, v) -> obj.put(k, v) } })
        request(
            "POST",
            "/repos/${repo.slug}/actions/workflows/$workflowFile/dispatches",
            body = body.toString(),
            what = "Workflow $workflowFile in ${repo.slug}",
            expect = setOf(204),
        )
    }

    /** Latest runs of [workflowFile], newest first, following `Link: rel="next"` up to [limit]. */
    fun listWorkflowRuns(repo: RepoRef, workflowFile: String, limit: Int = 10, perPage: Int = 5): List<WorkflowRun> =
        parsing("workflow runs") { listRuns(repo, workflowFile, limit, perPage) }

    private fun listRuns(repo: RepoRef, workflowFile: String, limit: Int, perPage: Int): List<WorkflowRun> {
        require(limit in 1..100 && perPage in 1..100) { "Invalid page size" }
        val runs = mutableListOf<WorkflowRun>()
        var next: String? = "/repos/${repo.slug}/actions/workflows/$workflowFile/runs?per_page=$perPage"
        var pages = 0
        while (next != null && runs.size < limit && pages < 20) {
            val response = request("GET", next, what = "Workflow runs for ${repo.slug}")
            val array = JSONObject(response.body).getJSONArray("workflow_runs")
            for (index in 0 until array.length()) {
                if (runs.size >= limit) break
                val item = array.getJSONObject(index)
                runs += WorkflowRun(
                    id = item.getLong("id"),
                    status = item.getString("status"),
                    conclusion = if (item.isNull("conclusion")) null else item.getString("conclusion"),
                    htmlUrl = item.getString("html_url"),
                    headSha = item.getString("head_sha"),
                    createdAt = item.getString("created_at"),
                    runNumber = item.optInt("run_number", 0),
                )
            }
            next = response.nextPath
            pages++
        }
        return runs
    }

    /** Reads a text file at [ref], or null when it does not exist. */
    fun readFile(repo: RepoRef, path: String, ref: String, maxBytes: Int = MAX_RESPONSE_BYTES): String? {
        require(!path.startsWith("/") && path.split('/').none { it == ".." }) { "Invalid path" }
        val encodedPath = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return try {
            request(
                "GET",
                "/repos/${repo.slug}/contents/$encodedPath?ref=${URLEncoder.encode(ref, "UTF-8")}",
                what = "$path on $ref",
                accept = "application/vnd.github.raw+json",
                maxBytes = maxBytes,
            ).body
        } catch (_: GitHubException.NotFound) {
            null
        }
    }

    /**
     * Adds the caller workflow on a new branch and opens a pull request. Never pushes to the base
     * branch and never merges. Refuses when the workflow already exists on the base branch, and
     * picks the next free branch name when an earlier proposal's branch is still there.
     */
    fun proposeCallerWorkflow(repo: RepoRef, workflowPath: String, workflowText: String): String = parsing("pull request") {
        val baseBranch = defaultBranch(repo)
        if (readFile(repo, workflowPath, baseBranch) != null) {
            throw GitHubException.AlreadyExists(workflowPath, baseBranch)
        }
        val baseSha = JSONObject(
            request("GET", "/repos/${repo.slug}/git/ref/heads/${encodeRef(baseBranch)}", what = "Branch $baseBranch").body,
        ).getJSONObject("object").getString("sha")
        val branch = createBranch(repo, baseSha, PROPOSAL_BRANCH)
        request(
            "PUT",
            "/repos/${repo.slug}/contents/$workflowPath",
            body = JSONObject()
                .put("message", "Add Assay audit workflow")
                .put("content", Base64.encodeToString(workflowText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                .put("branch", branch)
                .toString(),
            what = workflowPath,
            expect = setOf(200, 201),
        )
        val pull = JSONObject(
            request(
                "POST",
                "/repos/${repo.slug}/pulls",
                body = JSONObject()
                    .put("title", "Add Assay audit workflow")
                    .put("head", branch)
                    .put("base", baseBranch)
                    .put(
                        "body",
                        "Adds `$workflowPath`, which runs Assay's hosted audit from workflow_dispatch.\n\n" +
                            "Review it before merging. Nothing runs until someone starts it.",
                    )
                    .toString(),
                what = "Pull request",
                expect = setOf(201),
            ).body,
        )
        pull.getString("html_url")
    }

    /**
     * Opens a pull request that creates or updates one file, on a new branch named from [branchPrefix]. [transform]
     * receives the file's current text (null when it does not exist) and returns the new text. Never pushes to the
     * base branch and never merges.
     */
    fun proposeFileChange(
        repo: RepoRef,
        path: String,
        branchPrefix: String,
        commitMessage: String,
        title: String,
        body: String,
        transform: (String?) -> String,
    ): String = parsing("pull request") {
        require(branchPrefix.matches(Regex("assay/[a-z0-9-]{1,60}"))) { "Invalid branch name" }
        require(!path.startsWith("/") && path.split('/').none { it == ".." || it.isEmpty() }) { "Invalid path" }
        val baseBranch = defaultBranch(repo)
        val current = readFile(repo, path, baseBranch)
        val updated = transform(current)
        val fileSha = if (current == null) null else {
            val encoded = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            JSONObject(request("GET", "/repos/${repo.slug}/contents/$encoded?ref=${URLEncoder.encode(baseBranch, "UTF-8")}", what = path).body).getString("sha")
        }
        val baseSha = JSONObject(
            request("GET", "/repos/${repo.slug}/git/ref/heads/${encodeRef(baseBranch)}", what = "Branch $baseBranch").body,
        ).getJSONObject("object").getString("sha")
        val branch = createBranch(repo, baseSha, branchPrefix)
        val put = JSONObject()
            .put("message", commitMessage.take(200))
            .put("content", Base64.encodeToString(updated.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            .put("branch", branch)
        if (fileSha != null) put.put("sha", fileSha)
        val encodedPath = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        request("PUT", "/repos/${repo.slug}/contents/$encodedPath", body = put.toString(), what = path, expect = setOf(200, 201))
        JSONObject(
            request(
                "POST",
                "/repos/${repo.slug}/pulls",
                body = JSONObject().put("title", title.take(200)).put("head", branch).put("base", baseBranch).put("body", body.take(10_000)).toString(),
                what = "Pull request",
                expect = setOf(201),
            ).body,
        ).getString("html_url")
    }

    /** What [proposeOrExtendFileChange] did: opened [url] as a new pull request, or added to the open one there. */
    data class FileChangeProposal(val url: String, val addedToOpen: Boolean)

    /**
     * Like [proposeFileChange], but when a pull request from [branch] (or an earlier `branch-N`) is still open against
     * the default branch, the change is committed on that pull request's branch instead, starting from the file as it
     * is there, and [body] is posted on it as a comment. Several changes made before any is merged then sit in one
     * pull request and never conflict with each other. Never pushes to the base branch and never merges.
     */
    fun proposeOrExtendFileChange(
        repo: RepoRef,
        path: String,
        branch: String,
        commitMessage: String,
        title: String,
        body: String,
        transform: (String?) -> String,
    ): FileChangeProposal = parsing("pull request") {
        require(branch.matches(Regex("assay/[a-z0-9-]{1,60}"))) { "Invalid branch name" }
        require(!path.startsWith("/") && path.split('/').none { it == ".." || it.isEmpty() }) { "Invalid path" }
        val baseBranch = defaultBranch(repo)
        val ours = Regex("${Regex.escape(branch)}(?:-[0-9]{1,2})?")
        val pulls = JSONArray(
            request(
                "GET",
                "/repos/${repo.slug}/pulls?state=open&base=${URLEncoder.encode(baseBranch, "UTF-8")}&per_page=100",
                what = "Pull requests",
            ).body,
        )
        val open = (0 until pulls.length()).map { pulls.getJSONObject(it) }.firstOrNull { pull ->
            val head = pull.getJSONObject("head")
            ours.matches(head.getString("ref")) && head.optJSONObject("repo")?.optString("full_name") == repo.slug
        }
        if (open == null) {
            FileChangeProposal(proposeFileChange(repo, path, branch, commitMessage, title, body, transform), addedToOpen = false)
        } else {
            val ref = open.getJSONObject("head").getString("ref")
            val current = readFile(repo, path, ref)
            val updated = transform(current)
            val encodedPath = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            val fileSha = if (current == null) null else {
                JSONObject(request("GET", "/repos/${repo.slug}/contents/$encodedPath?ref=${URLEncoder.encode(ref, "UTF-8")}", what = path).body).getString("sha")
            }
            val put = JSONObject()
                .put("message", commitMessage.take(200))
                .put("content", Base64.encodeToString(updated.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                .put("branch", ref)
            if (fileSha != null) put.put("sha", fileSha)
            request("PUT", "/repos/${repo.slug}/contents/$encodedPath", body = put.toString(), what = path, expect = setOf(200, 201))
            // The decision's own description goes on the pull request as a comment (HttpURLConnection cannot PATCH).
            request(
                "POST",
                "/repos/${repo.slug}/issues/${open.getInt("number")}/comments",
                body = JSONObject().put("body", body.take(10_000)).toString(),
                what = "Pull request comment",
                expect = setOf(201),
            )
            FileChangeProposal(open.getString("html_url"), addedToOpen = true)
        }
    }

    private fun createBranch(repo: RepoRef, baseSha: String, prefix: String): String {
        for (attempt in 1..MAX_BRANCH_ATTEMPTS) {
            val branch = if (attempt == 1) prefix else "$prefix-$attempt"
            try {
                request(
                    "POST",
                    "/repos/${repo.slug}/git/refs",
                    body = JSONObject().put("ref", "refs/heads/$branch").put("sha", baseSha).toString(),
                    what = "Branch $branch",
                    expect = setOf(201),
                )
                return branch
            } catch (e: GitHubException.Validation) {
                // 422 "Reference already exists": an earlier proposal's branch is still there.
                if (attempt == MAX_BRANCH_ATTEMPTS) throw e
            }
        }
        error("unreachable")
    }

    /** JSON the server sent back that is not the shape we expect is an error, never a crash. */
    private fun <T> parsing(what: String, block: () -> T): T = try {
        block()
    } catch (e: JSONException) {
        throw GitHubException.Unexpected(what)
    }

    private data class Response(val code: Int, val body: String, val nextPath: String?)

    private fun request(
        method: String,
        pathOrUrl: String,
        body: String? = null,
        what: String,
        expect: Set<Int> = setOf(200),
        accept: String = "application/vnd.github+json",
        maxBytes: Int = MAX_RESPONSE_BYTES,
    ): Response {
        val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: throw GitHubException.NoToken()
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else base + pathOrUrl
        val connection = (URL(url).openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", accept)
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("User-Agent", userAgent)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { readBounded(it, maxBytes) }.orEmpty()
            if (code in expect) {
                return Response(code, text, nextLink(connection.getHeaderField("Link")))
            }
            throw failure(
                code, text, what,
                RateHeaders(
                    remaining = connection.getHeaderField("X-RateLimit-Remaining"),
                    reset = connection.getHeaderField("X-RateLimit-Reset"),
                    retryAfter = connection.getHeaderField("Retry-After"),
                ),
            )
        } catch (e: GitHubException) {
            throw e
        } catch (e: IOException) {
            throw GitHubException.Network(e.message?.take(200) ?: e::class.java.simpleName)
        } finally {
            connection.disconnect()
        }
    }

    private data class RateHeaders(val remaining: String?, val reset: String?, val retryAfter: String?)

    private fun failure(code: Int, text: String, what: String, rate: RateHeaders): GitHubException {
        val detail = runCatching { JSONObject(text).optString("message") }.getOrNull().orEmpty().take(300)
        // A 403 is a rate limit only when GitHub says so: no requests left, a Retry-After, or its own words.
        val limited = code == 429 || (code == 403 && (rate.remaining == "0" || rate.retryAfter != null || detail.contains("rate limit", ignoreCase = true)))
        if (limited) {
            return GitHubException.RateLimited(
                resetEpochSeconds = rate.reset?.trim()?.toLongOrNull()?.takeIf { it > 0 },
                retryAfterSeconds = rate.retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 },
                code = code,
            )
        }
        return when (code) {
            401 -> GitHubException.Unauthorized()
            403 -> GitHubException.Forbidden(detail.ifBlank { "forbidden" })
            in 500..599 -> GitHubException.ServerError(code)
            404 -> GitHubException.NotFound(what)
            301, 302, 307, 308 -> GitHubException.Http(code, "the repository may have been renamed or moved; update it in Repos")
            422 -> GitHubException.Validation(detail.ifBlank { "invalid request" })
            else -> GitHubException.Http(code, detail.ifBlank { "request failed" })
        }
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw GitHubException.Unexpected("it was larger than ${maxBytes / (1024 * 1024)} MB")
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    /** Returns the `rel="next"` target as a path on [base], or null when it points elsewhere. */
    private fun nextLink(header: String?): String? {
        if (header == null) return null
        val match = Regex("<([^>]+)>;\\s*rel=\"next\"").find(header) ?: return null
        val target = match.groupValues[1]
        // Never follow a link off the configured API host: that is where the token would leak.
        return if (target.startsWith("$base/")) target else null
    }

    private fun encodeRef(branch: String): String =
        branch.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.github.com"
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        private const val PROPOSAL_BRANCH = "assay/add-audit-workflow"
        private const val MAX_BRANCH_ATTEMPTS = 5
        private const val MAX_PREVIOUS_CANDIDATES = 6
        private const val MAX_LISTED_FILES = 30
        private const val GITHUB_COMPARE_FILE_CAP = 300
    }
}
