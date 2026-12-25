package dev.assay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.assay.FleetOutcome
import dev.assay.FleetResult
import dev.assay.PickerState
import dev.assay.RepoSummary

/** "Add from GitHub": pick repositories from the signed-in account and open one pull request each. */
@Composable
fun AddFromGitHubScreen(picker: PickerState, actions: ConsoleActions, pro: Boolean = true) {
    ScreenTitle("Add from GitHub")
    Muted("Assay opens one pull request per repository that adds its audit workflow. Nothing runs until you merge it and tap Run, or the weekly schedule fires.")
    VerticalGap(8)
    AssayButton("Back to Repos", onClick = { actions.closePicker() }, secondary = true)

    picker.message?.let { MessageLine(it.text, it.isError) }

    if (!picker.loaded) {
        Muted("Lists the repositories your token can see. Tap to load.")
        VerticalGap(8)
        AssayButton(if (picker.loading) "Loading…" else "List my repositories", onClick = { actions.loadRepositories(false) }, enabled = !picker.loading)
        return
    }

    OutlinedTextField(
        value = picker.query,
        onValueChange = { actions.setPickerQuery(it) },
        label = { Text("Search loaded repositories") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    VerticalGap(8)
    RunnerChoice(picker, actions)

    SectionTitle("Repositories (${picker.selected.size} selected)")
    if (picker.visible.isEmpty()) {
        Muted(if (picker.items.isEmpty()) "No repositories were returned for this token." else "No loaded repository matches that search.")
    }
    picker.visible.forEachIndexed { index, item ->
        if (index > 0) Hairline()
        PickerRow(item, item.ref.slug in picker.selected, picker.loading, pro) { actions.togglePicked(item.ref.slug) }
    }
    picker.nextPage?.let {
        VerticalGap(8)
        AssayButton(if (picker.loading) "Loading…" else "Load more repositories", onClick = { actions.loadRepositories(true) }, enabled = !picker.loading, secondary = true)
        Muted("Search covers only the repositories loaded so far.", Modifier.padding(top = 4.dp))
    }

    VerticalGap(16)
    AssayButton(if (picker.loading && picker.items.isNotEmpty()) "Working with GitHub…" else "Open pull requests (${picker.selected.size})", onClick = { actions.proposeSelected() }, enabled = picker.selected.isNotEmpty() && !picker.loading)

    picker.results?.let { results ->
        SectionTitle("Results")
        results.forEachIndexed { index, result ->
            if (index > 0) Hairline()
            ResultRow(result, actions)
        }
    }
}

@Composable
private fun RunnerChoice(picker: PickerState, actions: ConsoleActions) {
    Column(Modifier.fillMaxWidth()) {
        LabeledSwitch(
            checked = picker.selfHostedPrivate,
            onCheckedChange = { actions.setSelfHostedPrivate(it, picker.runnerLabel) },
            label = "Private repositories use a self-hosted runner",
        )
        Muted(
            if (picker.selfHostedPrivate) "Private repositories will target the runner label below. Public repositories always use GitHub-hosted runners."
            else "Private repositories use GitHub-hosted runners, which spend your Actions minutes.",
        )
        if (picker.selfHostedPrivate) {
            VerticalGap(6)
            OutlinedTextField(
                value = picker.runnerLabel,
                onValueChange = { actions.setSelfHostedPrivate(true, it) },
                label = { Text("Runner label") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            VerticalGap(6)
            LabeledSwitch(
                checked = picker.ephemeralRunner,
                onCheckedChange = { actions.setEphemeralRunner(it) },
                label = "The runner takes one job and is then destroyed",
            )
            Muted(
                if (picker.ephemeralRunner) "Assay builds the app on it. The runner also needs Docker (or Podman) for the APK check."
                else "Assay won't build your app on a runner that is reused, so the result reads Not checked: the APK and dependencies aren't checked. " +
                    "Turn this on only for a runner that is destroyed after each job.",
            )
        }
    }
}

@Composable
private fun PickerRow(item: RepoSummary, checked: Boolean, busy: Boolean, pro: Boolean, onToggle: () -> Unit) {
    val selectable = PickerState.selectable(item, pro) && !busy
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .toggleable(value = checked, enabled = selectable, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CheckMark(checked = checked, enabled = selectable)
        Column(Modifier.weight(1f)) {
            Text(item.ref.slug, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            val notes = buildList {
                add(if (item.isPrivate) "Private" else "Public")
                add(
                    when (item.hasWorkflow) {
                        true -> "Assay workflow: present"
                        false -> "Assay workflow: missing"
                        null -> "Assay workflow: could not check"
                    },
                )
                if (item.archived) add("Archived: cannot take a pull request")
                else if (!item.canPush) add("No write access")
                else if (item.isPrivate && !pro) add("Private: part of Assay Pro")
            }
            Muted(notes.joinToString(" · "))
        }
    }
}

@Composable
private fun ResultRow(result: FleetResult, actions: ConsoleActions) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(result.repo.slug, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        when (val outcome = result.outcome) {
            is FleetOutcome.Opened -> {
                MessageLine("Pull request opened. Review and merge it in GitHub.", false)
                AssayButton("Open pull request", onClick = { actions.openUrl(outcome.pullRequestUrl) }, secondary = true)
            }
            FleetOutcome.AlreadyPresent -> MessageLine("Already set up: the workflow is on the default branch. Added to your list.", false)
            is FleetOutcome.Failed -> MessageLine("Failed: ${outcome.message}", true)
            is FleetOutcome.NotAttempted -> MessageLine("Not attempted: ${outcome.reason}", true)
        }
    }
}
