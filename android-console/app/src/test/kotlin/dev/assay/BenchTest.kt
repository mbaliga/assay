package dev.assay

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.Tab
import dev.assay.ui.swipeTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BenchTest {
    @get:Rule
    val compose = createComposeRule()

    private fun target(name: String, display: RunDisplay = RunDisplay.UNKNOWN, lifecycles: List<String> = emptyList(), finishedAt: String? = null): TargetState {
        val candidates = lifecycles.mapIndexed { i, l ->
            val id = "cand1-" + i.toString().padStart(20, '0')
            ConsoleCandidate(id, "c".repeat(64), l, 2, "assay/fix/$id", l == "approved")
        }
        val snapshot = if (candidates.isEmpty()) null else ConsoleSnapshot(
            "2026-12-02T00:00:00Z", ConsoleAvailability.READY, null, "octo/$name", "b".repeat(40), "run-1", emptyList(), candidates,
        )
        val index = finishedAt?.let { IndexSummary("run", "a".repeat(40), "COMPLETE", null, it, 0, 0) }
        return TargetState(RepoTarget(RepoRef("octo", name), "assay/output"), display = display, candidates = snapshot, index = index)
    }

    @Test
    fun `needs you is ordered by kind, then repository, and says each state in words`() {
        val items = Bench.needsYou(
            listOf(
                target("b", RunDisplay.FAILED, listOf("proof_passed", "proof_passed", "stale")),
                target("a", RunDisplay.PARTIAL, listOf("proof_passed")),
                target("c", RunDisplay.COMPLETE),
            ),
            tokenSaved = true, account = null,
        )
        assertEquals(
            listOf(BenchMark.READY, BenchMark.READY, BenchMark.FAILED, BenchMark.PARTIAL, BenchMark.STALE, BenchMark.TOKEN),
            items.map { it.mark },
        )
        assertEquals("octo/a: 1 candidate ready for your decision", items[0].text)
        assertEquals("octo/b: 2 candidates ready for your decision", items[1].text)
        assertEquals(BenchDestination.CANDIDATES, items[0].destination)
        assertEquals("octo/b@assay/output", items[2].targetKey)
        assertEquals(BenchDestination.SETTINGS, items.last().destination)
        assertTrue(Bench.needsYou(listOf(target("c", RunDisplay.COMPLETE)), tokenSaved = true, account = "octocat").isEmpty())
    }

    @Test
    fun `running and recent come from run state, recent is the last three newest first`() {
        val targets = listOf(
            target("a", RunDisplay.RUNNING), target("b", RunDisplay.QUEUED),
            target("c", RunDisplay.COMPLETE, finishedAt = "2026-12-01T10:00:00Z"), target("d", RunDisplay.PARTIAL, finishedAt = "2026-12-02T10:00:00Z"),
            target("e", RunDisplay.FAILED, finishedAt = "2026-11-30T10:00:00Z"), target("f", RunDisplay.COMPLETE, finishedAt = "2026-11-29T10:00:00Z"),
        )
        assertEquals(listOf("octo/a: running", "octo/b: queued"), Bench.running(targets).map { it.text })
        val recent = Bench.recent(targets)
        assertEquals(3, recent.size)
        assertEquals(listOf("octo/d", "octo/c", "octo/e"), recent.map { it.text.substringBefore(":") })
        assertTrue(Bench.recent(listOf(target("a", RunDisplay.RUNNING))).isEmpty())
    }

    @Test
    fun `swipes move between the origin and its east and west rooms only`() {
        assertEquals(Tab.CANDIDATES, swipeTarget(Tab.HOME, towardsEast = true))
        assertEquals(Tab.REPOS, swipeTarget(Tab.HOME, towardsEast = false))
        assertEquals(Tab.HOME, swipeTarget(Tab.REPOS, towardsEast = true))
        assertEquals(Tab.HOME, swipeTarget(Tab.CANDIDATES, towardsEast = false))
        assertNull(swipeTarget(Tab.REPOS, towardsEast = false))
        assertNull(swipeTarget(Tab.CANDIDATES, towardsEast = true))
        assertNull(swipeTarget(Tab.RUNS, towardsEast = true))
        assertNull(swipeTarget(Tab.SETTINGS, towardsEast = false))
        assertEquals(listOf(Tab.REPOS, Tab.RUNS, Tab.HOME, Tab.CANDIDATES, Tab.SETTINGS), Tab.entries.toList()) // compass order
    }

    @Test
    fun `every lifecycle sits on exactly one candidate shelf`() {
        val all = setOf("detected", "proposed", "proof_passed", "proof_failed", "approved", "rejected", "applied", "stale", "superseded", "withdrawn", "obsolete")
        assertEquals(all, CandidateShelf.entries.flatMap { it.lifecycles }.toSet())
        assertEquals(all.size, CandidateShelf.entries.sumOf { it.lifecycles.size })
    }

    @Test
    fun `the compass has a labelled tab per room and moving by tap or swipe works`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        Tab.entries.forEach { compose.onNode(hasContentDescription(it.label)).assertExists() }
        compose.onNodeWithText("Needs you").assertExists()
        compose.onNodeWithContentDescription("Runs").performClick()
        compose.onNodeWithText("Start an audit, then tap Refresh", substring = true).assertExists()
        compose.onNodeWithContentDescription("Bench").performClick()
        compose.onNodeWithText("Needs you").assertExists()
        compose.onNodeWithText("Needs you").assertExists()
    }

    @Test
    fun `swiping left from the Bench reaches Candidates and swiping right returns`() {
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, TestFixtures.NoopActions) } }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onNodeWithText("Proposed fixes for findings that scanners already reported.").assertExists()
        compose.onRoot().performTouchInput { swipeRight() }
        compose.onNodeWithText("Needs you").assertExists()
    }

    @Test
    fun `a snoozed line leaves Needs you and shows under Snoozed, and a new run brings it back`() {
        val run = { id: Long -> WorkflowRun(id, "completed", "success", "u", "s", "2026-12-02T00:00:00Z", 1) }
        val base = target("a", RunDisplay.COMPLETE, listOf("proof_passed")).copy(latestRun = run(100))
        val marks = LocalMarks(snoozed = mapOf("octo/a|ready" to "100"))
        assertTrue(Bench.needsYou(listOf(base), false, null, marks).isEmpty())
        assertEquals(1, Bench.snoozed(listOf(base), false, null, marks).size)
        val next = base.copy(latestRun = run(101))
        assertEquals(1, Bench.needsYou(listOf(next), false, null, marks).size)
        assertTrue(Bench.snoozed(listOf(next), false, null, marks).isEmpty())
        // lines that must always show cannot be snoozed
        assertNull(Bench.needsYou(listOf(base), true, null).first { it.mark == BenchMark.TOKEN }.snoozeKey)
    }
}
