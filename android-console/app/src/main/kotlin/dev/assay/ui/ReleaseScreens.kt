package dev.assay.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.asystemofcells.hyle.cells.HyleCard
import dev.assay.AuditFinding
import dev.assay.Connection
import dev.assay.ConnectionText
import dev.assay.ConsoleUiState
import dev.assay.DemoData
import dev.assay.FindingsLoad
import dev.assay.HistoryEntry
import dev.assay.LoadedAt
import dev.assay.NextStep
import dev.assay.PriceState
import dev.assay.ProStatus
import dev.assay.ReleaseCheckResult
import dev.assay.ReleaseVerdicts
import dev.assay.SampleApp
import dev.assay.TargetState
import dev.assay.TokenGuide
import dev.assay.Verdict

/** How many findings "to review" the release check lists before pointing to the full list. */
private const val REVIEW_PREVIEW = 12

/**
 * The top of the Bench: the release check. One line per app with Ready, Not ready or Not checked (shape and word) and
 * why; a connection problem is shown above it with the one thing to do, and never empties the list.
 */
@Composable
fun ReleaseCheckSection(ui: ConsoleUiState, actions: ConsoleActions, goTo: (Tab) -> Unit) {
    Text("ASSAY", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    VerticalGap(10)
    ScreenTitle("Release check")
    Muted("Before you ship: is there anything in your app that should stop this build? Each app gets one answer, from what the scanners found in its own GitHub Actions.")
    ConnectionNotice(ui, actions, goTo)
    if (ui.targets.isEmpty()) {
        VerticalGap(12)
        Text("No apps yet.", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Muted("Pick an app from GitHub and Assay adds its workflow with one pull request. Or look at a sample first.")
        VerticalGap(10)
        FlowRow2 {
            AssayButton("Pick apps", onClick = { if (ui.tokenSaved) actions.openPicker() else goTo(Tab.SETTINGS) })
            AssayButton("Explore the sample", onClick = actions::openSample, secondary = true)
        }
        return
    }
    val checkable = ui.targets.filter { ui.lockFor(it) == null }
    // A connection notice already carries the one way forward; a second primary button beside it would compete.
    if (ConnectionText.of(noticeConnection(ui)) == null) {
        VerticalGap(10)
        AssayButton(
            if (checkable.size == 1) "Check my app" else "Check all apps",
            onClick = actions::loadFleet,
            enabled = ui.tokenSaved && checkable.isNotEmpty() && checkable.none { it.busy },
        )
    }
    if (ui.targets.any { it.busy }) Muted("Reading results from GitHub…", Modifier.padding(top = 6.dp))
    VerticalGap(6)
    ui.targets.forEach { t ->
        VerticalGap(8)
        ReleaseLine(ui, t, actions, goTo)
    }
    if (!ui.pro.isPro && ui.targets.size > 1) {
        VerticalGap(10)
        Muted("The free version checks one public app. Assay Pro checks all of them, private ones too, and keeps their history.")
        AssayButton("See Assay Pro", onClick = actions::openPro, secondary = true, modifier = Modifier.padding(top = 6.dp))
    }
}

/** One app: its verdict in shape and word, why, when it was read, and the next thing to do. Tap opens the detail. */
@Composable
private fun ReleaseLine(ui: ConsoleUiState, t: TargetState, actions: ConsoleActions, goTo: (Tab) -> Unit) {
    val result = ui.releaseCheck(t)
    HyleCard(onClick = { actions.openReleaseDetail(t.target.key) }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            VerdictChip(result.verdict)
            Text(t.target.repo.slug, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        }
        VerticalGap(6)
        Text(result.reason, style = MaterialTheme.typography.bodyMedium)
        result.runNote?.let { Muted(it, Modifier.padding(top = 4.dp)) }
        Muted(LoadedAt.line(t, ui.connection), Modifier.padding(top = 4.dp))
        // A locked app is not read or run, so an old message about it would only mislead.
        if (ui.lockFor(t) == null) t.message?.let { MessageLine(it.text, it.isError) }
        result.nextStep?.let { step ->
            VerticalGap(8)
            NextStepButton(step, t, actions, goTo, busy = t.busy)
        }
    }
}

@Composable
private fun NextStepButton(step: NextStep, t: TargetState, actions: ConsoleActions, goTo: (Tab) -> Unit, busy: Boolean) {
    val key = t.target.key
    val primary = step == NextStep.RUN_CHECK || step == NextStep.LOAD || step == NextStep.ADD_WORKFLOW || step == NextStep.UPDATE_WORKFLOW
    AssayButton(
        step.label,
        onClick = {
            when (step) {
                NextStep.LOAD, NextStep.RETRY -> actions.loadFindings(key)
                NextStep.CONNECT, NextStep.RECONNECT -> goTo(Tab.SETTINGS)
                NextStep.ADD_WORKFLOW -> actions.proposeWorkflow(key)
                NextStep.UPDATE_WORKFLOW -> actions.updateWorkflow(key)
                NextStep.RUN_CHECK -> actions.runReleaseCheck(key)
                NextStep.UPGRADE -> actions.openPro()
            }
        },
        enabled = !busy,
        secondary = !primary,
    )
}

/**
 * A connection problem, above the release check: what happened in plain words and one way forward. A rejected or
 * missing token gets the reconnect steps right here, so it is one tap to a new token and one to save it.
 */
@Composable
private fun ConnectionNotice(ui: ConsoleUiState, actions: ConsoleActions, goTo: (Tab) -> Unit) {
    val connection = noticeConnection(ui)
    val problem = ConnectionText.of(connection) ?: return
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .border(1.5.dp, MaterialTheme.colorScheme.onSurface, shape)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlyphMark(if (connection is Connection.Offline || connection is Connection.GitHubDown) Glyph.CIRCLE_DASHED else Glyph.CROSS, MaterialTheme.colorScheme.onSurface)
            Text(problem.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        }
        VerticalGap(4)
        Text(problem.body, style = MaterialTheme.typography.bodyMedium)
        VerticalGap(8)
        when (problem.action) {
            NextStep.CONNECT, NextStep.RECONNECT -> ReconnectPanel(ui, actions)
            else -> AssayButton(problem.action.label, onClick = actions::loadFleet, enabled = ui.targets.none { it.busy })
        }
        if (connection is Connection.MissingPermission) {
            AssayButton("Open Settings", onClick = { goTo(Tab.SETTINGS) }, secondary = true, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

private fun noticeConnection(ui: ConsoleUiState): Connection =
    if (!ui.tokenSaved && ui.targets.isNotEmpty()) Connection.NoToken else ui.connection

/** Make a new token (pre-filled form on GitHub), paste it, save it. The token is never kept in saved UI state. */
@Composable
private fun ReconnectPanel(ui: ConsoleUiState, actions: ConsoleActions) {
    AssayButton("Create token on GitHub", onClick = { actions.openUrl(TokenGuide.PREFILLED_URL) })
    Muted("Opens GitHub's form with every permission Assay needs already chosen.", Modifier.padding(top = 4.dp))
    // Deliberately `remember`, not `rememberSaveable`: a token must never reach the saved-state bundle.
    var token by remember { mutableStateOf("") }
    OutlinedTextField(
        value = token,
        onValueChange = { token = it },
        label = { Text("Paste the new token") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    VerticalGap(8)
    AssayButton(
        "Save and check",
        onClick = { if (actions.saveToken(token)) { token = ""; actions.verifyToken() } },
        enabled = token.isNotBlank(),
    )
    if (ui.account != null) Muted("Signed in as ${ui.account}.", Modifier.padding(top = 4.dp))
}

/** One app's release check in full: blocking first, then to review, accepted risks, what was not checked, history. */
@Composable
fun ReleaseDetailScreen(ui: ConsoleUiState, t: TargetState, actions: ConsoleActions) {
    val result = ui.releaseCheck(t)
    val key = t.target.key
    AssayButton("Back", onClick = { actions.closeReleaseDetail() }, secondary = true)
    VerticalGap(8)
    ScreenTitle(t.target.repo.slug)
    VerdictChip(result.verdict)
    VerticalGap(8)
    Text(result.reason, style = MaterialTheme.typography.bodyLarge)
    result.runNote?.let { Muted(it, Modifier.padding(top = 4.dp)) }
    Muted(LoadedAt.line(t, ui.connection), Modifier.padding(top = 4.dp))
    result.runId?.let { Mono("run $it · commit ${result.sourceCommit.orEmpty().take(7)} · finished ${result.finishedAt.orEmpty()}", Modifier.padding(top = 4.dp)) }
    t.message?.let { m ->
        MessageLine(m.text, m.isError)
        m.url?.let { url -> AssayButton("Open in GitHub", onClick = { actions.openUrl(url) }, secondary = true) }
    }
    VerticalGap(10)
    val locked = ui.lockFor(t) != null
    FlowRow2 {
        if (locked) {
            AssayButton("Unlock with Pro", onClick = actions::openPro)
        } else {
            AssayButton("Check again", onClick = { actions.loadFindings(key) }, enabled = !t.busy && ui.tokenSaved)
            AssayButton("Run a release check", onClick = { actions.runReleaseCheck(key) }, enabled = !t.busy && ui.tokenSaved, secondary = true)
        }
        t.latestRun?.let { run -> AssayButton("Open run #${run.runNumber}", onClick = { actions.openUrl(run.htmlUrl) }, secondary = true) }
    }
    if (t.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))
    if (result.nextStep == NextStep.ADD_WORKFLOW) {
        AssayButton("Add the workflow", onClick = { actions.proposeWorkflow(key) }, enabled = !t.busy, modifier = Modifier.padding(top = 8.dp))
    }
    Muted(
        "A release check runs Gitleaks, Semgrep and OSV-Scanner on the source and MobSF on the release APK, in this repository's own GitHub Actions. It takes about ten minutes; then tap Check again.",
        Modifier.padding(top = 8.dp),
    )
    val snapshotReady = t.findings is FindingsLoad.Ready
    ReleaseBody(
        result,
        onOpenFinding = if (snapshotReady) { fp -> actions.openReleaseFinding(key, fp) } else null,
        onAllFindings = if (snapshotReady) { { actions.openFindings(key) } } else null,
    )
    HistorySection(ui, t, actions)
}

/** The parts of a verdict, shared by a real app and the sample. [onOpenFinding] is null where findings cannot be opened. */
@Composable
private fun ReleaseBody(result: ReleaseCheckResult, onOpenFinding: ((String) -> Unit)?, onAllFindings: (() -> Unit)?) {
    result.riskFileProblem?.let { MessageLine("The repository's accepted-risk file was ignored by the engine, so no acceptance counts: $it", true) }

    SectionTitle("Blocking (${result.blocking.size})")
    if (result.blocking.isEmpty()) {
        Muted(
            when (result.verdict) {
                Verdict.READY -> "Nothing blocks this release."
                else -> if (result.runId == null) "Nothing has been read yet." else "No SEV1 or SEV2 finding is open."
            },
        )
    } else {
        Muted("SEV1 and SEV2 findings without a live acceptance. Each one stops the release until it is fixed or, if it is not a secret, accepted for a while with a reason.")
        result.blocking.forEach { FindingItem(it, onOpenFinding) }
    }

    SectionTitle("To review (${result.toReview.size})")
    if (result.toReview.isEmpty()) {
        Muted("No SEV3 or SEV4 findings.")
    } else {
        Muted("Worth a look; they never block a release.")
        result.toReview.take(REVIEW_PREVIEW).forEach { FindingItem(it, onOpenFinding) }
        if (result.toReview.size > REVIEW_PREVIEW && onAllFindings != null) {
            AssayButton("All ${result.toReview.size} in Findings", onClick = onAllFindings, secondary = true, modifier = Modifier.padding(top = 6.dp))
        }
    }

    SectionTitle("Accepted risks (${result.accepted.size})")
    if (result.accepted.isEmpty()) {
        Muted("None. To accept one, open a finding and choose Accept this risk: it opens a pull request that records who, why and until when. A secret that matches a provider's key format can never be accepted; rotate it. A low-confidence secret match can be marked not a secret, with a reason.")
    } else {
        Muted("Still reported by the scanner, not blocking until the acceptance expires.")
        result.accepted.forEach { item ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .let { m -> if (onOpenFinding != null) m.clickable(onClickLabel = "Open finding", role = Role.Button) { onOpenFinding(item.finding.fingerprint) } else m }
                    .padding(vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SeverityChip(item.finding.severity)
                    Text(item.finding.ruleId, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                }
                Mono("${item.finding.file}:${item.finding.startLine}", Modifier.padding(top = 4.dp))
                Text(
                    if (item.entry.notASecret) "Marked not a secret by ${item.entry.acceptedBy} on ${item.entry.acceptedAt}, until ${item.entry.expires}."
                    else "Accepted by ${item.entry.acceptedBy} on ${item.entry.acceptedAt}, until ${item.entry.expires}.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                Muted("Why: ${item.entry.reason}")
            }
        }
    }
    if (result.expired > 0) {
        MessageLine("${result.expired} acceptance${if (result.expired == 1) " has" else "s have"} expired, so ${if (result.expired == 1) "that finding counts" else "those findings count"} as open again.", true)
    }

    SectionTitle("Not checked (${result.notChecked.size})")
    if (result.notChecked.isEmpty()) {
        Muted(if (result.runId != null && result.verdict != Verdict.NOT_CHECKED) "Every part of the check ran completely." else "Nothing to list until a check has run.")
    } else {
        Muted("What the engine says it could not check. Until these run, the app cannot be called ready.")
        result.notChecked.forEach { line ->
            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.foundation.layout.Box(Modifier.padding(top = 3.dp)) { GlyphMark(Glyph.HALF_CIRCLE, MaterialTheme.colorScheme.onSurface) }
                Text(line, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** One finding as a line: severity, rule, place, and the engine's release-check notes. Tap opens it. */
@Composable
private fun FindingItem(f: AuditFinding, onOpen: ((String) -> Unit)?) {
    Column(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .let { m -> if (onOpen != null) m.clickable(onClickLabel = "Open finding", role = Role.Button) { onOpen(f.fingerprint) } else m }
            .padding(vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SeverityChip(f.severity)
            Text(f.ruleId, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        }
        Text(f.message, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        Mono("${f.scanner} · ${f.file}:${f.startLine}", Modifier.padding(top = 2.dp))
        if (f.isSecret) {
            Muted(
                if (f.canBeMarkedNotASecret) "A possible secret: rotate it, or open it and mark it not a secret with a reason."
                else "A committed secret: rotate it. It can never be accepted.",
            )
        }
        f.releaseNotes().forEach { Muted(it) }
    }
    Hairline()
}

/** Past checks of this app, newest first. Part of Pro; the free version says so and offers it. */
@Composable
private fun HistorySection(ui: ConsoleUiState, t: TargetState, actions: ConsoleActions) {
    SectionTitle("History")
    if (!ui.pro.isPro) {
        Muted("Every past check of this app, with its answer, is part of Assay Pro.")
        AssayButton("See Assay Pro", onClick = actions::openPro, secondary = true, modifier = Modifier.padding(top = 6.dp))
        return
    }
    val history = t.releaseHistory
    if (history == null) {
        Muted("Reads the last ten checks from GitHub when you tap.")
        AssayButton("Load history", onClick = { actions.loadHistory(t.target.key) }, enabled = !t.busy && ui.tokenSaved, secondary = true, modifier = Modifier.padding(top = 6.dp))
        return
    }
    if (history.isEmpty()) Muted("No past checks were found.")
    history.forEach { HistoryLine(it, actions) }
}

@Composable
private fun HistoryLine(e: HistoryEntry, actions: ConsoleActions) {
    Column(
        Modifier
            .fillMaxWidth()
            .let { m -> if (e.runUrl != null) m.clickable(onClickLabel = "Open run in GitHub", role = Role.Button) { actions.openUrl(e.runUrl) } else m }
            .padding(vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VerdictChip(e.verdict)
            Mono(listOfNotNull(e.at.ifBlank { null }, e.sourceCommit?.take(7)?.let { "commit $it" }, e.runNumber?.let { "run #$it" }).joinToString(" · "))
        }
        Text(e.reason, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
    }
    Hairline()
}

/** The sample release check: made-up apps, said so at the top of every screen. Never evidence. */
@Composable
fun SampleReleaseScreen(selected: String?, actions: ConsoleActions) {
    val apps = DemoData.sampleApps()
    val app = apps.firstOrNull { it.name == selected }
    AssayButton(if (app != null) "Back to the sample" else "Close the sample", onClick = { if (app != null) actions.openSampleApp(null) else actions.closeOverlay() }, secondary = true)
    VerticalGap(8)
    SampleBanner()
    if (app == null) {
        ScreenTitle("Release check")
        Muted("Three made-up apps, one for each answer Assay gives. Tap one to see what it would show for your own app.")
        apps.forEach { sample ->
            VerticalGap(8)
            SampleLine(sample) { actions.openSampleApp(sample.name) }
        }
        SectionTitle("More of the sample")
        Muted("Assay can also propose a fix for a finding, prove it with a test, and wait for your decision.")
        AssayButton("See a proposed fix", onClick = actions::openSampleCandidate, secondary = true, modifier = Modifier.padding(top = 6.dp))
    } else {
        val result = ReleaseVerdicts.of(app.snapshot, SAMPLE_DAY)
        ScreenTitle(app.name)
        VerdictChip(result.verdict)
        VerticalGap(8)
        Text(result.reason, style = MaterialTheme.typography.bodyLarge)
        Muted("Loaded ${app.loadedAt} (sample).", Modifier.padding(top = 4.dp))
        ReleaseBody(result, onOpenFinding = null, onAllFindings = null)
    }
}

@Composable
private fun SampleLine(app: SampleApp, onOpen: () -> Unit) {
    val result = ReleaseVerdicts.of(app.snapshot, SAMPLE_DAY)
    HyleCard(onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            VerdictChip(result.verdict)
            Text(app.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        }
        VerticalGap(6)
        Text(result.reason, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SampleBanner() {
    Row(
        Modifier.fillMaxWidth().drawDashedOutline(MaterialTheme.colorScheme.onSurface).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GlyphMark(Glyph.CIRCLE_DASHED, MaterialTheme.colorScheme.onSurface)
        Text("SAMPLE: made-up apps and findings, not evidence about anything real.", style = MaterialTheme.typography.labelLarge)
    }
    VerticalGap(12)
}

/** Assay Pro: what it adds, Google Play's own price, and buying or restoring it. No subscription, no server. */
@Composable
fun ProScreen(ui: ConsoleUiState, actions: ConsoleActions) {
    val pro = ui.pro
    AssayButton("Back", onClick = actions::closePro, secondary = true)
    VerticalGap(8)
    Text("ASSAY PRO", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    VerticalGap(10)
    ScreenTitle("Check every app before it ships")
    Muted("One purchase through Google Play. No subscription, no account and no server of ours.")

    SectionTitle("Your status")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlyphMark(
            when (pro.status) {
                ProStatus.PRO -> Glyph.CHECK_CIRCLE
                ProStatus.PENDING -> Glyph.CLOCK
                ProStatus.FREE -> Glyph.CIRCLE_OUTLINE
            },
            MaterialTheme.colorScheme.onSurface,
        )
        Text(
            when (pro.status) {
                ProStatus.PRO -> "Pro is unlocked"
                ProStatus.PENDING -> "Purchase pending"
                ProStatus.FREE -> "Free version"
            },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
    Muted(
        when {
            pro.status == ProStatus.PRO && pro.verified -> "Confirmed by Google Play just now."
            pro.status == ProStatus.PRO -> "As Google Play last confirmed it${pro.confirmedAt?.let { " (${LoadedAt.format(it)})" }.orEmpty()}. Assay asks Google Play again each time it starts."
            pro.status == ProStatus.PENDING -> "Google Play has not confirmed the payment yet. Pro unlocks as soon as it does; nothing is unlocked before that."
            else -> "One public app in the release check, the sample, and Scan an APK."
        },
        Modifier.padding(top = 4.dp),
    )
    pro.message?.let { MessageLine(it.text, it.isError) }

    SectionTitle("What Pro adds")
    ProPoint("Every app in the release check", "The free version checks one. Pro checks all of the apps you add.")
    ProPoint("Private repositories", "Check apps whose code is private. They run in your own GitHub Actions, as before.")
    ProPoint("History", "Every past check of each app with its answer, so you can see when something started blocking.")
    Muted("The free version keeps one public app in the release check, the sample and Scan an APK, for as long as you like.", Modifier.padding(top = 8.dp))

    if (pro.status != ProStatus.PRO) {
        SectionTitle("Buy")
        when (val price = pro.price) {
            PriceState.Loading -> Muted(if (pro.billingAvailable == false) "Google Play is not available." else "Asking Google Play for the price…")
            is PriceState.Ready -> Text("${price.formatted}, once", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            is PriceState.Unavailable -> MessageLine("Price unavailable: ${price.reason}", true)
        }
        VerticalGap(8)
        AssayButton(
            if (pro.busy) "Waiting for Google Play…" else "Buy Assay Pro",
            onClick = actions::buyPro,
            enabled = !pro.busy && pro.price is PriceState.Ready && pro.status != ProStatus.PENDING,
        )
        Muted("Google Play shows the price in your currency and takes the payment. Assay never sees your card.", Modifier.padding(top = 6.dp))
    }
    VerticalGap(12)
    AssayButton("Restore purchase", onClick = actions::restorePro, enabled = !pro.busy, secondary = true)
    Muted("Bought it on another phone with the same Google account? Restore asks Google Play again.", Modifier.padding(top = 4.dp))
}

@Composable
private fun ProPoint(title: String, body: String) {
    Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        androidx.compose.foundation.layout.Box(Modifier.padding(top = 3.dp)) { GlyphMark(Glyph.DIAMOND_FILLED, MaterialTheme.colorScheme.onSurface) }
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Muted(body)
        }
    }
}

/** Buttons that wrap to the next line rather than clip. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowRow2(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/** The sample is a fixed picture of 20 Dec 2026, so its answers never change with the calendar. */
private val SAMPLE_DAY: java.time.LocalDate = java.time.LocalDate.of(2026, 12, 20)
