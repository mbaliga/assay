package dev.assay.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import dev.assay.BenchMark
import dev.assay.BenchItem
import dev.assay.BenchDestination
import dev.assay.Bench
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import dev.assay.CandidateShelf
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import dev.assay.Overlay
import dev.assay.RepoTarget
import dev.assay.HandOff
import dev.assay.RunDisplay
import dev.assay.RunDisplayMapper
import dev.assay.TokenGuide
import dev.assay.TargetState
import dev.assay.UiMessage

/**
 * The rooms, in compass order: West, North, the origin (Bench), East, South. The tab bar is the compass, so every room
 * is a tap away; swipes move between the origin and its east and west neighbours, and Back returns to the origin.
 */
enum class Tab(val label: String, val glyph: Glyph) {
    REPOS("Repos", Glyph.TRIANGLE),
    RUNS("Runs", Glyph.PLAY),
    HOME("Bench", Glyph.CIRCLE_OUTLINE),
    CANDIDATES("Candidates", Glyph.DIAMOND_OUTLINE),
    SETTINGS("Settings", Glyph.DOT),
}

/** The four ways to move between rooms. West is Repos, east Candidates, north Runs and south Settings, from the Bench. */
enum class Direction(val label: String) { WEST("west"), EAST("east"), NORTH("north"), SOUTH("south") }

/**
 * The one rule for moving between rooms, shared by swipes, keys, the compass and TalkBack actions. From the Bench each
 * direction reaches a room; from a room only the way back to the Bench is a move. Null: no room that way.
 */
fun roomMove(tab: Tab, direction: Direction): Tab? = when (tab) {
    Tab.HOME -> when (direction) {
        Direction.WEST -> Tab.REPOS
        Direction.EAST -> Tab.CANDIDATES
        Direction.NORTH -> Tab.RUNS
        Direction.SOUTH -> Tab.SETTINGS
    }
    Tab.REPOS -> if (direction == Direction.EAST) Tab.HOME else null
    Tab.CANDIDATES -> if (direction == Direction.WEST) Tab.HOME else null
    Tab.RUNS -> if (direction == Direction.SOUTH) Tab.HOME else null
    Tab.SETTINGS -> if (direction == Direction.NORTH) Tab.HOME else null
}

/** Where a horizontal swipe from [tab] goes. Swiping right reveals the room to the west. Null: no room that way. */
fun swipeTarget(tab: Tab, towardsEast: Boolean): Tab? = roomMove(tab, if (towardsEast) Direction.EAST else Direction.WEST)

/** A room asked for from outside, by a widget press. [count] tells two presses for the same room apart. */
data class RoomJump(val tab: Tab, val count: Int)

/** Everything the UI can ask for. Network-touching members are called only from button taps. */
interface ConsoleActions {
    fun pickApk()
    fun pickSnapshot()
    fun openSample()
    fun closeOverlay()
    fun openUrl(url: String)

    /** Hands plain text to another app through the system share sheet. The person picks the app; nothing is sent by Assay. */
    fun shareText(title: String, text: String)

    /** Returns true when the token was stored, so the field can be cleared. */
    fun saveToken(token: String): Boolean
    fun clearToken()
    fun verifyToken()
    fun dismissBanner()

    fun addTarget(ownerRepo: String, branch: String)
    fun removeTarget(key: String)
    fun selectTarget(key: String)
    fun checkWorkflow(key: String)
    fun proposeWorkflow(key: String)

    /** Opens a pull request that points the app's Assay workflow at the engine this app was built for. */
    fun updateWorkflow(key: String)
    fun runAudit(key: String, scanners: String, buildApk: Boolean)
    fun refresh(key: String)
    fun loadCandidates(key: String)

    fun openPicker()
    fun closePicker()
    fun loadRepositories(more: Boolean)
    fun setPickerQuery(query: String)
    fun togglePicked(slug: String)
    fun setSelfHostedPrivate(enabled: Boolean, label: String)
    fun setEphemeralRunner(ephemeral: Boolean)
    fun proposeSelected()

    fun finishFirstRun()
    fun openFindings(key: String)
    fun closeFindings()
    fun setFindingsScanner(scanner: String?)
    fun setOnlyNew(enabled: Boolean)
    fun setShowHidden(enabled: Boolean)
    fun openFinding(fingerprint: String?)
    fun hideFinding(fingerprint: String)
    fun unhideFinding(fingerprint: String)
    fun loadFindings(key: String)
    fun loadFleet()
    fun loadExplanation(fingerprint: String)
    fun requestIssue(fingerprint: String)
    fun confirmIssue()
    fun cancelIssue()
    fun askPropose(fingerprint: String)
    fun cancelPropose()
    fun confirmPropose()
    fun setModelProvider(spec: String)
    fun openModels()
    fun closeModels()
    fun setHideAccepted(hide: Boolean)
    fun askAccept(fingerprint: String)
    fun setAcceptReason(reason: String)
    fun setAcceptDays(days: Int)
    fun cancelAccept()
    fun confirmAccept()

    fun openCandidate(key: String, candidateId: String)
    fun closeCandidate()
    fun openRunDetail(key: String)
    fun closeRunDetail()
    fun loadCandidateDiff()
    fun askDecision(decision: String)
    fun cancelDecision()
    fun confirmDecision()
    fun openFixPr()
    fun setTheme(theme: dev.assay.ThemeChoice)
    fun setGuidance(guidance: dev.assay.Guidance)
    fun setImmersive(enabled: Boolean)
    fun setHaptics(enabled: Boolean)
    fun setDensity(density: dev.assay.Density)
    fun toggleBookmark(candidateId: String)
    fun snooze(key: String, marker: String)
    fun unsnooze(key: String)
    fun approveByHold()
    fun setRejectReason(text: String)

    /** The sample release check: [app] opens one sample app, null the list. Sample data, never evidence. */
    fun openSampleApp(app: String?)
    /** The older sample: a proposed fix (candidate) with its proof. */
    fun openSampleCandidate()
    fun openReleaseDetail(key: String)
    fun closeReleaseDetail()
    /** Opens one finding from the release check; Back returns to the release check. */
    fun openReleaseFinding(key: String, fingerprint: String)
    fun runReleaseCheck(key: String)
    fun loadHistory(key: String)
    fun openPro()
    fun closePro()
    fun buyPro()
    fun restorePro()
}

@Composable
fun AssayRoot(
    ui: ConsoleUiState,
    actions: ConsoleActions,
    initialTab: Tab = Tab.HOME,
    initialZoomedOut: Boolean = false,
    playLoader: Boolean = false,
    /** Where felt feedback goes; null is the device's haptics through Hyle. Tests pass a recorder. */
    feedbackSink: Feedback? = null,
    /** Which first-run step opens (0, 1 or 2); tests pass it to show each step. */
    initialFirstRunStep: Int = 0,
    jump: RoomJump? = null,
) {
    androidx.compose.runtime.CompositionLocalProvider(LocalDensityChoice provides ui.appearance.density) {
        AssayRootContent(ui, actions, initialTab, initialZoomedOut, playLoader, feedbackSink, initialFirstRunStep, jump)
    }
}

@Composable
private fun AssayRootContent(
    ui: ConsoleUiState,
    actions: ConsoleActions,
    initialTab: Tab,
    initialZoomedOut: Boolean,
    playLoader: Boolean,
    feedbackSink: Feedback?,
    initialFirstRunStep: Int,
    jump: RoomJump?,
) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var loading by rememberSaveable { mutableStateOf(playLoader) }
    val feedback = rememberFeedback(ui.appearance.haptics, feedbackSink)
    if (loading) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { CellGrowthLoader { loading = false } }
        return
    }
    val overlay = ui.overlay
    val picker = ui.picker
    val view = ui.findingsView
    val candidate = ui.candidateView
    val models = ui.modelsOpen
    val runDetail = ui.runDetailKey?.let { k -> ui.targets.firstOrNull { it.target.key == k } }
    val release = ui.releaseKey?.let { k -> ui.targets.firstOrNull { it.target.key == k } }
    val proOpen = ui.pro.open
    // Z position: the Bench zoomed out to the Portfolio. Saved with the room so a restart returns to it.
    var zoomedOut by rememberSaveable { mutableStateOf(initialZoomedOut) }
    val inRoom = overlay == null && picker == null && view == null && candidate == null && !models && !ui.firstRun && runDetail == null &&
        release == null && !proOpen
    // Back from any cardinal room returns to the origin (registered first, so every more specific handler wins).
    BackHandler(enabled = tab != Tab.HOME && inRoom) { tab = Tab.HOME }
    BackHandler(enabled = tab == Tab.HOME && zoomedOut && inRoom) { zoomedOut = false }
    BackHandler(enabled = overlay == null && runDetail != null && picker == null && candidate == null && view == null && !models) { actions.closeRunDetail() }
    BackHandler(enabled = overlay == null && release != null && picker == null && candidate == null && view == null && !models) { actions.closeReleaseDetail() }
    BackHandler(enabled = overlay != null) {
        if (overlay is Overlay.Sample && overlay.selected != null) actions.openSampleApp(null) else actions.closeOverlay()
    }
    BackHandler(enabled = overlay == null && picker != null) { actions.closePicker() }
    BackHandler(enabled = overlay == null && models) { actions.closeModels() }
    BackHandler(enabled = overlay == null && picker == null && candidate != null) { actions.closeCandidate() }
    BackHandler(enabled = overlay == null && picker == null && candidate == null && view != null) {
        if (view?.detail != null && !view.fromRelease) actions.openFinding(null) else actions.closeFindings()
    }
    BackHandler(enabled = overlay == null && proOpen) { actions.closePro() }
    ImmersiveSystemBars(ui.appearance.immersive && inRoom)
    val scroll = rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(jump) {
        if (jump != null) {
            tab = jump.tab
            zoomedOut = false
            scroll.scrollTo(0)
        }
    }
    // A new room opens at its top, so what you read first is the start of it and a pull down always means "north".
    androidx.compose.runtime.LaunchedEffect(tab, zoomedOut) { scroll.scrollTo(0) }
    // The release check's own screens open at their top too: a detail opened from far down the list, Assay Pro, the
    // sample and each app in it, and the release check after the first run ends. (Each first-run step does the same,
    // inside FirstRunScreen.)
    androidx.compose.runtime.LaunchedEffect(release?.target?.key, proOpen, overlay?.javaClass, (overlay as? Overlay.Sample)?.selected, ui.firstRun) { scroll.scrollTo(0) }
    val keyFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { keyFocus.requestFocus() } }
    Scaffold(
        modifier = Modifier.roomKeys(inRoom && !(tab == Tab.HOME && zoomedOut), tab) { feedback.settle(); tab = it }.focusRequester(keyFocus).focusable(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (inRoom && ui.appearance.immersive) {
                ImmersiveStrip(tab.label, Bench.needsYou(ui.targets, ui.tokenSaved, ui.account, ui.marks).size, onShowControls = { actions.setImmersive(false) })
            }
        },
        bottomBar = { if (inRoom && !ui.appearance.immersive) TabBar(tab) { tab = it } },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .pinchZoom(enabled = inRoom && tab == Tab.HOME) { pinch -> zoomedOut = pinch == Pinch.OUT }
                .roomActions(inRoom, tab, zoomedOut, onMove = { feedback.settle(); tab = it }, onZoom = { feedback.settle(); zoomedOut = it })
                .roomSwipes(enabled = inRoom && !(tab == Tab.HOME && zoomedOut), tab) { feedback.settle(); tab = it }
                .verticalRoomPulls(
                    inRoom && !(tab == Tab.HOME && zoomedOut), tab,
                    onRefresh = {
                        val target = ui.targets.firstOrNull { it.target.key == ui.selectedKey } ?: ui.targets.firstOrNull()
                        if (target != null && !target.busy && overlay == null && candidate == null && runDetail == null && view == null) {
                            when (tab) {
                                Tab.RUNS -> { feedback.settle(); actions.refresh(target.target.key) }
                                Tab.CANDIDATES -> { feedback.settle(); actions.loadCandidates(target.target.key) }
                                else -> Unit
                            }
                        }
                    },
                ) { feedback.settle(); tab = it }
                .verticalScroll(scroll)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            ui.banner?.let { Banner(it, actions) }
            when (overlay) {
                is Overlay.Loading -> LoadingScreen(overlay)
                is Overlay.LocalReport -> LocalReportScreen(overlay.report, actions)
                is Overlay.Snapshot -> SnapshotScreen(overlay.snapshot, overlay.trust, actions)
                is Overlay.Sample -> SampleReleaseScreen(overlay.selected, actions)
                null -> if (proOpen) ProScreen(ui, actions) else if (models) ModelsScreen(ui, actions) else if (picker != null) AddFromGitHubScreen(picker, actions, ui.pro.isPro) else if (candidate != null) {
                    CandidateRoute(ui, candidate, actions, feedback)
                } else if (ui.firstRun) {
                    FirstRunScreen(ui, actions, initialFirstRunStep, scroll)
                } else if (view != null) {
                    FindingsRoute(ui, view, actions)
                } else if (release != null) {
                    ReleaseDetailScreen(ui, release, actions)
                } else if (runDetail != null) {
                    RunDetailScreen(runDetail, actions)
                } else when (tab) {
                    Tab.HOME -> if (zoomedOut) {
                        PortfolioScreen(ui.targets, onZoomIn = { zoomedOut = false }, onOpen = { key -> actions.selectTarget(key); zoomedOut = false })
                    } else BenchScreen(ui, actions, onZoomOut = { zoomedOut = true }) { tab = it }
                    Tab.REPOS -> ReposScreen(ui, actions)
                    Tab.RUNS -> RunsScreen(ui, actions)
                    Tab.CANDIDATES -> CandidatesScreen(ui, actions)
                    Tab.SETTINGS -> SettingsScreen(ui, actions)
                }
            }
        }
    }
}

/**
 * The compass. Hyle's file-tab bar, one tab per room in compass order. Each tab's spoken label is the room's name, and
 * the selected tab is cut from the same material as the room (shape and weight), not just coloured.
 */
@Composable
private fun TabBar(selected: Tab, onSelect: (Tab) -> Unit) {
    val specs = Tab.entries.map { tab -> com.asystemofcells.hyle.cells.HyleTabSpec(tab.label) { color -> drawGlyph(tab.glyph, color) } }
    // Five rooms do not fit with every label, even at normal font size, and the bar would clip the last ones (at
    // 200 % the last two vanish). Hyle shows only the selected tab's label below 380 dp, so the bar is held under
    // that width and centred on Hyle's ink; the other tabs keep their shape and a spoken name.
    Box(
        Modifier.fillMaxWidth().background(com.asystemofcells.hyle.theme.LocalHyleColors.current.ink).navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        com.asystemofcells.hyle.cells.HyleBottomTabBar(
            tabs = specs,
            selected = Tab.entries.indexOf(selected),
            onSelect = { onSelect(Tab.entries[it]) },
            modifier = Modifier.widthIn(max = 379.dp),
        )
    }
}

@Composable
private fun Banner(message: UiMessage, actions: ConsoleActions) {
    MessageLine(message.text, message.isError)
    AssayButton("Dismiss", onClick = actions::dismissBanner, secondary = true)
}

@Composable
private fun LoadingScreen(overlay: Overlay.Loading) {
    ScreenTitle(overlay.title)
    Muted(overlay.body)
    VerticalGap(16)
    Text("Working on this phone…", style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun ScreenTitle(text: String) {
    Text(text, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
    VerticalGap(6)
}

/** The origin room: what needs a person, what is running, what finished, then the portfolio and the pocket actions. */
@Composable
private fun BenchScreen(ui: ConsoleUiState, actions: ConsoleActions, onZoomOut: () -> Unit, goTo: (Tab) -> Unit) {
    ReleaseCheckSection(ui, actions, goTo)
    SectionTitle("Bench")
    Muted("What needs you, what is running, and what finished. Swipe left for Candidates, right for Repos, or use the bar below.")
    AssayButton("Zoom out to the Portfolio", onClick = onZoomOut, secondary = true)

    val needs = Bench.needsYou(ui.targets, ui.tokenSaved, ui.account, ui.marks)
    val snoozed = Bench.snoozed(ui.targets, ui.tokenSaved, ui.account, ui.marks)
    val running = Bench.running(ui.targets)
    val recent = Bench.recent(ui.targets)
    fun open(item: BenchItem) {
        item.targetKey?.let { actions.selectTarget(it) }
        when (item.destination) {
            BenchDestination.CANDIDATES -> goTo(Tab.CANDIDATES)
            BenchDestination.RUNS -> goTo(Tab.RUNS)
            BenchDestination.SETTINGS -> goTo(Tab.SETTINGS)
            BenchDestination.FINDINGS -> item.targetKey?.let { key -> actions.openFindings(key) }
        }
    }
    if (needs.isNotEmpty()) {
        SectionTitle("Needs you")
        Muted("Swipe a line left to snooze it, right to open it, or spread two fingers on it to open it. The ⋯ menu does the same.")
        needs.forEach { item ->
            BenchLine(item, menuLabel = item.snoozeKey?.let { "Snooze until the next run" }, onMenu = { item.snoozeKey?.let { actions.snooze(it, item.snoozeMarker) } }) { open(item) }
        }
    }
    if (running.isNotEmpty()) {
        SectionTitle("Running")
        running.forEach { BenchLine(it) { open(it) } }
    }
    if (recent.isNotEmpty()) {
        SectionTitle("Recent")
        recent.forEach { BenchLine(it) { open(it) } }
    }
    if (snoozed.isNotEmpty()) {
        SectionTitle("Snoozed until the next run (${snoozed.size})")
        snoozed.forEach { item ->
            BenchLine(item, menuLabel = "Bring back now", onMenu = { item.snoozeKey?.let { actions.unsnooze(it) } }) { open(item) }
        }
    }
    if (needs.isEmpty() && running.isEmpty() && recent.isEmpty() && snoozed.isEmpty()) {
        VerticalGap(12)
        Muted(
            if (ui.targets.isEmpty()) "Nothing here yet. Add repositories in Repos (west), or try one of the pocket actions below."
            else "Nothing needs you right now. Open Runs (north) to start an audit.",
        )
    }

    FleetSection(ui.targets, actions)

    SectionTitle("Pocket")
    ActionRow(
        title = "Scan an APK on this phone",
        detail = "Local quick check. Nothing leaves the phone.",
        button = "Choose APK",
        onClick = actions::pickApk,
    )
    Hairline()
    ActionRow(
        title = "Open an audit snapshot",
        detail = "A console.json file from an Assay workflow. Assay checks its format, not who made it.",
        button = "Open file",
        onClick = actions::pickSnapshot,
    )
    Hairline()
    ActionRow(
        title = "Explore the sample",
        detail = "A sample release check of three made-up apps. Clearly labelled; not evidence.",
        button = "Explore",
        onClick = actions::openSample,
    )

    SectionTitle("Connection")
    val connection = when {
        ui.account != null -> "GitHub: signed in as ${ui.account}"
        ui.tokenSaved -> "GitHub: token saved, not checked yet"
        else -> "GitHub: not connected"
    }
    Text(connection, style = MaterialTheme.typography.bodyLarge)
    VerticalGap(4)
    Muted("${ui.targets.size} repositor${if (ui.targets.size == 1) "y" else "ies"} added")

    SectionTitle("About the two kinds of check")
    InfoLine(
        "Quick check vs runner audit",
        "The quick check inspects one APK on this phone. A runner audit runs Gitleaks, Semgrep, " +
            "OSV-Scanner and MobSF on the repository in GitHub Actions and publishes the results to a " +
            "branch of the repository, which you read here.",
    )
}

/** One Bench line: a mark and a sentence that says the state in words. */
@Composable
private fun BenchLine(item: BenchItem, menuLabel: String? = null, onMenu: () -> Unit = {}, onClick: () -> Unit) {
    val glyph = when (item.mark) {
        BenchMark.READY -> Glyph.CHECK_CIRCLE
        BenchMark.FAILED -> Glyph.CROSS
        BenchMark.PARTIAL -> Glyph.HALF_CIRCLE
        BenchMark.NEW_FINDINGS -> Glyph.DIAMOND_OUTLINE
        BenchMark.RUNNING -> Glyph.PLAY
        BenchMark.STALE -> Glyph.CLOCK
        BenchMark.TOKEN -> Glyph.QUESTION
        BenchMark.RECENT -> Glyph.CIRCLE_OUTLINE
    }
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(onClickLabel = "Open", role = Role.Button, onClick = onClick)
            .lineSwipes(onLeft = if (menuLabel != null) onMenu else null, onRight = if (menuLabel != null) onClick else null)
            .pinchZoom(true) { if (it == Pinch.IN) onClick() }
            .padding(vertical = lineGap(10.dp, 4.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        GlyphMark(glyph, MaterialTheme.colorScheme.onSurface, Modifier.cellLife(when (item.mark) { BenchMark.RUNNING -> CellLife.RUNNING; BenchMark.FAILED -> CellLife.FAILED; else -> CellLife.NONE }))
        Text(item.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (menuLabel != null) OverflowMenu(item.text, menuLabel, onMenu)
    }
}

/** A "more" control with one action. The line's tap stays "Open"; this is the parity for a swipe or pull. */
@Composable
private fun OverflowMenu(forItem: String, label: String, onChoose: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier
                .size(48.dp)
                .clickable(role = Role.Button, onClickLabel = "More actions") { open = true }
                .semantics { contentDescription = "More actions for $forItem" },
            contentAlignment = Alignment.Center,
        ) { Text("⋯", style = MaterialTheme.typography.titleLarge) }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            androidx.compose.material3.DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onChoose() })
        }
    }
}

@Composable
private fun ActionRow(title: String, detail: String, button: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Muted(detail)
        VerticalGap(10)
        AssayButton(button, onClick = onClick, secondary = true)
    }
}

@Composable
private fun ReposScreen(ui: ConsoleUiState, actions: ConsoleActions) {
    ScreenTitle("Repos")
    Muted("Repositories you audit, and the branch that receives each one's .assay/ output.")

    var ownerRepo by rememberSaveable { mutableStateOf("") }
    var branch by rememberSaveable { mutableStateOf(RepoTarget.DEFAULT_BRANCH) }
    SectionTitle("Add from GitHub")
    Muted("Pick from the repositories your token can see. Assay opens one pull request per repository.")
    VerticalGap(8)
    AssayButton("Add from GitHub", onClick = { actions.openPicker() }, enabled = ui.tokenSaved)
    if (!ui.tokenSaved) Muted("Add a GitHub token in Settings first.", Modifier.padding(top = 4.dp))

    SectionTitle("Add one by name")
    OutlinedTextField(
        value = ownerRepo,
        onValueChange = { ownerRepo = it },
        label = { Text("owner/repo") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    VerticalGap(8)
    OutlinedTextField(
        value = branch,
        onValueChange = { branch = it },
        label = { Text("Output branch") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    VerticalGap(10)
    AssayButton("Add repository", onClick = { actions.addTarget(ownerRepo, branch); ownerRepo = "" })

    SectionTitle("Your repositories")
    if (ui.targets.isEmpty()) {
        Muted("No repositories yet. Tap Add from GitHub above to pick some, or type owner/repo below.")
    }
    ui.targets.forEachIndexed { index, state ->
        if (index > 0) Hairline()
        RepoRow(state, actions)
    }
}

@Composable
private fun RepoRow(state: TargetState, actions: ConsoleActions) {
    val key = state.target.key
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Text(state.target.repo.slug, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Mono("output branch: ${state.target.outputBranch}")
        VerticalGap(6)
        Text(
            when (state.hasWorkflow) {
                true -> "Assay workflow: present"
                false -> "Assay workflow: missing"
                null -> "Assay workflow: not checked"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        VerticalGap(8)
        FlowRow2 {
            AssayButton("Check", onClick = { actions.checkWorkflow(key) }, enabled = !state.busy, secondary = true)
            AssayButton("Add workflow", onClick = { actions.proposeWorkflow(key) }, enabled = !state.busy && state.hasWorkflow == false)
            AssayButton("Remove", onClick = { actions.removeTarget(key) }, secondary = true)
        }
        if (state.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))
        TargetMessage(state, actions)
    }
}

@Composable
private fun TargetMessage(state: TargetState, actions: ConsoleActions) {
    state.message?.let { message ->
        MessageLine(message.text, message.isError)
        message.url?.let { url -> AssayButton("Open in GitHub", onClick = { actions.openUrl(url) }, secondary = true) }
    }
}

@Composable
private fun RunsScreen(ui: ConsoleUiState, actions: ConsoleActions) {
    ScreenTitle("Runs")
    Muted("Start an audit, then tap Refresh or pull down to follow it. Nothing here updates by itself.")
    val selected = ui.targets.firstOrNull { it.target.key == ui.selectedKey } ?: ui.targets.firstOrNull()
    if (selected == null) {
        VerticalGap(16)
        Muted("Add a repository first.")
        return
    }
    if (ui.targets.size > 1) {
        SectionTitle("Repository")
        ui.targets.forEach { state ->
            val isSelected = state.target.key == selected.target.key
            AssayButton((if (isSelected) "\u25CF " else "\u25CB ") + state.target.repo.slug + if (isSelected) " (selected)" else "", onClick = { actions.selectTarget(state.target.key) }, secondary = true)
        }
    }
    RunBlock(selected, actions)
}

/** One line per recent run: number, time, short commit and the state in words with its shape. */
@Composable
private fun RunHistory(state: TargetState) {
    val older = state.history.drop(1)
    if (older.isEmpty()) return
    SectionTitle("Earlier runs")
    older.forEach { run ->
        // An older run has no index of its own here, so a finished run is "Unverified" unless the latest index names its commit.
        val display = RunDisplayMapper.map(run, state.index)
        Row(
            Modifier.fillMaxWidth().padding(vertical = lineGap(6.dp, 2.dp)).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusChip(display)
            Mono("#${run.runNumber} \u00B7 ${run.createdAt} \u00B7 ${run.headSha.take(7)}")
        }
    }
}

@Composable
private fun RunBlock(state: TargetState, actions: ConsoleActions) {
    val key = state.target.key
    var withMobSf by rememberSaveable(key) { mutableStateOf(true) }
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp)) {
        Text(state.target.repo.slug, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Mono("output branch: ${state.target.outputBranch}")
        VerticalGap(10)
        StatusChip(state.display)
        state.latestRun?.let { run ->
            VerticalGap(6)
            Muted("Run #${run.runNumber} · ${run.createdAt}")
            AssayButton("Open run in GitHub", onClick = { actions.openUrl(run.htmlUrl) }, secondary = true)
        }
        if (state.latestRun != null || state.index != null) AssayButton("Run details", onClick = { actions.openRunDetail(key) }, secondary = true)
        state.index?.let { index ->
            VerticalGap(6)
            Text("${index.findingCount} finding(s) · ${index.provingTestCount} proving test(s)", style = MaterialTheme.typography.bodyLarge)
            Mono("completeness ${index.completeness} · finished ${index.finishedAt}")
            index.explanation?.let { Muted(it, Modifier.padding(top = 4.dp)) }
        }
        VerticalGap(10)
        LabeledSwitch(withMobSf, { withMobSf = it }, "Scan the release APK with MobSF (builds it first, signed with a throwaway key). Without it the release check reads Not checked.")
        VerticalGap(10)
        FlowRow2 {
            AssayButton(
                "Run audit now",
                onClick = { actions.runAudit(key, if (withMobSf) "gitleaks,semgrep,osv,mobsf" else "gitleaks,semgrep,osv", withMobSf) },
                enabled = !state.busy,
            )
            AssayButton("Refresh", onClick = { actions.refresh(key) }, enabled = !state.busy, secondary = true)
        }
        if (state.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))
        TargetMessage(state, actions)
        if (state.index != null || state.display == RunDisplay.COMPLETE || state.display == RunDisplay.PARTIAL) {
            VerticalGap(10)
            Muted(
                "Open in Fonebrew Audit: choose ${state.target.repo.slug}, then Check branch " +
                    "\u201c${state.target.outputBranch}\u201d.",
            )
            AssayButton("Share to Fonebrew Audit", onClick = { actions.shareText("Open in Fonebrew Audit", HandOff.fonebrew(state)) }, secondary = true)
        }
        if (state.latestRun != null) {
            AssayButton("Share status to Orrery", onClick = { actions.shareText("Status in Orrery", HandOff.orrery(state)) }, secondary = true)
        }
        RunHistory(state)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CandidatesScreen(ui: ConsoleUiState, actions: ConsoleActions) {
    ScreenTitle("Candidates")
    Muted("Proposed fixes for findings that scanners already reported.")
    val selected = ui.targets.firstOrNull { it.target.key == ui.selectedKey } ?: ui.targets.firstOrNull()
    if (selected == null) {
        VerticalGap(16)
        Muted("Add a repository first.")
        return
    }
    if (ui.targets.size > 1) {
        SectionTitle("Repository")
        ui.targets.forEach { state ->
            val isSelected = state.target.key == selected.target.key
            AssayButton((if (isSelected) "● " else "○ ") + state.target.repo.slug + if (isSelected) " (selected)" else "", onClick = { actions.selectTarget(state.target.key) }, secondary = true)
        }
    }
    SectionTitle(selected.target.repo.slug)
    AssayButton("Load candidates", onClick = { actions.loadCandidates(selected.target.key) }, enabled = !selected.busy)
    if (selected.busy) Muted("Working with GitHub…", Modifier.padding(top = 6.dp))
    TargetMessage(selected, actions)
    selected.candidatesNote?.let { Muted(it, Modifier.padding(top = 8.dp)) }
    selected.candidates?.let { snapshot ->
        var shelf by rememberSaveable { mutableStateOf(CandidateShelf.OPEN) }
        VerticalGap(8)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CandidateShelf.entries.forEach { entry ->
                val count = snapshot.candidates.count { it.lifecycle in entry.lifecycles }
                ChoiceChip(selected = shelf == entry, onClick = { shelf = entry }, label = "${entry.label} ($count)")
            }
        }
        val shown = snapshot.copy(candidates = snapshot.candidates.filter { it.lifecycle in shelf.lifecycles })
        if (shown.candidates.isEmpty() && snapshot.candidates.isNotEmpty()) Muted("Nothing in ${shelf.label.lowercase()}.", Modifier.padding(top = 8.dp))
        else CandidateLines(shown, ui.marks, onOpen = { id -> actions.openCandidate(selected.target.key, id) }, onBookmark = { id -> actions.toggleBookmark(id) })
    }
    VerticalGap(16)
    InfoLine(
        "Where are the findings?",
        "Findings are on Home, under Open findings. A candidate is a fix proposed for one of them; open one " +
            "to see what it changes and, once its proof has passed, approve or reject it.",
    )
}

@Composable
private fun FindingsRoute(ui: ConsoleUiState, view: dev.assay.FindingsView, actions: ConsoleActions) {
    val state = ui.targets.firstOrNull { it.target.key == view.key }
    if (state == null) {
        Muted("That repository is no longer in your list.")
        AssayButton("Back", onClick = { actions.closeFindings() }, secondary = true)
        return
    }
    val snapshot = (state.findings as? dev.assay.FindingsLoad.Ready)?.snapshot
    val finding = view.detail?.let { fp -> snapshot?.findings?.firstOrNull { it.fingerprint == fp } }
    if (snapshot != null && finding != null) FindingDetailScreen(state, snapshot, finding, view, ui.modelProvider, actions)
    else FindingsListScreen(state, view, actions)
}

@Composable
private fun CandidateRoute(ui: ConsoleUiState, view: dev.assay.CandidateView, actions: ConsoleActions, feedback: Feedback) {
    val state = ui.targets.firstOrNull { it.target.key == view.key }
    val candidate = state?.candidates?.candidates?.firstOrNull { it.candidateId == view.candidateId }
    if (state == null || candidate == null) {
        Muted("That candidate is no longer in the list. Load candidates again.")
        AssayButton("Back", onClick = { actions.closeCandidate() }, secondary = true)
        return
    }
    CandidateDetailScreen(state, state.candidates!!, candidate, view, ui.account, actions, ui.appearance.guidance, ui.marks, feedback)
}

/**
 * Planar swipes from the origin to its east and west rooms, and back. A swipe a child already handles (a scrolling
 * row) never reaches here. Every room is also a tap away on the compass, so no gesture is required.
 */
private fun Modifier.roomSwipes(enabled: Boolean, tab: Tab, onMove: (Tab) -> Unit): Modifier =
    if (!enabled) this else pointerInput(tab) {
        var total = 0f
        val threshold = 96.dp.toPx()
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragCancel = { total = 0f },
            onDragEnd = {
                val target = when {
                    total >= threshold -> swipeTarget(tab, towardsEast = false)
                    total <= -threshold -> swipeTarget(tab, towardsEast = true)
                    else -> null
                }
                total = 0f
                if (target != null) onMove(target)
            },
        ) { _, dragAmount -> total += dragAmount }
    }


/** Which way a two-finger pinch went: fingers together shrinks the view (zoom out), fingers apart grows it (zoom in). */
enum class Pinch { OUT, IN }

/**
 * Detects a two-finger pinch without consuming anything, so scrolling and swipes keep working. It fires once per
 * gesture, when the fingers have moved clearly together (to under 80 %) or apart (over 125 %) from where they started.
 */
internal fun Modifier.pinchZoom(enabled: Boolean, onPinch: (Pinch) -> Unit): Modifier =
    if (!enabled) this else pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var scale = 1f
            var fired = false
            do {
                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                if (!fired && event.changes.count { it.pressed } >= 2) {
                    scale *= event.calculateZoom()
                    when {
                        scale < 0.8f -> { fired = true; onPinch(Pinch.OUT) }
                        scale > 1.25f -> { fired = true; onPinch(Pinch.IN) }
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }
