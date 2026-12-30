package dev.assay

import dev.assay.ui.ConsoleActions

/** Deterministic UI state for screenshot and accessibility tests. No network, no clock. */
object TestFixtures {
    private val sha = "a".repeat(40)

    private fun run(number: Int, status: String, conclusion: String?) = WorkflowRun(
        id = number.toLong(), status = status, conclusion = conclusion,
        htmlUrl = "https://github.com/octo/widget/actions/runs/$number", headSha = sha,
        createdAt = "2026-11-04T01:00:00Z", runNumber = number,
    )

    private fun index(completeness: String, explanation: String?, findings: Int) = IndexSummary(
        runId = "20261104T010000Z-aaaaaaa", sourceCommit = sha, completeness = completeness,
        explanation = explanation, finishedAt = "2026-11-04T01:09:00Z", findingCount = findings, provingTestCount = 0,
        files = listOf(IndexFile("findings.sarif", findings, "d".repeat(64))),
        startedAt = "2026-11-04T01:00:30Z", toolName = "assay", toolVersion = "1.1.0",
    )

    private fun snapshotOf(sarif: String, runId: String, completeness: String = "COMPLETE", explanation: String? = null, previous: String? = null): FindingsSnapshot {
        val index = FindingsParser.parseIndex(FindingsFixtures.index(sarif, runId, completeness, explanation))
        val findings = FindingsParser.parseFindings(sarif, index)
        val diff = previous?.let {
            val before = FindingsParser.parseFindings(it, FindingsParser.parseIndex(FindingsFixtures.index(it, "20261103T010000Z-bbbbbbb")))
            FindingsComparer.compare(findings, completeness == "COMPLETE", "20261103T010000Z-bbbbbbb", before)
        }
        // Every scanner ran, except MobSF in the PARTIAL fixture, whose explanation says it failed.
        val scanners = if (completeness == "COMPLETE") ScannerCoverage.ALL else ScannerCoverage(ScannerCoverage.ALL.states + ("mobsf" to "failed"))
        return FindingsSnapshot(
            index, findings, diff, if (diff == null) "No earlier complete run could be read, so \"new since last run\" is unavailable." else null,
            scanners = scanners,
        )
    }

    private val plain: FindingsSnapshot = snapshotOf(
        FindingsFixtures.sample70(), "20261104T035532Z-cccbd69",
        previous = FindingsFixtures.sarif(keep = { it >= 5 }),
    )

    /** The first Semgrep finding carries a live acceptance, and one OSV finding has an expired one. */
    val widgetFindings: FindingsSnapshot = plain.copy(
        risk = plain.findings.let { all ->
            val accepted = all.first { it.scanner == "Semgrep" }
            val expired = all.first { it.scanner == "OSV-Scanner" }
            AcceptedRiskReport(
                accepted = mapOf(accepted.fingerprint to AcceptedRiskEntry(accepted.fingerprint, "Only loads our own bundled pages", "human:octocat", "2026-11-20", "2027-02-18")),
                expired = mapOf(expired.fingerprint to AcceptedRiskEntry(expired.fingerprint, "Waiting for the upstream fix", "human:octocat", "2026-08-01", "2026-11-01")),
                error = null,
                present = true,
            )
        },
    )
    private val gadgetFindings: FindingsSnapshot = snapshotOf(
        FindingsFixtures.sarif(keep = { it < 67 }), "20261104T034741Z-6270718", "PARTIAL", "mobsf failed: MobSF did not become ready",
    )

    /** A fixed "loaded at" time, so screenshots never depend on the clock: 2026-12-22 09:30 UTC. */
    const val LOADED_AT = 1_797_931_800_000L

    val state: ConsoleUiState = ConsoleUiState(
        today = java.time.LocalDate.of(2026, 12, 22),
        tokenSaved = true,
        account = "octocat",
        // Most screens are shown as a Pro user sees them; the free version has its own states below.
        pro = ProState(status = ProStatus.PRO, verified = true, billingAvailable = true, price = PriceState.Ready("$39.00")),
        selectedKey = "octo/widget@assay/output",
        targets = listOf(
            TargetState(
                target = RepoTarget(RepoRef("octo", "widget"), "assay/output"),
                hasWorkflow = true,
                latestRun = run(12, "completed", "success"),
                index = index("COMPLETE", null, 70),
                display = RunDisplay.COMPLETE,
                candidates = DemoData.snapshot(),
                findings = FindingsLoad.Ready(widgetFindings),
                hidden = setOf(widgetFindings.findings.last().fingerprint),
                isPrivate = false,
                loadedAt = LOADED_AT,
            ),
            TargetState(
                target = RepoTarget(RepoRef("octo", "gadget"), "assay/output"),
                hasWorkflow = true,
                latestRun = run(4, "completed", "failure"),
                index = index("PARTIAL", "mobsf failed: MobSF did not become ready", 67),
                display = RunDisplay.PARTIAL,
                message = UiMessage("Audit requested. Tap Refresh to follow it.", false),
                findings = FindingsLoad.Ready(gadgetFindings),
                isPrivate = true,
                loadedAt = LOADED_AT,
                fromCache = true,
            ),
            TargetState(
                target = RepoTarget(RepoRef("octo", "gizmo"), "assay/output"),
                hasWorkflow = false,
                latestRun = run(1, "in_progress", null),
                display = RunDisplay.RUNNING,
                message = UiMessage("Could not reach GitHub: timeout", true),
            ),
        ),
    )

    val firstRunFresh: ConsoleUiState = ConsoleUiState(firstRun = true)

    /** The release check of one app in detail: blocking first, then to review, accepted risks, not checked, history. */
    val releaseDetailState: ConsoleUiState = state.copy(
        releaseKey = "octo/widget@assay/output",
        targets = state.targets.mapIndexed { i, t ->
            if (i != 0) t else t.copy(
                releaseHistory = listOf(
                    HistoryEntry("20261104T035532Z-cccbd69", "a".repeat(40), "2026-11-04T03:55:32Z", Verdict.NOT_READY, "3 blocking findings, the worst a SEV1 Gitleaks finding (generic-api-key).", 3, 60),
                    HistoryEntry(null, "b".repeat(40), "2026-11-03T01:00:00Z", Verdict.NOT_CHECKED, "Run #11 ended without publishing results (failure).", runNumber = 11, runUrl = "https://github.com/octo/widget/actions/runs/11"),
                    HistoryEntry("20261028T010000Z-ddddddd", "c".repeat(40), "2026-10-28T01:09:00Z", Verdict.READY, "All four scanners ran and nothing blocks this release.", 0, 4),
                ),
            )
        },
    )

    /** The free version: the first public app is checked, the others say why not. */
    val freeState: ConsoleUiState = state.copy(pro = ProState(status = ProStatus.FREE, verified = true, billingAvailable = true, price = PriceState.Ready("$39.00")))

    val proScreenFree: ConsoleUiState = freeState.copy(pro = freeState.pro.copy(open = true))

    val proScreenUnavailable: ConsoleUiState = freeState.copy(
        pro = ProState(status = ProStatus.FREE, billingAvailable = false, price = PriceState.Unavailable("Google Play billing is not available on this device (no Play Store, an emulator without one, or Play is blocked)"), open = true),
    )

    val proScreenPending: ConsoleUiState = freeState.copy(
        pro = ProState(status = ProStatus.PENDING, verified = true, billingAvailable = true, price = PriceState.Ready("$39.00"), open = true,
            message = UiMessage("Your purchase is pending with Google Play (for example, waiting for payment). Pro unlocks when Google Play confirms it.", false)),
    )

    /** Offline: the results read earlier stay, each saying when it was loaded. */
    val offlineState: ConsoleUiState = state.copy(connection = Connection.Offline("Could not reach GitHub: Unable to resolve host"))

    /** GitHub rejected the token: the reconnect steps are on the release check itself. */
    val tokenRejectedState: ConsoleUiState = state.copy(account = null, connection = Connection.TokenRejected)

    val rateLimitedState: ConsoleUiState = state.copy(connection = Connection.RateLimited(resetEpochSeconds = 1_797_935_400L, retryAfterSeconds = null))

    val sampleState: ConsoleUiState = state.copy(overlay = Overlay.Sample(null))

    val sampleDetailState: ConsoleUiState = state.copy(overlay = Overlay.Sample("sample/payments"))

    val firstRunHalfway: ConsoleUiState = ConsoleUiState(firstRun = true, tokenSaved = true, account = "octocat")

    val modelsState: ConsoleUiState = state.copy(modelsOpen = true, modelProvider = "asom")

    val findingsListState: ConsoleUiState = state.copy(findingsView = FindingsView("octo/widget@assay/output"))

    val findingDetailState: ConsoleUiState = state.copy(
        findingsView = FindingsView(
            "octo/widget@assay/output",
            detail = widgetFindings.findings.first { it.scanner == "Semgrep" }.fingerprint,
        ),
    )

    val findingExplanationState: ConsoleUiState = findingDetailState.copy(
        findingsView = findingDetailState.findingsView!!.copy(
            explanation = ExplanationState.Ready(
                AiExplanation(
                    "CLOUD", "anthropic", "claude-sonnet-5-5",
                    "The WebView runs JavaScript from any page it loads. If it can load untrusted content, that content can call into your app. Turn JavaScript off unless this view only ever shows pages you control, and never expose native methods to it.",
                ),
            ),
        ),
    )

    private val candidateId = "cand1-" + "a".repeat(20)

    private fun candidateSnapshot(lifecycle: String) = ConsoleSnapshot(
        generatedAt = "2026-12-02T00:00:00Z", availability = ConsoleAvailability.READY, reason = null,
        sourceRepo = "octo/widget", sourceCommit = "b".repeat(40), runId = "run-1", findings = emptyList(),
        candidates = listOf(ConsoleCandidate(candidateId, "c".repeat(64), lifecycle, 3, "assay/fix/$candidateId", lifecycle == "approved")),
    )

    private fun withCandidate(lifecycle: String, open: Boolean): ConsoleUiState = state.copy(
        targets = state.targets.mapIndexed { i, t -> if (i == 0) t.copy(candidates = candidateSnapshot(lifecycle)) else t },
        candidateView = if (open) CandidateView(
            "octo/widget@assay/output", candidateId,
            diff = CompareSummary(2, 3, 1, listOf("README.md", "app/src/main/kotlin/Web.kt"), false),
        ) else null,
    )

    val immersiveState: ConsoleUiState = state.copy(appearance = Appearance(immersive = true))

    val runDetailState: ConsoleUiState = state.copy(runDetailKey = state.targets.first().target.key)

    val candidatesListState: ConsoleUiState = withCandidate("proof_passed", open = false)
    val candidateProofPassedState: ConsoleUiState = withCandidate("proof_passed", open = true)
    val candidateApprovedState: ConsoleUiState = withCandidate("approved", open = true)
    val candidateWorkState: ConsoleUiState = candidateProofPassedState.copy(account = "octocat", appearance = Appearance(guidance = Guidance.WORK))
    val candidateExpertState: ConsoleUiState = candidateProofPassedState.copy(account = "octocat", appearance = Appearance(guidance = Guidance.EXPERT))
    val candidateRejectReasonState: ConsoleUiState = candidateProofPassedState.copy(
        account = "octocat",
        candidateView = candidateProofPassedState.candidateView!!.copy(confirm = "reject", rejectReason = "Changes the settings screen"),
    )
    val candidatesBookmarkedState: ConsoleUiState = candidatesListState.copy(
        marks = LocalMarks(bookmarks = setOf(candidateId)),
        targets = candidatesListState.targets.mapIndexed { i, t ->
            if (i == 0) t.copy(candidates = t.candidates!!.copy(findings = listOf(ConsoleFinding("c".repeat(64), "Semgrep", "android.webview.js-enabled", "SEV2", "m", "app/A.kt", 3, listOf(candidateId))))) else t
        },
    )

    private fun repo(name: String, private: Boolean = false, workflow: Boolean? = false, archived: Boolean = false, push: Boolean = true) =
        RepoSummary(RepoRef("octo", name), private, "main", archived, push, workflow)

    val pickerState: ConsoleUiState = state.copy(
        picker = PickerState(
            items = listOf(
                repo("widget", workflow = true),
                repo("gadget"),
                repo("ledger", private = true),
                repo("attic", archived = true),
                repo("upstream", push = false),
                repo("mystery", workflow = null),
            ),
            nextPage = 2,
            loaded = true,
            selected = setOf("octo/gadget", "octo/ledger"),
            selfHostedPrivate = true,
            results = listOf(
                FleetResult(RepoRef("octo", "gadget"), FleetOutcome.Opened("https://github.com/octo/gadget/pull/1")),
                FleetResult(RepoRef("octo", "widget"), FleetOutcome.AlreadyPresent),
                FleetResult(RepoRef("octo", "ledger"), FleetOutcome.Failed("GitHub refused the request (HTTP 403): Resource not accessible", 403)),
                FleetResult(RepoRef("octo", "attic"), FleetOutcome.NotAttempted("GitHub rejected the token on an earlier repository.")),
            ),
        ),
    )

    object NoopActions : ConsoleActions {
        override fun pickApk() = Unit
        override fun pickSnapshot() = Unit
        override fun openSample() = Unit
        override fun closeOverlay() = Unit
        override fun openUrl(url: String) = Unit
        override fun shareText(title: String, text: String) = Unit
        override fun saveToken(token: String): Boolean = true
        override fun clearToken() = Unit
        override fun verifyToken() = Unit
        override fun dismissBanner() = Unit
        override fun addTarget(ownerRepo: String, branch: String) = Unit
        override fun removeTarget(key: String) = Unit
        override fun selectTarget(key: String) = Unit
        override fun checkWorkflow(key: String) = Unit
        override fun proposeWorkflow(key: String) = Unit
        override fun updateWorkflow(key: String) = Unit
        override fun runAudit(key: String, scanners: String, buildApk: Boolean) = Unit
        override fun refresh(key: String) = Unit
        override fun loadCandidates(key: String) = Unit
        override fun openPicker() = Unit
        override fun closePicker() = Unit
        override fun loadRepositories(more: Boolean) = Unit
        override fun setPickerQuery(query: String) = Unit
        override fun togglePicked(slug: String) = Unit
        override fun setSelfHostedPrivate(enabled: Boolean, label: String) = Unit
        override fun setEphemeralRunner(ephemeral: Boolean) = Unit
        override fun proposeSelected() = Unit
        override fun finishFirstRun() = Unit
        override fun openFindings(key: String) = Unit
        override fun closeFindings() = Unit
        override fun setFindingsScanner(scanner: String?) = Unit
        override fun setOnlyNew(enabled: Boolean) = Unit
        override fun setShowHidden(enabled: Boolean) = Unit
        override fun openFinding(fingerprint: String?) = Unit
        override fun hideFinding(fingerprint: String) = Unit
        override fun unhideFinding(fingerprint: String) = Unit
        override fun loadFindings(key: String) = Unit
        override fun loadFleet() = Unit
        override fun loadExplanation(fingerprint: String) = Unit
        override fun requestIssue(fingerprint: String) = Unit
        override fun confirmIssue() = Unit
        override fun cancelIssue() = Unit
        override fun askPropose(fingerprint: String) = Unit
        override fun cancelPropose() = Unit
        override fun confirmPropose() = Unit
        override fun setModelProvider(spec: String) = Unit
        override fun openModels() = Unit
        override fun closeModels() = Unit
        override fun setHideAccepted(hide: Boolean) = Unit
        override fun askAccept(fingerprint: String) = Unit
        override fun setAcceptReason(reason: String) = Unit
        override fun setAcceptDays(days: Int) = Unit
        override fun cancelAccept() = Unit
        override fun confirmAccept() = Unit
        override fun openCandidate(key: String, candidateId: String) = Unit
        override fun closeCandidate() = Unit
        override fun loadCandidateDiff() = Unit
        override fun askDecision(decision: String) = Unit
        override fun cancelDecision() = Unit
        override fun confirmDecision() = Unit
        override fun openFixPr() = Unit
        override fun setTheme(theme: ThemeChoice) = Unit
        override fun openRunDetail(key: String) = Unit
        override fun closeRunDetail() = Unit
        override fun setGuidance(guidance: Guidance) = Unit
        override fun setImmersive(enabled: Boolean) = Unit
        override fun setHaptics(enabled: Boolean) = Unit
        override fun setDensity(density: Density) = Unit
        override fun toggleBookmark(candidateId: String) = Unit
        override fun snooze(key: String, marker: String) = Unit
        override fun unsnooze(key: String) = Unit
        override fun approveByHold() = Unit
        override fun setRejectReason(text: String) = Unit
        override fun openSampleApp(app: String?) = Unit
        override fun openSampleCandidate() = Unit
        override fun openReleaseDetail(key: String) = Unit
        override fun closeReleaseDetail() = Unit
        override fun openReleaseFinding(key: String, fingerprint: String) = Unit
        override fun runReleaseCheck(key: String) = Unit
        override fun loadHistory(key: String) = Unit
        override fun openPro() = Unit
        override fun closePro() = Unit
        override fun buyPro() = Unit
        override fun restorePro() = Unit
    }
}
