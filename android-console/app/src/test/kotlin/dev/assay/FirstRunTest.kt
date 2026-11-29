package dev.assay

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FirstRunTest {
    @get:Rule
    val compose = createComposeRule()

    private val target = RepoTarget(RepoRef("octo", "widget"), "assay/output")

    private fun viewModel(
        tokens: TokenStore = InMemoryTokenStore(),
        repos: RepoStore = InMemoryRepoStore(),
        onboarding: OnboardingStore = InMemoryOnboardingStore(),
    ) = ConsoleViewModel(tokens, repos, GitHubClient({ tokens.get() }, baseUrl = "http://127.0.0.1:9"), onboarding = onboarding)

    // ---- routing, at the state level ----

    @Test
    fun `a fresh install routes to first run`() {
        assertTrue(viewModel().ui.firstRun)
    }

    @Test
    fun `a configured install does not`() {
        assertFalse(viewModel(repos = InMemoryRepoStore(listOf(target))).ui.firstRun)
        assertFalse(viewModel(onboarding = InMemoryOnboardingStore(done = true)).ui.firstRun)
    }

    @Test
    fun `a token with no repositories yet keeps the path open, and saving a token does not close it`() {
        val tokens = InMemoryTokenStore("github_pat_11TESTTOKEN0123456789")
        assertTrue(viewModel(tokens = tokens).ui.firstRun)
        val vm = viewModel()
        assertTrue(vm.saveToken("github_pat_11TESTTOKEN0123456789"))
        assertTrue(vm.ui.firstRun)
    }

    @Test
    fun `finishing or skipping is remembered across a restart`() {
        val onboarding = InMemoryOnboardingStore()
        val vm = viewModel(onboarding = onboarding)
        vm.finishFirstRun()
        assertFalse(vm.ui.firstRun)
        assertFalse(viewModel(onboarding = onboarding).ui.firstRun)
    }

    // ---- routing, in the rendered UI ----

    @Test
    fun `the root shows the three steps for a fresh install and Home for a configured one`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.firstRunFresh, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Step 1 of 3 · What Assay does").assertExists()
        compose.onNodeWithText("Step 2 of 3 · Connect GitHub").assertExists()
        compose.onNodeWithText("Step 3 of 3 · Pick repositories").assertExists()
        compose.onNodeWithText("Scan an APK").assertExists()
        compose.onNodeWithText("Explore the sample").assertExists()
        compose.onNodeWithText("Audit your Android repos").assertDoesNotExist()
    }

    @Test
    fun `a configured install opens Home`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Audit your Android repos").assertExists()
        compose.onNodeWithText("Step 1 of 3 · What Assay does").assertDoesNotExist()
    }

    @Test
    fun `steps say done or to do in words`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.firstRunHalfway, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Done").assertExists() // step 2: token saved
        compose.onNodeWithText("To do").assertExists() // step 3: no repository yet
    }

    // ---- the token guide ----

    @Test
    fun `the token link is a github dot com URL that pre-fills every permission the console uses`() {
        val uri = URI(TokenGuide.PREFILLED_URL)
        assertEquals("https", uri.scheme)
        assertEquals("github.com", uri.host) // the only host openGitHubUrl will open
        val query = uri.query.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals("Assay", query["name"])
        listOf("contents", "pull_requests", "workflows", "actions", "issues").forEach { assertEquals("write", query[it]) }
        assertFalse("metadata is implicit", query.containsKey("metadata"))
        assertEquals(TokenGuide.PERMISSIONS.map { it.githubName }.toSet(), query.keys.minus(setOf("name", "description", "expires_in")) + "metadata")
    }
}
