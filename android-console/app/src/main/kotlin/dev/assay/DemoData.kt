package dev.assay

/** A made-up app for the sample release check. Labelled as a sample wherever it is shown; never evidence. */
data class SampleApp(val name: String, val snapshot: FindingsSnapshot, val loadedAt: String)

object DemoData {
    private fun fp(seed: Char, n: Int) = (seed.toString().repeat(62) + "%02x".format(n)).take(64)

    private fun finding(
        print: String, scanner: String, rule: String, severity: String, message: String, file: String, line: Int,
        properties: Map<String, String> = emptyMap(),
    ) = AuditFinding(print, scanner, rule, severity, message, file, line, line, "", properties)

    private fun index(runId: String, completeness: String, explanation: String?, count: Int) = FindingsIndex(
        runId = runId, sourceCommit = "e".repeat(40), completeness = completeness, explanation = explanation,
        finishedAt = "2026-12-20T09:14:00Z", findingsPath = "findings.sarif", findingsSha256 = "f".repeat(64), findingsCount = count,
        toolVersion = ReleaseVerdicts.MIN_ENGINE_VERSION,
    )

    /**
     * Three made-up apps that show the three answers a release check gives: one Ready (with findings to review and an
     * accepted risk), one Not ready (a committed key, a WebView bridge and a vulnerable dependency), and one Not checked
     * (the release build failed, so MobSF fell back to the debug APK, and the Gradle dependencies could not be resolved).
     */
    fun sampleApps(): List<SampleApp> {
        val lan = finding(
            fp('1', 1), "Semgrep", "assay.android.network-security-config.cleartext-base-config", "SEV3",
            "Cleartext traffic is allowed for every host in base-config.", "app/src/main/res/xml/network_security_config.xml", 4,
        )
        val ready = listOf(
            lan,
            finding(fp('1', 2), "Semgrep", "assay.android.manifest.allow-backup", "SEV4", "android:allowBackup is true: app data can be copied off the device with adb backup.", "app/src/main/AndroidManifest.xml", 12),
            finding(fp('1', 3), "MobSF", "android_manifest_min_sdk", "SEV4", "The app runs on Android 8.0 and newer, which still receive some security patches.", "AndroidManifest.xml", 1, mapOf(AuditFinding.PROP_APK_VARIANT to "release")),
        )
        val notes = FindingsSnapshot(
            index("20261220T091400Z-1a2b3c4", "COMPLETE", null, ready.size), ready, null, null, "sample",
            AcceptedRiskReport(
                accepted = mapOf(lan.fingerprint to AcceptedRiskEntry(lan.fingerprint, "Talks only to the home server the user types in, on their own network.", "human:sample-dev", "2026-12-01", "2027-03-01")),
                expired = emptyMap(), error = null, present = true,
            ),
            scanners = ScannerCoverage.ALL,
        )
        val blocking = listOf(
            finding(fp('2', 1), "Gitleaks", "aws-access-token", "SEV1", "A live-looking AWS access key is committed.", "app/src/main/res/values/keys.xml", 7),
            finding(fp('2', 2), "Semgrep", "assay.android.webview.javascript-interface", "SEV2", "A JavaScript interface is exposed to WebView content that can load remote pages.", "app/src/main/java/sample/pay/CheckoutActivity.kt", 58),
            finding(fp('2', 3), "OSV-Scanner", "GHSA-sample-0001", "SEV2", "com.squareup.okhttp3:okhttp 4.9.0 is affected by a known vulnerability; 4.9.2 fixes it.", "app/gradle.lockfile", 41),
            finding(fp('2', 4), "Semgrep", "assay.android.gradle.release-minify-disabled", "SEV3", "The release build type is not minified.", "app/build.gradle.kts", 31),
        )
        val pay = FindingsSnapshot(index("20261220T091400Z-2b3c4d5", "COMPLETE", null, blocking.size), blocking, null, null, "sample", scanners = ScannerCoverage.ALL)
        val partial = listOf(
            finding(
                fp('3', 1), "MobSF", "app_is_debuggable", "SEV4", "The app is debuggable.", "AndroidManifest.xml", 1,
                mapOf(
                    AuditFinding.PROP_APK_VARIANT to "debug",
                    AuditFinding.PROP_EXPECTED_IN_DEBUG_BUILD to "true",
                    AuditFinding.PROP_SEVERITY_REASON to "MobSF scanned a debug APK (the release build was not available), and every debug build is debuggable. Kept as SEV4 so it stays visible; it says nothing about the release build.",
                ),
            ),
            finding(fp('3', 2), "Semgrep", "assay.android.log.sensitive", "SEV3", "A token is written to the log.", "app/src/main/java/sample/cam/Upload.kt", 22),
        )
        val camera = FindingsSnapshot(
            index(
                "20261220T091400Z-3c4d5e6", "PARTIAL",
                "osv: Gradle dependencies of :app releaseRuntimeClasspath could not be resolved, so they were not checked; mobsf: the release build failed, so the debug APK was scanned instead",
                partial.size,
            ),
            partial, null, null, "sample", scanners = ScannerCoverage.ALL,
        )
        return listOf(
            SampleApp("sample/notes", notes, "20 Dec 2026, 09:20"),
            SampleApp("sample/payments", pay, "20 Dec 2026, 09:20"),
            SampleApp("sample/camera", camera, "20 Dec 2026, 09:20"),
        )
    }

    fun snapshot(): ConsoleSnapshot {
        val firstFingerprint = "a".repeat(64)
        val secondFingerprint = "b".repeat(64)
        val candidateId = "cand1-${"c".repeat(20)}"
        return ConsoleSnapshot(
            generatedAt = "2026-08-03T12:00:00Z",
            availability = ConsoleAvailability.READY,
            reason = null,
            sourceRepo = "sample/compass",
            sourceCommit = "d".repeat(40),
            runId = "run-sample-android-001",
            findings = listOf(
                ConsoleFinding(
                    fingerprint = firstFingerprint,
                    scanner = "semgrep",
                    ruleId = "android-webview-javascript-interface",
                    severity = "SEV2",
                    message = "A JavaScript interface is exposed to WebView content. Confirm that only trusted content can reach the interface.",
                    file = "app/src/main/java/sample/BrowserActivity.kt",
                    startLine = 84,
                    candidateIds = listOf(candidateId),
                ),
                ConsoleFinding(
                    fingerprint = secondFingerprint,
                    scanner = "osv",
                    ruleId = "GHSA-sample-1234",
                    severity = "SEV3",
                    message = "A sample dependency is affected by a known vulnerability and should be upgraded after compatibility review.",
                    file = "gradle/libs.versions.toml",
                    startLine = 17,
                    candidateIds = emptyList(),
                ),
            ),
            candidates = listOf(
                ConsoleCandidate(
                    candidateId = candidateId,
                    findingFingerprint = firstFingerprint,
                    lifecycle = "proof_passed",
                    revision = 3,
                    fixBranch = "assay/fix/$candidateId",
                    humanApproved = false,
                ),
            ),
        )
    }
}
