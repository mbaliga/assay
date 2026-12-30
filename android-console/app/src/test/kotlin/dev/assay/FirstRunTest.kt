package dev.assay

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
    fun `a fresh install shows step 1, what Assay checks, with the sample and Scan an APK reachable`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.firstRunFresh, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Step 1 of 3").assertExists()
        compose.onNodeWithText("What Assay checks before you release").assertExists()
        listOf("Committed secrets", "Android release mistakes", "Vulnerable dependencies", "The release APK itself").forEach {
            compose.onNodeWithText(it).assertExists()
        }
        // The secret check says what it does not cover: Git history is not scanned (strict review C5).
        compose.onNodeWithText("Earlier commits are not scanned", substring = true).assertExists()
        compose.onNodeWithText("history (Gitleaks)", substring = true).assertDoesNotExist()
        // The three answers, each as a shape and a word.
        listOf("Ready", "Not ready", "Not checked").forEach { compose.onNodeWithContentDescription("Release check: $it").assertExists() }
        compose.onNodeWithText("Scan an APK").assertExists()
        compose.onNodeWithText("Explore the sample").assertExists()
        compose.onNodeWithText("Needs you").assertDoesNotExist()
    }

    @Test
    fun `Next walks the three steps and Back returns`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.firstRunHalfway, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Next: connect GitHub").performScrollTo().performClick()
        compose.onNodeWithText("Step 2 of 3").assertExists()
        compose.onNodeWithText("Connect GitHub").assertExists()
        compose.onNodeWithText("Next: pick your apps").performScrollTo().performClick()
        compose.onNodeWithText("Step 3 of 3").assertExists()
        compose.onNodeWithText("Pick your apps and run the first check").assertExists()
        compose.onNodeWithText("Back").performScrollTo().performClick()
        compose.onNodeWithText("Step 2 of 3").assertExists()
    }

    @Test
    fun `step 3 runs the first release check of each added app`() {
        val started = mutableListOf<String>()
        val actions = object : dev.assay.ui.ConsoleActions by TestFixtures.NoopActions {
            override fun runReleaseCheck(key: String) { started += key }
        }
        val ui = TestFixtures.firstRunHalfway.copy(targets = listOf(TargetState(target)))
        compose.setContent { AssayTheme { AssayRoot(ui, actions, initialFirstRunStep = 2) } }
        compose.onNodeWithText("Run the first check").performScrollTo().performClick()
        assertEquals(listOf(target.key), started)
        compose.onNodeWithText("Go to release check").performScrollTo().assertIsEnabled()
    }

    @Test
    fun `a configured install opens the release check`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Release check").assertExists()
        compose.onNodeWithText("Needs you").assertExists()
        compose.onNodeWithText("Step 1 of 3").assertDoesNotExist()
    }

    @Test
    fun `steps say done or to do in words`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.firstRunHalfway, TestFixtures.NoopActions, initialFirstRunStep = 1) } }
        compose.onNodeWithText("Done").assertExists() // step 2: token saved
    }

    @Test
    fun `step 3 says to do until an app is added`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.firstRunHalfway, TestFixtures.NoopActions, initialFirstRunStep = 2) } }
        compose.onNodeWithText("To do").assertExists()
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
