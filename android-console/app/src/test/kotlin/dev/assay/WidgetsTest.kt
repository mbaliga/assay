package dev.assay

import android.content.Context
import android.content.Intent
import com.asystemofcells.widgetkit.Face
import com.asystemofcells.widgetkit.WidgetKit
import dev.assay.widget.AppFacts
import dev.assay.widget.AssayWidgets
import dev.assay.widget.NeedFacts
import dev.assay.widget.WidgetFacts
import dev.assay.widget.WidgetNeed
import dev.assay.widget.WidgetOpen
import dev.assay.widget.WidgetVerdict
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What each home screen widget says when there is nothing, something, or something it may not show (docs/WIDGETS.md). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetsTest {
    private val c: Context get() = RuntimeEnvironment.getApplication()
    private val sha = "a".repeat(40)
    private val now = 1_800_000_000_000
    private val day = java.time.LocalDate.of(2026, 12, 23)

    private fun f(n: Int, severity: String, scanner: String = "Semgrep") =
        AuditFinding("%064x".format(n), scanner, "secret.rule.$n", severity, "message $n", "app/F$n.kt", n, n, "")

    private fun snapshot(findings: List<AuditFinding>, diff: FindingsDiff? = null, completeness: String = "COMPLETE", scanners: ScannerCoverage? = ScannerCoverage.ALL, tool: String? = ReleaseVerdicts.MIN_ENGINE_VERSION) =
        FindingsSnapshot(
            FindingsIndex("run-1", sha, completeness, if (completeness == "COMPLETE") null else "osv: failed", "2026-12-22T00:10:00Z", "findings.sarif", "b".repeat(64), findings.size, tool),
            findings, diff, null, sha, scanners = scanners,
        )

    private fun app(name: String, s: FindingsSnapshot? = null, owner: String = "octo") = TargetState(
        RepoTarget(RepoRef(owner, name), "assay/output"), findings = s?.let { FindingsLoad.Ready(it) }, hasWorkflow = if (s == null) null else true,
        loadedAt = if (s == null) null else now - 5_000, sourceHead = if (s == null) null else BranchHead("main", sha), isPrivate = false,
    )

    private fun run(status: String, conclusion: String? = null, head: String = sha) =
        WorkflowRun(5, status, conclusion, "https://github.com/octo/ferry/actions/runs/5", head, "2026-12-23T01:00:00Z", 5)

    private fun ui(vararg t: TargetState) = ConsoleUiState(today = day, tokenSaved = true, targets = t.toList(), pro = ProState(status = ProStatus.PRO))
    private fun facts(vararg t: TargetState) = WidgetFacts.of(ui(*t), now)

    private fun all(facts: WidgetFacts?, shown: Boolean = false): List<Face> = listOf(
        AssayWidgets.release(c, facts, 7, shown), AssayWidgets.needs(c, facts, 7, shown), AssayWidgets.findings(c, facts),
        AssayWidgets.changed(c, facts), AssayWidgets.audits(c, facts, 7, shown),
    )

    private fun words(f: Face) = (listOf(f.label, f.asOf, f.value, f.unit, f.title, f.body, f.foot, f.says) + f.rows.flatMap { listOf(it.title, it.sub, it.trail) } + f.pads.map { it.name }).joinToString("\n")

    @Test
    fun `nothing stored, no apps and nothing read are said plainly, with no number`() {
        val states = mapOf(null to "Open Assay", WidgetFacts(emptyList(), emptyList()) to "No apps yet")
        states.forEach { (facts, title) -> all(facts).forEach { assertEquals(title, it.title); assertFalse(words(it).any(Char::isDigit)); assertNotNull(it.tap) } }
        val unread = all(facts(app("ferry"), app("tide")))
        assertEquals(listOf("Not read yet", "Not read yet", "Not read yet", "Not read yet", "No runs yet"), unread.map { it.title })
        unread.forEach { assertFalse(words(it).any(Char::isDigit)); assertTrue(it.pads.isEmpty()) }
    }

    @Test
    fun `a ready app is only ever said to have been ready`() {
        val ready = facts(app("ferry", snapshot(listOf(f(1, "SEV3")))))
        assertEquals(WidgetVerdict.WAS_READY, ready.apps[0].verdict)
        val f = AssayWidgets.release(c, ready, 7, false)
        assertEquals("Was ready", f.title)
        assertEquals("Check again", f.body)
        assertTrue(f.says.contains("The code may have moved since"))
        // The same words when the console was opened again and shows its kept result as Not checked.
        assertEquals(ready.apps[0].verdict, facts(app("ferry", snapshot(listOf(f(1, "SEV3")))).copy(fromCache = true)).apps[0].verdict)
    }

    @Test
    fun `anything the console would not call ready is not checked here either`() {
        val clean = snapshot(emptyList())
        listOf(
            app("a", clean).copy(sourceHead = BranchHead("main", "c".repeat(40))),
            app("a", clean).copy(sourceHead = null),
            app("a", snapshot(emptyList(), completeness = "PARTIAL")),
            app("a", snapshot(emptyList(), scanners = null)),
            app("a", snapshot(emptyList(), tool = "1.1.0")),
            app("a", clean).copy(latestRun = run("completed", "failure", "d".repeat(40))),
        ).forEachIndexed { i, t -> assertEquals("case $i", WidgetVerdict.NOT_CHECKED, facts(t).apps[0].verdict) }
        // The free version does not check a second app, so its old result is neither judged nor counted.
        val free = WidgetFacts.of(ui(app("a", clean), app("b", snapshot(listOf(f(1, "SEV1"))))).copy(pro = ProState()), now)
        assertEquals(WidgetVerdict.NOT_CHECKED, free.apps[1].verdict)
        assertNull(free.apps[1].open)
    }

    @Test
    fun `the release check counts apps, and names them only when asked`() {
        val facts = facts(app("ferry", snapshot(listOf(f(1, "SEV1"), f(2, "SEV2")))), app("tide", snapshot(emptyList())), app("map"))
        val hidden = AssayWidgets.release(c, facts, 7, false)
        assertEquals("1 not ready", hidden.title)
        assertEquals(listOf("1 not checked", "1 was ready"), hidden.rows.map { it.title })
        assertEquals(listOf("Show apps"), hidden.pads.map { it.name })
        assertTrue(hidden.says.contains("App names are hidden"))
        val shown = AssayWidgets.release(c, facts, 7, true)
        assertEquals(listOf("ferry · 2 blocking", "map · Not read yet", "tide · Was ready"), shown.rows.map { it.title })
        assertEquals(listOf("Hide apps"), shown.pads.map { it.name })
    }

    @Test
    fun `no widget shows a name before Show is pressed, and none ever shows a rule, a file or a message`() {
        val run = run("in_progress")
        val facts = facts(
            app("ferry", snapshot(listOf(f(1, "SEV1"), f(2, "SEV3")), FindingsDiff("run-0", setOf(f(1, "SEV1").fingerprint), 4))).copy(latestRun = run, display = RunDisplay.RUNNING),
            app("tide", snapshot(emptyList())).copy(display = RunDisplay.FAILED),
        )
        all(facts).forEach { f -> listOf("ferry", "tide", "octo").forEach { assertFalse("${f.label} shows $it", words(f).contains(it)) } }
        all(facts, shown = true).forEach { f -> listOf("secret.rule", "F1.kt", "message").forEach { assertFalse(words(f).contains(it)) } }
        assertTrue(words(AssayWidgets.needs(c, facts, 7, true)).contains("tide · audit failed"))
        val stored = facts.encode()
        listOf("secret.rule", "F1.kt", "message", "octo", f(1, "SEV1").fingerprint).forEach { assertFalse(stored.contains(it)) }
    }

    @Test
    fun `needs you repeats the Bench, without the line about the token`() {
        val facts = facts(app("ferry", snapshot(emptyList())).copy(display = RunDisplay.FAILED), app("tide", snapshot(emptyList())).copy(display = RunDisplay.PARTIAL))
        val f = AssayWidgets.needs(c, facts, 7, false)
        assertEquals("2 things", f.title)
        assertEquals(listOf("1 failed", "1 partial"), f.rows.map { it.title })
        val quiet = AssayWidgets.needs(c, facts(app("ferry", snapshot(emptyList()))), 7, false)
        assertEquals("Nothing", quiet.title)
        assertTrue(quiet.asOf.isNotEmpty())
    }

    @Test
    fun `open findings add up, and zero is never shown alone when part was not checked`() {
        val f = AssayWidgets.findings(c, facts(app("a", snapshot(listOf(f(1, "SEV1"), f(2, "SEV2"), f(3, "SEV3"), f(4, "SEV3", "Gitleaks")))), app("b")))
        assertEquals("4", f.value)
        // A secret blocks whatever its severity, as in the release check.
        assertEquals("3 blocking", f.title)
        assertEquals("1 app not counted.", f.body)
        assertTrue(f.says, f.says.contains("SEV1 1, SEV2 1, SEV3 2. 1 app not counted. Dec 2"))
        val partial = AssayWidgets.findings(c, facts(app("a", snapshot(emptyList(), completeness = "PARTIAL"))))
        assertEquals("", partial.value)
        assertEquals("Incomplete", partial.title)
        val clean = AssayWidgets.findings(c, facts(app("a", snapshot(emptyList()))))
        assertEquals("0", clean.value)
        assertTrue("dated by the check, not by when it was read", clean.asOf.startsWith("Dec 22") || clean.asOf.startsWith("Dec 21"))
        // No workflow on the branch any more: the verdict lists no findings, but the ones that were read are still counted.
        assertEquals("1", AssayWidgets.findings(c, facts(app("a", snapshot(listOf(f(1, "SEV1")))).copy(hasWorkflow = false))).value)
    }

    @Test
    fun `changes need something to compare with, and an unknown count of resolved stays unknown`() {
        val one = f(1, "SEV3")
        assertEquals("No earlier run", AssayWidgets.changed(c, facts(app("a", snapshot(listOf(one))))).title)
        val known = AssayWidgets.changed(c, facts(app("a", snapshot(listOf(one), FindingsDiff("r", setOf(one.fingerprint), 2)))))
        assertEquals("1 new", known.title)
        assertEquals("2 resolved since the run before.", known.body)
        val unknown = AssayWidgets.changed(c, facts(app("a", snapshot(listOf(one), FindingsDiff("r", emptySet(), 2))), app("b", snapshot(listOf(one), FindingsDiff("r", emptySet(), null)))))
        assertEquals("0 new", unknown.title)
        assertTrue(unknown.body.startsWith("Resolved: not known"))
    }

    @Test
    fun `audits lead with what was running, dated by when that was seen`() {
        val t = app("ferry", snapshot(emptyList())).copy(display = RunDisplay.RUNNING, latestRun = run("in_progress"))
        val first = WidgetFacts.of(ui(t, app("tide", snapshot(emptyList())).copy(display = RunDisplay.QUEUED), app("map", snapshot(emptyList())).copy(display = RunDisplay.COMPLETE)), now)
        assertEquals(now - 5_000, first.apps[0].runAt)
        val f = AssayWidgets.audits(c, first, 7, false)
        assertEquals("1 running", f.title)
        assertEquals(listOf("1 waiting", "1 complete"), f.rows.map { it.title })
        // Unchanged: the old time stays. Changed: the time of the change.
        assertEquals(now - 5_000, WidgetFacts.of(ui(t), now + 60_000, first).apps[0].runAt)
        assertEquals(now + 60_000, WidgetFacts.of(ui(t.copy(display = RunDisplay.COMPLETE)), now + 60_000, first).apps[0].runAt)
        assertEquals("0 running", AssayWidgets.audits(c, facts(t.copy(display = RunDisplay.FAILED)), 7, false).title)
    }

    @Test
    fun `the stored facts read back, and a damaged file reads as nothing`() {
        val facts = facts(app("ferry", snapshot(listOf(f(1, "SEV1")), FindingsDiff("r", emptySet(), null))), app("ferry", owner = "other"))
        assertEquals(facts, WidgetFacts.decode(JSONObject(facts.encode())))
        assertEquals(listOf("octo/ferry", "other/ferry"), facts.apps.map { it.name })
        assertNull(WidgetFacts.decode(null))
        assertNull(WidgetFacts.decode(JSONObject("{\"version\":2}")))
        assertNull(WidgetFacts.decode(JSONObject(facts.encode().replace("NOT_READY", "READY"))))
        val many = WidgetFacts(List(3) { AppFacts("x$it", WidgetVerdict.UNREAD) }, listOf(NeedFacts(WidgetNeed.NEW, "x1")))
        assertEquals(many, WidgetFacts.decode(JSONObject(many.encode())))
    }

    @Test
    fun `a press opens a screen from the list and nothing else`() {
        fun press(word: String) = Intent(Intent.ACTION_VIEW).putExtra(WidgetKit.EXTRA_OPEN, word)
        WidgetOpen.entries.forEach { assertEquals(it, WidgetOpen.of(press(it.word))) }
        listOf("", "RUNS", "runs:octo/a", "delete", "https://example.com").forEach { assertNull(WidgetOpen.of(press(it))) }
        assertNull(WidgetOpen.of(null))
        assertNull(WidgetOpen.of(Intent(Intent.ACTION_MAIN).putExtra(WidgetKit.EXTRA_OPEN, "runs")))

        val one = ui(app("a", snapshot(emptyList(), FindingsDiff("r", emptySet(), 0)))).copy(modelsOpen = true, overlay = Overlay.Sample())
        val key = one.targets[0].target.key
        assertEquals(key, WidgetOpen.apply(WidgetOpen.RELEASE, one).releaseKey)
        assertEquals(key, WidgetOpen.apply(WidgetOpen.FINDINGS, one).findingsView?.key)
        assertEquals(true, WidgetOpen.apply(WidgetOpen.CHANGES, one).findingsView?.filter?.onlyNew)
        WidgetOpen.entries.map { WidgetOpen.apply(it, one) }.forEach { assertFalse(it.modelsOpen); assertNull(it.overlay); assertEquals(one.targets, it.targets) }
        val two = ui(app("a"), app("b"))
        WidgetOpen.entries.forEach { assertEquals(two, WidgetOpen.apply(it, two)) }
    }

    @Test
    fun `the made-up apps are only in the launcher's list, and their button does nothing`() {
        val sample = AssayWidgets.sample(c)
        assertNull(AssayWidgets.release(c, sample, 0, false).pads.single().tap)
        assertNotNull(AssayWidgets.release(c, sample, 7, false).pads.single().tap)
        assertEquals("Open Assay", AssayWidgets.release(c, AssayWidgets.read(c), 7, false).title)
        assertEquals(listOf("Scan APK", "New audit", "Results"), AssayWidgets.quick(c).pads.map { it.name })
    }
}
