package dev.assay.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.assay.ConsoleUiState
import dev.assay.ModelChoices

/**
 * Where AI text comes from, as a shape and a word (never colour alone): on-device is a filled dot, cloud is an
 * outlined diamond (a watched object: an outside service), the test provider is a question mark.
 */
@Composable
fun ProvenanceMark(kind: String, label: String, modifier: Modifier = Modifier) {
    val glyph = when (kind) {
        "LOCAL" -> Glyph.DOT
        "CLOUD" -> Glyph.DIAMOND_OUTLINE
        else -> Glyph.QUESTION
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        GlyphMark(glyph, MaterialTheme.colorScheme.onSurface)
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

private fun kindOf(spec: String) = when {
    ModelChoices.isCloud(spec) -> "CLOUD"
    ModelChoices.isLocal(spec) -> "LOCAL"
    else -> "FAKE"
}

/** Which model "Propose a fix" asks the repository's runner to use, and what each choice means. */
@Composable
fun ModelsScreen(ui: ConsoleUiState, actions: ConsoleActions) {
    ScreenTitle("Models")
    TextButton(onClick = { actions.closeModels() }) { Text("Back to Settings") }
    Muted(
        "Models write explanations and proposed fixes. They run on your repository's GitHub runner when you ask, " +
            "never on this phone. A model never finds a finding, proves a fix or approves one.",
    )

    SectionTitle("Used for “Propose a fix”")
    ModelChoices.ALL.forEachIndexed { index, spec ->
        if (index > 0) Hairline()
        ModelRow(spec, selected = spec == ui.modelProvider) { actions.setModelProvider(spec) }
    }

    SectionTitle("Keys")
    Text(
        "Cloud keys are never entered on this phone. Add the key as an Actions secret named ASSAY_MODEL_KEY on the " +
            "repository. It reaches only the step that calls the model.",
        style = MaterialTheme.typography.bodyLarge,
    )
    val repo = ui.targets.firstOrNull { it.target.key == ui.selectedKey } ?: ui.targets.firstOrNull()
    if (repo != null) {
        OutlinedButton(onClick = { actions.openUrl("https://github.com/${repo.target.repo.slug}/settings/secrets/actions") }) {
            Text("Open secrets for ${repo.target.repo.slug}")
        }
    } else {
        Muted("Add a repository first.")
    }

    SectionTitle("ASOM")
    Text(
        "ASOM is a local model service. Assay points at it from a self-hosted runner that runs ASOM at " +
            "${ModelChoices.ASOM_ADDRESS}: choose ASOM above and set the runner label when you add the repository. " +
            "Nothing leaves that machine. On a GitHub-hosted runner ASOM is not reachable, so the pass is skipped.",
        style = MaterialTheme.typography.bodyLarge,
    )
    Muted("This build does not bundle a model runtime, and the phone does not run models.", Modifier.padding(top = 6.dp))

    SectionTitle("What a model sees")
    Text("For a proposed fix: the rule, the file path, the line, the message with secrets redacted, and the content of that file (up to 12,000 characters).", style = MaterialTheme.typography.bodyLarge)
    VerticalGap(6)
    Text("For an explanation: the same, without the file. Never a secret finding, never the rest of the repository, never your token.", style = MaterialTheme.typography.bodyLarge)

    SectionTitle("How AI text is marked")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ProvenanceMark("LOCAL", "On-device or self-hosted: stays on your machine")
        ProvenanceMark("CLOUD", "Cloud: written by an outside service")
        ProvenanceMark("FAKE", "Test provider: not a real model")
    }
}

@Composable
private fun ModelRow(spec: String, selected: Boolean, onSelect: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .padding(vertical = 4.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .then(if (selected) Modifier.border(1.5.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(ModelChoices.title(spec) + if (selected) " (selected)" else "", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        ProvenanceMark(kindOf(spec), if (kindOf(spec) == "CLOUD") "Cloud, an outside service" else if (kindOf(spec) == "LOCAL") "Local, self-hosted" else "Test provider, not a model", Modifier.padding(top = 4.dp))
        Muted(
            when {
                ModelChoices.isCloud(spec) -> "Sent only to ${ModelChoices.host(spec)}"
                ModelChoices.isLocal(spec) -> "Needs ASOM on your self-hosted runner at ${ModelChoices.host(spec)}"
                else -> "Writes a placeholder patch. Needs no key. Use it to try the pipeline."
            },
            Modifier.padding(top = 2.dp),
        )
    }
}
