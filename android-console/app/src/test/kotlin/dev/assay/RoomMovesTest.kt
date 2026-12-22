package dev.assay

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.ConsoleActions
import dev.assay.ui.Direction
import dev.assay.ui.Tab
import dev.assay.ui.roomMove
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomMovesTest {
    @get:Rule val compose = createComposeRule()

    private val runsText = "Start an audit, then tap Refresh"
    private val settingsText = "Seven cells"
    private val candidatesText = "Proposed fixes for findings that scanners already reported."
    private val benchText = "Needs you"

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `from the Bench every direction reaches one room and each room has one way back`() {
        assertEquals(Tab.REPOS, roomMove(Tab.HOME, Direction.WEST))
        assertEquals(Tab.CANDIDATES, roomMove(Tab.HOME, Direction.EAST))
        assertEquals(Tab.RUNS, roomMove(Tab.HOME, Direction.NORTH))
        assertEquals(Tab.SETTINGS, roomMove(Tab.HOME, Direction.SOUTH))
        assertEquals(Tab.HOME, roomMove(Tab.REPOS, Direction.EAST))
        assertEquals(Tab.HOME, roomMove(Tab.CANDIDATES, Direction.WEST))
        assertEquals(Tab.HOME, roomMove(Tab.RUNS, Direction.SOUTH))
        assertEquals(Tab.HOME, roomMove(Tab.SETTINGS, Direction.NORTH))
        // rooms never connect to each other directly
        Tab.entries.filter { it != Tab.HOME }.forEach { t -> Direction.entries.mapNotNull { roomMove(t, it) }.forEach { assertEquals(Tab.HOME, it) } }
        assertNull(roomMove(Tab.REPOS, Direction.NORTH))
    }

    @Test
    fun `pulling the Bench down reaches Runs, and pulling Runs up returns`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f) }
        compose.waitForIdle()
        assertTrue("reached Runs", shown(runsText))
        repeat(5) { if (!shown(benchText)) compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) } }
        assertTrue("back on the Bench", shown(benchText))
    }

    @Test
    fun `pulling the Bench up past its end reaches Settings, and pulling Settings down returns`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        // The Bench is long (the release check, then the bench itself): keep pulling until its end is passed.
        repeat(24) { if (!shown(settingsText)) compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) } }
        assertTrue("reached Settings", shown(settingsText))
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f) }
        compose.waitForIdle()
        assertTrue("back on the Bench", shown(benchText))
    }

    @Test
    fun `scrolling a room does not move rooms`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions, initialTab = Tab.SETTINGS) } }
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        compose.waitForIdle()
        assertTrue("still in Settings after scrolling", shown("About"))
    }

    @Test
    fun `Alt with an arrow moves to the room, and Escape returns to the Bench`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onRoot().performKeyInput { keyDown(Key.AltLeft); pressKey(Key.DirectionRight); keyUp(Key.AltLeft) }
        compose.waitForIdle()
        assertTrue("east is Candidates", shown(candidatesText))
        compose.onRoot().performKeyInput { pressKey(Key.Escape) }
        compose.waitForIdle()
        assertTrue("Escape is the Bench", shown(benchText))
        compose.onRoot().performKeyInput { keyDown(Key.AltLeft); pressKey(Key.DirectionUp); keyUp(Key.AltLeft) }
        compose.waitForIdle()
        assertTrue("north is Runs", shown(runsText))
    }

    private fun actionLabels(): List<String> {
        val node = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes().first()
        return node.config[SemanticsActions.CustomActions].map { it.label }
    }

    private fun runAction(label: String) {
        val node = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes().first()
        compose.runOnIdle { node.config[SemanticsActions.CustomActions].first { it.label == label }.action() }
    }

    @Test
    fun `TalkBack can move rooms and zoom without a gesture`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        val labels = actionLabels()
        assertEquals(
            listOf("Zoom out to the Portfolio", "Go to Repos, west", "Go to Candidates, east", "Go to Runs, north", "Go to Settings, south"),
            labels,
        )
        runAction("Go to Runs, north")
        compose.waitForIdle()
        assertTrue(shown(runsText))
        assertEquals(listOf("Go to the Bench, south"), actionLabels())
        runAction("Go to the Bench, south")
        compose.waitForIdle()
        runAction("Zoom out to the Portfolio")
        compose.waitForIdle()
        assertTrue(shown("Every repository at a glance"))
        assertEquals(listOf("Zoom in to the Bench"), actionLabels())
    }

    @Test
    fun `immersive mode hides the compass, keeps status in the top margin, and Show controls brings the bar back`() {
        var shownControls = false
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun setImmersive(enabled: Boolean) { shownControls = !enabled } }
        val ui = TestFixtures.state.copy(appearance = Appearance(immersive = true))
        compose.setContent { AssayTheme { AssayRoot(ui, actions) } }
        Tab.entries.forEach { assertEquals("no compass tab for ${it.label}", 0, compose.onAllNodes(hasContentDescription(it.label)).fetchSemanticsNodes().size) }
        assertTrue(shown("Bench · "))
        assertTrue(shown("need"))
        compose.onNodeWithText("Show controls").performClick()
        assertTrue(shownControls)
    }

    @Test
    fun `immersive mode still moves rooms by swipe`() {
        val ui = TestFixtures.state.copy(appearance = Appearance(immersive = true))
        compose.setContent { AssayTheme { AssayRoot(ui, TestFixtures.NoopActions) } }
        compose.onRoot().performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f) }
        compose.waitForIdle()
        assertTrue(shown(runsText))
        assertTrue("the margin names the room", shown("Runs · "))
    }

    @Test
    fun `the immersive choice is stored and survives a restart`() {
        val store = InMemoryAppearanceStore()
        fun vm() = ConsoleViewModel(InMemoryTokenStore(), InMemoryRepoStore(), GitHubClient({ null }, baseUrl = "http://127.0.0.1:9"), appearanceStore = store)
        assertEquals(false, vm().ui.appearance.immersive)
        vm().setImmersive(true)
        assertEquals(true, vm().ui.appearance.immersive)
        vm().setImmersive(false)
        assertEquals(false, vm().ui.appearance.immersive)
    }
}
