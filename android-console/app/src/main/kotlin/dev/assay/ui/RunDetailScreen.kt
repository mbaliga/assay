package dev.assay.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.assay.FindingsLoad
import dev.assay.TargetState

/**
 * One run, read from what the console already has: the Actions run and the ratified index. Scanner exit codes and
 * per-scanner status live in the internal bus, which is deliberately not part of the external contract, so this screen
 * does not show them; it shows the files the index lists (with digests) and, when findings are loaded, findings per scanner.
 */
@Composable
fun RunDetailScreen(state: TargetState, actions: ConsoleActions) {
    val repo = state.target.repo
    val index = state.index
    ScreenTitle("Run")
    Mono(repo.slug)
    TextButton(onClick = { actions.closeRunDetail() }) { Text("Back to runs") }
    StatusChip(state.display)
    VerticalGap(6)
    state.latestRun?.let { run ->
        Field("Actions run", "#${run.runNumber}, started ${run.createdAt}")
        TextButton(onClick = { actions.openUrl(run.htmlUrl) }) { Text("Open run in GitHub") }
    }
    if (index == null) {
        Muted(
            if (state.latestRun == null) "No run has been read yet. Open Runs and tap Refresh."
            else "No ratified index was read for this run, so nothing about its output is claimed. Tap Refresh in Runs.",
        )
    } else {
        SectionTitle("What the audit published")
        Field("Completeness", index.completeness + (index.explanation?.let { ": $it" } ?: ""))
        Field("Source commit", index.sourceCommit)
        Field("Run id", index.runId)
        index.startedAt?.let { Field("Started", it) }
        Field("Finished", index.finishedAt)
        if (index.toolName != null) Field("Tool", index.toolName + (index.toolVersion?.let { " $it" } ?: ""))
        Field("Findings", "${index.findingCount}")
        Field("Proving tests", "${index.provingTestCount}")

        SectionTitle("Files and digests")
        if (index.files.isEmpty()) Muted("The index lists no finding files for this run.")
        index.files.forEach { f ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Mono(f.path)
                Mono("${f.count} finding${if (f.count == 1) "" else "s"} · sha256 ${f.sha256}")
            }
        }
    }

    val snapshot = (state.findings as? FindingsLoad.Ready)?.snapshot
    SectionTitle("By scanner")
    if (snapshot == null) {
        Muted("Load this repository's findings to count them by scanner.")
        OutlinedButton(onClick = { actions.openFindings(state.target.key); actions.loadFindings(state.target.key) }) { Text("Open findings") }
    } else {
        snapshot.findings.groupingBy { it.scanner }.eachCount().toSortedMap().forEach { (scanner, count) ->
            Field(scanner, "$count finding${if (count == 1) "" else "s"}")
        }
        if (snapshot.findings.isEmpty()) Muted("No findings in this run.")
    }
    Muted(
        "Whether each scanner ran, and its exit code, are internal to the audit and not part of the published contract, so they are not shown here.",
        Modifier.padding(top = 6.dp),
    )

    SectionTitle("Hand-off")
    Muted("Open in Fonebrew Audit: choose ${repo.slug}, then Check branch “${state.target.outputBranch}”.")
}

@Composable
private fun Field(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
