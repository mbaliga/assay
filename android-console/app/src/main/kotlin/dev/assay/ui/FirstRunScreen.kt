package dev.assay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.assay.ConsoleUiState
import dev.assay.TokenGuide

/**
 * What a fresh install shows instead of Home: what Assay does, connect GitHub, pick repositories.
 * "Scan an APK" and the sample stay reachable for people who are not ready to connect.
 */
@Composable
fun FirstRunScreen(ui: ConsoleUiState, actions: ConsoleActions) {
    val connected = ui.tokenSaved
    val hasRepos = ui.targets.isNotEmpty()

    Text("ASSAY", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    VerticalGap(10)
    ScreenTitle("Find the glaring security problems in your repos")
    Muted("Three steps. Nothing is sent anywhere until you tap a button that says GitHub.")

    StepTitle(1, "What Assay does", done = null)
    Text(
        "Assay runs four security scanners (Gitleaks, Semgrep, OSV-Scanner and, optionally, MobSF) in your repository's own GitHub Actions. " +
            "The results land on a branch of that repository. You read them here, worst first, and see what changed since the last run.",
        style = MaterialTheme.typography.bodyLarge,
    )
    VerticalGap(6)
    Muted("Your code is scanned on GitHub's runners, not on this phone and not on a server of ours.")

    StepTitle(2, "Connect GitHub", done = connected)
    Text("Use a fine-grained personal access token limited to the repositories you want audited, with exactly these permissions:", style = MaterialTheme.typography.bodyLarge)
    VerticalGap(6)
    TokenGuide.PERMISSIONS.forEach { p ->
        Column(Modifier.padding(vertical = 3.dp)) {
            Text("${p.label}: ${p.access}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            Muted(p.why)
        }
    }
    TextButton(onClick = { actions.openUrl(TokenGuide.PREFILLED_URL) }) { Text("Create the token on GitHub (pre-filled)") }
    // Deliberately `remember`, not `rememberSaveable`: a token must never reach the saved-state bundle.
    var token by remember { mutableStateOf("") }
    OutlinedTextField(
        value = token,
        onValueChange = { token = it },
        label = { Text("Paste the token") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    VerticalGap(8)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { if (actions.saveToken(token)) token = "" }, enabled = token.isNotBlank()) { Text("Save token") }
        OutlinedButton(onClick = actions::verifyToken, enabled = connected) { Text("Check token") }
    }
    ui.account?.let { Text("Signed in as $it.", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 6.dp)) }
    ui.banner?.let { MessageLine(it.text, it.isError) }
    Muted("The token is encrypted with a key in the Android Keystore and kept out of backups.", Modifier.padding(top = 6.dp))

    StepTitle(3, "Pick repositories", done = if (connected) hasRepos else null)
    Text("Choose from your GitHub repositories. Assay opens one pull request per repository that adds its workflow. You review and merge it.", style = MaterialTheme.typography.bodyLarge)
    VerticalGap(8)
    Button(onClick = { actions.openPicker() }, enabled = connected) { Text("Pick repositories") }
    if (!connected) Muted("Connect GitHub in step 2 first.", Modifier.padding(top = 4.dp))
    if (hasRepos) Muted("${ui.targets.size} repositor${if (ui.targets.size == 1) "y" else "ies"} added.", Modifier.padding(top = 4.dp))

    VerticalGap(20)
    Button(onClick = { actions.finishFirstRun() }, enabled = connected && hasRepos) { Text("Go to Home") }
    if (!(connected && hasRepos)) Muted("Available once GitHub is connected and a repository is added.", Modifier.padding(top = 4.dp))

    SectionTitle("Not ready to connect?")
    Muted("You can still look around. Neither of these uses GitHub.")
    VerticalGap(8)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = actions::pickApk) { Text("Scan an APK") }
        OutlinedButton(onClick = actions::openSample) { Text("Explore the sample") }
    }
    TextButton(onClick = { actions.finishFirstRun() }) { Text("Skip this and go to Home") }
}

/** "Step n of 3 · title" with a state mark and word when the step has a state. */
@Composable
private fun StepTitle(number: Int, title: String, done: Boolean?) {
    SectionTitle("Step $number of 3 · $title")
    if (done != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            GlyphMark(if (done) Glyph.CHECK_CIRCLE else Glyph.CIRCLE_DASHED, MaterialTheme.colorScheme.onSurface)
            Text(if (done) "Done" else "To do", style = MaterialTheme.typography.labelLarge)
        }
    }
}
