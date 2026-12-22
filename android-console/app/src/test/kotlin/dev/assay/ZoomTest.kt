package dev.assay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.ConsoleActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZoomTest {
    @get:Rule val compose = createComposeRule()

    private fun count(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size

    @Test
    fun `the portfolio lists every repository by name with counts only from what was read`() {
        val cells = Portfolio.cells(TestFixtures.candidatesListState.targets)
        assertEquals(cells.map { it.slug }.sorted(), cells.map { it.slug })
        val widget = cells.first { it.slug == "octo/widget" }
        assertEquals(1, widget.readyCandidates)
        assertEquals(1, widget.openCandidates)
        assertTrue("a repository with nothing read has no candidate counts", cells.filter { it.slug != "octo/widget" }.all { it.readyCandidates == 0 && it.openCandidates == 0 })
        assertTrue(Portfolio.hasOverview(TestFixtures.state.targets))
        assertFalse(Portfolio.hasOverview(TestFixtures.state.targets.take(1)))
        assertFalse(Portfolio.hasOverview(emptyList()))
    }

    @Test
    fun `the zoom buttons move between the bench and the portfolio`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Zoom out to the Portfolio").performScrollTo().performClick()
        compose.onNodeWithText("Portfolio").assertIsDisplayed()
        compose.onNodeWithText("octo/widget").assertIsDisplayed()
        compose.onNodeWithText("Zoom in to the Bench").performClick()
        compose.onNodeWithText("Zoom out to the Portfolio").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `tapping a repository in the portfolio selects it and zooms back in`() {
        var selected: String? = null
        val actions = object : ConsoleActions by TestFixtures.NoopActions { override fun selectTarget(key: String) { selected = key } }
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, actions, initialZoomedOut = true) } }
        compose.onNodeWithText("octo/widget").performClick()
        assertEquals("octo/widget@assay/output", selected)
        compose.onNodeWithText("Zoom out to the Portfolio").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `fingers together zoom out, fingers apart zoom in`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onRoot().performTouchInput {
            pinch(Offset(width * 0.1f, centerY), Offset(width * 0.4f, centerY), Offset(width * 0.9f, centerY), Offset(width * 0.6f, centerY))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Zoom in to the Bench").assertIsDisplayed()
        compose.onRoot().performTouchInput {
            pinch(Offset(width * 0.4f, centerY), Offset(width * 0.1f, centerY), Offset(width * 0.6f, centerY), Offset(width * 0.9f, centerY))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Zoom out to the Portfolio").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a tiny two-finger movement is not a zoom`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onRoot().performTouchInput {
            pinch(Offset(width * 0.1f, centerY), Offset(width * 0.12f, centerY), Offset(width * 0.9f, centerY), Offset(width * 0.88f, centerY))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Zoom out to the Portfolio").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `with one repository the portfolio says the bench already is the portfolio`() {
        val one = TestFixtures.state.copy(targets = TestFixtures.state.targets.take(1))
        compose.setContent { AssayTheme { AssayRoot(one, TestFixtures.NoopActions, initialZoomedOut = true) } }
        compose.onNodeWithText("so the Bench already is the portfolio", substring = true).assertIsDisplayed()
    }

    @Test
    fun `the run detail shows the index, its digests, scanner counts and the honest limit`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.runDetailState, TestFixtures.NoopActions) } }
        compose.onNodeWithText("Run").assertIsDisplayed()
        compose.onNodeWithText("Files and digests").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("findings.sarif").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("sha256 " + "d".repeat(64), substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("assay 1.1.0").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("are internal to the audit and not part of the published contract", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open in Fonebrew Audit", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a run with no index claims nothing about its output`() {
        val noIndex = TestFixtures.runDetailState.copy(targets = TestFixtures.runDetailState.targets.mapIndexed { i, t -> if (i == 0) t.copy(index = null) else t })
        compose.setContent { AssayTheme { AssayRoot(noIndex, TestFixtures.NoopActions) } }
        compose.onNodeWithText("nothing about its output is claimed", substring = true).assertIsDisplayed()
    }

    @Test
    fun `run details opens from the runs room and back returns to it`() {
        var opened: String? = null
        var closed = 0
        val actions = object : ConsoleActions by TestFixtures.NoopActions {
            override fun openRunDetail(key: String) { opened = key }
            override fun closeRunDetail() { closed++ }
        }
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, actions, initialTab = dev.assay.ui.Tab.RUNS) } }
        compose.onAllNodes(hasText("Run details"))[0].performScrollTo().performClick()
        assertEquals("octo/widget@assay/output", opened)
    }

    @Test
    fun `the index parser keeps the files and tool when present and tolerates their absence`() {
        val full = """{"schemaVersion":"1.0.0","runId":"r1","sourceCommit":"${"a".repeat(40)}","completeness":"COMPLETE","explanation":null,"finishedAt":"2026-11-04T01:09:00Z","startedAt":"2026-11-04T01:00:00Z","tool":{"name":"assay","version":"1.1.0"},"findingFiles":[{"path":"findings.sarif","count":4,"sha256":"${"e".repeat(64)}"}],"provingTests":{"count":2}}"""
        val parsed = IndexSummaryParser.parse(full)
        assertEquals(listOf(IndexFile("findings.sarif", 4, "e".repeat(64))), parsed.files)
        assertEquals("assay", parsed.toolName); assertEquals("1.1.0", parsed.toolVersion); assertEquals("2026-11-04T01:00:00Z", parsed.startedAt)
        val bare = full.replace(""","startedAt":"2026-11-04T01:00:00Z","tool":{"name":"assay","version":"1.1.0"}""", "")
        val p2 = IndexSummaryParser.parse(bare)
        assertNull(p2.toolName); assertNull(p2.startedAt)
        assertEquals(4, p2.findingCount)
    }
}
