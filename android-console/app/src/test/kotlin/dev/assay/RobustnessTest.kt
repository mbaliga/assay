package dev.assay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

/**
 * The release check must survive a bad connection: a rejected token, a missing permission, a rate limit, GitHub being
 * down or no network at all each give a clear state and a way forward, never a crash or an empty list; what was read
 * before stays, labelled with when it was read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RobustnessTest {
    private lateinit var server: MockWebServer
    private val dispatcher = StandardTestDispatcher()
    private val widget = RepoTarget(RepoRef("octo", "widget"), "assay/output")
    private val gadget = RepoTarget(RepoRef("octo", "gadget"), "assay/output")
    private val requests = mutableListOf<String>()
    private val token = "github_pat_11TESTTOKEN0123456789"

    /** What the fake GitHub answers. Null: the normal published run. */
    private var failure: MockResponse? = null
    private var isPrivate = false
    private var workflowRuns: String? = """{"workflow_runs":[{"id":7,"status":"completed","conclusion":"success","html_url":"https://github.com/octo/widget/actions/runs/7","head_sha":"${FindingsFixtures.SOURCE}","created_at":"2026-12-22T01:00:00Z","run_number":7}]}"""
    private var published = true

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        server = MockWebServer().also { it.start() }
        val sarif = FindingsFixtures.sample70()
        val runs = FindingsFixtures.dispatcher(listOf(FindingsFixtures.Run("run-1", FindingsFixtures.sha('a'), FindingsFixtures.index(sarif, "run-1"), sarif)))
        val gadgetRuns = FindingsFixtures.dispatcher(emptyList(), repo = "octo/gadget")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                synchronized(requests) { requests += path }
                failure?.let { return it }
                return when {
                    path == "/repos/octo/widget" || path == "/repos/octo/gadget" -> MockResponse().setBody("""{"private":$isPrivate,"default_branch":"main"}""")
                    path.contains("/actions/workflows/assay.yml/runs") ->
                        workflowRuns?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}""")
                    path.startsWith("/repos/octo/gadget/") -> gadgetRuns.dispatch(request)
                    !published -> MockResponse().setResponseCode(404).setBody("{}")
                    else -> runs.dispatch(request)
                }
            }
        }
    }

    @After
    fun stop() {
        runCatching { server.shutdown() }
        Dispatchers.resetMain()
    }

    private fun viewModel(
        targets: List<RepoTarget> = listOf(widget),
        tokens: TokenStore = InMemoryTokenStore(token),
        cache: ResultCache = InMemoryResultCache(),
        pro: Boolean = true,
        clock: () -> Long = { 1_000L },
    ) = ConsoleViewModel(
        tokens, InMemoryRepoStore(targets), GitHubClient({ tokens.get() }, baseUrl = server.url("/").toString().trimEnd('/')), dispatcher,
        resultCache = cache, proStore = InMemoryProStore(if (pro) 1L else null), clock = clock,
    )

    private fun ConsoleViewModel.check(key: String = widget.key) {
        loadFindings(key)
        dispatcher.scheduler.advanceUntilIdle()
    }

    private fun ConsoleViewModel.widgetState() = ui.targets.first { it.target.key == widget.key }

    @Test
    fun `a published run is read, kept with when it was read, and gives a verdict`() {
        val vm = viewModel()
        vm.check()
        val t = vm.widgetState()
        assertTrue(t.findings is FindingsLoad.Ready)
        assertEquals(1_000L, t.loadedAt)
        assertFalse(t.fromCache)
        assertEquals(false, t.isPrivate)
        assertEquals(true, t.hasWorkflow)
        assertEquals(Connection.Ok, vm.ui.connection)
        assertTrue(vm.ui.releaseCheck(t).verdict != Verdict.READY || vm.ui.releaseCheck(t).blocking.isEmpty())
    }

    @Test
    fun `offline keeps the last results and their verdict, labelled with when they were loaded`() {
        val vm = viewModel()
        vm.check()
        val before = vm.ui.releaseCheck(vm.widgetState())
        server.shutdown()
        vm.check()
        val t = vm.widgetState()
        assertTrue(vm.ui.connection is Connection.Offline)
        assertTrue("results are kept", t.findings is FindingsLoad.Ready)
        assertEquals(1_000L, t.loadedAt)
        assertEquals(before.verdict, vm.ui.releaseCheck(t).verdict)
        assertTrue(t.message!!.isError)
        assertTrue(LoadedAt.line(t, vm.ui.connection).startsWith("Showing results loaded"))
        assertEquals(NextStep.RETRY, ConnectionText.of(vm.ui.connection)!!.action)
    }

    @Test
    fun `a rejected token says so with a reconnect path, keeps results, and a new token clears it`() {
        val vm = viewModel()
        vm.check()
        failure = MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}""")
        vm.check()
        assertEquals(Connection.TokenRejected, vm.ui.connection)
        assertNull(vm.ui.account)
        assertTrue(vm.widgetState().findings is FindingsLoad.Ready)
        assertEquals(NextStep.RECONNECT, ConnectionText.of(vm.ui.connection)!!.action)
        assertFalse(vm.widgetState().message!!.text.contains(token))
        assertTrue(vm.saveToken("github_pat_11NEWTOKEN000000000000"))
        assertEquals(Connection.Unknown, vm.ui.connection)
    }

    @Test
    fun `a token that was never read gives reconnect on the app line too`() {
        failure = MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}""")
        val vm = viewModel()
        vm.check()
        assertEquals(NextStep.RECONNECT, vm.ui.releaseCheck(vm.widgetState()).nextStep)
    }

    @Test
    fun `a 403 without rate-limit headers is a missing permission`() {
        failure = MockResponse().setResponseCode(403).setBody("""{"message":"Resource not accessible by personal access token"}""")
        val vm = viewModel()
        vm.check()
        val c = vm.ui.connection
        assertTrue(c is Connection.MissingPermission)
        assertTrue((c as Connection.MissingPermission).detail.contains("Resource not accessible"))
        assertEquals(NextStep.RECONNECT, ConnectionText.of(c)!!.action)
    }

    @Test
    fun `rate limits are explained with when they reset or how long to wait`() {
        failure = MockResponse().setResponseCode(429).setHeader("Retry-After", "60").setBody("""{"message":"You have exceeded a secondary rate limit"}""")
        val vm = viewModel()
        vm.check()
        assertEquals(Connection.RateLimited(null, 60), vm.ui.connection)
        assertTrue(vm.widgetState().message!!.text.contains("wait 60s"))
        assertTrue(ConnectionText.of(vm.ui.connection)!!.body.contains("60 seconds"))

        failure = MockResponse().setResponseCode(403).setHeader("X-RateLimit-Remaining", "0").setHeader("X-RateLimit-Reset", "1797935400")
            .setBody("""{"message":"API rate limit exceeded"}""")
        vm.check()
        assertEquals(Connection.RateLimited(1_797_935_400L, null), vm.ui.connection)
        assertTrue(ConnectionText.of(vm.ui.connection)!!.body.contains("resets at"))
    }

    @Test
    fun `GitHub answering 5xx is GitHub's trouble, not the token's`() {
        failure = MockResponse().setResponseCode(503).setBody("<html>unicorn</html>")
        val vm = viewModel()
        vm.check()
        assertEquals(Connection.GitHubDown(503), vm.ui.connection)
        assertEquals(NextStep.RETRY, ConnectionText.of(vm.ui.connection)!!.action)
    }

    @Test
    fun `no token asks nothing of GitHub and says connect`() {
        val vm = viewModel(tokens = InMemoryTokenStore())
        vm.check()
        assertEquals(Connection.NoToken, vm.ui.connection)
        assertTrue(requests.isEmpty())
        assertEquals(NextStep.CONNECT, ConnectionText.of(Connection.NoToken)!!.action)
    }

    @Test
    fun `a repository without the workflow is not checked, with Add the workflow`() {
        workflowRuns = null
        published = false
        val vm = viewModel()
        vm.check()
        val t = vm.widgetState()
        assertEquals(false, t.hasWorkflow)
        val r = vm.ui.releaseCheck(t)
        assertEquals(Verdict.NOT_CHECKED, r.verdict)
        assertEquals(NextStep.ADD_WORKFLOW, r.nextStep)
    }

    @Test
    fun `a check that has not published yet is not checked, and a running one says so`() {
        published = false
        workflowRuns = """{"workflow_runs":[{"id":8,"status":"in_progress","conclusion":null,"html_url":"https://github.com/octo/widget/actions/runs/8","head_sha":"${"d".repeat(40)}","created_at":"2026-12-22T02:00:00Z","run_number":8}]}"""
        val vm = viewModel()
        vm.check()
        val r = vm.ui.releaseCheck(vm.widgetState())
        assertEquals(Verdict.NOT_CHECKED, r.verdict)
        assertEquals(NextStep.RUN_CHECK, r.nextStep)
        assertTrue(r.runNote!!.contains("run #8"))
    }

    @Test
    fun `results survive a restart from this phone's record, marked as such, with no request`() {
        val dir = Files.createTempDirectory("assay-cache").toFile()
        val cache = FileResultCache(dir)
        viewModel(cache = cache).check()
        val count = requests.size
        val restarted = viewModel(cache = FileResultCache(dir))
        val t = restarted.widgetState()
        assertTrue(t.findings is FindingsLoad.Ready)
        assertEquals(70, (t.findings as FindingsLoad.Ready).snapshot.findings.size)
        assertTrue(t.fromCache)
        assertEquals(1_000L, t.loadedAt)
        assertEquals(count, requests.size)
        // A damaged record is no record: never fewer findings, never a crash.
        dir.listFiles()!!.filter { it.name.endsWith(".json") }.forEach { it.writeText("{\"version\":1,") }
        assertNull(viewModel(cache = FileResultCache(dir)).widgetState().findings)
        dir.deleteRecursively()
    }

    @Test
    fun `the cache round-trips every load kind exactly`() {
        val sarif = FindingsFixtures.sample70()
        val index = FindingsParser.parseIndex(FindingsFixtures.index(sarif, "run-1"))
        val snapshot = FindingsSnapshot(index, FindingsParser.parseFindings(sarif, index), FindingsDiff("run-0", setOf("a".repeat(64)), 2), null, "abc")
        val run = WorkflowRun(1, "completed", "success", "https://github.com/o/r/actions/runs/1", "a".repeat(40), "2026-12-22T00:00:00Z", 1)
        listOf(
            FindingsLoad.Ready(snapshot),
            FindingsLoad.NoOutput("none yet"),
            FindingsLoad.Rejected("bad digest"),
            FindingsLoad.EngineFailed(index.copy(completeness = "FAILED", explanation = "all failed")),
        ).forEach { load ->
            val cached = CachedResult(5L, load, run, true, true, BranchHead("main", "c".repeat(40)))
            assertEquals(cached, CachedResultCodec.decode(CachedResultCodec.encode("k", cached), "k"))
        }
        assertNull("a record for another app is refused", CachedResultCodec.decode(CachedResultCodec.encode("k", CachedResult(5L, FindingsLoad.NoOutput("x"), null, null, null)), "other"))
    }

    @Test
    fun `after a restart a result known to be for an older commit still is not ready`() {
        val sarif = FindingsFixtures.sarif(keep = { false })
        val index = FindingsParser.parseIndex(FindingsFixtures.index(sarif, "run-1"))
        val clean = FindingsSnapshot(index, FindingsParser.parseFindings(sarif, index), null, null, "abc", scanners = ScannerCoverage.ALL)
        // Judged on a day within a week of the fixture's run, so the result's age is never the reason it is not Ready.
        fun ConsoleViewModel.verdictOn(t: TargetState) = ui.copy(today = java.time.LocalDate.parse("2026-12-21")).releaseCheck(t)
        val cache = InMemoryResultCache()
        cache.save(widget.key, CachedResult(5L, FindingsLoad.Ready(clean), null, false, true, BranchHead("main", "c".repeat(40))))
        val vm = viewModel(cache = cache)
        val t = vm.widgetState()
        assertTrue(t.fromCache && t.sourceHead != null)
        assertEquals(Verdict.NOT_CHECKED, vm.verdictOn(t).verdict)
        // Even with the head it was checked at, a kept result is not Ready until it is read again this session.
        cache.save(widget.key, CachedResult(5L, FindingsLoad.Ready(clean), null, false, true, BranchHead("main", index.sourceCommit)))
        val same = viewModel(cache = cache)
        val kept = same.verdictOn(same.widgetState())
        assertEquals(Verdict.NOT_CHECKED, kept.verdict)
        assertEquals(NextStep.LOAD, kept.nextStep)
        // An older cache that never recorded the branch head is not Ready either.
        cache.save(widget.key, CachedResult(5L, FindingsLoad.Ready(clean), null, false, true, null))
        val old = viewModel(cache = cache)
        assertEquals(Verdict.NOT_CHECKED, old.verdictOn(old.widgetState()).verdict)
    }

    @Test
    fun `the free version reads one public app and asks nothing about the others`() {
        val vm = viewModel(targets = listOf(widget, gadget), pro = false)
        vm.loadFleet()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(requests.isNotEmpty())
        assertTrue("gadget was not read: $requests", requests.none { it.contains("octo/gadget") })
        assertEquals(ProLock.MORE_APPS, vm.ui.lockFor(vm.ui.targets.first { it.target.key == gadget.key }))
        vm.loadFindings(gadget.key)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(requests.none { it.contains("octo/gadget") })
        assertEquals(ProLock.MORE_APPS.text, vm.ui.targets.first { it.target.key == gadget.key }.message!!.text)
    }

    @Test
    fun `a private repository is locked in the free version before any result is read`() {
        isPrivate = true
        val vm = viewModel(pro = false)
        vm.check()
        val t = vm.widgetState()
        assertEquals(true, t.isPrivate)
        assertNull(t.findings)
        assertEquals(listOf("/repos/octo/widget"), requests)
        assertEquals(ProLock.PRIVATE, vm.ui.lockFor(t))
        assertEquals(Verdict.NOT_CHECKED, vm.ui.releaseCheck(t).verdict)
        assertEquals(NextStep.UPGRADE, vm.ui.releaseCheck(t).nextStep)
    }

    @Test
    fun `history is read for Pro, newest first, and the free version is offered Pro instead`() {
        val vm = viewModel()
        vm.loadHistory(widget.key)
        dispatcher.scheduler.advanceUntilIdle()
        val history = vm.widgetState().releaseHistory
        assertNotNull(history)
        assertEquals("run-1", history!!.first().runId)

        requests.clear()
        val free = viewModel(pro = false)
        free.loadHistory(widget.key)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(requests.isEmpty())
        assertTrue(free.ui.pro.open)
    }

    @Test
    fun `a release check dispatches every scanner with the release APK, and a missing workflow says to merge it`() {
        val vm = viewModel()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request.path.orEmpty() + " " + request.body.readUtf8() }
                return when {
                    request.path == "/repos/octo/widget" -> MockResponse().setBody("""{"private":false,"default_branch":"main"}""")
                    else -> MockResponse().setResponseCode(204)
                }
            }
        }
        vm.runReleaseCheck(widget.key)
        dispatcher.scheduler.advanceUntilIdle()
        val dispatch = requests.single { it.contains("/dispatches") }
        assertTrue(dispatch.contains("\"scanners\":\"gitleaks,semgrep,osv,mobsf\"") && dispatch.contains("\"build_apk\":\"true\""))
        assertEquals(RunDisplay.QUEUED, vm.widgetState().display)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/repos/octo/widget" -> MockResponse().setBody("""{"private":false,"default_branch":"main"}""")
                else -> MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}""")
            }
        }
        vm.runReleaseCheck(widget.key)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(false, vm.widgetState().hasWorkflow)
        assertTrue(vm.widgetState().message!!.text.contains("Merge the pull request"))
    }
}
