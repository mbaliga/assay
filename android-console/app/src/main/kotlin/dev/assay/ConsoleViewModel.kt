package dev.assay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.assay.widget.WidgetOpen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Marks a function that touches the network. These run only in response to a user tap: the
 * NetworkPolicyTest fails the build if one is referenced from a lifecycle callback, an `init`
 * block or a Compose effect.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
annotation class NetworkAction

enum class SnapshotTrust { VERIFIED, SAMPLE }

data class UiMessage(val text: String, val isError: Boolean, val url: String? = null)

data class TargetState(
    val target: RepoTarget,
    val busy: Boolean = false,
    val hasWorkflow: Boolean? = null,
    val latestRun: WorkflowRun? = null,
    /** The last few workflow runs, newest first (read by Refresh in Runs). */
    val history: List<WorkflowRun> = emptyList(),
    val index: IndexSummary? = null,
    val display: RunDisplay = RunDisplay.UNKNOWN,
    val candidates: ConsoleSnapshot? = null,
    val candidatesNote: String? = null,
    val message: UiMessage? = null,
    val findings: FindingsLoad? = null,
    /** Fingerprints hidden on this device for this repository. */
    val hidden: Set<String> = emptySet(),
    /** Whether GitHub says the repository is private; null until it has been asked. */
    val isPrivate: Boolean? = null,
    /** When [findings] were read from GitHub (epoch ms). Null: never read on this phone. */
    val loadedAt: Long? = null,
    /** True when [findings] come from this phone's record of an earlier read, not from this session. */
    val fromCache: Boolean = false,
    /** Past release checks, newest first (Pro). Null until loaded. */
    val releaseHistory: List<HistoryEntry>? = null,
    /** The default branch and the commit it pointed at when results were read; null when it could not be read. */
    val sourceHead: BranchHead? = null,
    /** True when Assay could not read where the default branch points now (a failed read, or an older cache). */
    val headUnconfirmed: Boolean = false,
)

data class BranchHead(val branch: String, val sha: String)

sealed interface Overlay {
    data class Loading(val title: String, val body: String) : Overlay
    data class LocalReport(val report: LocalApkReport) : Overlay
    data class Snapshot(val snapshot: ConsoleSnapshot, val trust: SnapshotTrust) : Overlay

    /** The sample release check: clearly labelled sample data, never evidence. [selected] is the sample app opened. */
    data class Sample(val selected: String? = null) : Overlay
}

/** The open candidate: what its fix changes, and a decision awaiting the person's confirmation. */
data class CandidateView(
    val key: String,
    val candidateId: String,
    val diff: CompareSummary? = null,
    /** "approve" or "reject" while the confirmation dialog is showing. */
    val confirm: String? = null,
    /** What the person has typed for a rejection. Kept on this phone only; the ledger records the rejection and who made it. */
    val rejectReason: String = "",
    val busy: Boolean = false,
    val message: UiMessage? = null,
)

data class ConsoleUiState(
    /** The day acceptances are judged against; null is today (UTC). Fixed only in previews and tests. */
    val today: java.time.LocalDate? = null,
    val tokenSaved: Boolean = false,
    val account: String? = null,
    val targets: List<TargetState> = emptyList(),
    val selectedKey: String? = null,
    val overlay: Overlay? = null,
    val banner: UiMessage? = null,
    val picker: PickerState? = null,
    val findingsView: FindingsView? = null,
    val candidateView: CandidateView? = null,
    /** The repository whose latest run is open in the run detail, or null. */
    val runDetailKey: String? = null,
    val modelsOpen: Boolean = false,
    /** The model "Propose a fix" will ask for, e.g. cloud:anthropic. */
    val modelProvider: String = ModelChoices.DEFAULT,
    /** True on a fresh install: the three-step path is shown instead of Home until finished or skipped. */
    val firstRun: Boolean = false,
    val appearance: Appearance = Appearance(),
    val marks: LocalMarks = LocalMarks(),
    val appVersion: String = "",
    /** What the last attempt to reach GitHub said. */
    val connection: Connection = Connection.Unknown,
    /** The app whose release check is open in detail, or null. */
    val releaseKey: String? = null,
    val pro: ProState = ProState(),
) {
    /** Why the free version does not check this app, or null when it does. */
    fun lockFor(t: TargetState): ProLock? = ProGate.lock(t, targets, pro.isPro)

    /** The release check of one app, from what has been read. */
    fun releaseCheck(t: TargetState): ReleaseCheckResult =
        ReleaseVerdicts.forTarget(
            t, lockFor(t), tokenSaved, connection, today ?: ReleaseVerdicts.todayUtc(),
            // The wall clock only when the day is not fixed (previews and tests fix both).
            nowMillis = if (today == null) System.currentTimeMillis() else null,
        )
}

class ConsoleViewModel(
    private val tokens: TokenStore,
    private val repos: RepoStore,
    private val client: GitHubClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val hiddenStore: HiddenStore = InMemoryHiddenStore(),
    private val onboarding: OnboardingStore = InMemoryOnboardingStore(),
    private val modelPrefs: ModelPrefs = InMemoryModelPrefs(),
    private val appearanceStore: AppearanceStore = InMemoryAppearanceStore(),
    private val marksStore: MarksStore = InMemoryMarksStore(),
    appVersion: String = "",
    /** The date acceptances are stamped with. A parameter so tests are deterministic. */
    private val today: () -> java.time.LocalDate = { java.time.LocalDate.now(java.time.ZoneOffset.UTC) },
    /** Results kept on this phone, so the release check still shows the last read results offline or after a restart. */
    private val resultCache: ResultCache = InMemoryResultCache(),
    private val billing: BillingGateway = UnavailableBillingGateway(),
    private val proStore: ProStore = InMemoryProStore(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {
    // Every write to `ui` goes through [mutate], so the main thread and IO coroutines cannot
    // overwrite each other's read-modify-write.
    private val lock = Any()

    var ui by mutableStateOf(
        ConsoleUiState(
            tokenSaved = tokens.get() != null,
            // Fresh install: nothing finished and no repository added. Sticky until the user finishes or
            // skips, so saving a token does not make the path vanish before repositories are picked.
            firstRun = !onboarding.isDone() && repos.list().isEmpty(),
            modelProvider = modelPrefs.provider(),
            appearance = appearanceStore.load(),
            marks = marksStore.load(),
            appVersion = appVersion,
            targets = repos.list().map { restore(TargetState(it, hidden = hiddenStore.hidden(it.repo.slug))) },
            // Pro as Google Play last confirmed it on this phone; startBilling() asks Play again.
            pro = proStore.confirmedAt().let { at -> ProState(status = if (at != null) ProStatus.PRO else ProStatus.FREE, confirmedAt = at) },
        ),
    )
        private set

    /** Fills a target from this phone's record of its last read, marked as such. Local only: no network. */
    private fun restore(t: TargetState): TargetState {
        val cached = resultCache.load(t.target.key) ?: return t
        val index = indexSummary(cached.findings)
        return t.copy(
            findings = cached.findings,
            latestRun = cached.latestRun,
            index = index,
            display = if (cached.latestRun != null) RunDisplayMapper.map(cached.latestRun, index) else t.display,
            isPrivate = cached.isPrivate,
            hasWorkflow = cached.hasWorkflow,
            loadedAt = cached.loadedAt,
            fromCache = true,
            sourceHead = cached.sourceHead,
            headUnconfirmed = cached.sourceHead == null,
        )
    }

    private fun indexSummary(result: FindingsLoad): IndexSummary? =
        (result as? FindingsLoad.Ready)?.snapshot?.let { snap ->
            IndexSummary(
                runId = snap.index.runId, sourceCommit = snap.index.sourceCommit, completeness = snap.index.completeness,
                explanation = snap.index.explanation, finishedAt = snap.index.finishedAt,
                findingCount = snap.findings.size, provingTestCount = 0,
            )
        } ?: (result as? FindingsLoad.EngineFailed)?.index?.let { idx ->
            IndexSummary(idx.runId, idx.sourceCommit, idx.completeness, idx.explanation, idx.finishedAt, 0, 0)
        }

    private fun mutate(change: (ConsoleUiState) -> ConsoleUiState) {
        synchronized(lock) { ui = change(ui) }
    }

    // ---- local state only: no network ----

    /** Returns true when the token was accepted and stored, so the caller can clear its text field. */
    fun saveToken(token: String): Boolean {
        val trimmed = token.trim()
        if (trimmed.length < 20 || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            mutate { it.copy(banner = UiMessage("That does not look like a GitHub token.", isError = true)) }
            return false
        }
        return try {
            tokens.put(trimmed)
            mutate {
                it.copy(
                    tokenSaved = true, account = null, banner = UiMessage("Token saved on this device.", false),
                    // A new token answers "no token" and "rejected"; whether it works is known at the next tap.
                    connection = if (it.connection is Connection.NoToken || it.connection is Connection.TokenRejected || it.connection is Connection.MissingPermission) Connection.Unknown else it.connection,
                )
            }
            true
        } catch (e: Exception) {
            mutate {
                it.copy(banner = UiMessage("The token could not be stored securely on this device (${e::class.java.simpleName}).", true))
            }
            false
        }
    }

    fun clearToken() {
        try {
            tokens.clear()
            mutate { it.copy(tokenSaved = false, account = null, banner = UiMessage("Token removed.", false), connection = Connection.NoToken) }
        } catch (e: Exception) {
            mutate { it.copy(banner = UiMessage("The token could not be removed (${e::class.java.simpleName}).", true)) }
        }
    }

    fun addTarget(ownerRepo: String, branch: String) {
        val target = runCatching { RepoTarget(RepoRef.parse(ownerRepo), branch.trim().ifBlank { RepoTarget.DEFAULT_BRANCH }) }
            .getOrElse { error ->
                mutate { it.copy(banner = UiMessage(error.message ?: "Invalid repository.", isError = true)) }
                return
            }
        repos.add(target)
        mutate { state ->
            state.copy(
                targets = repos.list().map { saved -> state.targets.firstOrNull { it.target.key == saved.key } ?: TargetState(saved, hidden = hiddenStore.hidden(saved.repo.slug)) },
                selectedKey = state.selectedKey ?: target.key,
                banner = null,
            )
        }
    }

    fun removeTarget(key: String) {
        mutate { state ->
            val target = state.targets.firstOrNull { it.target.key == key }?.target ?: return@mutate state
            repos.remove(target)
            resultCache.remove(key)
            state.copy(
                targets = state.targets.filterNot { it.target.key == key },
                selectedKey = state.selectedKey.takeIf { it != key }
                    ?: state.targets.firstOrNull { it.target.key != key }?.target?.key,
            )
        }
    }

    fun selectTarget(key: String) {
        mutate { it.copy(selectedKey = key) }
    }

    // ---- "Add from GitHub" picker: local state ----

    fun openPicker() = mutate { it.copy(picker = it.picker ?: PickerState()) }

    fun closePicker() = mutate { it.copy(picker = null) }

    fun setPickerQuery(query: String) = mutatePicker { it.copy(query = query.take(100)) }

    fun togglePicked(slug: String) = mutatePicker { picker ->
        val item = picker.items.firstOrNull { it.ref.slug == slug }
        when {
            item == null || !PickerState.selectable(item, ui.pro.isPro) -> picker
            slug in picker.selected -> picker.copy(selected = picker.selected - slug)
            else -> picker.copy(selected = picker.selected + slug)
        }
    }

    fun setSelfHostedPrivate(enabled: Boolean, label: String) =
        mutatePicker { it.copy(selfHostedPrivate = enabled, runnerLabel = label.trim().take(64)) }

    fun setEphemeralRunner(ephemeral: Boolean) = mutatePicker { it.copy(ephemeralRunner = ephemeral) }

    private fun mutatePicker(change: (PickerState) -> PickerState) {
        mutate { state -> state.picker?.let { state.copy(picker = change(it)) } ?: state }
    }

    /** Leaves the first-run path for Home, and remembers that. */
    fun finishFirstRun() {
        onboarding.markDone()
        mutate { it.copy(firstRun = false) }
    }

    // ---- release check: local state ----

    fun openReleaseDetail(key: String) = mutate { state ->
        if (state.targets.none { it.target.key == key }) state else state.copy(releaseKey = key)
    }

    fun closeReleaseDetail() = mutate { it.copy(releaseKey = null) }

    /** One finding from the release check, in the findings detail (where it can be accepted); Back returns here. */
    fun openReleaseFinding(key: String, fingerprint: String) = mutate { state ->
        val t = state.targets.firstOrNull { it.target.key == key }
        val known = (t?.findings as? FindingsLoad.Ready)?.snapshot?.findings?.any { it.fingerprint == fingerprint } == true
        if (!known) state else state.copy(findingsView = FindingsView(key, detail = fingerprint, fromRelease = true), picker = null)
    }

    /** The sample release check, labelled as sample data. [app] opens one sample app's detail; null shows the list. */
    fun openSample(app: String? = null) = mutate { it.copy(overlay = Overlay.Sample(app)) }

    // ---- Assay Pro: Google Play billing ----

    private var billingStarted = false

    /**
     * Connects to Google Play once per process and asks it for the price and every purchase, so a purchase made on
     * another device, a refund or a pending purchase that completed is reflected. This goes to the Play Store app on the
     * phone, not to GitHub, and sends nothing of the user's.
     */
    fun startBilling() {
        if (billingStarted) return
        billingStarted = true
        billing.start(::onBillingEvent)
    }

    fun openPro() = mutate { it.copy(pro = it.pro.copy(open = true, message = null)) }

    fun closePro() = mutate { it.copy(pro = it.pro.copy(open = false)) }

    /** Shows Google Play's purchase sheet. Never unlocks by itself: only Play's answer does. */
    fun buyPro(activity: android.app.Activity) {
        val pro = ui.pro
        if (pro.isPro || pro.busy || pro.status == ProStatus.PENDING) return
        if (pro.price !is PriceState.Ready) {
            mutatePro { it.copy(message = UiMessage("The price has not come from Google Play, so nothing can be bought yet. Try Restore purchase, or check that the Play Store is signed in.", true)) }
            return
        }
        mutatePro { it.copy(busy = true, message = null) }
        val problem = billing.launchPurchase(activity)
        if (problem != null) mutatePro { it.copy(busy = false, message = UiMessage(problem, true)) }
    }

    /** Asks Google Play again for the price and every purchase. */
    fun restorePro() {
        mutatePro { it.copy(busy = true, message = null) }
        billing.refresh()
    }

    private fun mutatePro(change: (ProState) -> ProState) = mutate { it.copy(pro = change(it.pro)) }

    /** Google Play's answers. Only a PURCHASED Pro purchase unlocks; a full answer without one takes Pro away (a refund). */
    internal fun onBillingEvent(event: BillingEvent) {
        when (event) {
            is BillingEvent.Setup -> mutatePro {
                if (event.ok) it.copy(billingAvailable = true)
                else it.copy(
                    billingAvailable = false, busy = false,
                    price = PriceState.Unavailable(event.reason ?: "Google Play billing is not available."),
                    message = if (it.isPro) UiMessage("Google Play could not be reached, so Pro was not re-checked this time. It stays as Google Play last confirmed it.", false) else null,
                )
            }
            is BillingEvent.Price -> mutatePro {
                it.copy(price = event.formatted?.let { p -> PriceState.Ready(p) } ?: PriceState.Unavailable(event.reason ?: "Google Play did not return a price."))
            }
            is BillingEvent.Purchases -> {
                val status = ProEntitlement.status(event.purchases)
                val now = clock()
                mutatePro { current ->
                    val next = when {
                        event.complete -> status
                        // A purchase-flow update lists only what changed: it can unlock or mark pending, never revoke.
                        current.isPro -> ProStatus.PRO
                        else -> status
                    }
                    current.copy(
                        status = next,
                        verified = true,
                        confirmedAt = if (next == ProStatus.PRO) now else null,
                        busy = false,
                        message = when {
                            next == ProStatus.PRO && !current.isPro -> UiMessage("Assay Pro is unlocked. Thank you.", false)
                            next == ProStatus.PENDING -> UiMessage("Your purchase is pending with Google Play (for example, waiting for payment). Pro unlocks when Google Play confirms it.", false)
                            current.isPro && next == ProStatus.FREE -> UiMessage("Google Play no longer lists Assay Pro for this account (for example, it was refunded), so Pro is off.", true)
                            event.complete && current.busy -> UiMessage("Google Play has no Assay Pro purchase for this account.", false)
                            else -> current.message
                        },
                    )
                }
                if (event.complete || status == ProStatus.PRO) proStore.save(if (ui.pro.isPro) now else null)
                ProEntitlement.toAcknowledge(event.purchases).forEach { billing.acknowledge(it) }
            }
            is BillingEvent.PurchaseEnded -> {
                if (event.alreadyOwned) {
                    billing.refresh()
                    mutatePro { it.copy(message = UiMessage("Google Play says you already own Assay Pro. Restoring it…", false)) }
                } else {
                    mutatePro {
                        it.copy(busy = false, message = if (event.cancelled) UiMessage("Purchase cancelled. Nothing was charged.", false) else UiMessage("The purchase did not go through: ${event.reason ?: "Google Play gave no reason"}.", true))
                    }
                }
            }
            is BillingEvent.QueryFailed -> mutatePro {
                it.copy(busy = false, message = UiMessage("Google Play could not be asked about your purchase (${event.reason}). Pro stays as Google Play last confirmed it.", true))
            }
            is BillingEvent.Acknowledged -> if (!event.ok) {
                mutatePro { it.copy(message = UiMessage("Google Play has not recorded the purchase as delivered yet (${event.reason ?: "no reason given"}). Assay tries again next time it starts.", true)) }
            }
        }
    }

    override fun onCleared() {
        billing.end()
        super.onCleared()
    }

    // ---- candidate decisions: local state ----

    fun openCandidate(key: String, candidateId: String) = mutate { state ->
        if (state.targets.none { it.target.key == key }) state else state.copy(candidateView = CandidateView(key, candidateId))
    }

    fun closeCandidate() = mutate { it.copy(candidateView = null) }

    fun openRunDetail(key: String) = mutate { state ->
        if (state.targets.none { it.target.key == key }) state else state.copy(runDetailKey = key)
    }

    fun closeRunDetail() = mutate { it.copy(runDetailKey = null) }

    /** Only a proof-passed candidate can be approved or rejected; the confirmation names who is deciding. */
    fun askDecision(decision: String) {
        val view = ui.candidateView ?: return
        val candidate = candidateOf(view) ?: return
        val message = when {
            decision != "approve" && decision != "reject" -> "Unknown decision."
            candidate.lifecycle != "proof_passed" -> "Only a candidate whose proof passed can be approved or rejected."
            ui.account == null -> "Check your token in Settings first, so the decision can name you."
            else -> null
        }
        mutateCandidate { it.copy(confirm = if (message == null) decision else null, rejectReason = if (message == null && decision == "reject") it.rejectReason else "", message = message?.let { m -> UiMessage(m, true) }) }
    }

    /**
     * Approve by holding the control: the hold is the confirmation, so the decision goes straight to the workflow.
     * The same checks as [askDecision] apply (proof passed, signed in), and the ledger still refuses anything else.
     */
    @NetworkAction
    fun approveByHold() {
        askDecision("approve")
        if (ui.candidateView?.confirm == "approve") confirmDecision()
    }

    fun cancelDecision() = mutateCandidate { it.copy(confirm = null) }

    private fun candidateOf(view: CandidateView): ConsoleCandidate? =
        ui.targets.firstOrNull { it.target.key == view.key }?.candidates?.candidates?.firstOrNull { it.candidateId == view.candidateId }

    private fun mutateCandidate(change: (CandidateView) -> CandidateView) {
        mutate { state -> state.candidateView?.let { state.copy(candidateView = change(it)) } ?: state }
    }

    // ---- findings screens: local state only ----

    fun openFindings(key: String) = mutate { state ->
        if (state.targets.none { it.target.key == key }) state else state.copy(findingsView = FindingsView(key), picker = null)
    }

    fun closeFindings() = mutate { it.copy(findingsView = null) }

    fun setFindingsScanner(scanner: String?) = mutateView { it.copy(filter = it.filter.copy(scanner = scanner), detail = null) }

    fun setOnlyNew(enabled: Boolean) = mutateView { it.copy(filter = it.filter.copy(onlyNew = enabled), detail = null) }

    fun setHideAccepted(hide: Boolean) = mutateView { it.copy(filter = it.filter.copy(hideAccepted = hide)) }

    fun setShowHidden(enabled: Boolean) = mutateView { it.copy(filter = it.filter.copy(showHidden = enabled)) }

    fun openFinding(fingerprint: String?) =
        mutateView { it.copy(detail = fingerprint, issueDraft = null, message = null, explanation = ExplanationState.None) }

    fun hideFinding(fingerprint: String) = changeHidden(fingerprint, hide = true)

    fun unhideFinding(fingerprint: String) = changeHidden(fingerprint, hide = false)

    private fun changeHidden(fingerprint: String, hide: Boolean) {
        val key = ui.findingsView?.key ?: return
        val state = ui.targets.firstOrNull { it.target.key == key } ?: return
        val repo = state.target.repo.slug
        if (hide) hiddenStore.hide(repo, fingerprint) else hiddenStore.unhide(repo, fingerprint)
        val now = hiddenStore.hidden(repo)
        mutate { s -> s.copy(targets = s.targets.map { if (it.target.repo.slug == repo) it.copy(hidden = now) else it }) }
    }

    fun cancelIssue() = mutateView { it.copy(issueDraft = null) }

    /** Asks the person to confirm sending a finding to the chosen model. Secret findings are refused here too. */
    fun askPropose(fingerprint: String) {
        val view = ui.findingsView ?: return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val finding = (state.findings as? FindingsLoad.Ready)?.snapshot?.findings?.firstOrNull { it.fingerprint == fingerprint } ?: return
        if (finding.isCredential) {
            mutateView { it.copy(message = UiMessage("Findings about a password or key are never sent to a model.", true)) }
            return
        }
        if (finding.scanner != "Semgrep") {
            mutateView { it.copy(message = UiMessage("A fix can be proposed only for a code finding. Update or remove the library, or change the app, yourself.", true)) }
            return
        }
        if (!finding.file.endsWith(".kt") && !finding.file.endsWith(".java")) {
            mutateView { it.copy(message = UiMessage("A fix can be proposed only for Kotlin or Java code, where a test can prove it. Change build, manifest and config files yourself.", true)) }
            return
        }
        mutateView { it.copy(proposeAsk = true, detail = fingerprint, message = null) }
    }

    fun cancelPropose() = mutateView { it.copy(proposeAsk = false) }

    /** Opens the "accept this risk" dialog. Secret findings cannot be accepted, and the decision must name a person. */
    fun askAccept(fingerprint: String) {
        val view = ui.findingsView ?: return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val snapshot = (state.findings as? FindingsLoad.Ready)?.snapshot ?: return
        val finding = snapshot.findings.firstOrNull { it.fingerprint == fingerprint } ?: return
        val problem = when {
            finding.isSecret && !finding.canBeMarkedNotASecret -> "This matches a provider's own key format, so it cannot be accepted: rotate it."
            finding.isCommittedCredential -> "This is a password or key committed to the repository, so it cannot be accepted: remove it and rotate it."
            ui.account == null -> "Check your token in Settings first, so the decision can name you."
            else -> null
        }
        val draft = AcceptDraft(notASecret = finding.isSecret)
        mutateView { it.copy(detail = fingerprint, acceptDraft = if (problem == null) draft else null, message = problem?.let { m -> UiMessage(m, true) }) }
    }

    fun setAcceptReason(reason: String) = mutateView { v -> v.acceptDraft?.let { v.copy(acceptDraft = it.copy(reason = reason.take(500))) } ?: v }

    fun setAcceptDays(days: Int) = mutateView { v -> v.acceptDraft?.takeIf { days in AcceptDraft.PERIODS }?.let { v.copy(acceptDraft = it.copy(days = days)) } ?: v }

    fun cancelAccept() = mutateView { it.copy(acceptDraft = null) }

    fun openModels() = mutate { it.copy(modelsOpen = true) }

    fun closeModels() = mutate { it.copy(modelsOpen = false) }

    fun setModelProvider(spec: String) {
        if (!ModelChoices.isValid(spec)) return
        modelPrefs.setProvider(spec)
        mutate { it.copy(modelProvider = spec) }
    }

    fun setTheme(theme: ThemeChoice) {
        val next = ui.appearance.copy(theme = theme)
        appearanceStore.save(next)
        mutate { it.copy(appearance = next) }
    }

    fun setGuidance(guidance: Guidance) {
        val next = ui.appearance.copy(guidance = guidance)
        appearanceStore.save(next)
        mutate { it.copy(appearance = next) }
    }

    fun setHaptics(enabled: Boolean) {
        val next = ui.appearance.copy(hapticsChoice = enabled)
        appearanceStore.save(next)
        mutate { it.copy(appearance = next) }
    }

    fun setDensity(density: Density) {
        val next = ui.appearance.copy(density = density)
        appearanceStore.save(next)
        mutate { it.copy(appearance = next) }
    }

    fun setImmersive(enabled: Boolean) {
        val next = ui.appearance.copy(immersive = enabled)
        appearanceStore.save(next)
        mutate { it.copy(appearance = next) }
    }

    private fun changeMarks(change: (LocalMarks) -> LocalMarks) {
        val next = synchronized(lock) { change(ui.marks).also { m -> ui = ui.copy(marks = m) } }
        marksStore.save(next)
    }

    /** Marks a candidate to come back to. Local to this phone. */
    fun toggleBookmark(candidateId: String) = changeMarks { m ->
        if (candidateId in m.bookmarks) m.copy(bookmarks = m.bookmarks - candidateId)
        else if (m.bookmarks.size >= LocalMarks.MAX_ENTRIES) m else m.copy(bookmarks = m.bookmarks + candidateId)
    }

    /** Hides a Bench line until the next run of its repository. Local to this phone. */
    fun snooze(key: String, marker: String) = changeMarks { m ->
        if (m.snoozed.size >= LocalMarks.MAX_ENTRIES && key !in m.snoozed) m else m.copy(snoozed = m.snoozed + (key to marker))
    }

    fun unsnooze(key: String) = changeMarks { it.copy(snoozed = it.snoozed - key) }

    fun setRejectReason(text: String) = mutateCandidate { it.copy(rejectReason = text.take(LocalMarks.MAX_NOTE)) }

    private fun mutateView(change: (FindingsView) -> FindingsView) {
        mutate { state -> state.findingsView?.let { state.copy(findingsView = change(it)) } ?: state }
    }

    /** A widget press: closes what is open and shows the screen it names. Local only; nothing is read or started. */
    fun openFromWidget(open: WidgetOpen) = mutate { WidgetOpen.apply(open, it) }

    fun showOverlay(overlay: Overlay?) {
        mutate { it.copy(overlay = overlay) }
    }

    fun dismissBanner() {
        mutate { it.copy(banner = null) }
    }

    fun showError(text: String) {
        mutate { it.copy(banner = UiMessage(text, isError = true)) }
    }

    // ---- network: only ever called from a user tap ----

    @NetworkAction
    fun verifyToken() {
        viewModelScope.launch(io) {
            try {
                val user = client.currentUser()
                mutate { it.copy(account = user.login, banner = UiMessage("Signed in as ${user.login}.", false), connection = Connection.Ok) }
            } catch (e: GitHubException) {
                mutate { it.copy(account = null, banner = UiMessage(e.message.orEmpty(), true), connection = Connection.from(e) ?: it.connection) }
            } catch (e: Exception) {
                mutate { it.copy(account = null, banner = UiMessage(unexpected(e), true)) }
            }
        }
    }

    /** Loads the first page, or the next one when [more]. A second tap while loading is ignored. */
    @NetworkAction
    fun loadRepositories(more: Boolean) {
        val page = synchronized(lock) {
            val picker = ui.picker ?: return
            if (picker.loading) return
            val next = if (more) picker.nextPage ?: return else 1
            ui = ui.copy(picker = picker.copy(loading = true, message = null))
            next
        }
        viewModelScope.launch(io) {
            try {
                val result = client.listRepositories(page)
                mutatePicker { picker ->
                    val merged = if (page == 1) result.items else picker.items + result.items.filter { new -> picker.items.none { it.ref == new.ref } }
                    picker.copy(items = merged, nextPage = result.nextPage, loaded = true)
                }
            } catch (e: GitHubException) {
                mutatePicker { it.copy(message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutatePicker { it.copy(message = UiMessage(unexpected(e), true)) }
            } finally {
                mutatePicker { it.copy(loading = false) }
            }
        }
    }

    /** Opens one caller-workflow pull request per selected repository and records each result. */
    @NetworkAction
    fun proposeSelected() {
        val requests: List<FleetRequest> = synchronized(lock) {
            val picker = ui.picker ?: return
            if (picker.loading || picker.selected.isEmpty()) return
            val chosen = picker.items.filter { it.ref.slug in picker.selected && PickerState.selectable(it, ui.pro.isPro) }
            val built = try {
                chosen.map { item ->
                    val runsOn = if (item.isPrivate && picker.selfHostedPrivate) picker.runnerLabel else CallerWorkflow.HOSTED_RUNNER
                    val selfHosted = runsOn != CallerWorkflow.HOSTED_RUNNER
                    val settings = CallerWorkflow.Settings(ephemeralRunner = selfHosted && picker.ephemeralRunner)
                    FleetRequest(item.ref, CallerWorkflow.render(ASSAY_REF, runsOn, settings))
                }
            } catch (e: IllegalArgumentException) {
                ui = ui.copy(picker = picker.copy(message = UiMessage(e.message ?: "Invalid runner label.", true)))
                return
            }
            if (built.isEmpty()) return
            ui = ui.copy(picker = picker.copy(loading = true, message = null, results = null))
            built
        }
        viewModelScope.launch(io) {
            try {
                val results = client.proposeFleet(requests)
                val keep = results.filter { it.outcome is FleetOutcome.Opened || it.outcome == FleetOutcome.AlreadyPresent }
                keep.forEach { repos.add(RepoTarget(it.repo, RepoTarget.DEFAULT_BRANCH)) }
                mutate { state ->
                    val saved = repos.list()
                    val targets = saved.map { s -> state.targets.firstOrNull { it.target.key == s.key } ?: TargetState(s, hidden = hiddenStore.hidden(s.repo.slug)) }
                        .map { t ->
                            if (results.any { it.repo == t.target.repo && it.outcome == FleetOutcome.AlreadyPresent }) t.copy(hasWorkflow = true) else t
                        }
                    val done = results.filter { it.outcome !is FleetOutcome.Failed && it.outcome !is FleetOutcome.NotAttempted }
                        .map { it.repo.slug }.toSet()
                    state.copy(
                        targets = targets,
                        selectedKey = state.selectedKey ?: targets.firstOrNull()?.target?.key,
                        picker = state.picker?.copy(
                            results = results,
                            selected = state.picker.selected - done,
                            items = state.picker.items.map { item ->
                                if (results.any { it.repo == item.ref && it.outcome == FleetOutcome.AlreadyPresent }) item.copy(hasWorkflow = true) else item
                            },
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutatePicker { it.copy(message = UiMessage(unexpected(e), true)) }
            } finally {
                mutatePicker { it.copy(loading = false) }
            }
        }
    }

    /**
     * The release check of one app: reads its published findings, the latest Actions run and whether the repository is
     * private. The free version checks one public app; anything else is refused here before any request is made, or
     * (for a repository that turns out to be private) before any result is kept. What was read is kept on this phone so
     * it is still shown offline, labelled with when it was read.
     */
    @NetworkAction
    fun loadFindings(key: String) {
        val state = ui.targets.firstOrNull { it.target.key == key } ?: return
        ui.lockFor(state)?.let { lock ->
            update(key) { it.copy(message = UiMessage(lock.text, false)) }
            return
        }
        withTarget(key) { target ->
            val info = client.repoInfo(target.repo)
            if (info.isPrivate && !ui.pro.isPro) {
                update(key) { it.copy(isPrivate = true, message = UiMessage(ProLock.PRIVATE.text, false)) }
                return@withTarget
            }
            val result = client.loadFindings(target.repo, target.outputBranch)
            // The latest Actions run feeds the status chip. A repository without the workflow has no runs (404).
            val (run, hasWorkflow) = try {
                client.listWorkflowRuns(target.repo, CallerWorkflow.FILE, limit = 1, perPage = 1).firstOrNull() to true
            } catch (e: GitHubException.NotFound) {
                null to false
            }
            // What the default branch points at now, so a result for an older commit is never read as current.
            val head = try {
                BranchHead(info.defaultBranch, client.branchHead(target.repo, info.defaultBranch))
            } catch (e: GitHubException.Unauthorized) {
                throw e
            } catch (e: GitHubException) {
                null
            }
            val summary = indexSummary(result)
            val now = clock()
            update(key) {
                it.copy(
                    findings = result,
                    sourceHead = head,
                    headUnconfirmed = head == null,
                    latestRun = run,
                    hasWorkflow = hasWorkflow,
                    index = summary ?: it.index,
                    display = if (run != null) RunDisplayMapper.map(run, summary) else RunDisplay.UNKNOWN,
                    isPrivate = info.isPrivate,
                    loadedAt = now,
                    fromCache = false,
                )
            }
            resultCache.save(key, CachedResult(now, result, run, info.isPrivate, hasWorkflow, head))
        }
    }

    /** Reads the release check of every app the current tier checks (one tap on the release check). */
    @NetworkAction
    fun loadFleet() {
        ui.targets.filter { ui.lockFor(it) == null }.forEach { loadFindings(it.target.key) }
    }

    /** Starts a full release check: all four scanners, the release APK and the dependency check. */
    @NetworkAction
    fun runReleaseCheck(key: String) = runAudit(key, RELEASE_SCANNERS, buildApk = true)

    /** Past release checks of one app, newest first. Part of Pro. */
    @NetworkAction
    fun loadHistory(key: String) {
        if (!ui.pro.isPro) {
            mutatePro { it.copy(open = true, message = UiMessage("History of past checks is part of Assay Pro.", false)) }
            return
        }
        withTarget(key) { target ->
            val runs = try {
                client.listWorkflowRuns(target.repo, CallerWorkflow.FILE, limit = ReleaseHistory.LIMIT, perPage = ReleaseHistory.LIMIT)
            } catch (e: GitHubException.NotFound) {
                emptyList()
            }
            val published = client.loadReleaseHistory(target.repo, target.outputBranch)
            val merged = ReleaseHistory.merge(published, runs)
            update(key) {
                it.copy(
                    releaseHistory = merged,
                    message = if (merged.isEmpty()) UiMessage("No past checks were found for ${target.repo.slug}.", false) else null,
                )
            }
        }
    }

    /** What the candidate's fix branch changes, read from GitHub's compare API. */
    @NetworkAction
    fun loadCandidateDiff() {
        val view = ui.candidateView ?: return
        if (view.busy) return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val snapshot = state.candidates ?: return
        val candidate = candidateOf(view) ?: return
        val source = snapshot.sourceCommit ?: return
        mutateCandidate { it.copy(busy = true, message = null) }
        viewModelScope.launch(io) {
            try {
                val summary = client.compareToFix(state.target.repo, source, candidate.fixBranch)
                mutateCandidate { it.copy(diff = summary) }
            } catch (e: GitHubException) {
                mutateCandidate { it.copy(message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutateCandidate { it.copy(message = UiMessage(unexpected(e), true)) }
            } finally {
                mutateCandidate { it.copy(busy = false) }
            }
        }
    }

    /**
     * Sends the confirmed decision to the repository's Assay workflow. The workflow, not this app, records it,
     * as the GitHub login that triggered the run; the ledger refuses anything but a human actor on a
     * proof-passed candidate at the revision shown here.
     */
    @NetworkAction
    fun confirmDecision() {
        val view = ui.candidateView ?: return
        val decision = view.confirm ?: return
        if (view.busy) return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val candidate = candidateOf(view) ?: return
        val login = ui.account
        if (candidate.lifecycle != "proof_passed" || login == null) {
            mutateCandidate { it.copy(confirm = null) }
            return
        }
        val reason = view.rejectReason.trim()
        if (decision == "reject" && reason.isEmpty()) {
            mutateCandidate { it.copy(message = UiMessage("Say why you are rejecting this fix. An empty reason is refused.", true)) }
            return
        }
        mutateCandidate { it.copy(busy = true, message = null) }
        viewModelScope.launch(io) {
            try {
                val branch = client.defaultBranch(state.target.repo)
                client.dispatchWorkflow(
                    state.target.repo, CallerWorkflow.FILE, branch,
                    mapOf("decision" to decision, "candidate_id" to candidate.candidateId, "candidate_revision" to candidate.revision.toString()),
                )
                if (decision == "reject") changeMarks { m -> m.copy(notes = m.notes + (LocalMarks.noteKey(candidate.candidateId, candidate.revision) to reason.replace("\u0001", " "))) }
                mutateCandidate {
                    it.copy(
                        confirm = null,
                        rejectReason = "",
                        message = UiMessage(
                            "Your ${if (decision == "approve") "approval" else "rejection"} was requested as human:$login. The workflow records it on ${CANDIDATES_BRANCH}; open Candidates and tap Load candidates in a minute.",
                            false,
                        ),
                    )
                }
            } catch (e: GitHubException.Validation) {
                mutateCandidate {
                    it.copy(
                        confirm = null,
                        message = UiMessage(
                            "${state.target.repo.slug} has an older Assay workflow that does not accept decisions. Replace .github/workflows/assay.yml with the current template. (${e.message})",
                            true,
                        ),
                    )
                }
            } catch (e: GitHubException) {
                mutateCandidate { it.copy(confirm = null, message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutateCandidate { it.copy(confirm = null, message = UiMessage(unexpected(e), true)) }
            } finally {
                mutateCandidate { it.copy(busy = false) }
            }
        }
    }

    /** Opens a pull request for an approved candidate's fix branch. It never merges: a person does that on GitHub. */
    @NetworkAction
    fun openFixPr() {
        val view = ui.candidateView ?: return
        if (view.busy) return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val candidate = candidateOf(view) ?: return
        if (candidate.lifecycle != "approved") {
            mutateCandidate { it.copy(message = UiMessage("Only an approved candidate can be opened as a pull request.", true)) }
            return
        }
        mutateCandidate { it.copy(busy = true, message = null) }
        viewModelScope.launch(io) {
            try {
                val url = client.openFixPullRequest(
                    state.target.repo, candidate.fixBranch,
                    "Assay fix ${candidate.candidateId}",
                    "Fix proposed by Assay for finding `${candidate.findingFingerprint.take(16)}`, proven by a test that fails before the fix and " +
                        "passes after it, and approved by a person. Review it like any change; nothing was merged for you.\n\nCandidate: `${candidate.candidateId}` (revision ${candidate.revision}).",
                )
                mutateCandidate { it.copy(message = UiMessage("Pull request opened. Review and merge it in GitHub.", false, url)) }
            } catch (e: GitHubException) {
                mutateCandidate { it.copy(message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutateCandidate { it.copy(message = UiMessage(unexpected(e), true)) }
            } finally {
                mutateCandidate { it.copy(busy = false) }
            }
        }
    }

    /**
     * Asks the repository's runner to propose a patch and a proving test for the finding, prove them, and publish
     * the candidate. Only after the person confirmed which model will see the finding. Nothing is applied.
     */
    @NetworkAction
    fun confirmPropose() {
        val view = ui.findingsView ?: return
        if (!view.proposeAsk || view.busy) return
        val fingerprint = view.detail ?: return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val finding = (state.findings as? FindingsLoad.Ready)?.snapshot?.findings?.firstOrNull { it.fingerprint == fingerprint }
        if (finding == null || finding.isCredential) {
            mutateView { it.copy(proposeAsk = false) }
            return
        }
        val provider = ui.modelProvider
        mutateView { it.copy(busy = true, message = null) }
        viewModelScope.launch(io) {
            try {
                val branch = client.defaultBranch(state.target.repo)
                client.dispatchWorkflow(
                    state.target.repo, CallerWorkflow.FILE, branch,
                    mapOf("decision" to "propose", "finding" to fingerprint, "ai" to provider, "output_branch" to state.target.outputBranch),
                )
                mutateView {
                    it.copy(
                        proposeAsk = false,
                        message = UiMessage(
                            "Fix requested with ${ModelChoices.describe(provider)}. The run proposes a patch and a proving test, proves them, and publishes the candidate; it can take about fifteen minutes. Then open Candidates and tap Load candidates.",
                            false,
                        ),
                    )
                }
            } catch (e: GitHubException.Validation) {
                mutateView {
                    it.copy(
                        proposeAsk = false,
                        message = UiMessage(
                            "${state.target.repo.slug} has an older Assay workflow that cannot propose fixes. Replace .github/workflows/assay.yml with the current template. (${e.message})",
                            true,
                        ),
                    )
                }
            } catch (e: GitHubException) {
                mutateView { it.copy(proposeAsk = false, message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutateView { it.copy(proposeAsk = false, message = UiMessage(unexpected(e), true)) }
            } finally {
                mutateView { it.copy(busy = false) }
            }
        }
    }

    /**
     * Opens a pull request that adds an acceptance for the finding to the repository's accepted-risk file, dated
     * today, expiring after the chosen period, in the signed-in person's name. Nothing changes until the pull
     * request is merged and the next audit runs; the finding stays a finding either way.
     */
    @NetworkAction
    fun confirmAccept() {
        val view = ui.findingsView ?: return
        val draft = view.acceptDraft ?: return
        if (view.busy || !draft.valid) return
        val fingerprint = view.detail ?: return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val finding = (state.findings as? FindingsLoad.Ready)?.snapshot?.findings?.firstOrNull { it.fingerprint == fingerprint }
        val login = ui.account
        // A secret finding can only be marked "not a secret", and only a low-confidence match; the draft must say so.
        val allowed = finding != null && if (finding.isSecret) finding.canBeMarkedNotASecret && draft.notASecret else !draft.notASecret
        if (finding == null || !allowed || login == null) {
            mutateView { it.copy(acceptDraft = null) }
            return
        }
        val start = today()
        val entry = AcceptedRiskEntry(
            fingerprint, draft.reason.trim(), "human:$login", start.toString(), start.plusDays(draft.days.toLong()).toString(), notASecret = draft.notASecret,
        )
        mutateView { it.copy(busy = true, message = null) }
        viewModelScope.launch(io) {
            try {
                val proposal = client.proposeOrExtendFileChange(
                    state.target.repo, AcceptedRiskEdit.FILE, AcceptedRiskEdit.BRANCH,
                    if (entry.notASecret) "Mark finding ${fingerprint.take(16)} as not a secret" else "Accept risk for finding ${fingerprint.take(16)}",
                    if (entry.notASecret) "Not a secret: ${finding.ruleId} in ${finding.file}" else "Accept risk: ${finding.ruleId} in ${finding.file}",
                    (if (entry.notASecret) "Records that ${entry.acceptedBy} says the ${finding.ruleId} match in ${finding.file} is not a secret, until ${entry.expires}.\n\n"
                    else "Records that ${entry.acceptedBy} accepted finding `${fingerprint.take(16)}` (${finding.scanner}, ${finding.ruleId}) until ${entry.expires}.\n\n") +
                        "Reason: ${entry.reason}\n\nMerging this does not hide the finding from the scanners. The next audit marks it as an accepted risk, and the acceptance expires on its own.",
                ) { existing -> AcceptedRiskEdit.addEntry(existing, entry) }
                val text = if (proposal.addedToOpen) "Added to your open acceptance pull request. Merge it to record every decision in it; the next audit will show them."
                else "Pull request opened. Merge it to record the acceptance; the next audit will show it. Decisions you make before merging are added to it."
                mutateView { it.copy(acceptDraft = null, message = UiMessage(text, false, proposal.url)) }
            } catch (e: GitHubException) {
                mutateView { it.copy(message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: IllegalArgumentException) {
                mutateView { it.copy(message = UiMessage(e.message ?: "Invalid acceptance.", true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutateView { it.copy(message = UiMessage(unexpected(e), true)) }
            } finally {
                mutateView { it.copy(busy = false) }
            }
        }
    }

    /** Reads the AI explanation the audit published for one finding, if any, from the commit the list was read at. */
    @NetworkAction
    fun loadExplanation(fingerprint: String) {
        val view = ui.findingsView ?: return
        if (view.explanation == ExplanationState.Loading) return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val snapshot = (state.findings as? FindingsLoad.Ready)?.snapshot ?: return
        val finding = snapshot.findings.firstOrNull { it.fingerprint == fingerprint } ?: return
        if (finding.isSecret || snapshot.ref.isEmpty()) return
        mutateView { it.copy(explanation = ExplanationState.Loading) }
        viewModelScope.launch(io) {
            try {
                val raw = client.readFile(state.target.repo, AiExplanation.path(snapshot.index.runId, fingerprint), snapshot.ref)
                val result = if (raw == null) ExplanationState.Missing
                else try { ExplanationState.Ready(AiExplanation.parse(raw)) } catch (e: FindingsFormatException) { ExplanationState.Rejected(e.message.orEmpty()) }
                mutateView { if (it.detail == fingerprint) it.copy(explanation = result) else it }
            } catch (e: GitHubException) {
                mutateView { it.copy(explanation = ExplanationState.None, message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutateView { it.copy(explanation = ExplanationState.None, message = UiMessage(unexpected(e), true)) }
            }
        }
    }

    /**
     * Prepares an issue for a non-secret finding and finds out whether the repository is public, so the
     * confirmation can say so. Nothing is posted until [confirmIssue].
     */
    @NetworkAction
    fun requestIssue(fingerprint: String) {
        val view = ui.findingsView ?: return
        if (view.busy) return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val snapshot = (state.findings as? FindingsLoad.Ready)?.snapshot ?: return
        val finding = snapshot.findings.firstOrNull { it.fingerprint == fingerprint } ?: return
        if (finding.isSecret) {
            mutateView { it.copy(message = UiMessage("Secret findings never get an issue: an issue would publish the secret's location.", true)) }
            return
        }
        mutateView { it.copy(busy = true, message = null) }
        viewModelScope.launch(io) {
            try {
                val info = client.repoInfo(state.target.repo)
                val draft = IssueDraft(fingerprint, IssueText.title(finding), IssueText.body(state.target.repo, snapshot.index, finding), isPublic = !info.isPrivate)
                mutateView { it.copy(issueDraft = draft) }
            } catch (e: GitHubException) {
                mutateView { it.copy(message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutateView { it.copy(message = UiMessage(unexpected(e), true)) }
            } finally {
                mutateView { it.copy(busy = false) }
            }
        }
    }

    /** Posts the drafted issue. Only reachable after the user has seen the confirmation. */
    @NetworkAction
    fun confirmIssue() {
        val view = ui.findingsView ?: return
        val draft = view.issueDraft ?: return
        if (view.busy) return
        val state = ui.targets.firstOrNull { it.target.key == view.key } ?: return
        val finding = (state.findings as? FindingsLoad.Ready)?.snapshot?.findings?.firstOrNull { it.fingerprint == draft.fingerprint }
        if (finding == null || finding.isSecret) {
            mutateView { it.copy(issueDraft = null) }
            return
        }
        mutateView { it.copy(busy = true, message = null) }
        viewModelScope.launch(io) {
            try {
                val url = client.createIssue(state.target.repo, draft.title, draft.body)
                mutateView { it.copy(issueDraft = null, message = UiMessage("Issue created.", false, url)) }
            } catch (e: GitHubException) {
                mutateView { it.copy(message = UiMessage(e.message.orEmpty(), true)) }
            } catch (e: IllegalArgumentException) {
                mutateView { it.copy(message = UiMessage(e.message ?: "Invalid issue.", true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutateView { it.copy(message = UiMessage(unexpected(e), true)) }
            } finally {
                mutateView { it.copy(busy = false) }
            }
        }
    }

    @NetworkAction
    fun checkWorkflow(key: String) = withTarget(key) { target ->
        val branch = client.defaultBranch(target.repo)
        val present = client.readFile(target.repo, CallerWorkflow.PATH, branch) != null
        update(key) {
            it.copy(
                hasWorkflow = present,
                message = UiMessage(
                    if (present) "The Assay workflow is already in ${target.repo.slug}."
                    else "${target.repo.slug} has no Assay workflow yet.",
                    isError = false,
                ),
            )
        }
    }

    @NetworkAction
    fun proposeWorkflow(key: String) = withTarget(key) { target ->
        val url = client.proposeCallerWorkflow(target.repo, CallerWorkflow.PATH, CallerWorkflow.render(ASSAY_REF))
        update(key) { it.copy(hasWorkflow = true, message = UiMessage("Pull request opened. Review and merge it in GitHub.", false, url)) }
    }

    /**
     * Opens a pull request that rewrites the app's Assay workflow to call the engine this app was built for
     * ([ASSAY_REF]). Results from an older engine read Not checked until it is merged and a check has run again.
     * The runner label already in the file is kept.
     */
    @NetworkAction
    fun updateWorkflow(key: String) = withTarget(key) { target ->
        val url = client.proposeFileChange(
            target.repo,
            CallerWorkflow.PATH,
            branchPrefix = "assay/update-audit-workflow",
            commitMessage = "Update the Assay audit workflow",
            title = "Update the Assay audit workflow",
            body = "Points `${CallerWorkflow.PATH}` at Assay ${ASSAY_REF.take(7)}, the engine this version of the Assay app " +
                "reads. Results from the older engine read Not checked until this is merged and the check runs again.\n\n" +
                "Review it before merging. Nothing runs until someone starts it.",
        ) { current ->
            CallerWorkflow.render(
                ASSAY_REF,
                current?.let(CallerWorkflow::runnerLabelIn) ?: CallerWorkflow.HOSTED_RUNNER,
                current?.let(CallerWorkflow::settingsIn) ?: CallerWorkflow.Settings(),
            )
        }
        update(key) { it.copy(hasWorkflow = true, message = UiMessage("Pull request opened. Review and merge it in GitHub, then run the check again.", false, url)) }
    }

    @NetworkAction
    fun runAudit(key: String, scanners: String, buildApk: Boolean) = withTarget(key) { target ->
        val branch = client.defaultBranch(target.repo)
        try {
            client.dispatchWorkflow(
                target.repo,
                CallerWorkflow.FILE,
                branch,
                mapOf(
                    "output_branch" to target.outputBranch,
                    "scanners" to scanners,
                    "build_apk" to buildApk.toString(),
                ),
            )
        } catch (e: GitHubException.NotFound) {
            update(key) {
                it.copy(
                    hasWorkflow = false,
                    message = UiMessage("The Assay workflow is not on $branch of ${target.repo.slug} yet. Merge the pull request that adds it, then try again.", true),
                )
            }
            return@withTarget
        }
        update(key) {
            it.copy(message = UiMessage("Audit requested. Tap Refresh to follow it.", false), display = RunDisplay.QUEUED)
        }
    }

    @NetworkAction
    fun refresh(key: String) = withTarget(key) { target ->
        val runs = client.listWorkflowRuns(target.repo, CallerWorkflow.FILE, limit = RUN_HISTORY, perPage = RUN_HISTORY)
        val run = runs.firstOrNull()
        val index = client.readFile(target.repo, ".assay/assay-index.v1.json", target.outputBranch)
            ?.let { runCatching { IndexSummaryParser.parse(it) }.getOrNull() }
        update(key) {
            it.copy(
                latestRun = run,
                history = runs,
                index = index,
                display = RunDisplayMapper.map(run, index),
                message = if (run == null) UiMessage("No audit run found. Start one first.", false) else null,
            )
        }
    }

    @NetworkAction
    fun loadCandidates(key: String) = withTarget(key) { target ->
        val text = client.readFile(target.repo, "console.json", CANDIDATES_BRANCH)
        update(key) {
            if (text == null) {
                it.copy(candidates = null, candidatesNote = "No candidate data has been published to $CANDIDATES_BRANCH yet. Candidates are proposed and proven by the engine; see docs/RUNNER-ACTIONS.md.")
            } else {
                runCatching { ConsoleSnapshotParser.parse(text) }.fold(
                    onSuccess = { snapshot -> it.copy(candidates = snapshot, candidatesNote = null) },
                    onFailure = { error ->
                        it.copy(candidates = null, candidatesNote = "Candidate data failed validation: ${error.message}")
                    },
                )
            }
        }
    }

    /**
     * Runs [block] for the target on the IO dispatcher. A second request for a target that is
     * already busy is ignored, so a double tap cannot start two audits.
     */
    private fun withTarget(key: String, block: (RepoTarget) -> Unit) {
        val target = synchronized(lock) {
            val state = ui.targets.firstOrNull { it.target.key == key } ?: return
            if (state.busy) return
            ui = ui.copy(targets = ui.targets.map { if (it.target.key == key) it.copy(busy = true, message = null) else it })
            state.target
        }
        viewModelScope.launch(io) {
            try {
                block(target)
                mutate { it.copy(connection = Connection.Ok) }
            } catch (e: GitHubException) {
                mutate { state ->
                    state.copy(
                        connection = Connection.from(e) ?: state.connection,
                        account = if (e is GitHubException.Unauthorized) null else state.account,
                        // A failed read keeps what was read before: the list is never emptied by a bad connection.
                        targets = state.targets.map { if (it.target.key == key) it.copy(message = UiMessage(e.message.orEmpty(), true)) else it },
                    )
                }
            } catch (e: IllegalArgumentException) {
                update(key) { it.copy(message = UiMessage(e.message ?: "Invalid request.", true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(key) { it.copy(message = UiMessage(unexpected(e), true)) }
            } finally {
                update(key) { it.copy(busy = false) }
            }
        }
    }

    private fun unexpected(e: Exception) = "Something unexpected went wrong (${e::class.java.simpleName})."

    private fun update(key: String, change: (TargetState) -> TargetState) {
        mutate { state -> state.copy(targets = state.targets.map { if (it.target.key == key) change(it) else it }) }
    }

    companion object {
        /** How many recent runs the Runs room lists. */
        const val RUN_HISTORY = 5

        /** A release check runs every scanner on the source and on the release APK. */
        const val RELEASE_SCANNERS = "gitleaks,semgrep,osv,mobsf"

        /** The internal bus (fail-closed run history). The console no longer reads it; candidates have their own branch. */
        const val INTERNAL_BUS_BRANCH = "assay/audit"

        /** Candidate records and the console.json projection of them, written by the engine and the decision workflow. */
        const val CANDIDATES_BRANCH = "assay/candidates"

        /**
         * The commit of mbaliga/assay whose reusable workflows the proposed (or updated) caller runs: 3615105, engine
         * 1.27.0 (PR #39). Never a branch: the caller grants that workflow a write
         * token, so it must not change underneath a merged pull request. Results from an older engine read Not checked
         * ([ReleaseVerdicts.MIN_ENGINE_VERSION]) and offer "Update the workflow". Raise both together, deliberately,
         * when a newer engine is verified (after #39 merges, its merge commit).
         */
        const val ASSAY_REF = "36151058a148867880b5599b9a1e7f35ce800fb2"
    }
}
