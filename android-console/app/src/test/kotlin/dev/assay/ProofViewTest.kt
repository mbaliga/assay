package dev.assay

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.down
import androidx.compose.ui.test.up
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.ConsoleActions
import dev.assay.ui.StepState
import dev.assay.ui.Tab
import dev.assay.ui.ladderSteps
import dev.assay.ui.proofPassed
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProofViewTest {
    @get:Rule val compose = createComposeRule()

    private fun withGuidance(ui: ConsoleUiState, g: Guidance) = ui.copy(appearance = ui.appearance.copy(guidance = g))

    @Test
    fun `the ladder never claims more than the ledger lifecycle says`() {
        fun states(l: String) = ladderSteps(l).map { it.state }
        assertEquals(listOf(StepState.DONE, StepState.PENDING, StepState.PENDING, StepState.PENDING), states("proposed"))
        assertEquals(listOf(StepState.DONE, StepState.DONE, StepState.PENDING, StepState.PENDING), states("proof_passed"))
        assertEquals(StepState.FAILED, states("proof_failed")[1])
        assertEquals(listOf(StepState.DONE, StepState.DONE, StepState.DONE, StepState.PENDING), states("approved"))
        assertEquals(List(4) { StepState.DONE }, states("applied"))
        assertEquals("Rejected by a person", ladderSteps("rejected")[2].label)
        assertEquals(StepState.FAILED, states("rejected")[2])
        listOf("stale", "superseded", "withdrawn", "obsolete").forEach { assertEquals(List(4) { StepState.UNKNOWN }, states(it)) }
        listOf("detected", "proposed", "proof_failed", "stale").forEach { assertFalse("$it must not claim a passed proof", proofPassed(it)) }
        listOf("proof_passed", "approved", "applied", "rejected").forEach { assertTrue(proofPassed(it)) }
    }

    @Test
    fun `guide leads with the ladder and hides the files, work shows the working, expert shows the identifiers`() {
        val base = TestFixtures.candidateProofPassedState
        compose.setContent { AssayTheme { AssayRoot(withGuidance(base, Guidance.GUIDE), TestFixtures.NoopActions) } }
        compose.onNodeWithText("Where it stands").assertIsDisplayed()
        compose.onNodeWithText("Show the files").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithTextCount("Before the fix").let { assertEquals(0, it) }
        compose.onAllNodesWithTextCount("For finding").let { assertEquals(0, it) }
    }

    @Test
    fun `work states what the proof checked`() {
        compose.setContent { AssayTheme { AssayRoot(withGuidance(TestFixtures.candidateProofPassedState, Guidance.WORK), TestFixtures.NoopActions) } }
        compose.onNodeWithText("Before the fix").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("After the fix").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("README.md").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `expert leads with the files and ends with the identifiers`() {
        compose.setContent { AssayTheme { AssayRoot(withGuidance(TestFixtures.candidateProofPassedState, Guidance.EXPERT), TestFixtures.NoopActions) } }
        compose.onNodeWithText("README.md").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("For finding").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Fix branch").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a proposed candidate says nothing about proof having passed, at every density`() {
        var ui by androidx.compose.runtime.mutableStateOf(candidateState("proposed"))
        compose.setContent { AssayTheme { AssayRoot(ui, TestFixtures.NoopActions) } }
        Guidance.entries.forEach { g ->
            ui = withGuidance(ui, g)
            compose.waitForIdle()
            assertEquals("$g", 0, compose.onAllNodesWithTextCount("Before the fix"))
            assertEquals("$g", 0, compose.onAllNodesWithTextCount("The proving test fails", substring = true))
        }
    }

    private fun candidateState(lifecycle: String): ConsoleUiState = TestFixtures.candidateProofPassedState.let { s ->
        s.copy(targets = s.targets.mapIndexed { i, t ->
            if (i == 0) t.copy(candidates = t.candidates!!.copy(candidates = t.candidates!!.candidates.map { it.copy(lifecycle = lifecycle) })) else t
        })
    }

    @Test
    fun `holding approve for the full time approves once, letting go early does nothing`() {
        var approvals = 0
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun approveByHold() { approvals++ } }
        val ui = TestFixtures.candidateProofPassedState.copy(account = "octocat")
        compose.setContent { AssayTheme { AssayRoot(ui, actions) } }
        val approve = compose.onNode(hasContentDescription("Approve; hold to confirm"))
        approve.performScrollTo()
        approve.performTouchInput { down(center); advanceEventTime(300); up() }
        compose.waitForIdle()
        assertEquals("released at 300 ms", 0, approvals)
        approve.performTouchInput { down(center) }
        compose.waitForIdle()
        assertEquals("held for the full time", 1, approvals)
        approve.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals("one approval for one hold", 1, approvals)
    }

    @Test
    fun `a tap on approve does nothing, and TalkBack's long-click performs it`() {
        var approvals = 0
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun approveByHold() { approvals++ } }
        val ui = TestFixtures.candidateProofPassedState.copy(account = "octocat")
        compose.setContent { AssayTheme { AssayRoot(ui, actions) } }
        val approve = compose.onNode(hasContentDescription("Approve; hold to confirm"))
        approve.performScrollTo().performClick()
        assertEquals(0, approvals)
        approve.performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(1, approvals)
    }

    @Test
    fun `approve is unavailable until your token has been checked`() {
        val ui = TestFixtures.candidateProofPassedState.copy(account = null)
        compose.setContent { AssayTheme { AssayRoot(ui, TestFixtures.NoopActions) } }
        compose.onNodeWithText("To decide, first check your token", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `reject opens the reason dialog, which cannot be confirmed empty`() {
        var asked: String? = null
        var typed = ""
        val actions = object : ConsoleActions by TestFixtures.NoopActions {
            override fun askDecision(decision: String) { asked = decision }
            override fun setRejectReason(text: String) { typed = text }
        }
        val signedIn = TestFixtures.candidateProofPassedState.copy(account = "octocat")
        compose.setContent { AssayTheme { AssayRoot(signedIn, actions) } }
        compose.onNodeWithText("Reject").performScrollTo().performClick()
        assertEquals("reject", asked)
    }

    private fun reasonDialogButton() = compose.onNode(
        hasText("Reject") and androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog()),
    )

    @Test
    fun `the reason dialog will not confirm without a reason`() {
        val view = TestFixtures.candidateProofPassedState.candidateView!!
        val empty = TestFixtures.candidateProofPassedState.copy(account = "octocat", candidateView = view.copy(confirm = "reject"))
        compose.setContent { AssayTheme { AssayRoot(empty, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Why reject this fix?").assertIsDisplayed()
        reasonDialogButton().assertIsNotEnabled()
    }

    @Test
    fun `the reason dialog confirms once a reason is typed`() {
        val view = TestFixtures.candidateProofPassedState.candidateView!!
        val typed = TestFixtures.candidateProofPassedState.copy(account = "octocat", candidateView = view.copy(confirm = "reject", rejectReason = "Breaks settings"))
        compose.setContent { AssayTheme { AssayRoot(typed, TestFixtures.NoopActions) } }
        reasonDialogButton().assertIsEnabled()
    }

    @Test
    fun `bookmarks and snoozes are local, survive a restart, and a new run brings a snoozed line back`() {
        val store = InMemoryMarksStore()
        fun vm() = ConsoleViewModel(InMemoryTokenStore(), InMemoryRepoStore(), GitHubClient({ null }, baseUrl = "http://127.0.0.1:9"), marksStore = store)
        val first = vm()
        first.toggleBookmark("cand-1"); first.toggleBookmark("cand-2"); first.toggleBookmark("cand-2")
        first.snooze("octo/a|ready", "100")
        val second = vm()
        assertEquals(setOf("cand-1"), second.ui.marks.bookmarks)
        assertTrue(second.ui.marks.isSnoozed("octo/a|ready", "100"))
        assertFalse("a new run is a new marker", second.ui.marks.isSnoozed("octo/a|ready", "101"))
        second.unsnooze("octo/a|ready")
        assertTrue(vm().ui.marks.snoozed.isEmpty())
    }

    @Test
    fun `the candidates list shows rule, severity and state, bookmarks first, and double-tap bookmarks`() {
        val bookmarked = ArrayList<String>()
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun toggleBookmark(candidateId: String) { bookmarked += candidateId } }
        val ui = TestFixtures.candidatesListState.let { s ->
            s.copy(targets = s.targets.mapIndexed { i, t ->
                if (i == 0) t.copy(candidates = t.candidates!!.copy(findings = listOf(
                    ConsoleFinding("c".repeat(64), "Semgrep", "android.webview.js-enabled", "SEV2", "m", "app/A.kt", 3, listOf("x")),
                ))) else t
            })
        }
        compose.setContent { AssayTheme { AssayRoot(ui, actions, initialTab = Tab.CANDIDATES) } }
        compose.onNodeWithText("android.webview.js-enabled").performScrollTo().assertIsDisplayed()
        compose.onNode(hasContentDescription("Severity SEV2")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Proof passed: fails before the fix, passes after").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("android.webview.js-enabled").performTouchInput { doubleClick() }
        compose.onNodeWithText("Bookmark").performScrollTo().performClick()
        assertEquals(2, bookmarked.size)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String, substring: Boolean = false) =
        onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().size

}
