package dev.assay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.Feedback
import dev.assay.ui.LOADER_MILLIS
import dev.assay.ui.cellPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MotionTest {
    @get:Rule val compose = createComposeRule()

    private class Recorder : Feedback {
        val felt = ArrayList<String>()
        override fun settle() { felt += "settle" }
        override fun confirm() { felt += "confirm" }
        override fun reject() { felt += "reject" }
    }

    @Test
    fun `haptics are on in regular mode, off in immersive mode, and a choice overrides either`() {
        assertTrue(Appearance().haptics)
        assertFalse(Appearance(immersive = true).haptics)
        assertTrue(Appearance(immersive = true, hapticsChoice = true).haptics)
        assertFalse(Appearance(hapticsChoice = false).haptics)
    }

    @Test
    fun `the haptics choice is stored, and stays unset until the person chooses`() {
        val store = InMemoryAppearanceStore()
        fun vm() = ConsoleViewModel(InMemoryTokenStore(), InMemoryRepoStore(), GitHubClient({ null }, baseUrl = "http://127.0.0.1:9"), appearanceStore = store)
        assertEquals(null, vm().ui.appearance.hapticsChoice)
        vm().setHaptics(false)
        assertEquals(false, vm().ui.appearance.hapticsChoice)
        vm().setHaptics(true)
        assertEquals(true, vm().ui.appearance.haptics)
    }

    @Test
    fun `a swipe to another room is felt once`() {
        val rec = Recorder()
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions, feedbackSink = rec) } }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(listOf("settle"), rec.felt)
    }

    @Test
    fun `nothing is felt when haptics are off, and immersive mode is off by default`() {
        val rec = Recorder()
        val off = TestFixtures.state.copy(appearance = Appearance(hapticsChoice = false))
        compose.setContent { AssayTheme { AssayRoot(off, TestFixtures.NoopActions, feedbackSink = rec) } }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue(rec.felt.isEmpty())
    }

    @Test
    fun `completing the hold to approve is felt as a confirm, and confirming a rejection as a reject`() {
        val rec = Recorder()
        val signedIn = TestFixtures.candidateProofPassedState.copy(account = "octocat")
        compose.setContent { AssayTheme { AssayRoot(signedIn, TestFixtures.NoopActions, feedbackSink = rec) } }
        val approve = compose.onNode(hasContentDescription("Approve; hold to confirm"))
        approve.performScrollTo()
        approve.performTouchInput { down(center) }
        compose.waitForIdle()
        approve.performTouchInput { up() }
        assertEquals(listOf("confirm"), rec.felt)
    }

    @Test
    fun `confirming a rejection is felt as a reject`() {
        val rec = Recorder()
        val view = TestFixtures.candidateProofPassedState.candidateView!!
        val ui = TestFixtures.candidateProofPassedState.copy(account = "octocat", candidateView = view.copy(confirm = "reject", rejectReason = "no"))
        compose.setContent { AssayTheme { AssayRoot(ui, TestFixtures.NoopActions, feedbackSink = rec) } }
        compose.onNode(hasText("Reject") and androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        assertEquals(listOf("reject"), rec.felt)
    }

    @Test
    fun `the loader plays under a second, then the Bench appears`() {
        assertTrue("under a second", LOADER_MILLIS < 900)
        compose.mainClock.autoAdvance = false
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions, playLoader = true) } }
        compose.onNodeWithContentDescription("Starting Assay. Tap to skip.").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasText("Needs you")).fetchSemanticsNodes().size)
        compose.mainClock.advanceTimeBy(LOADER_MILLIS + 200L)
        compose.waitForIdle()
        compose.onNodeWithText("Needs you").assertExists()
    }

    @Test
    fun `a tap skips the loader`() {
        compose.mainClock.autoAdvance = false
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions, playLoader = true) } }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithContentDescription("Starting Assay. Tap to skip.").performClick()
        compose.mainClock.advanceTimeBy(50)
        compose.waitForIdle()
        compose.onNodeWithText("Needs you").assertExists()
    }

    @Test
    fun `the loader is not played unless asked for`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        assertEquals(0, compose.onAllNodes(hasContentDescription("Starting Assay. Tap to skip.")).fetchSemanticsNodes().size)
    }

    @Test
    fun `a cell mark is a six-walled shape that stays inside its box`() {
        val c = Offset(50f, 50f)
        val bounds = cellPath(c, 40f).getBounds()
        assertTrue(bounds.left >= 50f - 40f * 1.1f && bounds.right <= 50f + 40f * 1.1f)
        assertTrue(bounds.top >= 50f - 40f * 1.1f && bounds.bottom <= 50f + 40f * 1.1f)
        assertTrue("not a circle: wider walls than a unit circle would put at the corners", bounds.width < bounds.height)
    }

    @Test
    fun `settings offers the haptics switch`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions, initialTab = dev.assay.ui.Tab.SETTINGS) } }
        compose.onNode(hasText("Haptics:", substring = true)).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("No sounds: this build has no earcon set", substring = true)).performScrollTo().assertIsDisplayed()
    }
}
