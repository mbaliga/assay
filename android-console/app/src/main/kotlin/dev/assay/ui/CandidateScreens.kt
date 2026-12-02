package dev.assay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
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

/** One candidate: what it changes, whether it is proven, and the decisions a person may make on it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CandidateDetailScreen(
    state: TargetState,
    snapshot: ConsoleSnapshot,
    candidate: ConsoleCandidate,
    view: CandidateView,
    account: String?,
    actions: ConsoleActions,
) {
    val repo = state.target.repo
    ScreenTitle("Candidate")
    Mono(repo.slug)
    TextButton(onClick = { actions.closeCandidate() }) { Text("Back to candidates") }
    LifecycleChip(candidate.lifecycle)
    VerticalGap(8)
    Text(lifecycleMeaning(candidate.lifecycle), style = MaterialTheme.typography.bodyLarge)
    VerticalGap(8)
    Field("Candidate", candidate.candidateId)
    Field("Revision", "${candidate.revision} (a decision applies only to the revision you see)")
    Field("For finding", candidate.findingFingerprint.take(16))
    Field("Fix branch", candidate.fixBranch)

    SectionTitle("What the fix changes")
    val diff = view.diff
    if (diff == null) {
        Muted("Not loaded. Reads the comparison between the audited commit and the fix branch from GitHub when you tap.")
        OutlinedButton(onClick = { actions.loadCandidateDiff() }, enabled = !view.busy) { Text("Load changes") }
    } else {
        Text("${diff.filesChanged} file${if (diff.filesChanged == 1) "" else "s"} changed, +${diff.additions} −${diff.deletions}", style = MaterialTheme.typography.bodyLarge)
        diff.files.forEach { Mono(it, Modifier.padding(top = 2.dp)) }
        if (diff.truncated) Muted("GitHub lists at most 300 files; there may be more.")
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
                else "Your decision is recorded as human:$account. Approving does not apply or merge anything.",
            )
            VerticalGap(8)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { actions.askDecision("approve") }, enabled = !view.busy) { Text("Approve") }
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
    TextButton(onClick = { actions.openUrl("https://github.com/${repo.slug}/tree/${candidate.fixBranch}") }) { Text("Open the fix branch on GitHub") }

    view.confirm?.let { decision ->
        val approve = decision == "approve"
        AlertDialog(
            onDismissRequest = { actions.cancelDecision() },
            title = { Text(if (approve) "Approve this fix?" else "Reject this fix?") },
            text = {
                Column {
                    Text(
                        (if (approve) "You are approving revision ${candidate.revision} of this candidate as human:$account. " else "You are rejecting revision ${candidate.revision} of this candidate as human:$account. ") +
                            "It is recorded in the candidate ledger on ${repo.slug}. " +
                            if (approve) "Nothing is applied or merged." else "A rejection cannot be undone.",
                    )
                    VerticalGap(8)
                    Mono(candidate.candidateId)
                }
            },
            confirmButton = { Button(onClick = { actions.confirmDecision() }, enabled = !view.busy) { Text(if (approve) "Approve" else "Reject") } },
            dismissButton = { TextButton(onClick = { actions.cancelDecision() }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Field(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
