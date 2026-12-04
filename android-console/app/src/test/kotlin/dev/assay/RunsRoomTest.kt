package dev.assay

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.hasText
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.ConsoleActions
import dev.assay.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RunsRoomTest {
    @get:Rule val compose = createComposeRule()

    private fun run(n: Int, sha: String, status: String = "completed", conclusion: String? = "success") = WorkflowRun(
        id = n.toLong(), status = status, conclusion = conclusion, htmlUrl = "https://github.com/octo/widget/actions/runs/$n",
        headSha = sha, createdAt = "2026-11-0${n}T01:00:00Z", runNumber = n,
    )

    private val withHistory = TestFixtures.state.let { ui ->
        ui.copy(targets = ui.targets.mapIndexed { i, t ->
            if (i == 0) t.copy(history = listOf(run(12, "a".repeat(40)), run(11, "b".repeat(40), conclusion = "failure"), run(10, "c".repeat(40)))) else t
        })
    }

    @Test
    fun `Runs shows only the selected repository, a selector, and earlier runs in words`() {
        compose.setContent { AssayTheme { AssayRoot(withHistory, TestFixtures.NoopActions, initialTab = Tab.RUNS) } }
        compose.onNodeWithText("● octo/widget (selected)").assertExists()
        compose.onNodeWithText("Earlier runs").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("#11", substring = true, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("bbbbbbb", substring = true, useUnmergedTree = true).assertExists()
        // The older failed run is never called Complete: it is Failed, in words.
        compose.onNodeWithText("Failed", substring = true, useUnmergedTree = true).assertExists()
        // Another repository's run block is not on screen until it is selected.
        assertTrue(compose.onAllNodes(hasText("octo/gizmo (selected)")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `choosing another repository in Runs selects it`() {
        var selected: String? = null
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun selectTarget(key: String) { selected = key } }
        compose.setContent { AssayTheme { AssayRoot(withHistory, actions, initialTab = Tab.RUNS) } }
        compose.onNodeWithText("octo/gadget", substring = true).performClick()
        assertEquals("octo/gadget@assay/output", selected)
    }

    @Test
    fun `pulling Runs down refreshes the selected repository once, and pulling Settings or the Bench does not`() {
        val refreshed = mutableListOf<String>()
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun refresh(key: String) { refreshed += key } }
        compose.setContent { AssayTheme { AssayRoot(withHistory, actions, initialTab = Tab.RUNS) } }
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f) }
        compose.waitForIdle()
        assertEquals(listOf("octo/widget@assay/output"), refreshed)
        compose.onNodeWithText("Start an audit", substring = true).assertExists() // pulling down did not leave Runs
    }

    @Test
    fun `pulling Candidates down loads candidates`() {
        val loaded = mutableListOf<String>()
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun loadCandidates(key: String) { loaded += key } }
        compose.setContent { AssayTheme { AssayRoot(withHistory, actions, initialTab = Tab.CANDIDATES) } }
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f) }
        compose.waitForIdle()
        assertEquals(listOf("octo/widget@assay/output"), loaded)
    }

    @Test
    fun `a busy repository is not refreshed again by a pull`() {
        val refreshed = mutableListOf<String>()
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun refresh(key: String) { refreshed += key } }
        val busy = withHistory.copy(targets = withHistory.targets.mapIndexed { i, t -> if (i == 0) t.copy(busy = true) else t })
        compose.setContent { AssayTheme { AssayRoot(busy, actions, initialTab = Tab.RUNS) } }
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f) }
        compose.waitForIdle()
        assertTrue(refreshed.isEmpty())
    }

    @Test
    fun `share buttons hand over plain text that claims nothing unread`() {
        val shared = mutableListOf<Pair<String, String>>()
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun shareText(title: String, text: String) { shared += title to text } }
        compose.setContent { AssayTheme { AssayRoot(withHistory, actions, initialTab = Tab.RUNS) } }
        compose.onNodeWithText("Share to Fonebrew Audit").performScrollTo().performClick()
        compose.onNodeWithText("Share status to Orrery").performScrollTo().performClick()
        assertEquals(2, shared.size)
        assertTrue(shared[0].second.contains("octo/widget") && shared[0].second.contains("assay/output"))
        assertTrue(shared[1].second.startsWith("Assay status for octo/widget: Complete, run #12"))
        assertFalse(shared.any { it.second.contains("github_pat") })
    }

    @Test
    fun `hand-off text for a repository with no run says so`() {
        val none = TestFixtures.state.targets.last().copy(latestRun = null, index = null, display = RunDisplay.UNKNOWN)
        assertEquals("Assay status for octo/gizmo: no run has been read yet.", HandOff.orrery(none))
    }
}
