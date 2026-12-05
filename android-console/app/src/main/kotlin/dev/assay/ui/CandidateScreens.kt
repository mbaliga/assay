package dev.assay.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.assay.Guidance
import dev.assay.LocalMarks
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.assay.CandidateView
import dev.assay.ConsoleCandidate
import dev.assay.ConsoleSnapshot
import dev.assay.TargetState

/** What each ledger state means, in words. The proof statement is only ever made for proof_passed. */
fun lifecycleMeaning(lifecycle: String): String = when (lifecycle) {
    "detected" -> "A scanner reported the finding. No fix has been proposed."
    "proposed" -> "A fix and a proving test are proposed. They have not been proven yet."
    "proof_passed" -> "Proof passed: the proving test fails on the unfixed code and passes on the fix, run twice each, and the scanner no longer reports the finding. " +
        "This was decided from exit codes by the engine's proof gate, not by a model."
    "proof_failed" -> "The proof did not establish that this fix works. It cannot be approved."
    "approved" -> "A person approved this fix. Nothing has been applied yet."
    "rejected" -> "A person rejected this fix."
    "applied" -> "The fix was applied to the source."
    "stale" -> "The source changed since this candidate was made, so its proof no longer applies."
    "superseded" -> "A newer candidate replaced this one."
    "withdrawn" -> "This candidate was withdrawn."
    else -> "This candidate is no longer relevant."
}

/** What the proof statement says, in words. Only ever shown once the engine's proof gate has passed. */
const val PROOF_STATEMENT = "The proving test fails on the unfixed code and passes on the fix, run twice each, and the scanner no longer reports the finding."

/**
 * One candidate as a proof view. The same facts at three densities, chosen by the Guidance dial: Guide leads with the
 * ladder as a picture and plain words, Work adds what the proof checked and half-opens the diff, Expert leads with the
 * diff and ends with the identifiers.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CandidateDetailScreen(
    state: TargetState,
    snapshot: ConsoleSnapshot,
    candidate: ConsoleCandidate,
    view: CandidateView,
    account: String?,
    actions: ConsoleActions,
    guidance: Guidance = Guidance.GUIDE,
    marks: LocalMarks = LocalMarks(),
    feedback: Feedback = Feedback.None,
) {
    val repo = state.target.repo
    val finding = snapshot.findings.firstOrNull { it.fingerprint == candidate.findingFingerprint }
    ScreenTitle("Candidate")
    Mono(repo.slug)
    TextButton(onClick = { actions.closeCandidate() }) { Text("Back to candidates") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        LifecycleChip(candidate.lifecycle)
        finding?.let { SeverityChip(it.severity) }
    }
    finding?.let { Mono(it.ruleId, Modifier.padding(top = 6.dp)) }
    val bookmarked = candidate.candidateId in marks.bookmarks
    TextButton(onClick = { actions.toggleBookmark(candidate.candidateId) }) {
        Text(if (bookmarked) "Bookmarked on this phone. Tap to remove" else "Bookmark for later (this phone only)")
    }
    VerticalGap(4)

    when (guidance) {
        Guidance.GUIDE -> {
            SectionTitle("Where it stands")
            ProofLadder(candidate.lifecycle)
            VerticalGap(8)
            Text(lifecycleMeaning(candidate.lifecycle), style = MaterialTheme.typography.bodyLarge)
            SectionTitle("What this changes")
            ChangeSummary(view, actions, expanded = false)
        }
        Guidance.WORK -> {
            SectionTitle("Where it stands")
            ProofLadder(candidate.lifecycle)
            VerticalGap(8)
            ProofChecked(candidate.lifecycle)
            SectionTitle("What this changes")
            ChangeSummary(view, actions, expanded = true, firstFiles = 3)
        }
        Guidance.EXPERT -> {
            SectionTitle("What this changes")
            ChangeSummary(view, actions, expanded = true)
            SectionTitle("Proof")
            ProofLadderRow(candidate.lifecycle)
            VerticalGap(8)
            Text(lifecycleMeaning(candidate.lifecycle), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (view.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))

    view.message?.let {
        VerticalGap(8)
        MessageLine(it.text, it.isError)
        it.url?.let { url -> TextButton(onClick = { actions.openUrl(url) }) { Text("Open in GitHub") } }
    }

    SectionTitle("Decision")
    when (candidate.lifecycle) {
        "proof_passed" -> {
            Muted(
                if (account == null) "To decide, first check your token in Settings so the decision can name you."
                else "Your decision is recorded as human:$account on revision ${candidate.revision}. Approving does not apply or merge anything. Hold Approve to confirm it; Reject asks for a reason first.",
            )
            VerticalGap(8)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HoldToConfirmButton("Approve", enabled = !view.busy && account != null, onConfirm = { feedback.confirm(); actions.approveByHold() })
                OutlinedButton(onClick = { actions.askDecision("reject") }, enabled = !view.busy) { Text("Reject") }
            }
        }
        "approved" -> {
            Muted("Open a pull request for the fix branch. It is never merged for you.")
            VerticalGap(8)
            Button(onClick = { actions.openFixPr() }, enabled = !view.busy) { Text("Open pull request") }
        }
        else -> Muted("No decision is available in this state.")
    }
    marks.notes[LocalMarks.noteKey(candidate.candidateId, candidate.revision)]?.let {
        VerticalGap(8)
        Field("Your reason for rejecting (kept on this phone only)", it)
    }
    TextButton(onClick = { actions.openUrl("https://github.com/${repo.slug}/tree/${candidate.fixBranch}") }) { Text("Open the fix branch on GitHub") }

    SectionTitle("Identifiers")
    Field("Candidate", candidate.candidateId)
    Field("Revision", "${candidate.revision} (a decision applies only to the revision you see)")
    if (guidance != Guidance.GUIDE) {
        Field("For finding", candidate.findingFingerprint)
        Field("Fix branch", candidate.fixBranch)
        Field("Human approved", if (candidate.humanApproved) "yes" else "no")
        if (guidance == Guidance.EXPERT) {
            Muted("The proof's attempt digests and the tool lock are in the audit evidence on the output branch; the candidate list the console reads does not carry them.")
        }
    }

    if (view.confirm == "reject") {
        AlertDialog(
            onDismissRequest = { actions.cancelDecision() },
            title = { Text("Why reject this fix?") },
            text = {
                Column {
                    Text(
                        "You are rejecting revision ${candidate.revision} as human:$account. It is recorded in the candidate ledger on ${repo.slug}, and a rejection cannot be undone. " +
                            "Your reason stays on this phone; the ledger records the rejection and who made it.",
                    )
                    VerticalGap(8)
                    OutlinedTextField(
                        value = view.rejectReason,
                        onValueChange = { actions.setRejectReason(it) },
                        label = { Text("Reason (required)") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    VerticalGap(4)
                    Mono(candidate.candidateId)
                }
            },
            confirmButton = { Button(onClick = { feedback.reject(); actions.confirmDecision() }, enabled = !view.busy && view.rejectReason.isNotBlank()) { Text("Reject") } },
            dismissButton = { TextButton(onClick = { actions.cancelDecision() }) { Text("Cancel") } },
        )
    }
}

/** What the proof checked, in words; says nothing about a proof that has not passed. */
@Composable
private fun ProofChecked(lifecycle: String) {
    if (proofPassed(lifecycle)) {
        Field("Before the fix", "The proving test fails, both times it was run.")
        Field("After the fix", "The proving test passes, both times it was run.")
        Field("Scanner", "Replayed on both trees: it no longer reports the finding.")
        Muted("Decided from exit codes by the engine's proof gate, not by a model.")
    } else {
        Muted(lifecycleMeaning(lifecycle))
    }
}

/** The change as a count, the files behind a tap (Guide) or shown (Work, Expert). */
@Composable
private fun ChangeSummary(view: CandidateView, actions: ConsoleActions, expanded: Boolean, firstFiles: Int = Int.MAX_VALUE) {
    val diff = view.diff
    if (diff == null) {
        Muted("Not loaded. Reads the comparison between the audited commit and the fix branch from GitHub when you tap.")
        OutlinedButton(onClick = { actions.loadCandidateDiff() }, enabled = !view.busy) { Text("Load changes") }
        return
    }
    Text("${diff.filesChanged} file${if (diff.filesChanged == 1) "" else "s"} changed, +${diff.additions} −${diff.deletions}", style = MaterialTheme.typography.bodyLarge)
    var open by rememberSaveable { mutableStateOf(expanded) }
    val shown = if (open) diff.files.take(firstFiles) else emptyList()
    shown.forEach { Mono(it, Modifier.padding(top = 2.dp)) }
    if (open && diff.files.size > firstFiles) Muted("…and ${diff.files.size - firstFiles} more. Open the fix branch on GitHub for the full diff.")
    if (!expanded) TextButton(onClick = { open = !open }) { Text(if (open) "Hide the files" else "Show the files") }
    if (diff.truncated) Muted("GitHub lists at most 300 files; there may be more.")
}

@Composable
private fun Field(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * The candidate list in the Candidates room: one entry per candidate, bookmarked ones first. Each says the rule, the
 * severity, the state and how far the proof has got, in words beside a shape. Double-tap bookmarks; the Bookmark
 * button does the same for anyone who cannot double-tap.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CandidateLines(snapshot: ConsoleSnapshot, marks: LocalMarks, onOpen: (String) -> Unit, onBookmark: (String) -> Unit) {
    if (snapshot.candidates.isEmpty()) {
        Muted("No candidates yet. Candidates are fixes proposed for a finding; none are published for this repository. Open Runs and start an audit to produce findings first.")
        return
    }
    val ordered = snapshot.candidates.sortedByDescending { it.candidateId in marks.bookmarks }
    ordered.forEachIndexed { index, candidate ->
        if (index > 0) Hairline()
        val finding = snapshot.findings.firstOrNull { it.fingerprint == candidate.findingFingerprint }
        val bookmarked = candidate.candidateId in marks.bookmarks
        Column(
            Modifier
                .fillMaxWidth()
                .androidx_combinedClickable(
                    onClickLabel = "Open this candidate",
                    onDoubleClickLabel = if (bookmarked) "Remove bookmark" else "Bookmark",
                    onClick = { onOpen(candidate.candidateId) },
                    onDoubleClick = { onBookmark(candidate.candidateId) },
                )
                .lineSwipes(onLeft = { onBookmark(candidate.candidateId) }, onRight = { onOpen(candidate.candidateId) })
                .pinchZoom(true) { if (it == Pinch.IN) onOpen(candidate.candidateId) }
                .padding(vertical = lineGap(12.dp, 5.dp)),
        ) {
            Text(finding?.ruleId ?: candidate.candidateId.take(24), style = MaterialTheme.typography.titleSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            VerticalGap(6)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                finding?.let { SeverityChip(it.severity) }
                LifecycleChip(candidate.lifecycle)
                if (bookmarked) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    GlyphMark(Glyph.DOT, MaterialTheme.colorScheme.onSurface)
                    Text("bookmarked", style = MaterialTheme.typography.labelMedium)
                }
            }
            Muted(
                when {
                    candidate.humanApproved -> "Proof passed, approved by a person"
                    proofPassed(candidate.lifecycle) -> "Proof passed: fails before the fix, passes after"
                    candidate.lifecycle == "proof_failed" -> "Proof did not pass"
                    candidate.lifecycle == "proposed" -> "Proof not yet run"
                    else -> "revision ${candidate.revision}"
                },
                Modifier.padding(top = 4.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onOpen(candidate.candidateId) }) { Text("Review") }
                TextButton(onClick = { onBookmark(candidate.candidateId) }) { Text(if (bookmarked) "Remove bookmark" else "Bookmark") }
            }
        }
    }
}

private fun Modifier.androidx_combinedClickable(
    onClickLabel: String, onDoubleClickLabel: String, onClick: () -> Unit, onDoubleClick: () -> Unit,
): Modifier = this.combinedClickable(
    onClickLabel = onClickLabel, onDoubleClick = onDoubleClick, onClick = onClick, role = androidx.compose.ui.semantics.Role.Button,
)
