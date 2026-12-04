package dev.assay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CandidateViewModelTest {
    private lateinit var server: MockWebServer
    private val dispatcher = StandardTestDispatcher()
    private val target = RepoTarget(RepoRef("octo", "widget"), "assay/output")
    private val cid = "cand1-" + "a".repeat(20)
    private val source = "b".repeat(40)
    private val dispatches = mutableListOf<RecordedRequest>()
    private val pulls = mutableListOf<RecordedRequest>()
    private var branchExists = true
    private var dispatchStatus = 204

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        server = MockWebServer().also { it.start() }
        dispatches.clear(); pulls.clear(); branchExists = true; dispatchStatus = 204
    }

    @After
    fun stop() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun consoleJson(lifecycle: String, revision: Int = 3): String {
        val fp = "c".repeat(64)
        return JSONObject()
            .put("schemaVersion", "1.1.0").put("generatedAt", "2026-12-02T00:00:00Z").put("availability", "ready")
            .put("reason", JSONObject.NULL).put("sourceRepo", "octo/widget").put("sourceCommit", source).put("runId", "run-1")
            .put(
                "findings",
                org.json.JSONArray().put(
                    JSONObject().put("fingerprint", fp).put("scanner", "Semgrep").put("ruleId", "r").put("severity", "SEV3")
                        .put("message", "m").put("file", "app/A.kt").put("startLine", 1).put("candidates", org.json.JSONArray().put(cid)),
                ),
            )
            .put(
                "candidates",
                org.json.JSONArray().put(
                    JSONObject().put("candidateId", cid).put("findingFingerprint", fp).put("lifecycle", lifecycle)
                        .put("revision", revision).put("fixBranch", "assay/fix/$cid").put("humanApproved", lifecycle == "approved"),
                ),
            ).toString()
    }

    private fun serve(lifecycle: String) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/repos/octo/widget/contents/console.json") -> MockResponse().setBody(consoleJson(lifecycle))
                    path == "/user" -> MockResponse().setBody("""{"login":"octocat","id":1}""")
                    path == "/repos/octo/widget" -> MockResponse().setBody("""{"default_branch":"main","private":false}""")
                    path.startsWith("/repos/octo/widget/compare/") ->
                        MockResponse().setBody("""{"ahead_by":1,"files":[{"filename":"README.md","additions":1,"deletions":0},{"filename":"app/src/A.kt","additions":2,"deletions":1}]}""")
                    request.method == "POST" && path.endsWith("/dispatches") -> {
                        dispatches += request
                        if (dispatchStatus == 204) MockResponse().setResponseCode(204)
                        else MockResponse().setResponseCode(dispatchStatus).setBody("""{"message":"Unexpected inputs provided: [\"decision\"]"}""")
                    }
                    path.startsWith("/repos/octo/widget/git/ref/heads/") ->
                        if (branchExists) MockResponse().setBody("""{"object":{"sha":"d"}}""") else MockResponse().setResponseCode(404).setBody("{}")
                    request.method == "POST" && path == "/repos/octo/widget/pulls" -> {
                        pulls += request
                        MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/widget/pull/9"}""")
                    }
                    else -> MockResponse().setResponseCode(404).setBody("{}")
                }
            }
        }
    }

    private fun viewModel(marksStore: MarksStore = InMemoryMarksStore()): ConsoleViewModel {
        val tokens = InMemoryTokenStore("github_pat_11TESTTOKEN0123456789")
        return ConsoleViewModel(
            tokens, InMemoryRepoStore(listOf(target)),
            GitHubClient({ tokens.get() }, baseUrl = server.url("/").toString().trimEnd('/')), dispatcher,
            marksStore = marksStore,
        )
    }

    private fun ConsoleViewModel.opened(signedIn: Boolean = true): ConsoleViewModel {
        if (signedIn) { verifyToken(); dispatcher.scheduler.advanceUntilIdle() }
        loadCandidates(target.key); dispatcher.scheduler.advanceUntilIdle()
        openCandidate(target.key, cid)
        return this
    }

    @Test
    fun `the candidate's changes are read from the comparison against the audited commit`() = runTest(dispatcher) {
        serve("proof_passed")
        val vm = viewModel().opened()
        vm.loadCandidateDiff(); advanceUntilIdle()
        val diff = vm.ui.candidateView!!.diff!!
        assertEquals(2, diff.filesChanged)
        assertEquals(3, diff.additions)
        assertEquals(1, diff.deletions)
        assertEquals(listOf("README.md", "app/src/A.kt"), diff.files)
    }

    @Test
    fun `approving a proof-passed candidate waits for confirmation, then dispatches the decision at the revision shown`() = runTest(dispatcher) {
        serve("proof_passed")
        val vm = viewModel().opened()
        vm.askDecision("approve")
        assertEquals("approve", vm.ui.candidateView!!.confirm)
        assertTrue("nothing is sent before the person confirms", dispatches.isEmpty())
        vm.confirmDecision(); vm.confirmDecision() // a double tap
        advanceUntilIdle()
        assertEquals(1, dispatches.size)
        val body = JSONObject(dispatches.single().body.readUtf8())
        assertEquals("main", body.getString("ref"))
        val inputs = body.getJSONObject("inputs")
        assertEquals("approve", inputs.getString("decision"))
        assertEquals(cid, inputs.getString("candidate_id"))
        assertEquals("3", inputs.getString("candidate_revision"))
        assertEquals(3, inputs.length())
        val view = vm.ui.candidateView!!
        assertNull(view.confirm)
        assertTrue(view.message!!.text.contains("human:octocat") && !view.message!!.isError)
        assertFalse("the actor is never sent: the workflow derives it", inputs.has("actor"))
    }

    @Test
    fun `rejecting needs a reason, keeps it on this phone, and cancelling sends nothing`() = runTest(dispatcher) {
        serve("proof_passed")
        val marksStore = InMemoryMarksStore()
        val vm = viewModel(marksStore).opened()
        vm.askDecision("reject"); vm.cancelDecision(); advanceUntilIdle()
        assertTrue(dispatches.isEmpty() && vm.ui.candidateView!!.confirm == null)
        vm.askDecision("reject"); vm.confirmDecision(); advanceUntilIdle()
        assertTrue("an empty reason is refused", dispatches.isEmpty())
        assertTrue(vm.ui.candidateView!!.message!!.isError && vm.ui.candidateView!!.message!!.text.contains("empty reason"))
        vm.setRejectReason("   "); vm.confirmDecision(); advanceUntilIdle()
        assertTrue("a blank reason is refused too", dispatches.isEmpty())
        vm.setRejectReason("Breaks the settings screen"); vm.confirmDecision(); advanceUntilIdle()
        val inputs = JSONObject(dispatches.single().body.readUtf8()).getJSONObject("inputs")
        assertEquals("reject", inputs.getString("decision"))
        assertEquals("the reason is never sent to the workflow", 3, inputs.length())
        assertEquals("Breaks the settings screen", marksStore.load().notes[LocalMarks.noteKey(cid, 3)])
        assertEquals("", vm.ui.candidateView!!.rejectReason)
    }

    @Test
    fun `approving by holding goes straight to the workflow at the revision shown, once`() = runTest(dispatcher) {
        serve("proof_passed")
        val vm = viewModel().opened()
        vm.approveByHold(); advanceUntilIdle()
        val inputs = JSONObject(dispatches.single().body.readUtf8()).getJSONObject("inputs")
        assertEquals("approve", inputs.getString("decision"))
        assertEquals("3", inputs.getString("candidate_revision"))
        assertTrue(vm.ui.candidateView!!.message!!.text.contains("human:octocat"))
    }

    @Test
    fun `holding to approve is refused for a candidate that has not passed proof or a person who is not signed in`() = runTest(dispatcher) {
        serve("proposed")
        viewModel().opened().approveByHold(); advanceUntilIdle()
        serve("proof_passed")
        viewModel().opened(signedIn = false).approveByHold(); advanceUntilIdle()
        assertTrue(dispatches.isEmpty())
    }

    @Test
    fun `only a proof-passed candidate can be decided, and only a signed-in person`() = runTest(dispatcher) {
        serve("proposed")
        val proposed = viewModel().opened()
        proposed.askDecision("approve")
        assertNull(proposed.ui.candidateView!!.confirm)
        assertTrue(proposed.ui.candidateView!!.message!!.isError)
        serve("proof_passed")
        val anonymous = viewModel().opened(signedIn = false)
        anonymous.askDecision("approve")
        assertNull(anonymous.ui.candidateView!!.confirm)
        assertTrue(anonymous.ui.candidateView!!.message!!.text.contains("Check your token"))
        anonymous.confirmDecision(); advanceUntilIdle()
        assertTrue(dispatches.isEmpty())
        val unknown = viewModel().opened()
        unknown.askDecision("delete")
        assertNull(unknown.ui.candidateView!!.confirm)
    }

    @Test
    fun `an older workflow that rejects the inputs is explained, not shown as success`() = runTest(dispatcher) {
        serve("proof_passed"); dispatchStatus = 422
        val vm = viewModel().opened()
        vm.askDecision("approve"); vm.confirmDecision(); advanceUntilIdle()
        val view = vm.ui.candidateView!!
        assertTrue(view.message!!.isError && view.message!!.text.contains("older Assay workflow"))
        assertNull(view.confirm)
        assertFalse(view.busy)
    }

    @Test
    fun `an approved candidate opens a pull request that is never merged`() = runTest(dispatcher) {
        serve("approved")
        val vm = viewModel().opened()
        vm.openFixPr(); advanceUntilIdle()
        val body = JSONObject(pulls.single().body.readUtf8())
        assertEquals("assay/fix/$cid", body.getString("head"))
        assertEquals("main", body.getString("base"))
        assertTrue(body.getString("body").contains("nothing was merged for you"))
        assertEquals("https://github.com/octo/widget/pull/9", vm.ui.candidateView!!.message!!.url)
    }

    @Test
    fun `a missing fix branch stops the pull request, and other states cannot open one`() = runTest(dispatcher) {
        serve("approved"); branchExists = false
        val vm = viewModel().opened()
        vm.openFixPr(); advanceUntilIdle()
        assertTrue(pulls.isEmpty())
        assertTrue(vm.ui.candidateView!!.message!!.isError)
        serve("proof_passed"); branchExists = true
        val other = viewModel().opened()
        other.openFixPr(); advanceUntilIdle()
        assertTrue(pulls.isEmpty() && other.ui.candidateView!!.message!!.isError)
        assertNotNull(other.ui.candidateView)
    }
}
