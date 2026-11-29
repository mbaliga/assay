package dev.assay

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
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
import dev.assay.FindingsFixtures as F

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FindingsViewModelTest {
    private lateinit var server: MockWebServer
    private val dispatcher = StandardTestDispatcher()
    private val target = RepoTarget(RepoRef("octo", "widget"), "assay/output")
    private val posted = mutableListOf<RecordedRequest>()

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        server = MockWebServer().also { it.start() }
    }

    @After
    fun stop() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun serve(isPrivate: Boolean) {
        val sarif = F.sample70()
        val runs = F.dispatcher(listOf(F.Run("run-1", F.sha('a'), F.index(sarif, "run-1"), sarif)))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/repos/octo/widget" -> MockResponse().setBody("""{"private":$isPrivate,"default_branch":"main"}""")
                request.method == "POST" && request.path == "/repos/octo/widget/issues" -> {
                    posted += request
                    MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/widget/issues/1"}""")
                }
                else -> runs.dispatch(request)
            }
        }
    }

    private fun viewModel(hidden: HiddenStore = InMemoryHiddenStore()): ConsoleViewModel {
        val tokens = InMemoryTokenStore("github_pat_11TESTTOKEN0123456789")
        return ConsoleViewModel(
            tokens,
            InMemoryRepoStore(listOf(target)),
            GitHubClient({ tokens.get() }, baseUrl = server.url("/").toString().trimEnd('/')),
            dispatcher,
            hidden,
        )
    }

    private fun ConsoleViewModel.loaded(): FindingsSnapshot {
        loadFindings(target.key)
        dispatcher.scheduler.advanceUntilIdle()
        return (ui.targets.single().findings as FindingsLoad.Ready).snapshot
    }

    @Test
    fun `loading fills findings and the run state, and hiding one is remembered with a count`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val store = InMemoryHiddenStore()
        val vm = viewModel(store)
        val snapshot = vm.loaded()
        assertEquals(70, snapshot.findings.size)
        assertTrue(vm.ui.targets.single().hidden.isEmpty())
        vm.openFindings(target.key)
        val first = snapshot.findings.first().fingerprint
        vm.hideFinding(first)
        assertEquals(setOf(first), vm.ui.targets.single().hidden)
        // A new view model over the same store sees it (a restart).
        assertEquals(setOf(first), viewModel(store).ui.targets.single().hidden)
        vm.unhideFinding(first)
        assertTrue(vm.ui.targets.single().hidden.isEmpty())
    }

    @Test
    fun `a secret finding never gets an issue and nothing is requested`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val vm = viewModel()
        val snapshot = vm.loaded()
        vm.openFindings(target.key)
        val before = server.requestCount
        vm.requestIssue(snapshot.findings.single { it.isSecret }.fingerprint)
        advanceUntilIdle()
        assertEquals(before, server.requestCount)
        assertNull(vm.ui.findingsView!!.issueDraft)
        assertTrue(vm.ui.findingsView!!.message!!.isError)
        vm.confirmIssue() // no draft: still nothing
        advanceUntilIdle()
        assertTrue(posted.isEmpty())
    }

    @Test
    fun `an issue on a public repository waits for a confirmation that says it is public`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val vm = viewModel()
        val finding = vm.loaded().findings.first { it.scanner == "OSV-Scanner" }
        vm.openFindings(target.key)
        vm.requestIssue(finding.fingerprint)
        advanceUntilIdle()
        val draft = vm.ui.findingsView!!.issueDraft
        assertNotNull(draft)
        assertTrue(draft!!.isPublic)
        assertTrue("nothing is posted before the user confirms", posted.isEmpty())
        vm.cancelIssue()
        advanceUntilIdle()
        assertTrue(posted.isEmpty())
        vm.requestIssue(finding.fingerprint)
        advanceUntilIdle()
        vm.confirmIssue()
        advanceUntilIdle()
        assertEquals(1, posted.size)
        assertTrue(posted.single().body.readUtf8().contains(finding.ruleId))
        assertEquals("https://github.com/octo/widget/issues/1", vm.ui.findingsView!!.message!!.url)
        assertNull(vm.ui.findingsView!!.issueDraft)
    }

    @Test
    fun `a private repository's draft is marked not public`() = runTest(dispatcher) {
        serve(isPrivate = true)
        val vm = viewModel()
        val finding = vm.loaded().findings.first { it.scanner == "Semgrep" }
        vm.openFindings(target.key)
        vm.requestIssue(finding.fingerprint)
        advanceUntilIdle()
        assertFalse(vm.ui.findingsView!!.issueDraft!!.isPublic)
    }

    @Test
    fun `filters and the open finding are local state and make no request`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val vm = viewModel()
        vm.loaded()
        val before = server.requestCount
        vm.openFindings(target.key)
        vm.setFindingsScanner("Semgrep")
        vm.setOnlyNew(true)
        vm.setShowHidden(true)
        vm.openFinding("x")
        assertEquals(FindingsFilter("Semgrep", true, true), vm.ui.findingsView!!.filter)
        vm.closeFindings()
        assertNull(vm.ui.findingsView)
        assertEquals(before, server.requestCount)
    }
}
