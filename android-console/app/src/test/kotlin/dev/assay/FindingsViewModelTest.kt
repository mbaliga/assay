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
import dev.assay.FindingsFixtures as F

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FindingsViewModelTest {
    private lateinit var server: MockWebServer
    private val dispatcher = StandardTestDispatcher()
    private val target = RepoTarget(RepoRef("octo", "widget"), "assay/output")
    private val posted = mutableListOf<RecordedRequest>()
    private val dispatched = mutableListOf<RecordedRequest>()
    private val puts = mutableListOf<RecordedRequest>()
    private val acceptPulls = mutableListOf<RecordedRequest>()
    private var existingRisk: String? = null
    private var openPulls = "[]"
    private var branchRisk: String? = null
    private val comments = mutableListOf<RecordedRequest>()
    private var dispatchStatus = 204

    @Before
    fun start() {
        dispatched.clear(); dispatchStatus = 204; puts.clear(); acceptPulls.clear(); existingRisk = null; openPulls = "[]"; branchRisk = null; comments.clear()
        Dispatchers.setMain(dispatcher)
        server = MockWebServer().also { it.start() }
    }

    @After
    fun stop() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun serve(isPrivate: Boolean, explanation: String? = null) {
        val sarif = F.sample70()
        val runs = F.dispatcher(listOf(F.Run("run-1", F.sha('a'), F.index(sarif, "run-1"), sarif)))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                explanation != null && request.path!!.contains("/evidence/") && request.path!!.endsWith("?ref=${F.sha('a')}") ->
                    MockResponse().setBody(explanation)
                request.path == "/user" -> MockResponse().setBody("""{"login":"octocat","id":1}""")
                request.path!!.startsWith("/repos/octo/widget/contents/.assay-accepted-risk.json?ref=main") ->
                    if (existingRisk == null) MockResponse().setResponseCode(404).setBody("{}")
                    else if (request.getHeader("Accept")!!.contains("raw")) MockResponse().setBody(existingRisk!!)
                    else MockResponse().setBody("""{"sha":"filesha"}""")
                request.method == "GET" && request.path!!.startsWith("/repos/octo/widget/pulls?state=open&base=main") -> MockResponse().setBody(openPulls)
                request.path!!.startsWith("/repos/octo/widget/contents/.assay-accepted-risk.json?ref=assay%2Faccepted-risk") ->
                    if (branchRisk == null) MockResponse().setResponseCode(404).setBody("{}")
                    else if (request.getHeader("Accept")!!.contains("raw")) MockResponse().setBody(branchRisk!!)
                    else MockResponse().setBody("""{"sha":"branchsha"}""")
                request.method == "POST" && request.path == "/repos/octo/widget/issues/7/comments" -> {
                    comments += request
                    MockResponse().setResponseCode(201).setBody("{}")
                }
                request.path == "/repos/octo/widget/git/ref/heads/main" -> MockResponse().setBody("""{"object":{"sha":"basesha"}}""")
                request.method == "POST" && request.path == "/repos/octo/widget/git/refs" -> MockResponse().setResponseCode(201).setBody("{}")
                request.method == "PUT" && request.path == "/repos/octo/widget/contents/.assay-accepted-risk.json" -> {
                    puts += request
                    MockResponse().setResponseCode(201).setBody("{}")
                }
                request.method == "POST" && request.path == "/repos/octo/widget/pulls" -> {
                    acceptPulls += request
                    MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/widget/pull/12"}""")
                }
                request.method == "POST" && request.path!!.endsWith("/dispatches") -> {
                    dispatched += request
                    if (dispatchStatus == 204) MockResponse().setResponseCode(204) else MockResponse().setResponseCode(dispatchStatus).setBody("""{"message":"Unexpected inputs provided"}""")
                }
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
            today = { java.time.LocalDate.parse("2026-12-02") },
            // These tests are about findings, issues and acceptances on public and private repositories: a Pro user.
            proStore = InMemoryProStore(confirmedAt = 1L),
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

    @Test
    fun `an explanation is read at the pinned commit, shown with its provenance, and a missing one says so`() = runTest(dispatcher) {
        serve(isPrivate = false, explanation = "<!-- assay-ai v1 kind=LOCAL provider=asom model=m1 -->\nTurn it off.\n")
        val vm = viewModel()
        val finding = vm.loaded().findings.first { it.scanner == "Semgrep" }
        vm.openFindings(target.key)
        vm.openFinding(finding.fingerprint)
        assertEquals(ExplanationState.None, vm.ui.findingsView!!.explanation)
        vm.loadExplanation(finding.fingerprint)
        advanceUntilIdle()
        val ready = vm.ui.findingsView!!.explanation as ExplanationState.Ready
        assertEquals("asom", ready.explanation.provider)
        // Opening another finding clears it.
        vm.openFinding(null)
        assertEquals(ExplanationState.None, vm.ui.findingsView!!.explanation)
        // Without a published file the state is Missing, not an error and not blank text.
        server.shutdown()
        server = MockWebServer().also { it.start() }
        serve(isPrivate = false)
        val vm2 = viewModel()
        val f2 = vm2.loaded().findings.first { it.scanner == "Semgrep" }
        vm2.openFindings(target.key)
        vm2.openFinding(f2.fingerprint)
        vm2.loadExplanation(f2.fingerprint)
        advanceUntilIdle()
        assertEquals(ExplanationState.Missing, vm2.ui.findingsView!!.explanation)
    }

    @Test
    fun `a secret finding never asks for an explanation`() = runTest(dispatcher) {
        serve(isPrivate = false, explanation = "<!-- assay-ai v1 kind=LOCAL provider=asom model=m1 -->\nx")
        val vm = viewModel()
        val secret = vm.loaded().findings.single { it.isSecret }
        vm.openFindings(target.key)
        val before = server.requestCount
        vm.loadExplanation(secret.fingerprint)
        advanceUntilIdle()
        assertEquals(before, server.requestCount)
    }

    @Test
    fun `proposing a fix waits for confirmation naming the model, then dispatches the propose run`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val vm = viewModel()
        val finding = vm.loaded().findings.first { it.scanner == "Semgrep" }
        vm.openFindings(target.key)
        vm.askPropose(finding.fingerprint)
        assertTrue(vm.ui.findingsView!!.proposeAsk)
        assertTrue("nothing is sent before the person confirms", dispatched.isEmpty())
        vm.confirmPropose(); vm.confirmPropose() // a double tap
        advanceUntilIdle()
        assertEquals(1, dispatched.size)
        val inputs = org.json.JSONObject(dispatched.single().body.readUtf8()).getJSONObject("inputs")
        assertEquals("propose", inputs.getString("decision"))
        assertEquals(finding.fingerprint, inputs.getString("finding"))
        assertEquals(ModelChoices.DEFAULT, inputs.getString("ai"))
        assertEquals("assay/output", inputs.getString("output_branch"))
        assertEquals(4, inputs.length())
        assertFalse(vm.ui.findingsView!!.proposeAsk)
        assertTrue(vm.ui.findingsView!!.message!!.text.contains("cloud model") && !vm.ui.findingsView!!.message!!.isError)
    }

    @Test
    fun `the chosen model is what is sent, cancelling sends nothing, and a secret is never proposed`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val vm = viewModel()
        val snapshot = vm.loaded()
        vm.openFindings(target.key)
        vm.setModelProvider("fake")
        vm.setModelProvider("cloud:nobody") // ignored
        assertEquals("fake", vm.ui.modelProvider)
        val finding = snapshot.findings.first { it.scanner == "Semgrep" }
        vm.askPropose(finding.fingerprint); vm.cancelPropose(); advanceUntilIdle()
        assertTrue(dispatched.isEmpty())
        vm.askPropose(finding.fingerprint); vm.confirmPropose(); advanceUntilIdle()
        assertEquals("fake", org.json.JSONObject(dispatched.single().body.readUtf8()).getJSONObject("inputs").getString("ai"))
        vm.askPropose(snapshot.findings.single { it.isSecret }.fingerprint)
        assertFalse(vm.ui.findingsView!!.proposeAsk)
        assertTrue(vm.ui.findingsView!!.message!!.isError)
        vm.confirmPropose(); advanceUntilIdle()
        assertEquals(1, dispatched.size)
        // Only a code finding: a dependency fix would have to be built before anyone reviewed it.
        snapshot.findings.firstOrNull { it.scanner == "OSV-Scanner" }?.let { osv ->
            vm.askPropose(osv.fingerprint)
            assertFalse(vm.ui.findingsView!!.proposeAsk)
            assertTrue(vm.ui.findingsView!!.message!!.text.contains("code finding"))
        }
    }

    @Test
    fun `an older workflow that cannot propose is explained`() = runTest(dispatcher) {
        serve(isPrivate = false); dispatchStatus = 422
        val vm = viewModel()
        val finding = vm.loaded().findings.first { it.scanner == "Semgrep" }
        vm.openFindings(target.key)
        vm.askPropose(finding.fingerprint); vm.confirmPropose(); advanceUntilIdle()
        assertTrue(vm.ui.findingsView!!.message!!.let { it.isError && it.text.contains("older Assay workflow") })
        assertFalse(vm.ui.findingsView!!.proposeAsk || vm.ui.findingsView!!.busy)
    }

    private fun ConsoleViewModel.signedInOnFinding(scanner: String): AuditFinding {
        verifyToken(); dispatcher.scheduler.advanceUntilIdle()
        val finding = loaded().findings.first { it.scanner == scanner }
        openFindings(target.key)
        return finding
    }

    @Test
    fun `accepting a risk needs a signed-in person, and a secret can only be marked not a secret`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val signedOut = viewModel()
        val finding = signedOut.loaded().findings.first { it.scanner == "Semgrep" }
        signedOut.openFindings(target.key)
        signedOut.askAccept(finding.fingerprint)
        assertNull(signedOut.ui.findingsView!!.acceptDraft)
        assertTrue(signedOut.ui.findingsView!!.message!!.text.contains("Check your token"))
        val vm = viewModel()
        // The sample's secret is a low-confidence generic-api-key match: the only decision offered is "not a secret".
        val secret = vm.signedInOnFinding("Gitleaks")
        assertTrue(secret.canBeMarkedNotASecret)
        vm.askAccept(secret.fingerprint)
        assertEquals(AcceptDraft(notASecret = true), vm.ui.findingsView!!.acceptDraft)
        vm.cancelAccept()
        val ok = vm.ui.findingsView!!.let { vm.askAccept(vm.ui.targets.single().findings.let { (it as FindingsLoad.Ready).snapshot.findings.first { f -> f.scanner == "Semgrep" } }.fingerprint) }
        assertEquals(AcceptDraft(), vm.ui.findingsView!!.acceptDraft)
        assertTrue(puts.isEmpty() && acceptPulls.isEmpty())
        assertNotNull(ok)
    }

    @Test
    fun `an acceptance becomes a pull request that adds a dated, expiring entry in the person's name`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val vm = viewModel()
        val finding = vm.signedInOnFinding("Semgrep")
        vm.askAccept(finding.fingerprint)
        vm.confirmAccept(); advanceUntilIdle()
        assertTrue("an empty reason sends nothing", puts.isEmpty())
        vm.setAcceptReason("  Only loads bundled pages  "); vm.setAcceptDays(30); vm.setAcceptDays(7) // 7 is not offered
        assertEquals(30, vm.ui.findingsView!!.acceptDraft!!.days)
        vm.setAcceptDays(90)
        vm.confirmAccept(); vm.confirmAccept() // a double tap
        advanceUntilIdle()
        assertEquals(1, puts.size)
        val put = JSONObject(puts.single().body.readUtf8())
        assertFalse("a new file has no sha", put.has("sha"))
        assertEquals("assay/accepted-risk", put.getString("branch"))
        val content = String(android.util.Base64.decode(put.getString("content"), android.util.Base64.DEFAULT))
        val entry = JSONObject(content).getJSONArray("accepted").getJSONObject(0)
        assertEquals(finding.fingerprint, entry.getString("fingerprint"))
        assertEquals("human:octocat", entry.getString("acceptedBy"))
        assertEquals("2026-12-02", entry.getString("acceptedAt"))
        assertEquals("2027-03-02", entry.getString("expires"))
        assertEquals("Only loads bundled pages", entry.getString("reason"))
        val pull = JSONObject(acceptPulls.single().body.readUtf8())
        assertEquals("main", pull.getString("base"))
        assertTrue(pull.getString("body").contains("does not hide the finding"))
        val view = vm.ui.findingsView!!
        assertNull(view.acceptDraft)
        assertEquals("https://github.com/octo/widget/pull/12", view.message!!.url)
    }

    @Test
    fun `marking a low-confidence secret not a secret writes notASecret in the person's name`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val vm = viewModel()
        val secret = vm.signedInOnFinding("Gitleaks")
        vm.askAccept(secret.fingerprint)
        vm.setAcceptReason("Public sample value from the vendor docs")
        vm.confirmAccept(); advanceUntilIdle()
        val put = JSONObject(puts.single().body.readUtf8())
        val content = String(android.util.Base64.decode(put.getString("content"), android.util.Base64.DEFAULT))
        val entry = JSONObject(content).getJSONArray("accepted").getJSONObject(0)
        assertEquals(secret.fingerprint, entry.getString("fingerprint"))
        assertTrue(entry.getBoolean("notASecret"))
        assertEquals("human:octocat", entry.getString("acceptedBy"))
        assertTrue(JSONObject(acceptPulls.single().body.readUtf8()).getString("body").contains("is not a secret"))
    }

    @Test
    fun `a second decision before the first is merged is added to the open pull request, so the two never conflict`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val first = "a".repeat(64)
        openPulls = """[{"number":3,"html_url":"https://github.com/someone/fork/pull/3","head":{"ref":"assay/accepted-risk","repo":{"full_name":"someone/widget"}}},""" +
            """{"number":7,"html_url":"https://github.com/octo/widget/pull/7","head":{"ref":"assay/accepted-risk-2","repo":{"full_name":"octo/widget"}}}]"""
        branchRisk = """{"schemaVersion":"1.0.0","accepted":[{"fingerprint":"$first","reason":"Decided a minute ago","acceptedBy":"human:octocat","acceptedAt":"2026-12-02","expires":"2027-01-01"}]}"""
        val vm = viewModel()
        val finding = vm.signedInOnFinding("Semgrep")
        vm.askAccept(finding.fingerprint); vm.setAcceptReason("Only loads bundled pages"); vm.confirmAccept(); advanceUntilIdle()
        assertTrue("no new pull request", acceptPulls.isEmpty())
        val put = JSONObject(puts.single().body.readUtf8())
        assertEquals("the open pull request's own branch", "assay/accepted-risk-2", put.getString("branch"))
        assertEquals("the file as it is on that branch", "branchsha", put.getString("sha"))
        val items = JSONObject(String(android.util.Base64.decode(put.getString("content"), android.util.Base64.DEFAULT))).getJSONArray("accepted")
        assertEquals(setOf(first, finding.fingerprint), List(items.length()) { items.getJSONObject(it).getString("fingerprint") }.toSet())
        assertTrue(JSONObject(comments.single().body.readUtf8()).getString("body").contains("Only loads bundled pages"))
        assertEquals("https://github.com/octo/widget/pull/7", vm.ui.findingsView!!.message!!.url)
        assertTrue(vm.ui.findingsView!!.message!!.text.contains("Added to your open acceptance pull request"))
    }

    @Test
    fun `an existing file keeps its other entries and is updated in place, and a broken one is not replaced`() = runTest(dispatcher) {
        serve(isPrivate = false)
        existingRisk = """{"schemaVersion":"1.0.0","accepted":[{"fingerprint":"${"f".repeat(64)}","reason":"An older acceptance","acceptedBy":"human:someone","acceptedAt":"2026-10-01","expires":"2027-01-01"}]}"""
        val vm = viewModel()
        val finding = vm.signedInOnFinding("OSV-Scanner")
        vm.askAccept(finding.fingerprint); vm.setAcceptReason("Waiting for the upstream fix"); vm.confirmAccept(); advanceUntilIdle()
        val put = JSONObject(puts.single().body.readUtf8())
        assertEquals("filesha", put.getString("sha"))
        val items = JSONObject(String(android.util.Base64.decode(put.getString("content"), android.util.Base64.DEFAULT))).getJSONArray("accepted")
        assertEquals(2, items.length())
        assertTrue(List(2) { items.getJSONObject(it).getString("fingerprint") }.contains("f".repeat(64)))

        puts.clear(); acceptPulls.clear(); existingRisk = "{broken"
        vm.askAccept(finding.fingerprint); vm.setAcceptReason("Waiting for the upstream fix"); vm.confirmAccept(); advanceUntilIdle()
        assertTrue(puts.isEmpty() && acceptPulls.isEmpty())
        assertTrue(vm.ui.findingsView!!.message!!.let { it.isError && it.text.contains("not valid") })
    }

    @Test
    fun `cancelling the accept dialog sends nothing, and accepted risks are hidden until asked for`() = runTest(dispatcher) {
        serve(isPrivate = false)
        val vm = viewModel()
        val finding = vm.signedInOnFinding("Semgrep")
        vm.askAccept(finding.fingerprint); vm.cancelAccept(); advanceUntilIdle()
        assertNull(vm.ui.findingsView!!.acceptDraft)
        assertTrue(puts.isEmpty())
        assertTrue(vm.ui.findingsView!!.filter.hideAccepted)
        vm.setHideAccepted(false)
        assertFalse(vm.ui.findingsView!!.filter.hideAccepted)
    }
}
