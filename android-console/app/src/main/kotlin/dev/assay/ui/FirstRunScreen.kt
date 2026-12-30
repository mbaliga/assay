package dev.assay.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.assay.ConsoleUiState
import dev.assay.TokenGuide
import dev.assay.Verdict

/**
 * What a fresh install shows instead of the release check: three short screens. What Assay checks before you release;
 * connect GitHub; pick your apps, add the workflow and run the first check. "Explore the sample" and "Scan an APK" stay
 * on every step for people who are not ready to connect, and "Skip for now" always leaves.
 */
@Composable
fun FirstRunScreen(ui: ConsoleUiState, actions: ConsoleActions, initialStep: Int = 0, scroll: ScrollState? = null) {
    var step by rememberSaveable { mutableIntStateOf(initialStep.coerceIn(0, 2)) }
    // Each step starts at its top ("Step n of 3" first), not where the Next button left the page.
    LaunchedEffect(step) { scroll?.scrollTo(0) }
    val connected = ui.tokenSaved
    val hasRepos = ui.targets.isNotEmpty()

    Text("ASSAY", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    VerticalGap(10)
    StepDots(step)
    when (step) {
        0 -> StepWhat()
        1 -> StepConnect(ui, actions)
        else -> StepApps(ui, actions)
    }

    VerticalGap(20)
    FlowRow2 {
        if (step > 0) AssayButton("Back", onClick = { step -= 1 }, secondary = true)
        when (step) {
            0 -> AssayButton("Next: connect GitHub", onClick = { step = 1 })
            1 -> AssayButton("Next: pick your apps", onClick = { step = 2 }, enabled = connected)
            else -> AssayButton("Go to release check", onClick = { actions.finishFirstRun() }, enabled = connected && hasRepos)
        }
    }
    when {
        step == 1 && !connected -> Muted("Save a token first, or skip and come back from Settings.", Modifier.padding(top = 4.dp))
        step == 2 && !hasRepos -> Muted("Pick at least one app first, or skip.", Modifier.padding(top = 4.dp))
    }

    SectionTitle("Not ready to connect?")
    Muted("You can look around first. Neither of these uses GitHub.")
    VerticalGap(8)
    FlowRow2 {
        AssayButton("Explore the sample", onClick = actions::openSample, secondary = true)
        AssayButton("Scan an APK", onClick = actions::pickApk, secondary = true)
    }
    VerticalGap(8)
    AssayButton("Skip for now", onClick = { actions.finishFirstRun() }, secondary = true)
}

/** "Step n of 3", with three marks that say which step this is in shape, not colour. */
@Composable
private fun StepDots(step: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(3) { i ->
            GlyphMark(if (i == step) Glyph.DOT else if (i < step) Glyph.CHECK_CIRCLE else Glyph.CIRCLE_OUTLINE, MaterialTheme.colorScheme.onSurface)
        }
        Text("Step ${step + 1} of 3", style = MaterialTheme.typography.labelLarge)
    }
    VerticalGap(10)
}

@Composable
private fun StepWhat() {
    ScreenTitle("What Assay checks before you release")
    Text(
        "Before you ship a build, Assay answers one question for each of your Android apps: is there anything here that should stop it?",
        style = MaterialTheme.typography.bodyLarge,
    )
    SectionTitle("Four checks, on every release")
    CheckPoint(
        "Committed secrets",
        "API keys, tokens and private keys in the current code (Gitleaks). Every secret found blocks: rotate it. " +
            "Earlier commits are not scanned, so a key removed from the code but still in Git history is not found: rotate any key that was ever committed.",
    )
    CheckPoint("Android release mistakes", "A debuggable or unminified release, cleartext traffic, exported components, risky WebView and TLS code (Semgrep, 49 Android rules for Kotlin, Java and build files).")
    CheckPoint("Vulnerable dependencies", "Known advisories in the libraries your release ships, read from Gradle even without a lockfile (OSV-Scanner). Each one blocks until you update the library or accept it.")
    CheckPoint("The release APK itself", "What the built app really contains and asks for (MobSF), on a release build signed with a throwaway key. One APK per app: an app that ships two (free and paid flavours, a Wear OS app) reads Not checked.")
    SectionTitle("One answer per app")
    VerdictLine(Verdict.READY, "All four scanners ran and nothing blocks the release.")
    VerdictLine(Verdict.NOT_READY, "Something serious is open (SEV1 or SEV2). Fix it, or accept it for a while with a reason.")
    VerdictLine(Verdict.NOT_CHECKED, "Part of the check could not run, so Assay will not call the app ready.")
    VerticalGap(10)
    Muted("It all runs in your repository's own GitHub Actions, on GitHub's runners. Your code never comes to this phone or to a server of ours; the phone reads the results.")
}

@Composable
private fun CheckPoint(title: String, body: String) {
    Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.padding(top = 3.dp)) { GlyphMark(Glyph.DIAMOND_OUTLINE, MaterialTheme.colorScheme.onSurface) }
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Muted(body)
        }
    }
}

@Composable
private fun VerdictLine(verdict: Verdict, text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        VerdictChip(verdict)
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun StepConnect(ui: ConsoleUiState, actions: ConsoleActions) {
    val connected = ui.tokenSaved
    ScreenTitle("Connect GitHub")
    StepState(done = connected)
    Text(
        "Assay reads your apps' results with a fine-grained personal access token. Limit it to the repositories you want checked, with exactly these permissions:",
        style = MaterialTheme.typography.bodyLarge,
    )
    VerticalGap(6)
    TokenGuide.PERMISSIONS.forEach { p ->
        Column(Modifier.padding(vertical = 3.dp)) {
            Text("${p.label}: ${p.access}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            Muted(p.why)
        }
    }
    VerticalGap(8)
    AssayButton("Create token on GitHub", onClick = { actions.openUrl(TokenGuide.PREFILLED_URL) })
    Muted("Opens GitHub's form with the name and these permissions already chosen. It expires in 90 days; Assay says so when GitHub stops accepting it.", Modifier.padding(top = 4.dp))
    // Deliberately `remember`, not `rememberSaveable`: a token must never reach the saved-state bundle.
    var token by remember { mutableStateOf("") }
    OutlinedTextField(
        value = token,
        onValueChange = { token = it },
        label = { Text("Paste the token") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    VerticalGap(8)
    FlowRow2 {
        AssayButton("Save token", onClick = { if (actions.saveToken(token)) token = "" }, enabled = token.isNotBlank())
        AssayButton("Check token", onClick = actions::verifyToken, enabled = connected, secondary = true)
    }
    ui.account?.let { Text("Signed in as $it.", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 6.dp)) }
    ui.banner?.let { MessageLine(it.text, it.isError) }
    Muted("The token is encrypted with a key in the Android Keystore and kept out of backups. It is only ever sent to api.github.com.", Modifier.padding(top = 6.dp))
}

@Composable
private fun StepApps(ui: ConsoleUiState, actions: ConsoleActions) {
    val connected = ui.tokenSaved
    val hasRepos = ui.targets.isNotEmpty()
    ScreenTitle("Pick your apps and run the first check")
    StepState(done = if (connected) hasRepos else null)
    Text(
        "Choose apps from your GitHub repositories. Assay opens one pull request in each that adds its workflow (.github/workflows/assay.yml). Review and merge it on GitHub; nothing runs before that.",
        style = MaterialTheme.typography.bodyLarge,
    )
    VerticalGap(8)
    AssayButton("Pick apps", onClick = { actions.openPicker() }, enabled = connected)
    if (!connected) Muted("Connect GitHub in step 2 first.", Modifier.padding(top = 4.dp))
    Muted(
        if (ui.pro.isPro) "Assay Pro: every app, private ones too."
        else "The free version checks one public app. Assay Pro checks all of them, private ones too.",
        Modifier.padding(top = 4.dp),
    )
    if (hasRepos) {
        SectionTitle("After the merge: the first check")
        Muted("Once the pull request is merged, start a release check. It takes about ten minutes in GitHub Actions; the release check then shows the answer.")
        ui.targets.forEach { t ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(t.target.repo.slug, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                VerticalGap(6)
                AssayButton("Run the first check", onClick = { actions.runReleaseCheck(t.target.key) }, enabled = !t.busy, secondary = true)
                if (t.busy) Muted("Working with GitHub…", Modifier.padding(top = 4.dp))
                t.message?.let { m ->
                    MessageLine(m.text, m.isError)
                    m.url?.let { url -> AssayButton("Open in GitHub", onClick = { actions.openUrl(url) }, secondary = true) }
                }
            }
            Hairline()
        }
    }
}

/** Done or To do, in a mark and a word. Null: the step has no state yet. */
@Composable
private fun StepState(done: Boolean?) {
    if (done == null) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
        GlyphMark(if (done) Glyph.CHECK_CIRCLE else Glyph.CIRCLE_DASHED, MaterialTheme.colorScheme.onSurface)
        Text(if (done) "Done" else "To do", style = MaterialTheme.typography.labelLarge)
    }
}
