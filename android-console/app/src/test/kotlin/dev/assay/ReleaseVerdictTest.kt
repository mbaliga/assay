package dev.assay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The release check's verdict rules (docs/RELEASE-CHECK.md): a check that could not run is never Ready. */
class ReleaseVerdictTest {
    // A fixed day close to the fixtures' run date, so a verdict never depends on the day the tests run.
    private val testDay = java.time.LocalDate.of(2026, 12, 23)
    private fun verdict(s: FindingsSnapshot, today: java.time.LocalDate = testDay) = ReleaseVerdicts.of(s, today)

    private val sha = "a".repeat(40)
    private val target = RepoTarget(RepoRef("octo", "widget"), "assay/output")

    private fun f(n: Int, severity: String, scanner: String = "Semgrep", props: Map<String, String> = emptyMap()) =
        AuditFinding("%064x".format(n), scanner, "rule.$n", severity, "message $n", "app/F$n.kt", n, n, "", props)

    private fun snapshot(
        findings: List<AuditFinding>,
        completeness: String = "COMPLETE",
        explanation: String? = null,
        accepted: List<AuditFinding> = emptyList(),
        expired: List<AuditFinding> = emptyList(),
        scanners: ScannerCoverage? = ScannerCoverage.ALL,
        toolVersion: String? = ReleaseVerdicts.MIN_ENGINE_VERSION,
    ) = FindingsSnapshot(
        FindingsIndex("20261222T000000Z-aaaaaaa", sha, completeness, explanation, "2026-12-22T00:10:00Z", "findings.sarif", "b".repeat(64), findings.size, toolVersion),
        findings, null, null, sha,
        AcceptedRiskReport(
            accepted.associate { it.fingerprint to AcceptedRiskEntry(it.fingerprint, "a reason that is long enough", "human:octocat", "2026-12-01", "2099-03-01") },
            expired.associate { it.fingerprint to AcceptedRiskEntry(it.fingerprint, "a reason that is long enough", "human:octocat", "2026-01-01", "2026-04-01") },
            null, present = accepted.isNotEmpty() || expired.isNotEmpty(),
        ),
        scanners,
    )

    @Test
    fun `a Ready older than a week reads Not checked, and a failed newer run of the same commit is noted`() {
        val clean = snapshot(emptyList())
        assertEquals(Verdict.READY, verdict(clean, java.time.LocalDate.of(2026, 12, 30)).verdict)
        val old = verdict(clean, java.time.LocalDate.of(2027, 1, 5))
        assertEquals(Verdict.NOT_CHECKED, old.verdict)
        assertEquals(NextStep.RUN_CHECK, old.nextStep)
        assertTrue(old.reason, old.reason.contains("14 days ago"))
        // A blocking finding still blocks however old the result is.
        assertEquals(Verdict.NOT_READY, verdict(snapshot(listOf(f(1, "SEV1"))), java.time.LocalDate.of(2027, 6, 1)).verdict)
    }

    @Test
    fun `a result from an engine older than the app's is Not checked, with the workflow update as the next step`() {
        listOf("1.1.0", null, "garbage").forEach { v ->
            val r = verdict(snapshot(emptyList(), toolVersion = v))
            assertEquals(Verdict.NOT_CHECKED, r.verdict)
            assertEquals(NextStep.UPDATE_WORKFLOW, r.nextStep)
        }
        assertEquals(Verdict.READY, verdict(snapshot(emptyList(), toolVersion = "99.0.0")).verdict)
        assertEquals(Verdict.READY, verdict(snapshot(emptyList(), toolVersion = ReleaseVerdicts.MIN_ENGINE_VERSION)).verdict)
        // An older engine's blocking finding is still real.
        assertEquals(Verdict.NOT_READY, verdict(snapshot(listOf(f(1, "SEV1")), toolVersion = "1.1.0")).verdict)
    }

    @Test
    fun `an update keeps the runner label the installed workflow uses`() {
        assertEquals("my-runner", CallerWorkflow.runnerLabelIn(CallerWorkflow.render("a".repeat(40), "my-runner")))
        assertEquals(CallerWorkflow.HOSTED_RUNNER, CallerWorkflow.runnerLabelIn(CallerWorkflow.render("a".repeat(40))))
        assertEquals(null, CallerWorkflow.runnerLabelIn("name: x\n"))
        // The APK a flavoured app ships and a declared ephemeral runner survive an update.
        val chosen = CallerWorkflow.Settings(apk = "app/build/outputs/apk/prod/release/*.apk", ephemeralRunner = true, gradleDir = "mobile/android", submodules = true, scanSubmodules = true)
        val installed = CallerWorkflow.render("a".repeat(40), "my-runner", chosen)
        assertEquals(chosen, CallerWorkflow.settingsIn(installed))
        assertEquals(CallerWorkflow.Settings(), CallerWorkflow.settingsIn(CallerWorkflow.render("a".repeat(40))))
        assertEquals(CallerWorkflow.Settings(), CallerWorkflow.settingsIn("      apk: '../../etc'\n"))
        assertEquals(CallerWorkflow.Settings(), CallerWorkflow.settingsIn("      gradle_dir: '../x'\n"))
    }

    @Test
    fun `complete with nothing above SEV3 is ready, and SEV3 and SEV4 are listed to review`() {
        val r = verdict(snapshot(listOf(f(1, "SEV3"), f(2, "SEV4"))))
        assertEquals(Verdict.READY, r.verdict)
        assertTrue(r.blocking.isEmpty())
        assertEquals(listOf("SEV3", "SEV4"), r.toReview.map { it.severity })
        assertTrue(r.reason.contains("2 findings to review"))
        assertNull(r.nextStep)
    }

    @Test
    fun `any open SEV1 or SEV2 is not ready, worst first, secrets first within a severity`() {
        val secret = f(3, "SEV1", scanner = "Gitleaks")
        val r = verdict(snapshot(listOf(f(1, "SEV2"), f(2, "SEV1"), secret, f(4, "SEV4"))))
        assertEquals(Verdict.NOT_READY, r.verdict)
        assertEquals(listOf(secret.fingerprint, f(2, "SEV1").fingerprint, f(1, "SEV2").fingerprint), r.blocking.map { it.fingerprint })
        assertTrue(r.reason.startsWith("3 blocking findings, the worst a SEV1 Gitleaks finding"))
    }

    @Test
    fun `a live acceptance stops a finding blocking, an expired one does not, and a secret can never be accepted`() {
        val accepted = f(1, "SEV2")
        val expired = f(2, "SEV2")
        val secret = f(3, "SEV1", scanner = "Gitleaks")
        val onlyAccepted = verdict(snapshot(listOf(accepted), accepted = listOf(accepted)))
        assertEquals(Verdict.READY, onlyAccepted.verdict)
        assertEquals(listOf(accepted.fingerprint), onlyAccepted.accepted.map { it.finding.fingerprint })

        val withExpired = verdict(snapshot(listOf(accepted, expired), accepted = listOf(accepted), expired = listOf(expired)))
        assertEquals(Verdict.NOT_READY, withExpired.verdict)
        assertEquals(listOf(expired.fingerprint), withExpired.blocking.map { it.fingerprint })
        assertEquals(1, withExpired.expired)

        val withSecret = verdict(snapshot(listOf(secret), accepted = listOf(secret)))
        assertEquals(Verdict.NOT_READY, withSecret.verdict)
        assertTrue(withSecret.accepted.isEmpty())
    }

    @Test
    fun `a secret blocks whatever severity it was published with, so an older SEV3 secret is not ready`() {
        // Runs from before the engine floored Gitleaks published a secret as SEV3 (Gitleaks' SARIF has no level).
        val secret = AuditFinding("%064x".format(7), "Gitleaks", "aws-access-token", "SEV3", "aws-access-token has detected secret", "app/Keys.kt", 7, 7, "REDACTED")
        val r = verdict(snapshot(listOf(secret, f(1, "SEV4"))))
        assertEquals(Verdict.NOT_READY, r.verdict)
        assertEquals(listOf(secret.fingerprint), r.blocking.map { it.fingerprint })
        assertTrue(r.toReview.none { it.isSecret })
    }

    @Test
    fun `only a low-confidence secret marked not a secret stops blocking`() {
        val generic = AuditFinding("%064x".format(8), "Gitleaks", "generic-api-key", "SEV2", "generic-api-key has detected secret", "app/Config.kt", 8, 8, "REDACTED")
        val aws = AuditFinding("%064x".format(9), "Gitleaks", "aws-access-token", "SEV1", "aws-access-token has detected secret", "app/Keys.kt", 9, 9, "REDACTED")
        assertTrue(generic.canBeMarkedNotASecret)
        assertFalse(aws.canBeMarkedNotASecret)
        fun with(entries: List<AcceptedRiskEntry>, findings: List<AuditFinding>) = snapshot(findings).copy(
            risk = AcceptedRiskReport(entries.associateBy { it.fingerprint }, emptyMap(), null, present = true),
        )
        fun mark(f: AuditFinding, notASecret: Boolean) =
            AcceptedRiskEntry(f.fingerprint, "public sample value from the docs", "human:octocat", "2026-12-01", "2099-03-01", notASecret)

        val marked = verdict(with(listOf(mark(generic, true)), listOf(generic)))
        assertEquals(Verdict.READY, marked.verdict)
        assertEquals(listOf(generic.fingerprint), marked.accepted.map { it.finding.fingerprint })

        // A plain acceptance (without notASecret) of a secret is ignored.
        assertEquals(Verdict.NOT_READY, verdict(with(listOf(mark(generic, false)), listOf(generic))).verdict)
        // A provider-format key stays blocking even when marked.
        assertEquals(Verdict.NOT_READY, verdict(with(listOf(mark(aws, true)), listOf(aws))).verdict)
    }

    @Test
    fun `ready needs all four scanners as the run records them, and a run without MobSF or without a record is not checked`() {
        val noMobSf = ScannerCoverage(mapOf("gitleaks" to "ran", "semgrep" to "ran", "osv" to "ran", "mobsf" to "not-run"))
        val r = verdict(snapshot(listOf(f(1, "SEV3")), scanners = noMobSf))
        assertEquals(Verdict.NOT_CHECKED, r.verdict)
        assertEquals(listOf("MobSF was not part of this check"), r.notChecked)
        assertFalse(r.reason.contains("Every scanner ran") || r.reason.contains("All four"))
        val unrecorded = verdict(snapshot(listOf(f(1, "SEV3")), scanners = null))
        assertEquals(Verdict.NOT_CHECKED, unrecorded.verdict)
        assertTrue(unrecorded.notChecked.single().contains("does not record which scanners ran"))
        val all = verdict(snapshot(listOf(f(1, "SEV3"))))
        assertEquals(Verdict.READY, all.verdict)
        assertTrue(all.reason.startsWith("All four scanners ran"))
        // A blocking finding still wins over a missing scanner.
        assertEquals(Verdict.NOT_READY, verdict(snapshot(listOf(f(2, "SEV2")), scanners = noMobSf)).verdict)
    }

    @Test
    fun `a result for an older commit says so, and Ready becomes not checked once the branch has moved`() {
        val loaded = TargetState(target, findings = FindingsLoad.Ready(snapshot(listOf(f(1, "SEV3")))))
        assertEquals(Verdict.READY, ReleaseVerdicts.forTarget(loaded.copy(sourceHead = BranchHead("main", sha)), today = testDay).verdict)
        val moved = ReleaseVerdicts.forTarget(loaded.copy(sourceHead = BranchHead("main", "c".repeat(40))), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, moved.verdict)
        assertTrue(moved.reason.contains("for commit aaaaaaa, and main is now at ccccccc"))
        assertEquals(NextStep.RUN_CHECK, moved.nextStep)
        assertEquals("c".repeat(40), moved.staleFor!!.sha)
        // Not ready stays Not ready, with the same note.
        val blocked = ReleaseVerdicts.forTarget(
            TargetState(target, findings = FindingsLoad.Ready(snapshot(listOf(f(2, "SEV1")))), sourceHead = BranchHead("main", "c".repeat(40))), today = testDay)
        assertEquals(Verdict.NOT_READY, blocked.verdict)
        assertTrue(blocked.runNote!!.contains("newer code has not been checked"))
        // Without a known head nothing changes, unless the read of the head failed: then Ready is not claimed.
        assertEquals(Verdict.READY, ReleaseVerdicts.forTarget(loaded, today = testDay).verdict)
        val unconfirmed = ReleaseVerdicts.forTarget(loaded.copy(headUnconfirmed = true), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, unconfirmed.verdict)
        assertTrue(unconfirmed.reason.contains("could not confirm"))
    }

    @Test
    fun `password and key findings are marked as credentials, so they are never offered to a model`() {
        fun finding(scanner: String, rule: String) = AuditFinding("%064x".format(11), scanner, rule, "SEV2", "m", "app/build.gradle", 1, 1, "")
        assertTrue(finding("Gitleaks", "generic-api-key").isCredential)
        assertTrue(finding("Semgrep", "assay.android.gradle.signing-password-committed").isCredential)
        assertTrue(finding("Semgrep", "assay.backend.service-account-key-file").isCredential)
        assertTrue(finding("MobSF", "android_hardcoded_secret").isCredential)
        assertFalse(finding("Semgrep", "assay.android.webview-javascript-enabled").isCredential)
        assertFalse(finding("OSV-Scanner", "GHSA-1234").isCredential)
        assertTrue(finding("Semgrep", "assay.android.gradle-properties-signing-password").isCommittedCredential)
        assertTrue(finding("MobSF", "mobsf_file_private_key_or_keystore").isCommittedCredential)
        assertFalse(finding("Semgrep", "assay.android.kotlin.insecure-random-secret").isCommittedCredential)
        assertFalse(finding("MobSF", "mobsf_file_certificate").isCommittedCredential)
    }

    @Test
    fun `an acceptance that has expired since the run blocks again on its expiry day, without a new run`() {
        val accepted = f(1, "SEV2")
        val snap = snapshot(listOf(accepted), accepted = listOf(accepted)) // published as accepted, expires 2099-03-01
        // The day before it expires the acceptance still holds (the result is old by then, so it reads Not checked, not
        // Not ready).
        val dayBefore = verdict(snap, java.time.LocalDate.of(2099, 2, 28))
        assertEquals(Verdict.NOT_CHECKED, dayBefore.verdict)
        assertEquals(1, dayBefore.accepted.size)
        val onExpiry = verdict(snap, java.time.LocalDate.of(2099, 3, 1))
        assertEquals(Verdict.NOT_READY, onExpiry.verdict)
        assertTrue(onExpiry.accepted.isEmpty())
        assertEquals(1, onExpiry.expired)
        val loaded = TargetState(target, findings = FindingsLoad.Ready(snap))
        assertEquals(Verdict.NOT_READY, ReleaseVerdicts.forTarget(loaded, today = java.time.LocalDate.of(2099, 4, 1)).verdict)
    }

    @Test
    fun `a partial run is never ready, says what was not checked, and blocking still wins`() {
        val explanation = "osv: Gradle dependencies of :app releaseRuntimeClasspath could not be resolved, so they were not checked; mobsf failed: MobSF did not become ready"
        val partial = verdict(snapshot(listOf(f(1, "SEV3")), "PARTIAL", explanation))
        assertEquals(Verdict.NOT_CHECKED, partial.verdict)
        assertEquals(2, partial.notChecked.size)
        assertTrue(partial.notChecked[0].startsWith("osv: Gradle dependencies"))
        assertTrue(partial.notChecked[1].startsWith("mobsf failed"))
        assertEquals(NextStep.RUN_CHECK, partial.nextStep)

        val partialBlocking = verdict(snapshot(listOf(f(1, "SEV1")), "PARTIAL", explanation))
        assertEquals(Verdict.NOT_READY, partialBlocking.verdict)
        assertTrue(partialBlocking.reason.contains("did not run"))
    }

    @Test
    fun `explanation lines keep a semicolon inside one scanner's words together`() {
        assertEquals(
            listOf("osv: one; two", "mobsf failed: three"),
            ReleaseVerdicts.explanationLines("osv: one; two; mobsf failed: three"),
        )
        assertTrue(ReleaseVerdicts.explanationLines(null).isEmpty())
    }

    @Test
    fun `an app that was never read, has no workflow, no output, failed output or a rejected file is not checked`() {
        val none = ReleaseVerdicts.forTarget(TargetState(target), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, none.verdict)
        assertEquals(NextStep.LOAD, none.nextStep)

        val noToken = ReleaseVerdicts.forTarget(TargetState(target), tokenSaved = false, today = testDay)
        assertEquals(NextStep.CONNECT, noToken.nextStep)

        val rejectedToken = ReleaseVerdicts.forTarget(TargetState(target), connection = Connection.TokenRejected, today = testDay)
        assertEquals(NextStep.RECONNECT, rejectedToken.nextStep)

        val noWorkflow = ReleaseVerdicts.forTarget(TargetState(target, hasWorkflow = false), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, noWorkflow.verdict)
        assertEquals(NextStep.ADD_WORKFLOW, noWorkflow.nextStep)

        val noOutput = ReleaseVerdicts.forTarget(TargetState(target, findings = FindingsLoad.NoOutput("The branch assay/output does not exist yet.")), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, noOutput.verdict)
        assertEquals(NextStep.RUN_CHECK, noOutput.nextStep)

        val rejected = ReleaseVerdicts.forTarget(TargetState(target, findings = FindingsLoad.Rejected("SHA-256 does not match the index")), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, rejected.verdict)

        val failed = FindingsIndex("r", sha, "FAILED", "gitleaks failed: x; semgrep failed: y", "t", null, null, 0)
        val engineFailed = ReleaseVerdicts.forTarget(TargetState(target, findings = FindingsLoad.EngineFailed(failed)), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, engineFailed.verdict)
        assertEquals(2, engineFailed.notChecked.size)
    }

    @Test
    fun `a newer run that failed before publishing makes a ready app not checked, and a running one is only noted`() {
        val ready = FindingsLoad.Ready(snapshot(listOf(f(1, "SEV4"))))
        val failedRun = WorkflowRun(9, "completed", "failure", "https://github.com/octo/widget/actions/runs/9", "c".repeat(40), "2026-12-22T01:00:00Z", 13)
        val r = ReleaseVerdicts.forTarget(TargetState(target, findings = ready, latestRun = failedRun), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, r.verdict)
        assertTrue(r.reason.contains("run #13") && r.reason.contains("Ready"))
        assertEquals(NextStep.RUN_CHECK, r.nextStep)

        val running = failedRun.copy(status = "in_progress", conclusion = null)
        val r2 = ReleaseVerdicts.forTarget(TargetState(target, findings = ready, latestRun = running), today = testDay)
        assertEquals(Verdict.READY, r2.verdict)
        assertTrue(r2.runNote!!.contains("running"))

        val sameCommit = failedRun.copy(headSha = sha, conclusion = "failure")
        assertEquals(Verdict.READY, ReleaseVerdicts.forTarget(TargetState(target, findings = ready, latestRun = sameCommit), today = testDay).verdict)

        // Run a check, then Refresh: the newer run finished on another commit, and its results are not read yet.
        val newerElsewhere = failedRun.copy(conclusion = "success")
        val r3 = ReleaseVerdicts.forTarget(TargetState(target, findings = ready, latestRun = newerElsewhere), today = testDay)
        assertEquals(Verdict.NOT_CHECKED, r3.verdict)
        assertEquals(NextStep.LOAD, r3.nextStep)
        assertTrue(r3.reason.contains("run #13"))
        // An older successful run on another commit (before this result was published) changes nothing.
        val olderElsewhere = newerElsewhere.copy(createdAt = "2026-01-01T00:00:00Z")
        assertEquals(Verdict.READY, ReleaseVerdicts.forTarget(TargetState(target, findings = ready, latestRun = olderElsewhere), today = testDay).verdict)
    }

    @Test
    fun `a ready read earlier in this session reads not checked after half an hour`() {
        val ready = FindingsLoad.Ready(snapshot(listOf(f(1, "SEV4"))))
        val t = TargetState(target, findings = ready, loadedAt = 1_000_000L)
        assertEquals(Verdict.READY, ReleaseVerdicts.forTarget(t, today = testDay, nowMillis = 1_000_000L + 60_000L).verdict)
        val old = ReleaseVerdicts.forTarget(t, today = testDay, nowMillis = 1_000_000L + ReleaseVerdicts.READ_FRESH_FOR_MS + 60_000L)
        assertEquals(Verdict.NOT_CHECKED, old.verdict)
        assertEquals(NextStep.LOAD, old.nextStep)
        // A blocking result stays Not ready however old the read.
        val blocking = TargetState(target, findings = FindingsLoad.Ready(snapshot(listOf(f(1, "SEV1")))), loadedAt = 1_000_000L)
        assertEquals(Verdict.NOT_READY, ReleaseVerdicts.forTarget(blocking, today = testDay, nowMillis = 9_000_000_000L).verdict)
    }

    @Test
    fun `hiding a finding on this phone never changes the verdict`() {
        val blocking = f(1, "SEV1")
        val t = TargetState(target, findings = FindingsLoad.Ready(snapshot(listOf(blocking))), hidden = setOf(blocking.fingerprint))
        assertEquals(Verdict.NOT_READY, ReleaseVerdicts.forTarget(t, today = testDay).verdict)
    }

    @Test
    fun `the free version checks the first public app, and private ones and the rest are locked`() {
        val a = TargetState(RepoTarget(RepoRef("octo", "a"), "assay/output"))
        val b = TargetState(RepoTarget(RepoRef("octo", "b"), "assay/output"))
        val privateA = a.copy(isPrivate = true)
        assertNull(ProGate.lock(a, listOf(a, b), pro = false))
        assertEquals(ProLock.MORE_APPS, ProGate.lock(b, listOf(a, b), pro = false))
        assertEquals(ProLock.PRIVATE, ProGate.lock(privateA, listOf(privateA, b), pro = false))
        assertNull(ProGate.lock(b, listOf(privateA, b), pro = false))
        listOf(a, b, privateA).forEach { assertNull(ProGate.lock(it, listOf(privateA, a, b), pro = true)) }
        val locked = ReleaseVerdicts.forTarget(b, lock = ProLock.MORE_APPS, today = testDay)
        assertEquals(Verdict.NOT_CHECKED, locked.verdict)
        assertEquals(NextStep.UPGRADE, locked.nextStep)
    }

    @Test
    fun `release-check properties are read, validated and said in words`() {
        val debug = f(1, "SEV4", "MobSF", mapOf(
            AuditFinding.PROP_APK_VARIANT to "debug",
            AuditFinding.PROP_EXPECTED_IN_DEBUG_BUILD to "true",
            AuditFinding.PROP_SEVERITY_REASON to "every debug build is debuggable",
        ))
        assertEquals("debug", debug.apkVariant)
        assertTrue(debug.expectedInDebugBuild)
        val notes = debug.releaseNotes()
        assertTrue(notes[0].contains("debug APK"))
        assertTrue(notes.any { it.contains("does not block") })
        assertTrue(notes.contains("every debug build is debuggable"))
        val npm = f(2, "SEV4", "OSV-Scanner", mapOf(
            AuditFinding.PROP_PACKAGE_SOURCE to "https://cdn.sheetjs.com/xlsx-0.20.3/xlsx-0.20.3.tgz",
            AuditFinding.PROP_VERSION_PAST_ADVISORY_RANGE to "true",
        ))
        assertTrue(npm.releaseNotes().any { it.startsWith("Installed from https://cdn.sheetjs.com") })
        assertTrue(npm.versionPastAdvisoryRange)
        assertFalse(f(3, "SEV3").releaseNotes().any())
    }

    @Test
    fun `history merges published runs with runs that published nothing, newest first`() {
        val published = listOf(
            HistoryEntry("r2", "b".repeat(40), "2026-12-20T00:00:00Z", Verdict.READY, "ok"),
            HistoryEntry("r1", "a".repeat(40), "2026-12-10T00:00:00Z", Verdict.NOT_READY, "bad"),
        )
        val runs = listOf(
            WorkflowRun(3, "completed", "failure", "https://github.com/o/r/actions/runs/3", "c".repeat(40), "2026-12-21T00:00:00Z", 3),
            WorkflowRun(2, "completed", "success", "https://github.com/o/r/actions/runs/2", "b".repeat(40), "2026-12-19T23:50:00Z", 2),
            WorkflowRun(4, "in_progress", null, "https://github.com/o/r/actions/runs/4", "d".repeat(40), "2026-12-22T00:00:00Z", 4),
        )
        val merged = ReleaseHistory.merge(published, runs)
        assertEquals(listOf(Verdict.NOT_CHECKED, Verdict.READY, Verdict.NOT_READY), merged.map { it.verdict })
        assertEquals(3, merged.first().runNumber)
    }
}
