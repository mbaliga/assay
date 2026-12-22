package dev.assay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.assay.ConsoleUiState
import dev.assay.ContactableHosts
import dev.assay.ModelChoices
import dev.assay.ScannerPins
import dev.assay.ThemeChoice
import dev.assay.TokenGuide

/**
 * The south room. Each concern is its own cell: a heading, what is true now in words, and the one control that
 * changes it. Nothing here is a wall of toggles, and nothing here calls the network except the buttons that say GitHub.
 */
@Composable
fun SettingsScreen(ui: ConsoleUiState, actions: ConsoleActions) {
    ScreenTitle("Settings")
    Muted("Seven cells: Assay Pro, GitHub, Models, Runner, Scanner policy, Appearance and About.")
    ProCell(ui, actions)
    GithubCell(ui, actions)
    ModelsCell(ui, actions)
    RunnerCell()
    ScannerPolicyCell()
    AppearanceCell(ui, actions)
    AboutCell(ui, actions)
}

@Composable
private fun GithubCell(ui: ConsoleUiState, actions: ConsoleActions) {
    SectionTitle("GitHub")
    Muted(
        when {
            ui.account != null -> "Signed in as ${ui.account}. Your decisions are recorded as human:${ui.account}; that is your identity in the ledger, and the workflow takes it from GitHub, not from this app."
            ui.tokenSaved -> "A token is saved on this device. Tap Check token to confirm it works."
            else -> "No token saved. Without one the console works offline: quick check and snapshots only."
        },
    )
    // Deliberately `remember`, not `rememberSaveable`: a token must never be written into the
    // saved-instance-state bundle, only into the Keystore-backed store.
    var token by remember { mutableStateOf("") }
    VerticalGap(10)
    OutlinedTextField(
        value = token,
        onValueChange = { token = it },
        label = { Text("Fine-grained personal access token") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    VerticalGap(10)
    FlowRow2 {
        AssayButton("Save token", onClick = { if (actions.saveToken(token)) token = "" }, enabled = token.isNotBlank())
        AssayButton("Check token", onClick = actions::verifyToken, enabled = ui.tokenSaved, secondary = true)
        AssayButton("Remove", onClick = actions::clearToken, enabled = ui.tokenSaved, secondary = true)
    }
    VerticalGap(8)
    InfoLine(
        "What the token needs",
        TokenGuide.PERMISSIONS.joinToString("; ") { "${it.label}: ${it.access}" } + ", on the repositories you audit. " +
            "It is encrypted with a key in the Android Keystore, kept out of backups, and sent only to " +
            "api.github.com when you tap a button that says GitHub.",
    )
    AssayButton("Create token on GitHub", onClick = { actions.openUrl(TokenGuide.PREFILLED_URL) }, secondary = true)
    Muted("Opens GitHub's form with every permission above already chosen. Use it to reconnect when GitHub rejects the old token.", Modifier.padding(top = 4.dp))
}

@Composable
private fun ProCell(ui: ConsoleUiState, actions: ConsoleActions) {
    SectionTitle("Assay Pro")
    Muted(
        when (ui.pro.status) {
            dev.assay.ProStatus.PRO -> "Unlocked: every app in the release check, private repositories and history."
            dev.assay.ProStatus.PENDING -> "Purchase pending with Google Play. Pro unlocks when Google Play confirms it."
            dev.assay.ProStatus.FREE -> "Free version: one public app in the release check, the sample and Scan an APK."
        },
    )
    AssayButton(if (ui.pro.isPro) "About Assay Pro" else "See Assay Pro", onClick = actions::openPro, secondary = true, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun ModelsCell(ui: ConsoleUiState, actions: ConsoleActions) {
    SectionTitle("Models")
    Muted("Proposed fixes use ${ModelChoices.title(ui.modelProvider)} (${if (ModelChoices.isCloud(ui.modelProvider)) "cloud, an outside service" else if (ModelChoices.isLocal(ui.modelProvider)) "local" else "test provider"}).")
    AssayButton("Choose a model", onClick = actions::openModels, secondary = true)
}

@Composable
private fun RunnerCell() {
    SectionTitle("Runner")
    Muted("Audits run in your own repository's GitHub Actions, on GitHub-hosted runners by default. Public repositories always use them.")
    InfoLine(
        "Self-hosted runners",
        "A private repository can target a self-hosted runner label; you choose that when you add repositories from GitHub. " +
            "The host's preflight (pinned scanners, workspace permissions, container runtime) is run on that machine by " +
            "runner-preflight.sh, described in docs/RUNNER-OPERATIONS.md. This console does not read those results yet, so it shows no pass or fail for a runner.",
    )
}

@Composable
private fun ScannerPolicyCell() {
    SectionTitle("Scanner policy")
    Muted("Read-only. The engine owns the policy; this shows what the hosted audit installs.")
    ScannerPins.pins.forEach { pin ->
        Field("${pin.tool} ${pin.version}", pin.how + (pin.sha256?.let { ". SHA-256 ${it.take(16)}…" } ?: ""))
    }
    Field("Semgrep rules", "${ScannerPins.DEFAULT_SEMGREP_CONFIG} (the audit's default config path)")
    InfoLine(
        "Severity floor",
        "Some rules carry a minimum severity that a scanner or a model cannot lower. The engine applies it; a model can never change a severity.",
    )
}

@Composable
private fun AppearanceCell(ui: ConsoleUiState, actions: ConsoleActions) {
    SectionTitle("Appearance")
    Muted("Theme. Dark is the primary one. State is never carried by colour alone, in either theme.")
    ThemeChoice.entries.forEach { choice ->
        ChoiceRow(
            label = choice.label,
            description = when (choice) {
                ThemeChoice.DARK -> "Hyle's dark palette."
                ThemeChoice.LIGHT -> "Hyle's light palette, for print and bright rooms."
                ThemeChoice.SYSTEM -> "Switches with the phone's setting."
            },
            selected = ui.appearance.theme == choice,
            onSelect = { actions.setTheme(choice) },
        )
    }
    VerticalGap(8)
    LabeledSwitch(
        checked = ui.appearance.immersive,
        onCheckedChange = actions::setImmersive,
        label = "Immersive mode: hide the compass bar and system bars",
    )
    Muted("Rooms are then reached by swiping (sideways or up and down), Alt with an arrow key, TalkBack actions, or Show controls in the top margin. Back still returns to the Bench.")
    VerticalGap(8)
    LabeledSwitch(
        checked = ui.appearance.haptics,
        onCheckedChange = actions::setHaptics,
        label = "Haptics: a tick when a room settles, a two-step pulse on approve, a low pulse on reject",
    )
    Muted("On in regular mode and off in immersive mode until you choose. The compass bar's own tick comes with Hyle's bar and follows the phone's touch-feedback setting. No sounds: this build has no earcon set.")
    VerticalGap(8)
    Muted("Density: how much room a list line takes. Controls keep their size.")
    dev.assay.Density.entries.forEach { d ->
        ChoiceRow(label = d.label, description = d.blurb, selected = ui.appearance.density == d, onSelect = { actions.setDensity(d) })
    }
    VerticalGap(8)
    Muted("Chart colours: this build has no charts, so there is nothing to colour. Severity is a shape and a word everywhere.")
    VerticalGap(8)
    Muted("Guidance: how much a candidate's proof view shows. You can change it any time.")
    dev.assay.Guidance.entries.forEach { g ->
        ChoiceRow(label = g.label, description = g.blurb, selected = ui.appearance.guidance == g, onSelect = { actions.setGuidance(g) })
    }
}

@Composable
private fun AboutCell(ui: ConsoleUiState, actions: ConsoleActions) {
    SectionTitle("About")
    Field("Version", ui.appVersion.ifBlank { "unknown" })
    Field("Licence", "Apache License 2.0")
    Field("Telemetry", "None. No analytics, no crash reporting to anyone, no background network activity.")
    InfoLine(
        "Hosts this app can contact",
        ContactableHosts.all.joinToString("; ") { "${it.host}: ${it.why}" } +
            ". It never contacts a model provider: the model is called by your repository's runner.",
    )
}

@Composable
private fun Field(label: String, value: String) {
    androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = androidx.compose.material3.MaterialTheme.typography.bodyLarge)
    }
}
