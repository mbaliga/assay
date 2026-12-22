package dev.assay

import android.util.Base64
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GitHubClientTest {
    private lateinit var server: MockWebServer
    private val token = "github_pat_11TESTTOKEN0123456789"
    private val repo = RepoRef("octo", "widget")

    @Before
    fun start() {
        server = MockWebServer().also { it.start() }
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private fun client(tokenValue: String? = token) =
        GitHubClient({ tokenValue }, baseUrl = server.url("/").toString().trimEnd('/'))

    @Test
    fun `current user sends the token and the GitHub headers`() {
        server.enqueue(MockResponse().setBody("""{"login":"octocat","id":42}"""))
        val user = client().currentUser()
        assertEquals(GitHubUser("octocat", 42), user)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/user", request.path)
        assertEquals("Bearer $token", request.getHeader("Authorization"))
        assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        assertEquals("2022-11-28", request.getHeader("X-GitHub-Api-Version"))
        assertTrue(request.getHeader("User-Agent")!!.startsWith("Assay-Console/"))
    }

    @Test
    fun `dispatch posts ref and string inputs to the workflow dispatches endpoint`() {
        server.enqueue(MockResponse().setResponseCode(204))
        client().dispatchWorkflow(
            repo, "assay.yml", "main",
            mapOf("scanners" to "gitleaks,semgrep", "output_branch" to "assay/output", "build_apk" to "false"),
        )
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/repos/octo/widget/actions/workflows/assay.yml/dispatches", request.path)
        assertEquals("Bearer $token", request.getHeader("Authorization"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("main", body.getString("ref"))
        val inputs = body.getJSONObject("inputs")
        assertEquals("gitleaks,semgrep", inputs.getString("scanners"))
        assertEquals("assay/output", inputs.getString("output_branch"))
        assertEquals("false", inputs.getString("build_apk"))
        assertEquals(3, inputs.length())
    }

    @Test
    fun `workflow runs follow the next link across pages and stop at the limit`() {
        val second = server.url("/repos/octo/widget/actions/workflows/assay.yml/runs?per_page=2&page=2")
        server.enqueue(
            MockResponse()
                .setHeader("Link", "<$second>; rel=\"next\", <$second>; rel=\"last\"")
                .setBody(runsJson(10, 9)),
        )
        server.enqueue(MockResponse().setBody(runsJson(8, 7)))
        val runs = client().listWorkflowRuns(repo, "assay.yml", limit = 3, perPage = 2)
        assertEquals(listOf(10L, 9L, 8L), runs.map { it.id })
        assertEquals("/repos/octo/widget/actions/workflows/assay.yml/runs?per_page=2", server.takeRequest().path)
        assertEquals("/repos/octo/widget/actions/workflows/assay.yml/runs?per_page=2&page=2", server.takeRequest().path)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a next link that points at another host is never followed`() {
        server.enqueue(
            MockResponse()
                .setHeader("Link", "<https://evil.example/steal?page=2>; rel=\"next\"")
                .setBody(runsJson(5)),
        )
        val runs = client().listWorkflowRuns(repo, "assay.yml", limit = 10, perPage = 1)
        assertEquals(listOf(5L), runs.map { it.id })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `401 becomes Unauthorized and the message never contains the token`() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}"""))
        val error = assertThrows(GitHubException.Unauthorized::class.java) { client().currentUser() }
        assertEquals(401, error.statusCode)
        assertFalse(error.message!!.contains(token))
        assertTrue(error.message!!.contains("Reconnect GitHub"))
    }

    @Test
    fun `403 with an exhausted rate limit says so`() {
        server.enqueue(
            MockResponse().setResponseCode(403).setHeader("X-RateLimit-Remaining", "0").setBody("""{"message":"API rate limit exceeded"}"""),
        )
        val error = assertThrows(GitHubException.RateLimited::class.java) { client().currentUser() }
        assertTrue(error.message!!.contains("rate limit"))
    }

    @Test
    fun `422 surfaces GitHub's validation message`() {
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"message":"Workflow does not have 'workflow_dispatch' trigger"}"""))
        val error = assertThrows(GitHubException.Validation::class.java) {
            client().dispatchWorkflow(repo, "assay.yml", "main", emptyMap())
        }
        assertTrue(error.message!!.contains("workflow_dispatch"))
    }

    @Test
    fun `no saved token fails before any request is made`() {
        assertThrows(GitHubException.NoToken::class.java) { client(tokenValue = null).currentUser() }
        assertThrows(GitHubException.NoToken::class.java) { client(tokenValue = "  ").currentUser() }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `readFile returns raw text, encodes the path, and maps 404 to null`() {
        server.enqueue(MockResponse().setBody("""{"schemaVersion":"1.0.0"}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))
        val found = client().readFile(repo, ".assay/assay-index.v1.json", "assay/output")
        assertEquals("""{"schemaVersion":"1.0.0"}""", found)
        val request = server.takeRequest()
        assertEquals("/repos/octo/widget/contents/.assay/assay-index.v1.json?ref=assay%2Foutput", request.path)
        assertEquals("application/vnd.github.raw+json", request.getHeader("Accept"))
        assertNull(client().readFile(repo, "console.json", "assay/audit"))
    }

    @Test
    fun `proposing the caller workflow branches, writes the file there, and opens a pull request`() {
        server.enqueue(MockResponse().setBody("""{"default_branch":"main"}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))
        server.enqueue(MockResponse().setBody("""{"object":{"sha":"abc123"}}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"ref":"refs/heads/assay/add-audit-workflow"}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"content":{}}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/widget/pull/7"}"""))
        val url = client().proposeCallerWorkflow(repo, CallerWorkflow.PATH, "name: Assay audit\n")
        assertEquals("https://github.com/octo/widget/pull/7", url)

        assertEquals("/repos/octo/widget", server.takeRequest().path)
        assertTrue(server.takeRequest().path!!.startsWith("/repos/octo/widget/contents/.github/workflows/assay.yml?ref=main"))
        assertEquals("/repos/octo/widget/git/ref/heads/main", server.takeRequest().path)
        val ref = server.takeRequest()
        assertEquals("POST", ref.method)
        val refBody = JSONObject(ref.body.readUtf8())
        assertEquals("refs/heads/assay/add-audit-workflow", refBody.getString("ref"))
        assertEquals("abc123", refBody.getString("sha"))
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("/repos/octo/widget/contents/.github/workflows/assay.yml", put.path)
        val putBody = JSONObject(put.body.readUtf8())
        assertEquals("assay/add-audit-workflow", putBody.getString("branch"))
        assertEquals("name: Assay audit\n", String(Base64.decode(putBody.getString("content"), Base64.DEFAULT)))
        val pull = server.takeRequest()
        assertEquals("/repos/octo/widget/pulls", pull.path)
        val pullBody = JSONObject(pull.body.readUtf8())
        assertEquals("main", pullBody.getString("base"))
        assertEquals("assay/add-audit-workflow", pullBody.getString("head"))
    }

    @Test
    fun `proposing refuses when the workflow already exists and writes nothing`() {
        server.enqueue(MockResponse().setBody("""{"default_branch":"main"}"""))
        server.enqueue(MockResponse().setBody("name: Assay audit\n"))
        val error = assertThrows(GitHubException.Validation::class.java) {
            client().proposeCallerWorkflow(repo, CallerWorkflow.PATH, "x")
        }
        assertTrue(error.message!!.contains("already exists"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `an earlier proposal's branch does not dead-end a second proposal`() {
        server.enqueue(MockResponse().setBody("""{"default_branch":"main"}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        server.enqueue(MockResponse().setBody("""{"object":{"sha":"abc123"}}"""))
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"message":"Reference already exists"}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/widget/pull/8"}"""))
        assertEquals("https://github.com/octo/widget/pull/8", client().proposeCallerWorkflow(repo, CallerWorkflow.PATH, "x"))
        repeat(3) { server.takeRequest() }
        assertEquals("refs/heads/assay/add-audit-workflow", JSONObject(server.takeRequest().body.readUtf8()).getString("ref"))
        assertEquals("refs/heads/assay/add-audit-workflow-2", JSONObject(server.takeRequest().body.readUtf8()).getString("ref"))
        assertEquals("assay/add-audit-workflow-2", JSONObject(server.takeRequest().body.readUtf8()).getString("branch"))
    }

    @Test
    fun `a 200 with an unexpected shape is a typed error, not a crash`() {
        server.enqueue(MockResponse().setBody("""{"unexpected":true}"""))
        assertThrows(GitHubException.Unexpected::class.java) { client().currentUser() }
        server.enqueue(MockResponse().setBody("<html>captive portal</html>"))
        assertThrows(GitHubException.Unexpected::class.java) { client().defaultBranch(repo) }
        server.enqueue(MockResponse().setBody("""{"workflow_runs":"nope"}"""))
        assertThrows(GitHubException.Unexpected::class.java) { client().listWorkflowRuns(repo, "assay.yml") }
    }

    @Test
    fun `a moved repository and an oversized response say what happened`() {
        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "https://api.github.com/x"))
        val moved = assertThrows(GitHubException.Http::class.java) { client().defaultBranch(repo) }
        assertTrue(moved.message!!.contains("renamed or moved"))
        server.enqueue(MockResponse().setBody("x".repeat(2 * 1024 * 1024 + 10)))
        val big = assertThrows(GitHubException.Unexpected::class.java) { client().readFile(repo, "console.json", "assay/audit") }
        assertTrue(big.message!!.contains("2 MB"))
    }

    @Test
    fun `the base URL must be https unless it is loopback`() {
        assertNotNull(GitHubClient({ token }, baseUrl = "https://api.github.com"))
        assertThrows(IllegalArgumentException::class.java) { GitHubClient({ token }, baseUrl = "http://api.github.com") }
        assertThrows(IllegalArgumentException::class.java) { GitHubClient({ token }, baseUrl = "http://evil.example") }
    }

    @Test
    fun `repo references reject anything that could alter the URL path`() {
        assertEquals("octo/widget", RepoRef.parse("octo/widget.git").slug)
        listOf("octo", "octo/widget/extra", "../x", "octo/..", "./x", "octo/wid get", "octo/%2e%2e", "").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { RepoRef.parse(it) }
        }
    }

    private fun repoJson(name: String, private: Boolean = false, archived: Boolean = false, push: Boolean = true, branch: String = "main") =
        """{"full_name":"octo/$name","private":$private,"archived":$archived,"default_branch":"$branch","permissions":{"push":$push}}"""

    @Test
    fun `listing repositories reads flags, checks the workflow on each default branch and reports the next page`() {
        val next = server.url("/user/repos?per_page=2&page=2")
        server.enqueue(
            MockResponse().setHeader("Link", "<$next>; rel=\"next\"")
                .setBody("[${repoJson("a")},${repoJson("b", private = true, branch = "trunk")}]"),
        )
        server.enqueue(MockResponse().setBody("name: Assay audit\n")) // a has the workflow
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}")) // b does not
        val page = client().listRepositories(page = 1, perPage = 2)
        assertEquals(2, page.nextPage)
        assertEquals(listOf(true, false), page.items.map { it.hasWorkflow })
        assertEquals(listOf(false, true), page.items.map { it.isPrivate })
        assertEquals("trunk", page.items[1].defaultBranch)
        assertTrue(server.takeRequest().path!!.startsWith("/user/repos?per_page=2&page=1&sort=updated"))
        assertTrue(server.takeRequest().path!!.contains("ref=main"))
        assertTrue(server.takeRequest().path!!.contains("ref=trunk"))
    }

    @Test
    fun `the last page has no next page and archived or read-only repositories are flagged`() {
        server.enqueue(MockResponse().setBody("[${repoJson("old", archived = true)},${repoJson("ro", push = false)}]"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        val page = client().listRepositories()
        assertNull(page.nextPage)
        assertTrue(page.items[0].archived)
        assertFalse(page.items[1].canPush)
    }

    @Test
    fun `a failed workflow lookup for one repository leaves it unknown instead of failing the page`() {
        server.enqueue(MockResponse().setBody("[${repoJson("a")},${repoJson("b")}]"))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Resource not accessible"}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        val page = client().listRepositories()
        assertNull(page.items[0].hasWorkflow)
        assertEquals(false, page.items[1].hasWorkflow)
    }

    @Test
    fun `listing repositories maps 401, 403 and 404 to typed errors`() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        assertThrows(GitHubException.Unauthorized::class.java) { client().listRepositories() }
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Forbidden by SSO"}"""))
        assertTrue(assertThrows(GitHubException.Forbidden::class.java) { client().listRepositories() }.message!!.contains("SSO"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        assertThrows(GitHubException.NotFound::class.java) { client().listRepositories() }
        // A 401 while looking up one repository's workflow is the token being rejected, so it stops the page.
        server.enqueue(MockResponse().setBody("[${repoJson("a")}]"))
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        assertThrows(GitHubException.Unauthorized::class.java) { client().listRepositories() }
    }

    @Test
    fun `a malformed repository list is a typed error`() {
        server.enqueue(MockResponse().setBody("""{"message":"not an array"}"""))
        assertThrows(GitHubException.Unexpected::class.java) { client().listRepositories() }
    }

    private fun enqueueSuccessfulProposal(pull: Int) {
        server.enqueue(MockResponse().setBody("""{"default_branch":"main"}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        server.enqueue(MockResponse().setBody("""{"object":{"sha":"abc123"}}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/r$pull/pull/$pull"}"""))
    }

    @Test
    fun `one failed proposal does not stop the others, and an existing workflow is reported as present`() {
        val a = RepoRef("octo", "a")
        val b = RepoRef("octo", "b")
        val c = RepoRef("octo", "c")
        val d = RepoRef("octo", "d")
        enqueueSuccessfulProposal(1) // a: opened
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}")) // b: repository not found
        server.enqueue(MockResponse().setBody("""{"default_branch":"main"}""")) // c: already has the workflow
        server.enqueue(MockResponse().setBody("name: Assay audit\n"))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Resource not accessible by personal access token"}""")) // d
        val results = client().proposeFleet(listOf(a, b, c, d).map { FleetRequest(it, "x") })
        assertEquals(listOf(a, b, c, d), results.map { it.repo })
        assertEquals(FleetOutcome.Opened("https://github.com/octo/r1/pull/1"), results[0].outcome)
        val notFound = results[1].outcome as FleetOutcome.Failed
        assertEquals(404, notFound.statusCode)
        assertEquals(FleetOutcome.AlreadyPresent, results[2].outcome)
        val forbidden = results[3].outcome as FleetOutcome.Failed
        assertEquals(403, forbidden.statusCode)
        assertTrue(forbidden.message.contains("Resource not accessible"))
    }

    @Test
    fun `a rejected token stops the fleet and marks the rest not attempted`() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        val results = client().proposeFleet(listOf("a", "b", "c").map { FleetRequest(RepoRef("octo", it), "x") })
        assertEquals(401, (results[0].outcome as FleetOutcome.Failed).statusCode)
        assertTrue(results[1].outcome is FleetOutcome.NotAttempted)
        assertTrue(results[2].outcome is FleetOutcome.NotAttempted)
        assertEquals(1, server.requestCount)
    }

    private fun runsJson(vararg ids: Long): String {
        val items = ids.joinToString(",") {
            """{"id":$it,"status":"completed","conclusion":"success","html_url":"https://github.com/octo/widget/actions/runs/$it","head_sha":"${"a".repeat(40)}","created_at":"2026-11-04T00:00:00Z","run_number":$it}"""
        }
        return """{"total_count":${ids.size},"workflow_runs":[$items]}"""
    }

    @Test
    fun `comparing a fix branch lists the files and totals the changes`() {
        server.enqueue(MockResponse().setBody("""{"ahead_by":2,"files":[{"filename":"a.kt","additions":4,"deletions":1},{"filename":"b/c.kt","additions":1,"deletions":0}]}"""))
        val id = "cand1-" + "a".repeat(20)
        val summary = client().compareToFix(repo, "b".repeat(40), "assay/fix/$id")
        assertEquals(CompareSummary(2, 5, 1, listOf("a.kt", "b/c.kt"), false), summary)
        assertEquals("/repos/octo/widget/compare/${"b".repeat(40)}...assay/fix/$id", server.takeRequest().path)
        assertThrows(IllegalArgumentException::class.java) { client().compareToFix(repo, "short", "assay/fix/$id") }
        assertThrows(IllegalArgumentException::class.java) { client().compareToFix(repo, "b".repeat(40), "main") }
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        assertThrows(GitHubException.NotFound::class.java) { client().compareToFix(repo, "b".repeat(40), "assay/fix/$id") }
    }

    @Test
    fun `a fix pull request needs the branch to exist and uses the default branch as its base`() {
        val id = "cand1-" + "a".repeat(20)
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}")) // the fix branch was never pushed
        assertThrows(GitHubException.NotFound::class.java) { client().openFixPullRequest(repo, "assay/fix/$id", "t", "b") }
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setBody("""{"object":{"sha":"d"}}"""))
        server.enqueue(MockResponse().setBody("""{"default_branch":"trunk"}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/widget/pull/4"}"""))
        assertEquals("https://github.com/octo/widget/pull/4", client().openFixPullRequest(repo, "assay/fix/$id", "Assay fix", "body"))
        server.takeRequest()
        server.takeRequest()
        server.takeRequest() // the first, failed call's request, then the repo lookup
        val pull = server.takeRequest()
        assertEquals("/repos/octo/widget/pulls", pull.path)
        val body = JSONObject(pull.body.readUtf8())
        assertEquals("trunk", body.getString("base"))
        assertEquals("assay/fix/$id", body.getString("head"))

        server.enqueue(MockResponse().setBody("""{"object":{"sha":"d"}}"""))
        server.enqueue(MockResponse().setBody("""{"default_branch":"main"}"""))
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"message":"A pull request already exists"}"""))
        assertThrows(GitHubException.Validation::class.java) { client().openFixPullRequest(repo, "assay/fix/$id", "t", "b") }
        assertThrows(IllegalArgumentException::class.java) { client().openFixPullRequest(repo, "main", "t", "b") }
    }
}
