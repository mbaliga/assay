package dev.assay

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.asystemofcells.crashrecovery.CrashRecovery
import com.asystemofcells.widgetkit.WidgetKit
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.ConsoleActions
import dev.assay.ui.RoomJump
import dev.assay.ui.Tab
import dev.assay.widget.AssayWidgets
import dev.assay.widget.WidgetOpen
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class AssayHomeActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()

    private val viewModel: ConsoleViewModel by viewModels {
        viewModelFactory {
            initializer {
                val tokens = KeystoreTokenStore(applicationContext)
                ConsoleViewModel(
                    tokens,
                    PreferencesRepoStore(applicationContext),
                    GitHubClient({ tokens.get() }),
                    hiddenStore = PreferencesHiddenStore(applicationContext),
                    onboarding = PreferencesOnboardingStore(applicationContext),
                    modelPrefs = PreferencesModelPrefs(applicationContext),
                    appearanceStore = PreferencesAppearanceStore(applicationContext),
                    marksStore = PreferencesMarksStore(applicationContext),
                    appVersion = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty(),
                    // Kept out of backups (no-backup directory): results are re-read from GitHub on the next tap anyway.
                    resultCache = FileResultCache(java.io.File(noBackupFilesDir, "results")),
                    billing = PlayBillingGateway(applicationContext),
                    proStore = PreferencesProStore(applicationContext),
                )
            }
        }
    }

    private val openApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runLocalAudit(uri)
    }

    private val openSnapshot = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadSnapshot(uri)
    }

    private val actions = object : ConsoleActions {
        override fun pickApk() = openApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
        override fun pickSnapshot() = openSnapshot.launch(arrayOf("application/json", "text/plain"))
        override fun openSample() = viewModel.openSample()
        override fun openSampleApp(app: String?) = viewModel.openSample(app)
        override fun openSampleCandidate() = viewModel.showOverlay(Overlay.Snapshot(DemoData.snapshot(), SnapshotTrust.SAMPLE))
        override fun closeOverlay() = viewModel.showOverlay(null)
        override fun openUrl(url: String) = openGitHubUrl(url)
        override fun shareText(title: String, text: String) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            startActivity(Intent.createChooser(send, title))
        }

        override fun saveToken(token: String): Boolean = viewModel.saveToken(token)
        override fun clearToken() = viewModel.clearToken()
        override fun verifyToken() = viewModel.verifyToken()
        override fun dismissBanner() = viewModel.dismissBanner()

        override fun addTarget(ownerRepo: String, branch: String) = viewModel.addTarget(ownerRepo, branch)
        override fun removeTarget(key: String) = viewModel.removeTarget(key)
        override fun selectTarget(key: String) = viewModel.selectTarget(key)
        override fun checkWorkflow(key: String) = viewModel.checkWorkflow(key)
        override fun proposeWorkflow(key: String) = viewModel.proposeWorkflow(key)
        override fun updateWorkflow(key: String) = viewModel.updateWorkflow(key)
        override fun runAudit(key: String, scanners: String, buildApk: Boolean) = viewModel.runAudit(key, scanners, buildApk)
        override fun refresh(key: String) = viewModel.refresh(key)
        override fun loadCandidates(key: String) = viewModel.loadCandidates(key)

        override fun openPicker() = viewModel.openPicker()
        override fun closePicker() = viewModel.closePicker()
        override fun loadRepositories(more: Boolean) = viewModel.loadRepositories(more)
        override fun setPickerQuery(query: String) = viewModel.setPickerQuery(query)
        override fun togglePicked(slug: String) = viewModel.togglePicked(slug)
        override fun setSelfHostedPrivate(enabled: Boolean, label: String) = viewModel.setSelfHostedPrivate(enabled, label)
        override fun setEphemeralRunner(ephemeral: Boolean) = viewModel.setEphemeralRunner(ephemeral)
        override fun proposeSelected() = viewModel.proposeSelected()

        override fun finishFirstRun() = viewModel.finishFirstRun()
        override fun openFindings(key: String) = viewModel.openFindings(key)
        override fun closeFindings() = viewModel.closeFindings()
        override fun setFindingsScanner(scanner: String?) = viewModel.setFindingsScanner(scanner)
        override fun setOnlyNew(enabled: Boolean) = viewModel.setOnlyNew(enabled)
        override fun setShowHidden(enabled: Boolean) = viewModel.setShowHidden(enabled)
        override fun openFinding(fingerprint: String?) = viewModel.openFinding(fingerprint)
        override fun hideFinding(fingerprint: String) = viewModel.hideFinding(fingerprint)
        override fun unhideFinding(fingerprint: String) = viewModel.unhideFinding(fingerprint)
        override fun loadFindings(key: String) = viewModel.loadFindings(key)
        override fun loadFleet() = viewModel.loadFleet()
        override fun loadExplanation(fingerprint: String) = viewModel.loadExplanation(fingerprint)
        override fun requestIssue(fingerprint: String) = viewModel.requestIssue(fingerprint)
        override fun confirmIssue() = viewModel.confirmIssue()
        override fun cancelIssue() = viewModel.cancelIssue()
        override fun askPropose(fingerprint: String) = viewModel.askPropose(fingerprint)
        override fun cancelPropose() = viewModel.cancelPropose()
        override fun confirmPropose() = viewModel.confirmPropose()
        override fun setModelProvider(spec: String) = viewModel.setModelProvider(spec)
        override fun openModels() = viewModel.openModels()
        override fun closeModels() = viewModel.closeModels()
        override fun setHideAccepted(hide: Boolean) = viewModel.setHideAccepted(hide)
        override fun askAccept(fingerprint: String) = viewModel.askAccept(fingerprint)
        override fun setAcceptReason(reason: String) = viewModel.setAcceptReason(reason)
        override fun setAcceptDays(days: Int) = viewModel.setAcceptDays(days)
        override fun cancelAccept() = viewModel.cancelAccept()
        override fun confirmAccept() = viewModel.confirmAccept()

        override fun openCandidate(key: String, candidateId: String) = viewModel.openCandidate(key, candidateId)
        override fun closeCandidate() = viewModel.closeCandidate()
        override fun openRunDetail(key: String) = viewModel.openRunDetail(key)
        override fun closeRunDetail() = viewModel.closeRunDetail()
        override fun loadCandidateDiff() = viewModel.loadCandidateDiff()
        override fun askDecision(decision: String) = viewModel.askDecision(decision)
        override fun cancelDecision() = viewModel.cancelDecision()
        override fun confirmDecision() = viewModel.confirmDecision()
        override fun openFixPr() = viewModel.openFixPr()
        override fun setTheme(theme: ThemeChoice) = viewModel.setTheme(theme)
        override fun setGuidance(guidance: Guidance) = viewModel.setGuidance(guidance)
        override fun setImmersive(enabled: Boolean) = viewModel.setImmersive(enabled)
        override fun setHaptics(enabled: Boolean) = viewModel.setHaptics(enabled)
        override fun setDensity(density: Density) = viewModel.setDensity(density)
        override fun toggleBookmark(candidateId: String) = viewModel.toggleBookmark(candidateId)
        override fun snooze(key: String, marker: String) = viewModel.snooze(key, marker)
        override fun unsnooze(key: String) = viewModel.unsnooze(key)
        override fun approveByHold() = viewModel.approveByHold()
        override fun setRejectReason(text: String) = viewModel.setRejectReason(text)

        override fun openReleaseDetail(key: String) = viewModel.openReleaseDetail(key)
        override fun closeReleaseDetail() = viewModel.closeReleaseDetail()
        override fun openReleaseFinding(key: String, fingerprint: String) = viewModel.openReleaseFinding(key, fingerprint)
        override fun runReleaseCheck(key: String) = viewModel.runReleaseCheck(key)
        override fun loadHistory(key: String) = viewModel.loadHistory(key)
        override fun openPro() = viewModel.openPro()
        override fun closePro() = viewModel.closePro()
        override fun buyPro() = viewModel.buyPro(this@AssayHomeActivity)
        override fun restorePro() = viewModel.restorePro()
    }

    private var jump by mutableStateOf<RoomJump?>(null)

    /** Opens the screen a widget press names, from a fixed list. A word that is not on it does nothing. */
    private fun openFromWidget(intent: Intent?) {
        val open = WidgetOpen.of(intent) ?: return
        // One press, once: not again when Android rebuilds the screen.
        intent?.removeExtra(WidgetKit.EXTRA_OPEN)
        viewModel.openFromWidget(open)
        jump = RoomJump(
            when (open) {
                WidgetOpen.RUNS -> Tab.RUNS
                WidgetOpen.REPOS -> Tab.REPOS
                else -> Tab.HOME
            },
            (jump?.count ?: 0) + 1,
        )
        if (open == WidgetOpen.SCAN) actions.pickApk()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFromWidget(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (CrashRecovery.maybeShowRecovery(this, "Assay")) return
        enableEdgeToEdge()
        // Google Play, not GitHub: asks the Play Store app on this phone whether Pro is owned (a refund takes it away).
        viewModel.startBilling()
        // The cell-growth loader plays once on a fresh install's first launch, never after a rotation or process restore.
        val coldStartLoader = savedInstanceState == null && viewModel.ui.firstRun
        AssayWidgets.follow(this, viewModel) { viewModel.ui }
        if (savedInstanceState == null) openFromWidget(intent)
        setContent {
            val ui = viewModel.ui
            AssayTheme(darkTheme = when (ui.appearance.theme) {
                ThemeChoice.DARK -> true
                ThemeChoice.LIGHT -> false
                ThemeChoice.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
            }) { AssayRoot(ui, actions, playLoader = coldStartLoader, jump = jump) }
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun runLocalAudit(uri: Uri) {
        viewModel.showOverlay(Overlay.Loading(getString(R.string.inspecting_apk), getString(R.string.inspecting_apk_body)))
        worker.execute {
            runCatching { LocalApkAuditor.audit(this, uri) }
                .onSuccess { report -> runOnUiThread { viewModel.showOverlay(Overlay.LocalReport(report)) } }
                .onFailure { error ->
                    runOnUiThread {
                        viewModel.showOverlay(null)
                        viewModel.showError(error.message?.take(2_048) ?: getString(R.string.local_apk_parse_failed))
                    }
                }
        }
    }

    private fun loadSnapshot(uri: Uri) {
        viewModel.showOverlay(Overlay.Loading(getString(R.string.validating_snapshot), getString(R.string.validating_snapshot_body)))
        worker.execute {
            runCatching {
                val text = contentResolver.openInputStream(uri)?.use(::readBounded)
                    ?: error(getString(R.string.snapshot_open_failed))
                ConsoleSnapshotParser.parse(text)
            }.onSuccess { snapshot ->
                runOnUiThread { viewModel.showOverlay(Overlay.Snapshot(snapshot, SnapshotTrust.VERIFIED)) }
            }.onFailure { error ->
                runOnUiThread {
                    viewModel.showOverlay(null)
                    viewModel.showError(error.message?.take(2_048) ?: getString(R.string.snapshot_invalid))
                }
            }
        }
    }

    private fun readBounded(input: java.io.InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= 8 * 1024 * 1024) { getString(R.string.snapshot_too_large) }
            output.write(buffer, 0, read)
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }

    /** Opens a GitHub page in the browser. Only github.com https links, only after a tap. */
    private fun openGitHubUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme == "https" && uri.host == "github.com") {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }
}
