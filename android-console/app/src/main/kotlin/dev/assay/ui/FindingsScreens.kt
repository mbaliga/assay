package dev.assay.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.assay.AcceptDraft
import dev.assay.AuditFinding
import dev.assay.ExplanationState
import dev.assay.ModelChoices
import dev.assay.FindingLinks
import dev.assay.FindingsFilter
import dev.assay.FindingsLoad
import dev.assay.FindingsSnapshot
import dev.assay.FindingsView
import dev.assay.RunDisplay
import dev.assay.TargetState

private const val PAGE = 100

/** Fleet section on Home: one row per repository, worst news first within what is loaded. */
@Composable
fun FleetSection(targets: List<TargetState>, actions: ConsoleActions) {
    SectionTitle("Your repositories")
    if (targets.isEmpty()) {
        Muted("None yet. Open Repos and use Add from GitHub.")
        return
    }
    AssayButton("Refresh all", onClick = { actions.loadFleet() }, enabled = targets.none { it.busy })
    Muted("Reads each repository's published results from GitHub when you tap.", Modifier.padding(top = 4.dp))
    targets.forEachIndexed { index, state ->
        if (index > 0) Hairline()
        FleetRow(state, actions)
    }
}

@Composable
private fun FleetRow(state: TargetState, actions: ConsoleActions) {
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Text(state.target.repo.slug, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        VerticalGap(6)
        StatusChip(state.display)
        val when_ = state.index?.finishedAt ?: state.latestRun?.createdAt
        Muted(if (when_ != null) "Last run: $when_" else "No run read yet.", Modifier.padding(top = 4.dp))
        when (val load = state.findings) {
            is FindingsLoad.Ready -> {
                val snapshot = load.snapshot
                val hidden = state.hidden
                val shown = snapshot.findings.filter { it.fingerprint !in hidden && snapshot.acceptanceFor(it) == null }
                CountsLine(snapshot.countBySeverity(shown))
                val acceptedCount = snapshot.findings.count { snapshot.acceptanceFor(it) != null }
                if (acceptedCount > 0) Muted("$acceptedCount accepted risk${if (acceptedCount == 1) "" else "s"} not counted above")
                ChangeLine(snapshot)
                if (hidden.isNotEmpty()) Muted("${snapshot.findings.count { it.fingerprint in hidden }} hidden on this device")
                if (snapshot.index.completeness != "COMPLETE") {
                    Muted("${snapshot.index.completeness.lowercase().replaceFirstChar { it.uppercase() }} run: counts may be incomplete.", Modifier.padding(top = 4.dp))
                }
            }
            is FindingsLoad.EngineFailed -> MessageLine("Run failed: ${load.index.explanation.orEmpty()}", true)
            is FindingsLoad.Rejected -> MessageLine("Findings were not shown: ${load.reason}", true)
            is FindingsLoad.NoOutput -> Muted(load.reason)
            null -> Muted("Findings not loaded. Tap Open findings.")
        }
        state.message?.let { MessageLine(it.text, it.isError) }
        VerticalGap(8)
        AssayButton("Open findings", onClick = { actions.openFindings(state.target.key); if (state.findings == null) actions.loadFindings(state.target.key) })
        if (state.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CountsLine(counts: Map<String, Int>) {
    FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AuditFinding.SEVERITIES.forEach { sev ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SeverityChip(sev)
                Text("${counts[sev] ?: 0}", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
private fun ChangeLine(snapshot: FindingsSnapshot) {
    val diff = snapshot.diff
    if (diff == null) {
        Muted(snapshot.diffNote.orEmpty(), Modifier.padding(top = 4.dp))
        return
    }
    val resolved = diff.resolvedCount?.let { ", $it resolved" } ?: ", resolved count unavailable (a run was not complete)"
    Text(
        "Since the previous complete run: ${diff.newFingerprints.size} new$resolved",
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(top = 4.dp),
    )
}

/** Findings of one repository, grouped by severity then rule. */
@Composable
fun FindingsListScreen(state: TargetState, view: FindingsView, actions: ConsoleActions) {
    ScreenTitle("Findings")
    Mono(state.target.repo.slug)
    AssayButton("Back", onClick = { actions.closeFindings() }, secondary = true)
    state.message?.let { MessageLine(it.text, it.isError) }
    when (val load = state.findings) {
        null -> {
            Muted("Not loaded yet.")
            AssayButton("Load findings", onClick = { actions.loadFindings(state.target.key) }, enabled = !state.busy)
        }
        is FindingsLoad.NoOutput -> Muted(load.reason)
        is FindingsLoad.Rejected -> {
            MessageLine("These findings failed the integrity or schema checks and are not shown.", true)
            Muted(load.reason)
        }
        is FindingsLoad.EngineFailed -> {
            MessageLine("The audit run failed. The engine reported:", true)
            Muted(load.index.explanation.orEmpty())
            Mono("run ${load.index.runId} · ${load.index.finishedAt}")
        }
        is FindingsLoad.Ready -> ReadyList(state, load.snapshot, view, actions)
    }
    if (state.findings != null) {
        VerticalGap(8)
        AssayButton("Reload", onClick = { actions.loadFindings(state.target.key) }, enabled = !state.busy, secondary = true)
    }
    if (state.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadyList(state: TargetState, snapshot: FindingsSnapshot, view: FindingsView, actions: ConsoleActions) {
    val index = snapshot.index
    Mono("run ${index.runId} · ${index.completeness} · ${index.finishedAt}")
    if (index.completeness != "COMPLETE") {
        MessageLine("Partial run. ${index.explanation.orEmpty()} Findings from scanners that did not finish are missing.", true)
    }
    val hidden = state.hidden
    val filter = view.filter
    val base = snapshot.findings.filter { f ->
        (filter.scanner == null || f.scanner == filter.scanner) && (!filter.onlyNew || snapshot.isNew(f))
    }
    val visible = base.filter { (filter.showHidden || it.fingerprint !in hidden) && (!filter.hideAccepted || snapshot.acceptanceFor(it) == null) }
    val hiddenCount = snapshot.findings.count { it.fingerprint in hidden }
    val acceptedCount = snapshot.findings.count { snapshot.acceptanceFor(it) != null }
    snapshot.risk.error?.let { MessageLine("The repository's accepted-risk file was ignored by the engine: $it", true) }

    CountsLine(
        snapshot.countBySeverity(
            snapshot.findings.filter { it.fingerprint !in hidden && (!filter.hideAccepted || snapshot.acceptanceFor(it) == null) },
        ),
    )
    ChangeLine(snapshot)
    VerticalGap(8)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(selected = filter.scanner == null, onClick = { actions.setFindingsScanner(null) }, label = "All scanners")
        AuditFinding.SCANNERS.forEach { name ->
            ChoiceChip(selected = filter.scanner == name, onClick = { actions.setFindingsScanner(name) }, label = name)
        }
    }
    LabeledSwitch(
        checked = filter.onlyNew,
        onCheckedChange = { actions.setOnlyNew(it) },
        label = if (snapshot.diff != null) "Only new since the previous complete run" else "New since last run: unavailable",
        modifier = Modifier.padding(top = 8.dp),
        enabled = snapshot.diff != null,
    )
    LabeledSwitch(filter.showHidden, { actions.setShowHidden(it) }, "Show the $hiddenCount hidden on this device")
    if (acceptedCount > 0) {
        LabeledSwitch(!filter.hideAccepted, { actions.setHideAccepted(!it) }, "Show the $acceptedCount accepted risk${if (acceptedCount == 1) "" else "s"}")
    }

    SectionTitle("${visible.size} finding${if (visible.size == 1) "" else "s"}")
    if (visible.isEmpty()) {
        Muted(
            if (snapshot.findings.isEmpty()) "The engine reported no findings for this run."
            else "No finding matches these filters.",
        )
    }
    var limit by rememberSaveable(state.target.key) { mutableStateOf(PAGE) }
    var shown = 0
    for (severity in AuditFinding.SEVERITIES) {
        val ofSeverity = visible.filter { it.severity == severity }
        if (ofSeverity.isEmpty() || shown >= limit) continue
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
            SeverityChip(severity)
            Text("${ofSeverity.size}", style = MaterialTheme.typography.titleSmall)
        }
        for ((rule, items) in ofSeverity.groupBy { it.ruleId }.toSortedMap()) {
            if (shown >= limit) break
            Text(rule, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            for (finding in items) {
                if (shown >= limit) break
                FindingRow(
                    finding, isNew = snapshot.isNew(finding), isHidden = finding.fingerprint in hidden,
                    acceptedUntil = snapshot.acceptanceFor(finding)?.expires,
                ) { actions.openFinding(finding.fingerprint) }
                shown++
            }
        }
    }
    if (shown < visible.size) {
        VerticalGap(8)
        AssayButton("Show more (${visible.size - shown} left)", onClick = { limit += PAGE }, secondary = true)
    }
}

@Composable
private fun FindingRow(finding: AuditFinding, isNew: Boolean, isHidden: Boolean, acceptedUntil: String?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Open finding", role = Role.Button, onClick = onClick).padding(vertical = 8.dp)) {
        Mono("${finding.file}:${finding.startLine}")
        Muted(
            buildList {
                add(finding.scanner)
                if (isNew) add("NEW since last run")
                if (isHidden) add("hidden on this device")
                if (acceptedUntil != null) add("ACCEPTED RISK until $acceptedUntil")
            }.joinToString(" · "),
        )
    }
}

/** One finding in full. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FindingDetailScreen(
    state: TargetState,
    snapshot: FindingsSnapshot,
    finding: AuditFinding,
    view: FindingsView,
    modelProvider: String,
    actions: ConsoleActions,
) {
    val repo = state.target.repo
    ScreenTitle("Finding")
    if (view.fromRelease) {
        AssayButton("Back to release check", onClick = { actions.closeFindings() }, secondary = true)
    } else {
        AssayButton("Back to list", onClick = { actions.openFinding(null) }, secondary = true)
    }
    SeverityChip(finding.severity)
    VerticalGap(8)
    Field("Scanner", finding.scanner)
    Field("Rule", finding.ruleId)
    Field("Location", "${finding.file}:${finding.startLine}" + if (finding.endLine > finding.startLine) "–${finding.endLine}" else "")
    Field("Message (as redacted by the engine)", finding.message)
    if (finding.snippet.isNotBlank()) Field("Code (as redacted by the engine)", finding.snippet)
    Field(
        "First seen",
        when {
            snapshot.isNew(finding) -> "In this run (${snapshot.index.runId})"
            snapshot.diff != null -> "In or before run ${snapshot.diff.previousRunId}"
            else -> "Unknown: no earlier complete run could be read"
        },
    )
    Field("Audited commit", snapshot.index.sourceCommit)
    val notes = finding.releaseNotes()
    if (notes.isNotEmpty()) Field("Release check", notes.joinToString("\n"))
    snapshot.acceptanceFor(finding)?.let { a ->
        SectionTitle("Accepted risk")
        Text("Accepted by ${a.acceptedBy} on ${a.acceptedAt}, until ${a.expires}.", style = MaterialTheme.typography.bodyLarge)
        Muted("Reason: ${a.reason}", Modifier.padding(top = 4.dp))
        Muted("The finding is still reported by the scanner. The acceptance expires on its own.", Modifier.padding(top = 4.dp))
    }
    snapshot.expiredFor(finding)?.let { a ->
        MessageLine("An acceptance by ${a.acceptedBy} expired on ${a.expires}, so this finding counts as open again.", true)
    }

    view.message?.let {
        MessageLine(it.text, it.isError)
        it.url?.let { url -> AssayButton("Open issue in GitHub", onClick = { actions.openUrl(url) }, secondary = true) }
    }
    VerticalGap(12)
    val isHidden = finding.fingerprint in state.hidden
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (finding.isRepositoryFile) {
            AssayButton("Open on GitHub", onClick = { actions.openUrl(FindingLinks.blob(repo, snapshot.index.sourceCommit, finding)) })
        }
        if (isHidden) {
            AssayButton("Unhide", onClick = { actions.unhideFinding(finding.fingerprint) }, secondary = true)
        } else {
            AssayButton("Hide on this device", onClick = { actions.hideFinding(finding.fingerprint) }, secondary = true)
        }
    }
    if (!finding.isRepositoryFile) Muted("This scanner reports against its own analysis, not a file in the repository.", Modifier.padding(top = 6.dp))
    Muted("Hiding affects only this phone. Assay's results are unchanged.", Modifier.padding(top = 6.dp))
    VerticalGap(8)
    if (!finding.isSecret) ExplanationBlock(finding.fingerprint, view, actions)
    if (finding.isSecret) {
        Muted("Issues are never offered for secret findings, and secret findings are never sent to a model.")
        if (finding.canBeMarkedNotASecret) {
            Muted(
                "This is a low-confidence match: a keyword next to a random-looking value. It blocks the release until you rotate it, " +
                    "or say it is not a secret (a placeholder, a public identifier) with a reason.",
                Modifier.padding(top = 6.dp),
            )
            if (snapshot.acceptanceFor(finding) == null) {
                AssayButton("Mark as not a secret", onClick = { actions.askAccept(finding.fingerprint) }, enabled = !view.busy, secondary = true)
            }
        } else {
            Muted("This matches a provider's own key format. It blocks the release until the key is rotated and removed.", Modifier.padding(top = 6.dp))
        }
        if (view.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AssayButton("Create issue", onClick = { actions.requestIssue(finding.fingerprint) }, enabled = !view.busy, secondary = true)
            if (!finding.isCredential && finding.scanner == "Semgrep") {
                AssayButton("Propose a fix", onClick = { actions.askPropose(finding.fingerprint) }, enabled = !view.busy, secondary = true)
            }
            if (snapshot.acceptanceFor(finding) == null) {
                AssayButton("Accept this risk", onClick = { actions.askAccept(finding.fingerprint) }, enabled = !view.busy, secondary = true)
            }
        }
        if (finding.isCredential) Muted("This finding is about a password or key, so it is never sent to a model for a fix.", Modifier.padding(top = 6.dp))
        if (view.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))
    }

    view.acceptDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { actions.cancelAccept() },
            title = { Text(if (draft.notASecret) "Mark as not a secret?" else "Accept this risk?") },
            text = {
                Column {
                    Text(
                        if (draft.notASecret) {
                            "This opens a pull request on ${state.target.repo.slug} that records, in .assay-accepted-risk.json, that this match is not a secret. " +
                                "It changes nothing until you merge it. If it is a real key, rotate it instead: marking it hides nothing from the scanner, and the mark expires."
                        } else {
                            "This opens a pull request on ${state.target.repo.slug} that records your acceptance in .assay-accepted-risk.json. " +
                                "It changes nothing until you merge it. The scanner still reports the finding; the next audit marks it as accepted, and the acceptance expires."
                        },
                    )
                    VerticalGap(8)
                    OutlinedTextField(
                        value = draft.reason,
                        onValueChange = { actions.setAcceptReason(it) },
                        label = { Text(if (draft.notASecret) "Why is this not a secret? (10 or more characters)" else "Why is this acceptable? (10 or more characters)") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    VerticalGap(8)
                    Text(if (draft.notASecret) "Mark for" else "Accept for", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AcceptDraft.PERIODS.forEach { days ->
                            ChoiceChip(selected = draft.days == days, onClick = { actions.setAcceptDays(days) }, label = "$days days")
                        }
                    }
                }
            },
            confirmButton = { AssayButton("Open pull request", onClick = { actions.confirmAccept() }, enabled = draft.valid && !view.busy) },
            dismissButton = { AssayButton("Cancel", onClick = { actions.cancelAccept() }, secondary = true) },
        )
    }

    if (view.proposeAsk) {
        AlertDialog(
            onDismissRequest = { actions.cancelPropose() },
            title = { Text("Propose a fix?") },
            text = {
                Text(
                    "This sends the finding's rule, file path, line and message, and the content of that file (up to 12,000 characters), to ${ModelChoices.describe(modelProvider)} so it can write a patch and a " +
                        "proving test. It uses the ASSAY_MODEL_KEY secret of ${state.target.repo.slug}. The result is only a proposal: it is tested in " +
                        "isolation, and nothing is applied until you approve it. This feature is new and has not yet been run end to end on a real app, so read the run's logs.",
                )
            },
            confirmButton = { AssayButton("Propose a fix", onClick = { actions.confirmPropose() }, enabled = !view.busy) },
            dismissButton = { AssayButton("Cancel", onClick = { actions.cancelPropose() }, secondary = true) },
        )
    }

    view.issueDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { actions.cancelIssue() },
            title = { Text(if (draft.isPublic) "Create a public issue?" else "Create an issue?") },
            text = {
                Column {
                    Text(
                        if (draft.isPublic) "${repo.slug} is a public repository. This issue will be public: anyone can read it, including the rule, file and line."
                        else "${repo.slug} is a private repository. Everyone with access to it can read this issue.",
                    )
                    VerticalGap(8)
                    Mono(draft.title)
                }
            },
            confirmButton = { AssayButton(if (draft.isPublic) "Create public issue" else "Create issue", onClick = { actions.confirmIssue() }, enabled = !view.busy) },
            dismissButton = { AssayButton("Cancel", onClick = { actions.cancelIssue() }, secondary = true) },
        )
    }
}

/** A label above its value, always fully visible (unlike the collapsible InfoLine). */
@Composable
private fun Field(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/** The AI explanation for a finding, if the audit published one. Always labelled as AI output. */
@Composable
private fun ExplanationBlock(fingerprint: String, view: FindingsView, actions: ConsoleActions) {
    when (val state = view.explanation) {
        ExplanationState.None -> AssayButton("Show AI explanation", onClick = { actions.loadExplanation(fingerprint) }, secondary = true)
        ExplanationState.Loading -> Muted("Loading the explanation…")
        ExplanationState.Missing -> {
            Muted("No AI explanation was published for this finding. Turn on AI in the audit workflow (ai input) to produce them.")
            AssayButton("Check again", onClick = { actions.loadExplanation(fingerprint) }, secondary = true)
        }
        is ExplanationState.Rejected -> MessageLine("Explanation not shown: ${state.reason}", true)
        is ExplanationState.Ready -> {
            val e = state.explanation
            SectionTitle("AI explanation")
            ProvenanceMark(e.kind, "Generated by a ${e.label()}. Not a scanner result.")
            if (e.isCloud) Muted("Cloud model: this text was produced by an outside service when the audit ran.", Modifier.padding(top = 4.dp))
            VerticalGap(6)
            Text(e.text, style = MaterialTheme.typography.bodyLarge)
        }
    }
    VerticalGap(8)
}
