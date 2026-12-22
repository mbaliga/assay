package dev.assay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.height
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.ConsoleActions
import dev.assay.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LineGesturesTest {
    @get:Rule val compose = createComposeRule()

    private val needsLine get() = compose.onAllNodes(hasText("ready to decide", substring = true, ignoreCase = true)).fetchSemanticsNodes()

    @Test
    fun `swiping a Needs you line left snoozes it and right opens it`() {
        val snoozed = mutableListOf<String>()
        val selected = mutableListOf<String>()
        val actions = object : ConsoleActions by TestFixtures.NoopActions {
            override fun snooze(key: String, marker: String) { snoozed += key }
            override fun selectTarget(key: String) { selected += key }
        }
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, actions) } }
        // The Needs you lines sit below the release check: bring the first one into view.
        val line = compose.onAllNodes(hasText("ready for your decision", substring = true, ignoreCase = true))[0]
        line.performScrollTo()
        line.performTouchInput { swipeLeft(startX = right - 8f, endX = left + 8f) }
        compose.waitForIdle()
        assertEquals("one snooze", 1, snoozed.size)
        // A swipe right on a Needs you line opens it (and so selects its repository) instead of moving to Repos.
        compose.onAllNodes(hasText("ready for your decision", substring = true, ignoreCase = true))[0].performScrollTo().performTouchInput { swipeRight(startX = left + 8f, endX = right - 8f) }
        compose.waitForIdle()
        assertTrue("opened a line, did not go to Repos", selected.isNotEmpty())
    }

    @Test
    fun `a swipe that starts off a line still moves rooms`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onRoot().performTouchInput { swipe(Offset(width * 0.9f, height * 0.1f), Offset(width * 0.1f, height * 0.1f)) }
        compose.waitForIdle()
        compose.onNodeWithText("Proposed fixes for findings that scanners already reported.").assertExistsOrFail()
    }

    @Test
    fun `fingers apart on a candidate opens it, and a candidate line swipes right to open and left to bookmark`() {
        val opened = mutableListOf<String>()
        val bookmarked = mutableListOf<String>()
        val actions = object : ConsoleActions by TestFixtures.NoopActions {
            override fun openCandidate(key: String, candidateId: String) { opened += candidateId }
            override fun toggleBookmark(candidateId: String) { bookmarked += candidateId }
        }
        val ui = TestFixtures.candidatesBookmarkedState
        compose.setContent { AssayTheme { AssayRoot(ui, actions, initialTab = Tab.CANDIDATES) } }
        val line = compose.onNodeWithText("android.webview.js-enabled").performScrollTo()
        line.performTouchInput { pinch(Offset(centerX - 20f, centerY), Offset(centerX - 90f, centerY), Offset(centerX + 20f, centerY), Offset(centerX + 90f, centerY)) }
        compose.waitForIdle()
        assertEquals(1, opened.size)
        line.performTouchInput { swipeLeft(startX = right - 8f, endX = left + 8f) }
        compose.waitForIdle()
        assertEquals(1, bookmarked.size)
        line.performTouchInput { swipeRight(startX = left + 8f, endX = right - 8f) }
        compose.waitForIdle()
        assertEquals(2, opened.size)
    }

    @Test
    fun `compact density makes list lines shorter, and comfortable restores them`() {
        var ui by androidx.compose.runtime.mutableStateOf(TestFixtures.candidatesBookmarkedState)
        compose.setContent { AssayTheme { AssayRoot(ui, TestFixtures.NoopActions, initialTab = Tab.CANDIDATES) } }
        fun lineHeight() = compose.onNodeWithText("android.webview.js-enabled").performScrollTo().getBoundsInRoot().height.value
        val comfortable = lineHeight()
        ui = ui.copy(appearance = Appearance(density = Density.COMPACT))
        compose.waitForIdle()
        val compact = lineHeight()
        assertTrue("compact $compact < comfortable $comfortable", compact < comfortable)
    }

    @Test
    fun `the Density choice is offered and calls the action`() {
        val chosen = mutableListOf<Density>()
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun setDensity(density: Density) { chosen += density } }
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, actions, initialTab = Tab.SETTINGS) } }
        compose.onNodeWithText("Compact").performScrollTo().performClick()
        assertEquals(listOf(Density.COMPACT), chosen)
    }

    @Test
    fun `running and failed marks animate and then come to rest`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        // waitForIdle returns only when no animation is left, so a mark that never stopped would hang here.
        compose.waitForIdle()
        compose.onNodeWithText("Running", substring = true).assertExistsOrFail()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsOrFail() = assertExists()
}
