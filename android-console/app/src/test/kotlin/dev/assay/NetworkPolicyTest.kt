package dev.assay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The console makes network calls only because the user tapped something (BUILD-SPEC §3.7,
 * INT-001). This reads the sources and fails if a network-touching function is reachable from a
 * lifecycle callback, an `init` block, a Compose effect, or any background scheduler.
 */
class NetworkPolicyTest {
    private val main = File("src/main/kotlin")
    private val sources: Map<String, String> = main.walkTopDown().filter { it.extension == "kt" }
        .associate { it.relativeTo(main).path to it.readText() }

    private val clientApi = listOf(
        "currentUser", "defaultBranch", "dispatchWorkflow", "listWorkflowRuns", "readFile", "proposeCallerWorkflow",
        "listRepositories", "proposeFleet", "listCommits", "repoInfo", "createIssue", "loadFindings", "compareToFix", "openFixPullRequest", "proposeFileChange", "proposeOrExtendFileChange", "loadReleaseHistory", "branchHead",
    )
    private val networkActions: List<String> = Regex("@NetworkAction\\s+fun\\s+(\\w+)")
        .findAll(sources.getValue("dev/assay/ConsoleViewModel.kt")).map { it.groupValues[1] }.toList()

    @Test
    fun `sources were found and the expected network actions are annotated`() {
        assertTrue(sources.size >= 10)
        assertEquals(
            setOf(
                "verifyToken", "checkWorkflow", "proposeWorkflow", "runAudit", "refresh", "loadCandidates",
                "loadRepositories", "proposeSelected", "loadFindings", "loadFleet", "requestIssue", "confirmIssue", "loadExplanation", "loadCandidateDiff", "confirmDecision", "approveByHold", "openFixPr", "confirmPropose", "confirmAccept",
                "runReleaseCheck", "loadHistory", "updateWorkflow",
            ),
            networkActions.toSet(),
        )
    }

    @Test
    fun `no background scheduling or connectivity listeners exist`() {
        val forbidden = listOf(
            "WorkManager", "androidx.work", "JobScheduler", "JobService", "AlarmManager", "BroadcastReceiver",
            "NetworkCallback", "ConnectivityManager", "startService", "FirebaseMessaging", "SyncAdapter",
        )
        sources.forEach { (file, text) ->
            forbidden.forEach { word -> assertTrue("$file mentions $word", !text.contains(word)) }
        }
        val manifest = File("src/main/AndroidManifest.xml").readText()
        listOf("<service", "<provider").forEach {
            assertTrue("manifest declares $it", !manifest.contains(it))
        }
        // The only receivers are the home screen widgets: private, and woken by Android's widget host, a language or time
        // zone change or an update of this app. Never by boot, connectivity, a timer or another app.
        val receivers = Regex("<receiver[\\s\\S]*?</receiver>").findAll(manifest).map { it.value }.toList()
        assertEquals(Regex("<receiver").findAll(manifest).count(), receivers.size)
        assertEquals(
            listOf("ReleaseWidget", "NeedsWidget", "FindingsWidget", "ChangedWidget", "AuditsWidget", "QuickWidget").map { ".widget.$it" },
            receivers.map { Regex("android:name=\"(.widget.\\w+)\"").find(it)!!.groupValues[1] },
        )
        val wakes = setOf(
            "android.appwidget.action.APPWIDGET_UPDATE", "android.intent.action.LOCALE_CHANGED",
            "android.intent.action.TIMEZONE_CHANGED", "android.intent.action.MY_PACKAGE_REPLACED",
        )
        receivers.forEach { r ->
            assertTrue(r.contains("android:exported=\"false\""))
            assertEquals(wakes, Regex("<action android:name=\"([^\"]+)\"").findAll(r).map { it.groupValues[1] }.toSet())
        }
        File("src/main/res/xml").listFiles().orEmpty().filter { it.name.startsWith("w_") }.also { assertEquals(6, it.size) }
            .forEach { assertTrue("${it.name} has a timer", it.readText().contains("android:updatePeriodMillis=\"0\"")) }
        assertTrue(manifest.contains("android.permission.INTERNET"))
        assertTrue("cleartext must stay off", manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue("backups must stay off", manifest.contains("android:allowBackup=\"false\""))
    }

    @Test
    fun `no lifecycle callback, init block or compose effect can reach the network`() {
        val reachable = networkActions + clientApi + listOf("GitHubClient", "client.")
        val triggers = listOf(
            "override fun onCreate", "override fun onStart", "override fun onResume", "override fun onPause",
            "override fun onStop", "override fun onDestroy", "override fun onRestart", "override fun onNewIntent",
            "override fun onConfigurationChanged", "init {", "LaunchedEffect(", "DisposableEffect(", "SideEffect {",
            "produceState", "rememberCoroutineScope",
        )
        sources.forEach { (file, text) ->
            triggers.forEach { trigger ->
                var from = 0
                while (true) {
                    val at = text.indexOf(trigger, from)
                    if (at < 0) break
                    val body = block(text, at)
                    reachable.forEach { name ->
                        assertTrue("$file: '$trigger' reaches $name", !Regex("\\b${Regex.escape(name)}\\b").containsMatchIn(body))
                    }
                    from = at + trigger.length
                }
            }
        }
    }

    @Test
    fun `the client is only used by annotated view model functions and built at the composition root`() {
        sources.forEach { (file, text) ->
            if (file != "dev/assay/GitHubClient.kt" && file != "dev/assay/ConsoleViewModel.kt") {
                if (file == "dev/assay/AssayHomeActivity.kt") {
                    assertEquals("constructed once at the composition root", 1, Regex("GitHubClient\\(").findAll(text).count())
                } else {
                    assertTrue("$file uses GitHubClient", !text.contains("GitHubClient"))
                }
            }
        }
        val vm = sources.getValue("dev/assay/ConsoleViewModel.kt")
        Regex("(@NetworkAction\\s+)?fun\\s+(\\w+)").findAll(vm).forEach { match ->
            val body = block(vm, match.range.last)
            if (Regex("\\bclient\\.").containsMatchIn(body)) {
                assertTrue("${match.groupValues[2]} uses client but is not @NetworkAction", match.groupValues[1].isNotEmpty())
            }
        }
    }

    @Test
    fun `the only call at startup is Google Play's purchase check, and nothing about Pro reaches GitHub`() {
        val activity = sources.getValue("dev/assay/AssayHomeActivity.kt")
        assertTrue(block(activity, activity.indexOf("override fun onCreate")).contains("viewModel.startBilling()"))
        val vm = sources.getValue("dev/assay/ConsoleViewModel.kt")
        listOf("fun startBilling", "fun onBillingEvent", "fun buyPro", "fun restorePro", "fun openPro").forEach { name ->
            val at = vm.indexOf(name)
            assertTrue("$name exists", at >= 0)
            assertTrue("$name reaches GitHub", !Regex("\\bclient\\.").containsMatchIn(block(vm, at)))
        }
        val gateway = sources.getValue("dev/assay/PlayBillingGateway.kt")
        listOf("HttpURLConnection", "java.net", "GitHubClient", "https://").forEach { assertTrue("billing mentions $it", !gateway.contains(it)) }
    }

    @Test
    fun `ui code can only talk to ConsoleActions`() {
        sources.filterKeys { it.startsWith("dev/assay/ui/") }.forEach { (file, text) ->
            listOf("GitHubClient", "ConsoleViewModel", "viewModel", "HttpURLConnection", "java.net").forEach {
                assertTrue("$file references $it", !text.contains(it))
            }
        }
    }

    @Test
    fun `widgets and what a widget press opens never reach the network`() {
        val widgets = sources.filterKeys { it.startsWith("dev/assay/widget/") }
        assertEquals(4, widgets.size)
        widgets.forEach { (file, text) ->
            (networkActions + clientApi + listOf("GitHubClient", "ConsoleViewModel", "HttpURLConnection", "java.net", "TokenStore")).forEach { name ->
                val used = if (name == "refresh") Regex("(?<!WidgetKit\\.)\\brefresh\\(") else Regex("\\b${Regex.escape(name)}\\b")
                assertTrue("$file mentions $name", !used.containsMatchIn(text))
            }
        }
        val activity = sources.getValue("dev/assay/AssayHomeActivity.kt")
        val press = block(activity, activity.indexOf("private fun openFromWidget"))
        assertTrue(press.contains("viewModel.openFromWidget(open)"))
        (networkActions + clientApi).forEach { assertTrue("a widget press reaches $it", !Regex("\\b$it\\b").containsMatchIn(press)) }
    }

    /** Text of the brace-delimited block that starts at or after [from] (balanced braces). */
    private fun block(text: String, from: Int): String {
        val open = text.indexOf('{', from)
        if (open < 0) return ""
        var depth = 0
        for (index in open until text.length) {
            when (text[index]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(open, index + 1)
            }
        }
        return text.substring(open)
    }
}
