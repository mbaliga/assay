package dev.assay.widget

import android.app.PendingIntent
import android.content.Context
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.lifecycleScope
import com.asystemofcells.widgetkit.Face
import com.asystemofcells.widgetkit.KitWidget
import com.asystemofcells.widgetkit.Snapshot
import com.asystemofcells.widgetkit.WidgetKit
import com.asystemofcells.widgetkit.WidgetSwitch
import dev.assay.AssayHomeActivity
import dev.assay.AuditFinding
import dev.assay.ConsoleUiState
import dev.assay.R
import dev.assay.RunDisplay
import java.lang.ref.WeakReference
import java.util.Date
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/**
 * Assay's home screen widgets (docs/WIDGETS.md). The console leaves a small file of counts and states whenever what it has
 * read changes, and each widget draws from that file. No timer, no network, no permission: a widget never reads GitHub.
 */
object AssayWidgets {
    const val FILE = "assay"

    private val all = arrayOf(
        ReleaseWidget::class.java, NeedsWidget::class.java, FindingsWidget::class.java,
        ChangedWidget::class.java, AuditsWidget::class.java, QuickWidget::class.java,
    )

    /** Once per process, from the Application: follows the reader's text size and offers live previews (Android 15 and later). */
    fun install(app: Context) {
        WidgetKit.followTextSize(app, *all)
        thread(name = "assay-widgets", isDaemon = true) { WidgetKit.offerPreviews(app, *all) }
    }

    // What this session last said, and whose session it was: a new view model starts again from what is stored.
    private var session = WeakReference<Any>(null)
    private var last: WidgetFacts? = null

    /** Keeps the widgets' file true to [state] while the console is open. Several changes in a row make one write. */
    fun follow(owner: ComponentActivity, session: Any, state: () -> ConsoleUiState) {
        if (this.session.get() !== session) { this.session = WeakReference(session); last = null }
        val app = owner.applicationContext
        owner.lifecycleScope.launch(Dispatchers.Default) {
            snapshotFlow(state).conflate().collect { ui ->
                val facts = WidgetFacts.of(ui, System.currentTimeMillis(), last)
                if (facts != last) {
                    last = facts
                    publish(app, facts)
                }
                delay(300)
            }
        }
    }

    private fun publish(app: Context, facts: WidgetFacts) {
        if (WidgetFacts.decode(Snapshot.read(app, FILE)) == facts) return
        // More apps than the file may hold: say nothing rather than keep an old count.
        if (!Snapshot.write(app, FILE, facts.encode())) Snapshot.forget(app, FILE)
        WidgetKit.refresh(app, *all)
    }

    // ---- what each widget says, from the facts alone ----

    private fun open(c: Context, what: WidgetOpen): PendingIntent = WidgetKit.open(c, AssayHomeActivity::class.java, what.word)

    /** Always with the day: a widget is not redrawn at midnight, and "14:05" alone would read as today. */
    internal fun time(c: Context, at: Long): String = if (at <= 0) "" else c.getString(
        R.string.w_when,
        DateFormat.format(DateFormat.getBestDateTimePattern(c.resources.configuration.locales[0], "dMMM"), Date(at)),
        DateFormat.getTimeFormat(c).format(Date(at)),
    )

    private fun message(c: Context, label: Int, title: Int, body: Int, glyph: Int, open: WidgetOpen) =
        Face().label(c.getString(label)).title(c.getString(title)).body(c.getString(body)).glyph(glyph).tap(open(c, open))

    fun trouble(c: Context): Face = message(c, R.string.app_name, R.string.w_trouble, R.string.w_open_body, R.drawable.w_mark, WidgetOpen.BENCH)

    /** The states every widget shares: nothing stored, no apps, and (where it matters) nothing read. Null when there is something to say. */
    private fun empty(c: Context, facts: WidgetFacts?, label: Int, glyph: Int): Face? = when {
        facts == null -> message(c, label, R.string.w_open, R.string.w_open_body, glyph, WidgetOpen.BENCH)
        facts.apps.isEmpty() -> message(c, label, R.string.w_no_apps, R.string.w_no_apps_body, glyph, WidgetOpen.REPOS)
        else -> null
    }

    private fun unread(c: Context, label: Int, glyph: Int) = message(c, label, R.string.w_unread, R.string.w_unread_body, glyph, WidgetOpen.BENCH)

    /** The control that shows app names on this widget only. They stay hidden until it is pressed. */
    private fun names(c: Context, f: Face, id: Int, shown: Boolean): Face = f.pad(
        Face.Pad(
            if (shown) R.drawable.w_eye_off else R.drawable.w_eye, c.getString(if (shown) R.string.w_hide else R.string.w_show),
            if (id == 0) null else WidgetSwitch.press(c, id, SHOW),
        ),
    )

    internal const val SHOW = "names"

    private fun line(text: String, glyph: Int = 0) = Face.Row(text, "", "", glyph, null)
    private fun line(c: Context, name: String, state: String, glyph: Int) = line(c.getString(R.string.w_pair, name, state), glyph)

    /** The whole widget for a screen reader: every line of it, and whether names were left out. */
    private fun spoken(c: Context, f: Face, hidden: Boolean, note: String = ""): Face = f.says(
        (listOf(f.label, f.title, f.body) + f.rows.map { it.title } + listOf(f.asOf, note, if (hidden) c.getString(R.string.w_hidden_says) else ""))
            .filter { it.isNotEmpty() }.joinToString(". ") { it.removeSuffix(".") },
    )

    fun release(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean): Face {
        empty(c, facts, R.string.w_release_top, R.drawable.w_question)?.let { return it }
        val apps = facts!!.apps
        val read = apps.filter { it.verdict != WidgetVerdict.UNREAD }
        if (read.none { it.readAt > 0 }) return unread(c, R.string.w_release_top, R.drawable.w_question)
        val notReady = apps.filter { it.verdict == WidgetVerdict.NOT_READY }
        val notChecked = apps.filter { it.verdict == WidgetVerdict.NOT_CHECKED || it.verdict == WidgetVerdict.UNREAD }
        val wasReady = apps.filter { it.verdict == WidgetVerdict.WAS_READY }
        val f = Face().label(c.getString(R.string.w_release_top)).asOf(time(c, apps.filter { it.readAt > 0 }.minOf { it.readAt })).tap(open(c, WidgetOpen.RELEASE))
            .glyph(if (notReady.isNotEmpty()) R.drawable.w_cross else if (notChecked.isNotEmpty()) R.drawable.w_question else R.drawable.w_clock)
        val lines = listOfNotNull(
            notReady.size.takeIf { it > 0 }?.let { c.getString(R.string.w_n_not_ready, it) },
            notChecked.size.takeIf { it > 0 }?.let { c.getString(R.string.w_n_not_checked, it) },
            wasReady.size.takeIf { it > 0 }?.let { c.resources.getQuantityString(R.plurals.w_n_were_ready, it, it) },
        )
        if (apps.size == 1) {
            f.title(c.getString(if (notReady.isNotEmpty()) R.string.w_not_ready else if (notChecked.isNotEmpty()) R.string.w_not_checked else R.string.w_was_ready))
            if (!shown) f.body(if (notReady.isNotEmpty()) c.getString(R.string.w_n_blocking, notReady[0].blocking) else c.getString(R.string.w_check_again))
        } else {
            f.title(lines[0])
            if (!shown) lines.drop(1).forEach { f.row(line(it)) }
        }
        if (shown) {
            notReady.forEach { f.row(line(c, it.name, c.getString(R.string.w_n_blocking, it.blocking), R.drawable.w_cross)) }
            notChecked.forEach { f.row(line(c, it.name, c.getString(if (it.verdict == WidgetVerdict.UNREAD) R.string.w_unread else R.string.w_not_checked), R.drawable.w_question)) }
            wasReady.forEach { f.row(line(c, it.name, c.getString(R.string.w_was_ready), R.drawable.w_clock)) }
        }
        return spoken(c, names(c, f, id, shown), !shown, if (wasReady.isEmpty()) "" else c.getString(R.string.w_was_ready_says))
    }

    fun needs(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean): Face {
        empty(c, facts, R.string.w_needs, R.drawable.w_list)?.let { return it }
        val needs = facts!!.needs
        val readAt = facts.apps.map { maxOf(it.readAt, it.runAt) }.filter { it > 0 }
        if (needs.isEmpty()) {
            if (readAt.isEmpty()) return unread(c, R.string.w_needs, R.drawable.w_list)
            return message(c, R.string.w_needs, R.string.w_nothing, R.string.w_nothing_body, R.drawable.w_list, WidgetOpen.BENCH).asOf(time(c, readAt.min()))
        }
        val f = Face().label(c.getString(R.string.w_needs)).title(c.resources.getQuantityString(R.plurals.w_things, needs.size, needs.size))
            .glyph(R.drawable.w_list).asOf(time(c, readAt.minOrNull() ?: 0)).tap(open(c, WidgetOpen.BENCH))
        if (shown) needs.forEach { f.row(line(c, it.name, c.getString(needItem(it.kind)), needGlyph(it.kind))) }
        else WidgetNeed.entries.forEach { kind -> needs.count { it.kind == kind }.let { n -> if (n > 0) f.row(line(c.getString(needCount(kind), n))) } }
        return spoken(c, names(c, f, id, shown), !shown)
    }

    private fun needItem(k: WidgetNeed) = when (k) {
        WidgetNeed.DECIDE -> R.string.w_item_decide
        WidgetNeed.FAILED -> R.string.w_item_failed
        WidgetNeed.PARTIAL -> R.string.w_item_partial
        WidgetNeed.NEW -> R.string.w_item_new
        WidgetNeed.STALE -> R.string.w_item_stale
    }

    private fun needCount(k: WidgetNeed) = when (k) {
        WidgetNeed.DECIDE -> R.string.w_need_decide
        WidgetNeed.FAILED -> R.string.w_need_failed
        WidgetNeed.PARTIAL -> R.string.w_need_partial
        WidgetNeed.NEW -> R.string.w_need_new
        WidgetNeed.STALE -> R.string.w_need_stale
    }

    private fun needGlyph(k: WidgetNeed) = when (k) {
        WidgetNeed.DECIDE -> R.drawable.w_check
        WidgetNeed.FAILED -> R.drawable.w_cross
        WidgetNeed.PARTIAL -> R.drawable.w_half
        WidgetNeed.NEW -> R.drawable.w_diamond
        WidgetNeed.STALE -> R.drawable.w_clock
    }

    /** Counts only: this widget never has a name to hide. */
    fun findings(c: Context, facts: WidgetFacts?): Face {
        empty(c, facts, R.string.w_findings_top, R.drawable.w_diamond)?.let { return it }
        val apps = facts!!.apps
        val counted = apps.filter { it.open != null }
        if (counted.isEmpty()) return unread(c, R.string.w_findings_top, R.drawable.w_diamond)
        val sev = AuditFinding.SEVERITIES.indices.map { i -> counted.sumOf { it.open!![i] } }
        val open = sev.sum()
        val left = apps.size - counted.size
        val missed = if (left > 0) c.resources.getQuantityString(R.plurals.w_not_counted, left, left) else null
        val gaps = listOfNotNull(if (counted.any { !it.complete }) c.getString(R.string.w_part_not_checked) else null, missed)
        val f = Face().label(c.getString(R.string.w_findings_top)).glyph(R.drawable.w_diamond).asOf(time(c, counted.minOf { it.checkedAt })).tap(open(c, WidgetOpen.FINDINGS))
        if (open == 0 && gaps.isNotEmpty()) {
            // "0 open" on its own would claim more than was checked.
            return f.title(c.getString(R.string.w_incomplete)).body(listOfNotNull(c.getString(R.string.w_zero_in_what_ran), missed).joinToString("\n"))
        }
        val each = AuditFinding.SEVERITIES.mapIndexedNotNull { i, name -> if (sev[i] > 0) c.getString(R.string.w_sev, name, sev[i]) else null }.joinToString(", ")
        f.value(open.toString(), c.getString(R.string.w_unit_open)).title(c.getString(R.string.w_n_blocking, counted.sumOf { it.blocking }))
            .body(((if (open == 0) listOf(c.getString(R.string.w_zero_open_body)) else emptyList()) + gaps).joinToString("\n"))
        // The bars are only a picture, so what they show is said in words too.
        if (open > 0) f.art(SeverityArt(sev)).says(listOf(f.label, "${f.value} ${f.unit}", f.title, each, f.body.replace(".\n", ". ").removeSuffix("."), f.asOf).filter { it.isNotEmpty() }.joinToString(". "))
        return f
    }

    /** Counts only, like [findings]. */
    fun changed(c: Context, facts: WidgetFacts?): Face {
        empty(c, facts, R.string.w_changed_top, R.drawable.w_diamond)?.let { return it }
        val apps = facts!!.apps
        if (apps.none { it.open != null }) return unread(c, R.string.w_changed_top, R.drawable.w_diamond)
        val compared = apps.filter { it.fresh != null }
        if (compared.isEmpty()) return message(c, R.string.w_changed_top, R.string.w_no_compare, R.string.w_no_compare_body, R.drawable.w_diamond, WidgetOpen.CHANGES)
        val left = apps.size - compared.size
        val body = listOfNotNull(
            // One unknown makes the sum unknown.
            if (compared.any { it.resolved == null }) c.getString(R.string.w_resolved_unknown) else c.getString(R.string.w_n_resolved, compared.sumOf { it.resolved!! }),
            if (left > 0) c.resources.getQuantityString(R.plurals.w_not_compared, left, left) else null,
        )
        return Face().label(c.getString(R.string.w_changed_top)).title(c.getString(R.string.w_n_new, compared.sumOf { it.fresh!! })).body(body.joinToString("\n"))
            .glyph(R.drawable.w_diamond).asOf(time(c, compared.minOf { it.checkedAt })).tap(open(c, WidgetOpen.CHANGES))
    }

    fun audits(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean): Face {
        empty(c, facts, R.string.w_audits, R.drawable.w_play)?.let { return it }
        val apps = facts!!.apps.filter { it.run != RunDisplay.UNKNOWN }
        if (apps.isEmpty()) return message(c, R.string.w_audits, R.string.w_no_runs, R.string.w_no_runs_body, R.drawable.w_play, WidgetOpen.RUNS)
        val by = RUN_ORDER.map { run -> run to apps.filter { it.run == run } }.filter { it.second.isNotEmpty() }
        // Running first, then waiting; with neither, "0 running" is the news and the finished ones follow.
        val lead = by.first().takeIf { it.first == RunDisplay.RUNNING || it.first == RunDisplay.QUEUED }
        val moving = lead?.second ?: apps
        val f = Face().label(c.getString(R.string.w_audits)).title(c.getString(runCount(lead?.first ?: RunDisplay.RUNNING), lead?.second?.size ?: 0))
            .glyph(if (lead == null) R.drawable.w_clock else runGlyph(lead.first)).asOf(time(c, moving.minOf { it.runAt })).tap(open(c, WidgetOpen.RUNS))
        if (shown) by.forEach { (run, some) -> some.forEach { f.row(line(c, it.name, c.getString(runItem(run)), runGlyph(run))) } }
        else by.filter { it != lead }.forEach { (run, some) -> f.row(line(c.getString(runCount(run), some.size))) }
        return spoken(c, names(c, f, id, shown), !shown, c.getString(R.string.w_runs_says))
    }

    private val RUN_ORDER = listOf(RunDisplay.RUNNING, RunDisplay.QUEUED, RunDisplay.FAILED, RunDisplay.PARTIAL, RunDisplay.UNVERIFIED, RunDisplay.COMPLETE)

    private fun runCount(r: RunDisplay) = when (r) {
        RunDisplay.QUEUED -> R.string.w_run_waiting
        RunDisplay.FAILED -> R.string.w_run_failed
        RunDisplay.PARTIAL -> R.string.w_run_partial
        RunDisplay.COMPLETE -> R.string.w_run_complete
        RunDisplay.UNVERIFIED, RunDisplay.UNKNOWN -> R.string.w_run_unverified
        RunDisplay.RUNNING -> R.string.w_run_running
    }

    private fun runItem(r: RunDisplay) = when (r) {
        RunDisplay.QUEUED -> R.string.w_item_waiting
        RunDisplay.FAILED -> R.string.w_item_run_failed
        RunDisplay.PARTIAL -> R.string.w_item_run_partial
        RunDisplay.COMPLETE -> R.string.w_item_complete
        RunDisplay.UNVERIFIED, RunDisplay.UNKNOWN -> R.string.w_item_unverified
        RunDisplay.RUNNING -> R.string.w_item_running
    }

    private fun runGlyph(r: RunDisplay) = when (r) {
        RunDisplay.QUEUED -> R.drawable.w_wait
        RunDisplay.FAILED -> R.drawable.w_cross
        RunDisplay.PARTIAL -> R.drawable.w_half
        RunDisplay.COMPLETE -> R.drawable.w_check
        RunDisplay.UNVERIFIED, RunDisplay.UNKNOWN -> R.drawable.w_question
        RunDisplay.RUNNING -> R.drawable.w_play
    }

    /** Three ways in. Each only opens a screen. */
    fun quick(c: Context): Face = Face().label(c.getString(R.string.w_quick)).title(c.getString(R.string.app_name)).glyph(R.drawable.w_mark).tap(open(c, WidgetOpen.BENCH))
        .pad(Face.Pad(R.drawable.w_scan, c.getString(R.string.w_scan), true, open(c, WidgetOpen.SCAN)))
        .pad(Face.Pad(R.drawable.w_play, c.getString(R.string.w_new_audit), open(c, WidgetOpen.RUNS)))
        .pad(Face.Pad(R.drawable.w_list, c.getString(R.string.w_results), open(c, WidgetOpen.RELEASE)))

    /** Made-up apps, used only by the launcher's list of widgets. */
    internal fun sample(c: Context): WidgetFacts {
        val n = c.resources.getStringArray(R.array.w_sample_apps)
        val at = 1_797_757_800_000 // 20 Dec 2026
        return WidgetFacts(
            listOf(
                AppFacts(n[0], WidgetVerdict.NOT_READY, 3, listOf(1, 2, 3, 0), true, 2, 1, at, at, RunDisplay.COMPLETE, 1, at),
                AppFacts(n[1], WidgetVerdict.WAS_READY, 0, listOf(0, 0, 1, 2), true, 0, 2, at, at, RunDisplay.RUNNING, 2, at),
                AppFacts(n[2], WidgetVerdict.WAS_READY, 0, listOf(0, 0, 0, 1), true, 1, 0, at, at, RunDisplay.COMPLETE, 3, at),
                AppFacts(n[3], WidgetVerdict.NOT_CHECKED, 0, listOf(0, 0, 1, 0), true, 0, 0, at, at, RunDisplay.QUEUED, 4, at),
            ),
            listOf(NeedFacts(WidgetNeed.DECIDE, n[0]), NeedFacts(WidgetNeed.NEW, n[0]), NeedFacts(WidgetNeed.NEW, n[2])),
        )
    }

    internal fun read(c: Context): WidgetFacts? = WidgetFacts.decode(Snapshot.read(c, FILE))
}

abstract class AssayWidget : KitWidget() {
    /** [id] 0 is the made-up one in the launcher's list. */
    protected abstract fun say(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean): Face
    final override fun face(c: Context, id: Int): Face = say(c, AssayWidgets.read(c), id, WidgetSwitch.on(c, id, AssayWidgets.SHOW))
    final override fun sample(c: Context): Face = say(c, AssayWidgets.sample(c), 0, false)
    final override fun trouble(c: Context): Face = AssayWidgets.trouble(c)
}

class ReleaseWidget : AssayWidget() {
    override fun say(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean) = AssayWidgets.release(c, facts, id, shown)
}

class NeedsWidget : AssayWidget() {
    override fun say(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean) = AssayWidgets.needs(c, facts, id, shown)
}

class FindingsWidget : AssayWidget() {
    override fun say(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean) = AssayWidgets.findings(c, facts)
}

class ChangedWidget : AssayWidget() {
    override fun say(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean) = AssayWidgets.changed(c, facts)
}

class AuditsWidget : AssayWidget() {
    override fun say(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean) = AssayWidgets.audits(c, facts, id, shown)
}

class QuickWidget : AssayWidget() {
    override fun say(c: Context, facts: WidgetFacts?, id: Int, shown: Boolean) = AssayWidgets.quick(c)
}
