package dev.assay

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class ConsoleViewModelTest {
    private lateinit var server: MockWebServer
    private val dispatcher = StandardTestDispatcher()
    private val target = RepoTarget(RepoRef("octo", "widget"), "assay/output")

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

    private fun viewModel(tokens: TokenStore = InMemoryTokenStore("github_pat_11TESTTOKEN0123456789"), io: CoroutineDispatcher = dispatcher, pro: Boolean = true) =
        ConsoleViewModel(
            tokens,
            InMemoryRepoStore(listOf(target)),
            GitHubClient({ tokens.get() }, baseUrl = server.url("/").toString().trimEnd('/')),
            io,
            // Setting up repositories is the same in both versions; private ones need Pro (tested below).
            proStore = InMemoryProStore(confirmedAt = if (pro) 1L else null),
        )

    @Test
    fun `a double tap on Run audit starts one audit`() = runTest(dispatcher) {
        server.enqueue(MockResponse().setBody("""{"default_branch":"main"}"""))
        server.enqueue(MockResponse().setResponseCode(204))
        val vm = viewModel()
        vm.runAudit(target.key, "gitleaks,semgrep,osv", false)
        assertTrue(vm.ui.targets.single().busy)
        vm.runAudit(target.key, "gitleaks,semgrep,osv", false)
        advanceUntilIdle()
        assertEquals(2, server.requestCount) // one repo lookup + one dispatch, not four
        assertFalse(vm.ui.targets.single().busy)
        assertEquals(RunDisplay.QUEUED, vm.ui.targets.single().display)
    }

    @Test
    fun `an unexpected response is shown as an error and never crashes`() = runTest(dispatcher) {
        server.enqueue(MockResponse().setBody("<html>nope</html>"))
        val vm = viewModel()
        vm.runAudit(target.key, "gitleaks", false)
        advanceUntilIdle()
        val state = vm.ui.targets.single()
        assertFalse(state.busy)
        assertTrue(state.message!!.isError)
    }

    @Test
    fun `a malformed token is rejected, reports false, and stores nothing`() {
        val tokens = InMemoryTokenStore()
        val vm = viewModel(tokens)
        assertFalse(vm.saveToken("short"))
        assertFalse(vm.saveToken("has a space in it but is long enough"))
        assertNull(tokens.get())
        assertTrue(vm.ui.banner!!.isError)
        assertTrue(vm.saveToken("github_pat_11TESTTOKEN0123456789"))
        assertEquals("github_pat_11TESTTOKEN0123456789", tokens.get())
    }

    @Test
    fun `a Keystore failure while saving is reported, not thrown`() {
        val failing = object : TokenStore {
            override fun get(): String? = null
            override fun put(token: String) = throw java.security.KeyStoreException("unavailable")
            override fun clear() = throw java.security.KeyStoreException("unavailable")
        }
        val vm = viewModel(failing)
        assertFalse(vm.saveToken("github_pat_11TESTTOKEN0123456789"))
        assertTrue(vm.ui.banner!!.isError)
        assertFalse(vm.ui.tokenSaved)
        vm.clearToken()
        assertTrue(vm.ui.banner!!.isError)
    }

    @Test
    fun `main thread and background updates do not lose each other`() = runTest(dispatcher) {
        server.enqueue(MockResponse().setBody("""{"login":"octocat","id":1}"""))
        val vm = viewModel()
        vm.verifyToken()
        vm.addTarget("octo/gadget", "assay/output")
        advanceUntilIdle()
        assertEquals("octocat", vm.ui.account)
        assertEquals(2, vm.ui.targets.size)
    }

    @Test
    fun `without a token no request is made and the error says why`() = runTest(dispatcher) {
        val vm = viewModel(InMemoryTokenStore())
        vm.refresh(target.key)
        advanceUntilIdle()
        assertEquals(0, server.requestCount)
        assertTrue(vm.ui.targets.single().message!!.text.contains("token"))
    }

    private fun repoJson(name: String, private: Boolean = false, archived: Boolean = false) =
        """{"full_name":"octo/$name","private":$private,"archived":$archived,"default_branch":"main","permissions":{"push":true}}"""

    private fun loadedPicker(vm: ConsoleViewModel) {
        server.enqueue(MockResponse().setBody("[${repoJson("alpha")},${repoJson("beta", private = true)},${repoJson("old", archived = true)}]"))
        repeat(3) { server.enqueue(MockResponse().setResponseCode(404).setBody("{}")) }
        vm.openPicker()
        vm.loadRepositories(false)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `the picker lists, searches, and refuses to select an archived repository`() = runTest(dispatcher) {
        val vm = viewModel()
        loadedPicker(vm)
        val picker = vm.ui.picker!!
        assertEquals(3, picker.items.size)
        vm.setPickerQuery("BET")
        assertEquals(listOf("octo/beta"), vm.ui.picker!!.visible.map { it.ref.slug })
        vm.togglePicked("octo/old")
        assertTrue(vm.ui.picker!!.selected.isEmpty())
        vm.togglePicked("octo/alpha")
        assertEquals(setOf("octo/alpha"), vm.ui.picker!!.selected)
        vm.togglePicked("octo/alpha")
        assertTrue(vm.ui.picker!!.selected.isEmpty())
    }

    @Test
    fun `opening the picker alone makes no request`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.openPicker()
        advanceUntilIdle()
        assertEquals(0, server.requestCount)
        vm.closePicker()
        assertNull(vm.ui.picker)
    }

    @Test
    fun `a picker load failure is shown and clears the loading state`() = runTest(dispatcher) {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        val vm = viewModel()
        vm.openPicker()
        vm.loadRepositories(false)
        advanceUntilIdle()
        val picker = vm.ui.picker!!
        assertFalse(picker.loading)
        assertTrue(picker.message!!.isError)
    }

    @Test
    fun `selected repositories get a pull request each, results are shown per repository, and successes join the list`() = runTest(dispatcher) {
        val vm = viewModel()
        loadedPicker(vm)
        vm.togglePicked("octo/alpha")
        vm.togglePicked("octo/beta")
        vm.setSelfHostedPrivate(true, "my-runner")
        // alpha: opened
        server.enqueue(MockResponse().setBody("""{"default_branch":"main"}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        server.enqueue(MockResponse().setBody("""{"object":{"sha":"abc123"}}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/alpha/pull/1"}"""))
        // beta: forbidden
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Resource not accessible"}"""))
        repeat(4) { server.takeRequest() } // drain the picker load: one list and three workflow lookups
        vm.proposeSelected()
        advanceUntilIdle()
        val picker = vm.ui.picker!!
        assertFalse(picker.loading)
        assertEquals(2, picker.results!!.size)
        assertTrue(picker.results!![0].outcome is FleetOutcome.Opened)
        assertTrue(picker.results!![1].outcome is FleetOutcome.Failed)
        assertEquals(setOf("octo/beta"), picker.selected) // the failed one stays selected for a retry
        assertTrue(vm.ui.targets.any { it.target.repo.slug == "octo/alpha" })
        assertFalse(vm.ui.targets.any { it.target.repo.slug == "octo/beta" })
    }

    @Test
    fun `the free version cannot pick a private repository, and Pro can`() = runTest(dispatcher) {
        val free = viewModel(pro = false)
        loadedPicker(free)
        val privateSlug = free.ui.picker!!.items.first { it.isPrivate }.ref.slug
        free.togglePicked(privateSlug)
        assertFalse(privateSlug in free.ui.picker!!.selected)
        val pro = viewModel()
        loadedPicker(pro)
        pro.togglePicked(privateSlug)
        assertTrue(privateSlug in pro.ui.picker!!.selected)
    }

    @Test
    fun `a private repository gets the self-hosted label only when asked, a public one never`() = runTest(dispatcher) {
        val vm = viewModel()
        loadedPicker(vm)
        vm.togglePicked("octo/alpha")
        vm.togglePicked("octo/beta")
        vm.setSelfHostedPrivate(true, "my-runner")
        vm.setEphemeralRunner(true)
        repeat(2) {
            server.enqueue(MockResponse().setBody("""{"default_branch":"main"}"""))
            server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
            server.enqueue(MockResponse().setBody("""{"object":{"sha":"abc123"}}"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
            server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"html_url":"https://github.com/octo/x/pull/1"}"""))
        }
        repeat(4) { server.takeRequest() } // drain the picker load: one list and three workflow lookups
        vm.proposeSelected()
        advanceUntilIdle()
        val bodies = generateSequence { server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS) }
            .filter { it.method == "PUT" }
            .map { org.json.JSONObject(it.body.readUtf8()).getString("content") }
            .map { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT)) }
            .toList()
        assertEquals(2, bodies.size)
        assertTrue(bodies[0].contains("inputs.runs_on || 'ubuntu-latest'")) // alpha, public
        assertTrue(bodies[1].contains("inputs.runs_on || 'my-runner'")) // beta, private
        // Only the self-hosted caller declares the runner ephemeral; GitHub's runners never need it.
        assertTrue(bodies[0].contains("ephemeral_runner: false"))
        assertTrue(bodies[1].contains("ephemeral_runner: true"))
    }

    @Test
    fun `an invalid runner label is reported and nothing is requested`() = runTest(dispatcher) {
        val vm = viewModel()
        loadedPicker(vm)
        vm.togglePicked("octo/beta")
        vm.setSelfHostedPrivate(true, "bad label; rm -rf")
        val before = server.requestCount
        vm.proposeSelected()
        advanceUntilIdle()
        assertEquals(before, server.requestCount)
        assertTrue(vm.ui.picker!!.message!!.isError)
    }

    @Test
    fun `refresh reads the recent runs and keeps the newest as the latest`() = runTest(dispatcher) {
        fun runJson(n: Int, sha: String) =
            """{"id":$n,"status":"completed","conclusion":"success","html_url":"https://github.com/octo/widget/actions/runs/$n","head_sha":"$sha","created_at":"2026-11-0${n}T01:00:00Z","run_number":$n}"""
        server.enqueue(MockResponse().setBody("""{"workflow_runs":[${runJson(3, "c".repeat(40))},${runJson(2, "b".repeat(40))},${runJson(1, "a".repeat(40))}]}"""))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        val vm = viewModel()
        vm.refresh(target.key)
        advanceUntilIdle()
        val state = vm.ui.targets.single()
        assertEquals(listOf(3, 2, 1), state.history.map { it.runNumber })
        assertEquals(3, state.latestRun!!.runNumber)
        assertTrue(server.takeRequest().path!!.contains("per_page=${ConsoleViewModel.RUN_HISTORY}"))
    }
}
