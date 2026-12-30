package dev.assay

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Release-check annotations (ReleaseCheck): the scanned APK variant, debug-build-only MobSF findings, Gradle
 * dependency coverage gaps, and npm packages installed from a non-registry tarball. Each must keep every scanner
 * finding (same count, same fingerprints) and must never let an unchecked part of the build read as COMPLETE.
 */
fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) {
        body()
        passed++
        println("PASS $name")
    }
    val base = Files.createTempDirectory("assay-release-check-")

    // ---- APK variant ---------------------------------------------------------------------------------------------
    val debuggable = MobSfAdapter.normalize(
        """{"manifest_analysis":{"findings":[
            {"rule":"app_is_debuggable","severity":"high","description":"Application is debuggable","file":"AndroidManifest.xml","line":1},
            {"rule":"explicitly_exported","severity":"high","description":"Activity is exported","file":"AndroidManifest.xml","line":9}]}}""",
        base,
    )

    test("a debug APK keeps app_is_debuggable, marked expected and SEV4, with the variant on every MobSF finding") {
        check(debuggable.size == 2 && debuggable.all { it.severity == Severity.SEV2 }) { "fixture ${debuggable.map { it.severity }}" }
        val out = ReleaseCheck.annotateApkVariant(debuggable, "debug")
        check(out.size == debuggable.size)
        check(out.map { it.fingerprint } == debuggable.map { it.fingerprint }) { "fingerprints changed" }
        val debug = out.single { it.ruleId == "app_is_debuggable" }
        check(debug.properties[ReleaseCheck.EXPECTED_IN_DEBUG_BUILD] == "true")
        check(debug.severity == Severity.SEV4) { "severity ${debug.severity}" }
        check(debug.properties[ReleaseCheck.SEVERITY_REASON].orEmpty().contains("debug APK"))
        val other = out.single { it.ruleId == "explicitly_exported" }
        check(other.severity == Severity.SEV2 && ReleaseCheck.EXPECTED_IN_DEBUG_BUILD !in other.properties)
        check(out.all { it.properties[ReleaseCheck.APK_VARIANT] == "debug" })
    }

    test("MobSF 4.x code, file and binary sections keep their rule names and files") {
        val report = """{"code_analysis":{"findings":{"android_webview_ignore_ssl":{"files":{"com/example/net/Web.java":"41,58","com/example/net/Other.java":"7"},
              "metadata":{"cvss":7.4,"cwe":"CWE-295","description":"WebView ignores SSL Certificate errors","severity":"high","masvs":"MSTG-NETWORK-3"}}},
              "summary":{"high":1,"warning":0,"info":0,"secure":0,"suppressed":0}},
            "file_analysis":[{"finding":"Certificate/Key Files Hardcoded inside the App.","files":[{"file_path":"assets/upload.jks"},{"file_path":"res/raw/pin.cer"},{"file_path":"res/raw/isrg_root_x1.pem"},{"file_path":"assets/update_signing.pub"},{"file_path":"res/raw/trust.jks"}]}],
            "network_security":{"network_findings":[{"scope":["192.168.1.10"],"description":"Domain config is insecurely configured to permit clear text traffic to these domains in scope.","severity":"high"},
              {"scope":["payments.example.com","api.example.com"],"description":"Domain config is insecurely configured to permit clear text traffic to these domains in scope.","severity":"high"}]},
            "binary_analysis":[{"name":"lib/arm64-v8a/libx.so","nx":{"is_nx":false,"severity":"high","description":"The binary does not have NX bit set"}}],
            "certificate_analysis":{"certificate_findings":[["high","Application is signed with a debug certificate","Signed Application"]]}}"""
        val found = MobSfAdapter.normalize(report, base)
        val code = found.filter { it.ruleId == "android_webview_ignore_ssl" }
        check(code.map { it.location.file to it.location.startLine }.toSet() == setOf("com/example/net/Web.java" to 41, "com/example/net/Web.java" to 58, "com/example/net/Other.java" to 7)) { code.map { it.location }.toString() }
        check(code.all { it.severity == Severity.SEV2 })
        check(found.none { it.ruleId == "metadata" || it.ruleId == "findings" || it.ruleId == "summary" }) { found.map { it.ruleId }.toString() }
        val keystore = found.single { it.location.file == "mobsf/apk/assets/upload.jks" }
        check(keystore.ruleId == "mobsf_file_private_key_or_keystore" && keystore.severity == Severity.SEV2) { "${keystore.ruleId} ${keystore.severity}" }
        val pin = found.single { it.location.file == "mobsf/apk/res/raw/pin.cer" }
        check(pin.ruleId == "mobsf_file_certificate" && pin.severity == Severity.SEV4) { "${pin.ruleId} ${pin.severity}" }
        // A bundled CA certificate (.pem), a public key and a truststore are not keys to rotate: none blocks for good.
        val pem = found.single { it.location.file == "mobsf/apk/res/raw/isrg_root_x1.pem" }
        check(pem.ruleId == "mobsf_file_pem_or_certificate" && pem.severity == Severity.SEV3) { "${pem.ruleId} ${pem.severity}" }
        check(found.single { it.location.file == "mobsf/apk/assets/update_signing.pub" }.severity == Severity.SEV4)
        check(found.single { it.location.file == "mobsf/apk/res/raw/trust.jks" }.ruleId == "mobsf_file_truststore")
        check(listOf(pem.ruleId, "mobsf_file_truststore").none { CredentialRules.isCommittedCredential(Scanner.MOBSF, it) })
        // Each cleartext domain set is its own finding, naming its domains.
        val cleartext = found.filter { it.message.contains("clear text") }
        check(cleartext.size == 2 && cleartext.any { "192.168.1.10" in it.message } && cleartext.any { "api.example.com, payments.example.com" in it.message }) { cleartext.map { it.message } }
        val nx = found.single { it.ruleId == "nx" }
        check(nx.location.file == "mobsf/apk/lib/arm64-v8a/libx.so") { nx.location.file }
        // Certificate findings describe Assay's throwaway signing key, not the app's, so they are not read.
        check(found.none { it.message.contains("debug certificate") })
    }

    test("a release APK never marks app_is_debuggable as expected: there it blocks") {
        val out = ReleaseCheck.annotateApkVariant(debuggable, "release")
        val debug = out.single { it.ruleId == "app_is_debuggable" }
        check(debug.severity == Severity.SEV2 && ReleaseCheck.EXPECTED_IN_DEBUG_BUILD !in debug.properties)
        check(out.all { it.properties[ReleaseCheck.APK_VARIANT] == "release" })
        check(runCatching { ReleaseCheck.annotateApkVariant(debuggable, "beta") }.isFailure) { "unknown variant accepted" }
        check(ReleaseCheck.annotateApkVariant(debuggable, null) == debuggable)
    }

    test("the debug-build marker only lowers MobSF findings, and a SEV1 floor still wins") {
        val gitleaks = Finding(
            Scanner.GITLEAKS, "generic-api-key", "key", Location("a.kt", 1), "x", SarifLevel.ERROR,
            properties = mapOf(ReleaseCheck.EXPECTED_IN_DEBUG_BUILD to "true", "assay.ruleClass" to "committed-live-secret"),
        )
        check(gitleaks.severity == Severity.SEV1)
        val osv = Finding(
            Scanner.OSV, "CVE-1", "vuln", Location("package-lock.json", 1), "x", SarifLevel.ERROR,
            properties = mapOf(ReleaseCheck.VERSION_PAST_ADVISORY_RANGE to "true", "cisaKev" to "true"),
        )
        check(osv.severity == Severity.SEV1) { "KEV floor must win over the advisory-range downgrade" }
    }

    test("every library advisory blocks whatever its CVSS score, unless the context lowers it") {
        fun osv(score: Double?, vararg props: Pair<String, String>) = Finding(
            Scanner.OSV, "CVE-2023-3635", "okio", Location("app/gradle.lockfile", 1), "com.squareup.okio:okio@3.3.0", SarifLevel.WARNING,
            securitySeverity = score, properties = mapOf(*props),
        )
        check(osv(5.9).severity == Severity.SEV2) { "a moderate advisory (5.9) must block: ${osv(5.9).severity}" }
        check(osv(2.0).severity == Severity.SEV2) { "a low advisory must block too" }
        check(osv(null).severity == Severity.SEV2) { "an unscored advisory blocks" }
        check(osv(7.5).severity == Severity.SEV2)
        check(osv(9.8).severity == Severity.SEV1)
        check(osv(5.9, ReleaseCheck.VERSION_PAST_ADVISORY_RANGE to "true").severity == Severity.SEV4) { "past the advisory's range" }
        check(osv(5.9, ReleaseCheck.BUILD_TOOL_METADATA to "true").severity == Severity.SEV4) { "build-tool metadata" }
        check(Finding(Scanner.SEMGREP, "r", "m", Location("a.kt", 1), "x", SarifLevel.WARNING, securitySeverity = 5.9).severity == Severity.SEV3) {
            "the advisory floor is for OSV only"
        }
    }

    test("a SARIF result without a level takes its rule's defaultConfiguration level (Semgrep ERROR blocks)") {
        val raw = """{"version":"2.1.0","runs":[{"tool":{"driver":{"name":"Semgrep OSS","rules":[
            {"id":"r.error","defaultConfiguration":{"level":"error"}},
            {"id":"r.info","defaultConfiguration":{"level":"note"}},
            {"id":"r.none"}]}},
          "results":[
            {"ruleId":"r.error","message":{"text":"e"},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"a.kt"},"region":{"startLine":1}}}]},
            {"ruleId":"r.info","message":{"text":"i"},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"a.kt"},"region":{"startLine":2}}}]},
            {"ruleId":"r.none","message":{"text":"n"},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"a.kt"},"region":{"startLine":3}}}]},
            {"ruleId":"r.info","level":"error","message":{"text":"o"},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"a.kt"},"region":{"startLine":4}}}]}]}]}"""
        val byLine = Sarif.decode(Scanner.SEMGREP, raw, base).associateBy { it.location.startLine }
        check(byLine.getValue(1).level == SarifLevel.ERROR && byLine.getValue(1).severity == Severity.SEV2)
        check(byLine.getValue(2).level == SarifLevel.NOTE && byLine.getValue(2).severity == Severity.SEV4)
        check(byLine.getValue(3).level == SarifLevel.WARNING && byLine.getValue(3).severity == Severity.SEV3) { "no level anywhere: warning" }
        check(byLine.getValue(4).level == SarifLevel.ERROR) { "a result's own level wins" }
    }

    // ---- Gradle coverage -----------------------------------------------------------------------------------------
    test("a Gradle build without a lockfile is a coverage gap; a lockfile closes it; verification metadata alone does not") {
        val plain = Files.createDirectories(base.resolve("plain"))
        Files.writeString(plain.resolve("package.json"), "{}")
        check(ReleaseCheck.gradleGaps(plain, null).isEmpty()) { "not a Gradle build" }

        val gradle = Files.createDirectories(base.resolve("gradle-app"))
        Files.writeString(gradle.resolve("settings.gradle.kts"), "include(\":app\")\n")
        Files.createDirectories(gradle.resolve("app/build"))
        Files.writeString(gradle.resolve("app/build/gradle.lockfile"), "a:b:1=releaseRuntimeClasspath\n")
        val gaps = ReleaseCheck.gradleGaps(gradle, null)
        check(gaps.size == 1 && gaps.single().contains("not checked")) { "a lockfile under build/ does not count: $gaps" }

        Files.writeString(gradle.resolve("app/gradle.lockfile"), "a:b:1=releaseRuntimeClasspath\nempty=\n")
        check(ReleaseCheck.gradleGaps(gradle, null).isEmpty())

        val verified = Files.createDirectories(base.resolve("verified/gradle"))
        Files.writeString(verified.parent.resolve("build.gradle"), "")
        // Verification metadata alone is not coverage: it can trust a whole group by key and list no versions.
        Files.writeString(verified.resolve("verification-metadata.xml"), "<verification-metadata><configuration><trusted-keys><trusted-key id=\"0123456789ABCDEF\" group=\"com.example\"/></trusted-keys></configuration><components/></verification-metadata>")
        val metadataOnly = ReleaseCheck.gradleGaps(verified.parent, null)
        check(metadataOnly.size == 1 && metadataOnly.single().contains("not checked")) { "verification metadata alone is not coverage: $metadataOnly" }
        Files.writeString(verified.parent.resolve("gradle.lockfile"), "com.example:vuln:1.0=runtimeClasspath\nempty=\n")
        check(ReleaseCheck.gradleGaps(verified.parent, null).isEmpty())
    }

    test("a Gradle build under android/ (React Native, Flutter) is found, and its missing lockfile is a gap") {
        val rn = Files.createDirectories(base.resolve("rn"))
        Files.writeString(rn.resolve("package.json"), "{}")
        Files.createDirectories(rn.resolve("android/app"))
        Files.writeString(rn.resolve("android/settings.gradle"), "include ':app'\n")
        Files.writeString(rn.resolve("android/app/build.gradle"), "apply plugin: 'com.android.application'\n")
        val root = ReleaseCheck.gradleRoot(rn, null)
        check(root == rn.resolve("android")) { root.toString() }
        check(ReleaseCheck.gradleGaps(root, null).single().contains("not checked"))
        Files.writeString(rn.resolve("android/app/gradle.lockfile"), "a:b:1=releaseRuntimeClasspath\nempty=\n")
        check(ReleaseCheck.gradleGaps(root, null).isEmpty())
        check(ReleaseCheck.gradleRoot(rn, "android") == rn.resolve("android") && ReleaseCheck.gradleRoot(rn, ".") == rn.resolve("android"))
        val plain = Files.createDirectories(base.resolve("plain"))
        check(ReleaseCheck.gradleRoot(plain, null) == plain)
    }

    test("lockfile coverage is judged per module: one module's lockfile does not cover another's dependencies") {
        val repo = Files.createDirectories(base.resolve("modules"))
        Files.writeString(
            repo.resolve("settings.gradle.kts"),
            "rootProject.name = \"m\"\ninclude(\":app\", \":core:data\")\ninclude(\":feature\")\nproject(\":feature\").projectDir = file(\"features/main\")\n",
        )
        listOf("app", "core/data", "features/main").forEach { Files.createDirectories(repo.resolve(it)) }
        Files.writeString(repo.resolve("app/gradle.lockfile"), "a:b:1=releaseRuntimeClasspath\nempty=\n")
        check(ReleaseCheck.modulesWithoutLockfile(repo) == listOf(":core:data", ":feature")) { ReleaseCheck.modulesWithoutLockfile(repo).toString() }
        val gaps = ReleaseCheck.gradleGaps(repo, null)
        check(gaps.single().contains(":core:data, :feature were not checked")) { gaps.toString() }
        Files.writeString(repo.resolve("core/data/gradle.lockfile"), "empty=\n")
        Files.writeString(repo.resolve("features/main/gradle.lockfile"), "empty=\n")
        check(ReleaseCheck.gradleGaps(repo, null).isEmpty())
        // With an application module, only it (and dynamic features) must carry a lockfile: its release classpath
        // holds the libraries it ships, which is what the lockfile step locks.
        val app = Files.createDirectories(base.resolve("app-build"))
        Files.writeString(app.resolve("settings.gradle.kts"), "include(\":app\", \":lib\")\n")
        Files.createDirectories(app.resolve("app")); Files.createDirectories(app.resolve("lib"))
        Files.writeString(app.resolve("app/build.gradle.kts"), "plugins { alias(libs.plugins.android.application) }\n")
        Files.writeString(app.resolve("lib/build.gradle.kts"), "plugins { id(\"com.android.library\") }\n")
        check(ReleaseCheck.modulesWithoutLockfile(app) == listOf(":app"))
        Files.writeString(app.resolve("app/gradle.lockfile"), "empty=\n")
        check(ReleaseCheck.gradleGaps(app, null).isEmpty()) { "the library is covered through the app" }
        // A single-module build is the root project.
        val single = Files.createDirectories(base.resolve("single"))
        Files.writeString(single.resolve("build.gradle.kts"), "")
        check(ReleaseCheck.modulesWithoutLockfile(single) == listOf(":"))
        Files.writeString(single.resolve("gradle.lockfile"), "empty=\n")
        check(ReleaseCheck.gradleGaps(single, null).isEmpty())
    }

    test("APKs of the build that MobSF did not scan are a gap, named") {
        check(ReleaseCheck.otherApksGap(emptyList()) == null)
        val gap = ReleaseCheck.otherApksGap(listOf("wear/build/outputs/apk/release/wear-release.apk"))
        check(gap != null && gap.contains("wear-release.apk was not checked")) { gap.toString() }
    }

    test("a Semgrep check that did not finish is a gap; so is every syntax error") {
        val root = base.resolve("sg-root")
        fun sarif(vararg notes: Pair<String, String>, ok: Boolean = true) = """{"runs":[{"results":[],"invocations":[{"executionSuccessful":$ok,""" +
            """"toolExecutionNotifications":[${notes.joinToString(",") { (id, text) -> """{"descriptor":{"id":"$id"},"level":"warning","message":{"text":"$text"}}""" }}]}]}]}"""
        check(ReleaseCheck.semgrepGap(sarif(), root) == null)
        // Real Semgrep 1.164.0 messages: a Kotlin 2.2 guard skips one line; a multi-dollar string skips the rest of the file.
        val oneLine = "Syntax error at line $root/A.kt:4:\\n `is String if x.isNotEmpty() -> 1` was unexpected"
        check(ReleaseCheck.semgrepGap(sarif("Syntax error" to oneLine), root)?.contains("A.kt") == true) { "a guard can drop its whole branch while quoting one line, so it is a gap too" }
        val rest = "Syntax error at line $root/app/B.kt:2:\\n `val t = $$\\\"\\\"\\\"price\\\"\\\"\\\"\\nclass B { fun f(w: WebView) { w.addJavascriptInterface(Any(), \\\"a\\\") } }` was unexpected"
        val skippedGap = ReleaseCheck.semgrepGap(sarif("Syntax error" to rest), root)
        check(skippedGap != null && skippedGap.contains("app/B.kt") && skippedGap.contains("skipped") && !skippedGap.contains(root.toString())) { skippedGap.toString() }
        check(ReleaseCheck.semgrepGap(sarif("Lexical error" to "Lexical error at line $root/C.kt:9: unrecognized symbol"), root)?.contains("C.kt") == true) { "a skip of unknown size is a gap" }
        // A file in which no blocking rule's subject appears could not have hidden a blocking finding: no gap.
        Files.createDirectories(root.resolve("app"))
        Files.writeString(root.resolve("app/Plain.kt"), "fun pick(x: Int) = when (x) {\n    in 0..9 -> \"small\"\n    else -> \"big\"\n}\n")
        Files.writeString(root.resolve("app/Web.kt"), "fun f(w: WebView) = when (w) {\n    is X if ok -> w.addJavascriptInterface(Any(), \"a\")\n    else -> Unit\n}\n")
        check(ReleaseCheck.semgrepGap(sarif("Syntax error" to "Syntax error at line $root/app/Plain.kt:2:\\n `->` was unexpected"), root) == null)
        check(ReleaseCheck.semgrepGap(sarif("Syntax error" to "Syntax error at line $root/app/Web.kt:2:\\n `->` was unexpected"), root)?.contains("app/Web.kt") == true)
        val gap = ReleaseCheck.semgrepGap(sarif("Timeout" to "Timeout when running no-log on $root/src/Big.kt:\\n "), root)
        check(gap != null && gap.contains("src/Big.kt") && !gap.contains(root.toString())) { gap.toString() }
        check(ReleaseCheck.semgrepGap(sarif(ok = false), root) != null) { "an unsuccessful run is a gap" }
        check(ReleaseCheck.semgrepGap(null, root) != null && ReleaseCheck.semgrepGap("not json", root) != null)
    }

    test("app modules are found through convention plugins and multi-line includes; Gradle's own module list wins") {
        val repo = Files.createDirectories(base.resolve("convention"))
        Files.writeString(
            repo.resolve("settings.gradle.kts"),
            "include(\n    \":app\",\n    \":wear\",\n    \":core\",\n)\ninclude \":tv\",\n    \":lib\"\n",
        )
        listOf("app", "wear", "core", "tv", "lib").forEach { Files.createDirectories(repo.resolve(it)) }
        Files.writeString(repo.resolve("app/build.gradle.kts"), "plugins { alias(libs.plugins.acme.android.application) }\n")
        Files.writeString(repo.resolve("wear/build.gradle.kts"), "plugins { id(\"acme.android.application.compose\") }\n")
        Files.writeString(repo.resolve("tv/build.gradle"), "android { defaultConfig { applicationId 'x.tv' } }\n")
        Files.writeString(repo.resolve("core/build.gradle.kts"), "plugins { id(\"acme.android.library\") }\n")
        Files.writeString(repo.resolve("lib/build.gradle.kts"), "plugins { id(\"acme.jvm.library\") }\n")
        Files.writeString(repo.resolve("app/gradle.lockfile"), "empty=\n")
        check(ReleaseCheck.modulesWithoutLockfile(repo) == listOf(":wear", ":tv")) { ReleaseCheck.modulesWithoutLockfile(repo).toString() }

        // When the lockfile step ran, its module lines (Gradle's own model) decide, not the text of the build files.
        val report = base.resolve("convention-report.tsv")
        Files.writeString(report, "module\t:app\tapp\t0\nresolved\t:app\treleaseRuntimeClasspath\t12\nmodule\t:core\tcore\t0\nresolved\t:core\treleaseRuntimeClasspath\t3\n")
        val gaps = ReleaseCheck.gradleGaps(repo, report)
        check(gaps.single().contains(":core was not checked") || gaps.single().contains("of :core ")) { gaps.toString() }
        Files.writeString(repo.resolve("core/gradle.lockfile"), "empty=\n")
        check(ReleaseCheck.gradleGaps(repo, report).isEmpty()) { "Gradle says only :app and :core ship" }
        // A module outside the scanned folder is not covered by what OSV reads.
        Files.writeString(report, "module\t:shared\t../shared\t0\nresolved\t:shared\treleaseRuntimeClasspath\t1\n")
        check(ReleaseCheck.gradleGaps(repo, report).single().contains(":shared")) { ReleaseCheck.gradleGaps(repo, report).toString() }
        // Vendored jars and AARs are in no lockfile: a gap, named by module.
        Files.writeString(report, "module\t:app\tapp\t0\nresolved\t:app\treleaseRuntimeClasspath\t12\nfiles\t:app\treleaseRuntimeClasspath\t2\n")
        Files.writeString(repo.resolve("core/gradle.lockfile"), "empty=\n")
        check(ReleaseCheck.gradleGaps(repo, report).single().contains(":app ships jars or AARs added as files")) { ReleaseCheck.gradleGaps(repo, report).toString() }
        // A report with nothing in it means resolution never got as far as any module.
        Files.writeString(report, "")
        check(ReleaseCheck.gradleGaps(repo, report).any { it.contains("did not run to the end") })
    }

    test("configurations the lockfile step could not resolve are named as not checked; a bad report is a gap too") {
        val repo = Files.createDirectories(base.resolve("report-app"))
        Files.writeString(repo.resolve("settings.gradle"), "")
        Files.writeString(repo.resolve("gradle.lockfile"), "empty=\n")
        val report = base.resolve("report.tsv")
        Files.writeString(report, "resolved\t:app\treleaseRuntimeClasspath\t120\nunresolved\t:feature:ai\treleaseRuntimeClasspath\t2\nfailed\t:core\truntimeClasspath\t0\n")
        val gaps = ReleaseCheck.gradleGaps(repo, report)
        check(gaps.size == 1) { "$gaps" }
        check(gaps.single().contains(":feature:ai releaseRuntimeClasspath") && gaps.single().contains(":core runtimeClasspath"))
        check(!gaps.single().contains(":app ")) { "a resolved configuration is not a gap" }

        Files.writeString(report, "resolved\t:app\treleaseRuntimeClasspath\t120\n")
        check(ReleaseCheck.gradleGaps(repo, report).isEmpty())
        Files.writeString(report, "resolved\t:app\trelease; rm -rf /\t1\n")
        check(ReleaseCheck.gradleGaps(repo, report).single().contains("malformed"))
        check(ReleaseCheck.gradleGaps(repo, base.resolve("missing.tsv")).single().contains("could not be read"))
    }

    // ---- npm from a non-registry tarball -------------------------------------------------------------------------
    val npm = Files.createDirectories(base.resolve("npm/viewer"))
    Files.writeString(
        npm.resolve("package-lock.json"),
        """{"name":"viewer","lockfileVersion":3,"packages":{
            "":{"name":"viewer"},
            "node_modules/xlsx":{"version":"0.20.3","resolved":"https://cdn.sheetjs.com/xlsx-0.20.3/xlsx-0.20.3.tgz?x=1"},
            "node_modules/lodash":{"version":"4.17.20","resolved":"https://registry.npmjs.org/lodash/-/lodash-4.17.20.tgz"}}}""",
    )
    val npmRoot = npm.parent
    fun osvFinding(rule: String) = Finding(
        Scanner.OSV, rule, "Package is vulnerable to $rule", Location("viewer/package-lock.json", 1), rule, SarifLevel.ERROR,
        securitySeverity = 7.8,
    )
    val osvJson = """{"results":[{"source":{"path":"/x/viewer/package-lock.json","type":"lockfile"},"packages":[
        {"package":{"name":"xlsx","version":"0.20.3","ecosystem":"npm"},"vulnerabilities":[
          {"id":"GHSA-4r6h-8v6p-xvw6","aliases":["CVE-2023-30533"],"affected":[{"package":{"ecosystem":"npm","name":"xlsx"},
            "ranges":[{"type":"ECOSYSTEM","events":[{"introduced":"0"}]}],"database_specific":{"last_known_affected_version_range":"< 0.19.3"}}]},
          {"id":"GHSA-5pgg-2g8v-p4x9","aliases":["CVE-2024-22363"],"affected":[{"package":{"ecosystem":"npm","name":"xlsx"},
            "ranges":[{"type":"ECOSYSTEM","events":[{"introduced":"0"}]}],"database_specific":{"last_known_affected_version_range":"<= 0.20.1"}}]},
          {"id":"CVE-2026-0001","affected":[{"package":{"ecosystem":"npm","name":"xlsx"},
            "ranges":[{"type":"ECOSYSTEM","events":[{"introduced":"0"}]}]}]},
          {"id":"GHSA-fixd-fixd-fixd","aliases":["CVE-2026-0002"],"affected":[{"package":{"ecosystem":"npm","name":"xlsx"},
            "ranges":[{"type":"ECOSYSTEM","events":[{"introduced":"0"},{"fixed":"0.30.0"}]}],"database_specific":{"last_known_affected_version_range":"< 0.19.0"}}]}]},
        {"package":{"name":"lodash","version":"4.17.20","ecosystem":"npm"},"vulnerabilities":[
          {"id":"GHSA-35jh-r3h4-6jhm","aliases":["CVE-2021-23337"],"affected":[{"package":{"ecosystem":"npm","name":"lodash"},
            "ranges":[{"type":"ECOSYSTEM","events":[{"introduced":"0"},{"fixed":"4.17.21"}]}],"database_specific":{"last_known_affected_version_range":"< 4.17.0"}}]}]}]}]}"""

    test("only lockfiles with OSV findings and a non-registry package get the second, detail run") {
        check(ReleaseCheck.nonRegistryNpmEntries(npm.resolve("package-lock.json")).map { it.name } == listOf("xlsx"))
        val v1 = Files.writeString(
            base.resolve("v1-lock.json"),
            """{"lockfileVersion":1,"dependencies":{"a":{"version":"1.0.0","resolved":"https://registry.npmjs.org/a/-/a-1.0.0.tgz",
              "dependencies":{"b":{"version":"2.0.0","resolved":"git+https://example.invalid/b.git#abc"}}}}}""",
        )
        check(ReleaseCheck.nonRegistryNpmEntries(v1).map { it.name + "@" + it.version } == listOf("b@2.0.0"))
        val needs = ReleaseCheck.lockfilesNeedingAdvisories(listOf(osvFinding("CVE-2023-30533")), npmRoot)
        check(needs == listOf("viewer/package-lock.json")) { "$needs" }
        val gradleOnly = osvFinding("CVE-x").copy(location = Location("app/gradle.lockfile", 1))
        check(ReleaseCheck.lockfilesNeedingAdvisories(listOf(gradleOnly), npmRoot).isEmpty())
    }

    test("a tarball package past the advisory's own affected range is SEV4 with the reason; nothing else is lowered") {
        val input = listOf("CVE-2023-30533", "CVE-2024-22363", "CVE-2026-0001", "CVE-2026-0002", "CVE-2021-23337").map(::osvFinding)
        val out = ReleaseCheck.annotateNonRegistryPackages(input, npmRoot, mapOf("viewer/package-lock.json" to osvJson))
        check(out.size == input.size && out.map { it.fingerprint } == input.map { it.fingerprint }) { "findings changed" }
        val byRule = out.associateBy { it.ruleId }
        listOf("CVE-2023-30533", "CVE-2024-22363").forEach { rule ->
            val f = byRule.getValue(rule)
            check(f.severity == Severity.SEV4) { "$rule ${f.severity}" }
            check(f.properties[ReleaseCheck.PACKAGE_SOURCE] == "https://cdn.sheetjs.com/xlsx-0.20.3/xlsx-0.20.3.tgz") { "query kept: ${f.properties}" }
            check(f.properties[ReleaseCheck.SEVERITY_REASON].orEmpty().contains("0.20.3 is past")) { "${f.properties}" }
        }
        val noBound = byRule.getValue("CVE-2026-0001")
        check(noBound.severity == Severity.SEV2 && noBound.properties[ReleaseCheck.PACKAGE_SOURCE_NOTE].orEmpty().contains("could not prove"))
        val registryFix = byRule.getValue("CVE-2026-0002")
        check(registryFix.severity == Severity.SEV2) { "a registry fix range means the installed version is in range" }
        val registryPackage = byRule.getValue("CVE-2021-23337")
        check(registryPackage == input.last()) { "a registry package is not annotated" }
    }

    test("without OSV's advisory details nothing is lowered, and the finding says why") {
        val out = ReleaseCheck.annotateNonRegistryPackages(listOf(osvFinding("CVE-2023-30533")), npmRoot, mapOf("viewer/package-lock.json" to null))
        check(out.single().severity == Severity.SEV2 && out.single().properties[ReleaseCheck.PACKAGE_SOURCE_NOTE].orEmpty().contains("could not be read"))
        val garbage = ReleaseCheck.annotateNonRegistryPackages(listOf(osvFinding("CVE-2023-30533")), npmRoot, mapOf("viewer/package-lock.json" to "not json"))
        check(garbage.single().severity == Severity.SEV2)
    }

    test("advisory bounds: only < X and <= X, compared numerically") {
        check(ReleaseCheck.parseBound("< 0.19.3") == ("<" to "0.19.3"))
        check(ReleaseCheck.parseBound("<= 0.19.2") == ("<=" to "0.19.2"))
        check(ReleaseCheck.parseBound(">= 1.0, < 2.0") == null && ReleaseCheck.parseBound("< 1.0.0-beta") == null)
        check(ReleaseCheck.versionPast("0.19.3", "<" to "0.19.3"))
        check(!ReleaseCheck.versionPast("0.19.2", "<=" to "0.19.2"))
        check(ReleaseCheck.versionPast("0.20.10", "<" to "0.20.9"))
        check(!ReleaseCheck.versionPast("0.20.3-rc1", "<" to "0.19.3")) { "pre-release versions are not reasoned about" }
    }

    // ---- end to end through `assay audit` ------------------------------------------------------------------------
    val tools = Files.createDirectory(base.resolve("tools"))
    fun install(name: String, version: String, sarif: String, json: String? = null) {
        val path = tools.resolve(name)
        Files.writeString(path, fakeScanner(version, sarif, json))
        path.toFile().setExecutable(true, true)
    }
    fun lock(): Path = Files.writeString(
        base.resolve("lock-${System.nanoTime()}.json"),
        Json.stringify(
            Json.obj(
                "schemaVersion" to Json.str("1.0.0"),
                "tools" to Json.obj(
                    "gitleaks" to pinOf("8.30.1", tools.resolve("gitleaks")),
                    "osv" to pinOf("2.3.8", tools.resolve("osv-scanner")),
                ),
            ),
        ),
    )
    install("gitleaks", "gitleaks 8.30.1", sarifOf("generic-api-key", "app/src/main/Keys.kt", "error"))

    fun repoWith(name: String, files: Map<String, String>): Pair<Path, String> {
        val repo = Files.createDirectories(base.resolve(name))
        files.forEach { (rel, text) -> Files.createDirectories(repo.resolve(rel).parent); Files.writeString(repo.resolve(rel), text) }
        runGit(repo, "init", "-q", "-b", "main")
        runGit(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "add", "-A")
        runGit(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "init")
        return repo to runGit(repo, "rev-parse", "HEAD")
    }
    fun audit(repo: Path, commit: String, work: String, report: Path? = null, mobSf: MobSfAuditInput? = null, scanners: Set<Scanner> = setOf(Scanner.GITLEAKS, Scanner.OSV), targetNotBuilt: String? = null) =
        AuditRunner().run(
            AuditConfig(
                repo = repo, commit = commit, sourceRepo = "owner/app", gitRemoteUrl = "https://github.com/owner/app.git",
                outputBranch = "assay/output", toolLock = lock(),
                toolPaths = mapOf(Scanner.GITLEAKS to tools.resolve("gitleaks"), Scanner.OSV to tools.resolve("osv-scanner")),
                scanners = scanners, workDir = base.resolve(work), gradleLockReport = report, mobSf = mobSf, targetNotBuilt = targetNotBuilt,
            ),
        )

    test("assay audit: a Gradle app with no lockfile is PARTIAL, keeps every finding, and says the dependencies were not checked") {
        install("osv-scanner", "osv-scanner version 2.3.8", sarifOf("CVE-2024-0001", "viewer/package-lock.json", "error"))
        val (repo, commit) = repoWith("gradle-no-lock", mapOf("settings.gradle.kts" to "include(\":app\")\n", "viewer/package-lock.json" to "{}"))
        val result = audit(repo, commit, "work-gradle-no-lock")
        check(result.completeness == AssayCompletenessV1.PARTIAL && result.exitCode == AuditExit.PARTIAL) { "${result.completeness}" }
        check(result.findingCount == 2) { "findings ${result.findingCount}" }
        check(result.explanation.orEmpty().contains("osv: the Gradle dependencies were not checked")) { "${result.explanation}" }
        check(result.internalBusRoot == null) { "the internal bus records complete runs only" }
        val index = Json.parse(Files.readString(result.outputRoot.resolve(".assay/assay-index.v1.json"))).requireObject()
        check(index.string("completeness") == "PARTIAL")
        IntegrationSchemas.validate(IntegrationSchemas.ASSAY_INDEX, Files.readString(result.outputRoot.resolve(".assay/assay-index.v1.json")))
    }

    test("assay audit: with lockfiles and a clean resolution report the same app is COMPLETE") {
        val (repo, commit) = repoWith(
            "gradle-locked",
            mapOf("settings.gradle.kts" to "include(\":app\")\n", "app/gradle.lockfile" to "a:b:1=releaseRuntimeClasspath\n"),
        )
        val report = Files.writeString(base.resolve("clean.tsv"), "resolved\t:app\treleaseRuntimeClasspath\t1\n")
        val result = audit(repo, commit, "work-gradle-locked", report)
        check(result.completeness == AssayCompletenessV1.COMPLETE && result.coverageGaps.isEmpty()) { "${result.explanation}" }
        val partial = Files.writeString(base.resolve("partial.tsv"), "unresolved\t:app\treleaseRuntimeClasspath\t3\n")
        val again = audit(repo, commit, "work-gradle-partial", partial)
        check(again.completeness == AssayCompletenessV1.PARTIAL && again.explanation.orEmpty().contains(":app releaseRuntimeClasspath"))
    }

    test("assay audit: OSV's second, JSON run lowers a provably fixed tarball package; the SARIF says why") {
        install("osv-scanner", "osv-scanner version 2.3.8", sarifOf("CVE-2023-30533", "viewer/package-lock.json", "error"), json = osvJson)
        val (repo, commit) = repoWith(
            "npm-tarball",
            mapOf("viewer/package-lock.json" to Files.readString(npm.resolve("package-lock.json"))),
        )
        val result = audit(repo, commit, "work-npm")
        check(result.completeness == AssayCompletenessV1.COMPLETE) { "${result.explanation}" }
        val results = sarifResults(result)
        val osv = results.single { it.string("ruleId") == "CVE-2023-30533" }.required("properties").requireObject()
        check(osv.string("assaySeverity") == "SEV4") { "severity ${osv.string("assaySeverity")}" }
        check(osv.string(ReleaseCheck.SEVERITY_REASON).contains("cdn.sheetjs.com"))
        check(Files.isRegularFile(base.resolve("work-npm/raw/osv-advisories-0.json"))) { "the detail run's output is kept as raw evidence" }
    }

    test("assay audit: --apk-variant debug on a MobSF report marks the debuggable finding expected; release does not") {
        val report = Files.writeString(
            base.resolve("mobsf.json"),
            """{"manifest_analysis":{"findings":[{"rule":"app_is_debuggable","severity":"high","description":"Application is debuggable","file":"AndroidManifest.xml","line":1}]},"code_analysis":{"findings":{}},"android_api":{"api_ipc":{"files":{"a/B.java":"3"}}}}""",
        )
        val (repo, commit) = repoWith("apk", mapOf("README.md" to "x\n"))
        fun run(variant: String, work: String) = audit(
            repo, commit, work,
            mobSf = MobSfAuditInput(image = "opensecurity/mobsf@sha256:" + "a".repeat(64), application = null, baseUri = null, apiKeyFile = null, reportFile = report, apkVariant = variant),
            scanners = setOf(Scanner.MOBSF),
        )
        val debug = sarifResults(run("debug", "work-apk-debug")).single().required("properties").requireObject()
        check(debug.string("assaySeverity") == "SEV4" && debug.string(ReleaseCheck.EXPECTED_IN_DEBUG_BUILD) == "true")
        check(debug.string(ReleaseCheck.APK_VARIANT) == "debug")
        val release = sarifResults(run("release", "work-apk-release")).single().required("properties").requireObject()
        check(release.string("assaySeverity") == "SEV2" && release.stringOrNull(ReleaseCheck.EXPECTED_IN_DEBUG_BUILD) == null)
        check(release.string(ReleaseCheck.APK_VARIANT) == "release")
    }

    test("assay audit: a debug APK (the release-build fallback) or an unstated one is PARTIAL with a gap; only release is COMPLETE") {
        val report = Files.writeString(
            base.resolve("mobsf-gap.json"),
            """{"manifest_analysis":{"findings":[{"rule":"exported_activity","severity":"warning","description":"Activity is exported","file":"AndroidManifest.xml","line":1}]},"code_analysis":{"findings":{}},"android_api":{"api_ipc":{"files":{"a/B.java":"3"}}}}""",
        )
        val (repo, commit) = repoWith("apk-gap", mapOf("README.md" to "x\n"))
        fun run(variant: String?, work: String) = audit(
            repo, commit, work,
            mobSf = MobSfAuditInput(image = "opensecurity/mobsf@sha256:" + "a".repeat(64), application = null, baseUri = null, apiKeyFile = null, reportFile = report, apkVariant = variant),
            scanners = setOf(Scanner.MOBSF),
        )
        val debug = run("debug", "work-gap-debug")
        check(debug.completeness == AssayCompletenessV1.PARTIAL) { "a debug APK must never read COMPLETE, was ${debug.completeness}" }
        check(debug.coverageGaps.single().startsWith("mobsf: MobSF scanned the debug APK"))
        check(debug.explanation!!.contains("release APK"))
        val unstated = run(null, "work-gap-unstated")
        check(unstated.completeness == AssayCompletenessV1.PARTIAL && unstated.coverageGaps.single().contains("not stated"))
        val release = run("release", "work-gap-release")
        check(release.completeness == AssayCompletenessV1.COMPLETE && release.coverageGaps.isEmpty())
        val another = audit(
            repo, commit, "work-gap-another",
            mobSf = MobSfAuditInput(image = "opensecurity/mobsf@sha256:" + "a".repeat(64), application = null, baseUri = null, apiKeyFile = null, reportFile = report, apkVariant = "release", apksNotScanned = listOf("wear/build/outputs/apk/release/wear-release.apk")),
            scanners = setOf(Scanner.MOBSF),
        )
        check(another.completeness == AssayCompletenessV1.PARTIAL && another.coverageGaps.single().contains("wear-release.apk")) { another.coverageGaps.toString() }
        // A target that was not built (a reused self-hosted runner) is a gap of its own, even if MobSF and OSV ran.
        val notBuilt = audit(
            repo, commit, "work-gap-not-built",
            mobSf = MobSfAuditInput(image = "opensecurity/mobsf@sha256:" + "a".repeat(64), application = null, baseUri = null, apiKeyFile = null, reportFile = report, apkVariant = "release"),
            scanners = setOf(Scanner.MOBSF),
            targetNotBuilt = "the runner is self-hosted and not declared ephemeral",
        )
        check(notBuilt.completeness == AssayCompletenessV1.PARTIAL && notBuilt.coverageGaps.single().startsWith("build: the target was not built")) { notBuilt.coverageGaps.toString() }
    }

    test("assay audit records which of the four scanners ran: one left out is not-run, so the run never claims all four") {
        install("osv-scanner", "osv-scanner version 2.3.8", sarifOf("CVE-2024-0003", "app/gradle.lockfile", "error"))
        val (repo, commit) = repoWith("coverage", mapOf("README.md" to "x\n", "app/gradle.lockfile" to "# lock\n"))
        val result = audit(repo, commit, "work-coverage")
        val record = Json.parse(Files.readString(result.outputRoot.resolve(".assay/runs/${result.runId}/${ScannerCoverage.FILE}"))).requireObject()
        val states = record.required("scanners").requireObject()
        check(states.string("gitleaks") == "ran" && states.string("osv") == "ran")
        check(states.string("semgrep") == "not-run" && states.string("mobsf") == "not-run") { "scanners not asked for are recorded as not-run" }
        check(ScannerCoverage.states(result.outcomes).size == 4)
    }

    test("the scanned repository cannot silence a scanner: inline allows, ignore files and repo configs are overridden") {
        val work = Files.createDirectories(base.resolve("suppress"))
        val target = Files.createDirectories(base.resolve("suppress-target"))
        fun ctx(name: String, config: Path? = null) = ScannerCommandContext(work.resolve("bin"), target, work.resolve("$name/out.sarif"), config)
        val gl = GitleaksAdapter.command(ctx("gitleaks")).arguments
        check("--ignore-gitleaks-allow" in gl) { "gitleaks:allow comments must be ignored" }
        val glConfig = Path.of(gl[gl.indexOf("--config") + 1])
        check(Files.readString(glConfig).contains("useDefault = true") && !glConfig.startsWith(target)) { "Assay's own config is always passed, never the repo's .gitleaks.toml" }
        val ignoreDir = Path.of(gl[gl.indexOf("--gitleaks-ignore-path") + 1])
        check(Files.isDirectory(ignoreDir) && !ignoreDir.startsWith(target) && Files.list(ignoreDir).use { it.count() } == 0L)
        val sg = SemgrepAdapter.command(ctx("semgrep", work.resolve("rules.yml"))).arguments
        check("--x-ignore-semgrepignore-files" in sg && "--disable-nosem" in sg) { "semgrepignore files and nosemgrep comments must be ignored" }
        val osv = OsvAdapter.command(ctx("osv")).arguments
        val osvConfig = Path.of(osv[osv.indexOf("--config") + 1])
        check(Files.readString(osvConfig).isEmpty() && !osvConfig.startsWith(target)) { "Assay's own empty OSV config overrides any osv-scanner.toml" }
    }

    test("assay audit: a .gitleaksignore at the scanned root is a gap, so the run is PARTIAL and says why") {
        install("osv-scanner", "osv-scanner version 2.3.8", sarifOf("CVE-2024-0004", "app/gradle.lockfile", "error"))
        val (repo, commit) = repoWith("gitleaksignore", mapOf("README.md" to "x\n", ".gitleaksignore" to "abc:app/Keys.kt:generic-api-key:1\n"))
        val result = audit(repo, commit, "work-gitleaksignore")
        check(result.completeness == AssayCompletenessV1.PARTIAL) { "was ${result.completeness}" }
        check(result.coverageGaps.any { it.startsWith("gitleaks: the repository has a .gitleaksignore") })
        val (clean, cleanCommit) = repoWith("no-gitleaksignore", mapOf("README.md" to "x\n", "sub/.gitleaksignore" to "abc\n"))
        check(audit(clean, cleanCommit, "work-no-gitleaksignore").coverageGaps.none { it.startsWith("gitleaks:") }) { "a nested .gitleaksignore is not read, so it is no gap" }
    }

    test("a Gitleaks scan that stops early (exit 1 with a valid, empty report) fails; found leaks use their own code") {
        check(GitleaksAdapter.command(ScannerCommandContext(base.resolve("g"), base, base.resolve("g-out/o.sarif"))).let {
            it.arguments.containsAll(listOf("--exit-code", "7")) && it.allowedExitCodes == setOf(0, 7)
        })
        val timedOut = tools.resolve("gitleaks")
        val saved = Files.readString(timedOut)
        // What real Gitleaks 8.30.1 does on --timeout: logs a partial scan, writes a valid SARIF with no results, exits 1.
        Files.writeString(
            timedOut,
            "#!/bin/sh\nif [ \"$1\" = \"--version\" ]; then echo 'gitleaks 8.30.1'; exit 0; fi\nout=\"\"\n" +
                "while [ $# -gt 0 ]; do case \"$1\" in --report-path) out=\"$2\"; shift;; esac; shift; done\n" +
                "printf '%s' '{\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{\"name\":\"gitleaks\",\"rules\":[]}},\"results\":[]}]}' > \"${'$'}out\"\n" +
                "echo 'partial scan completed' >&2\nexit 1\n",
        )
        try {
            install("osv-scanner", "osv-scanner version 2.3.8", sarifOf("CVE-2024-0005", "app/gradle.lockfile", "error"))
            val (repo, commit) = repoWith("timeout", mapOf("README.md" to "x\n", "app/gradle.lockfile" to "# lock\n"))
            val result = audit(repo, commit, "work-timeout")
            check(result.completeness == AssayCompletenessV1.PARTIAL) { "a partial secret scan must never read COMPLETE: ${result.completeness}" }
            check(result.explanation.orEmpty().contains("gitleaks failed: Gitleaks stopped before it finished")) { result.explanation.orEmpty() }
        } finally {
            Files.writeString(timedOut, saved)
        }
    }

    test("a MobSF report with no code analysis, or none and no Android API use, is a gap; code findings or API use are not") {
        check(ReleaseCheck.mobSfCodeGap("""{"manifest_analysis":{"manifest_findings":[]}}""")!!.contains("no code analysis"))
        check(ReleaseCheck.mobSfCodeGap("""{"manifest_analysis":{},"code_analysis":{"findings":{}},"android_api":{}}""")!!.contains("decompiling"))
        check(ReleaseCheck.mobSfCodeGap("""{"code_analysis":{"findings":{}},"android_api":{"api_ipc":{"files":{"a/B.java":"3"}}}}""") == null)
        check(ReleaseCheck.mobSfCodeGap("""{"code_analysis":{"findings":{"android_logging":{"files":{"a/B.java":"3"},"metadata":{"severity":"info"}}}}}""") == null)
        check(ReleaseCheck.mobSfCodeGap("not json") != null)
    }

    test("a MobSF report with Python's NaN and a secret next to a quote still parses, with the secret redacted") {
        val key = "AKIA" + "Q".repeat(16)
        val raw = """{"average_cvss":NaN,"appsec":{"score":Infinity,"low":-Infinity},"secrets":["\"aws\" : \"$key\""],""" +
            """"code_analysis":{"findings":{}},"android_api":{"api_ipc":{}},"title":"NaN in a string stays"}"""
        val safe = MobSfReport.sanitize(raw)
        val parsed = Json.parse(safe).requireObject()
        check(parsed.value("average_cvss") == JsonValue.Null) { safe }
        check(!safe.contains(key)) { "the key is redacted" }
        check(parsed.string("title") == "NaN in a string stays")
        val hook = "https://hooks.slack.com/services/" + "T0000/B0000/" + "x".repeat(24)
        val keyed = MobSfReport.sanitize("""{"urls":{"$hook":["a/B.java"]},"code_analysis":{"findings":{}}}""")
        check(!keyed.contains(hook) && !Redaction.containsSecret(keyed)) { keyed }
        // A key header quoted in one finding and an END line in another (MobSF quotes code) must not be read as one key
        // spanning the report: the report still parses.
        val split = """{"code_analysis":{"findings":{}},"strings":["val h = \"-----BEGIN PRIVATE KEY-----\"","x","val e = \"-----END PRIVATE KEY-----\""]}"""
        val splitSafe = MobSfReport.sanitize(split)
        check(Json.parse(splitSafe).requireObject().value("strings") is JsonValue.Arr) { splitSafe }
        // A real key block inside one string is still redacted.
        val pem = "-----BEGIN PRIVATE KEY-----\\nMIIB" + "A".repeat(40) + "\\n-----END PRIVATE KEY-----"
        check(!MobSfReport.sanitize("""{"code_analysis":{"findings":{}},"k":"$pem"}""").contains("MIIB")) { "a key block in one value is redacted" }
        // A report that is not JSON says so, with the text near the fault for the log.
        val broken = runCatching { MobSfReport.sanitize("""{"a":[1,2 3]}""") }.exceptionOrNull()?.message.orEmpty()
        check(broken.contains("not valid JSON") && broken.contains("near:")) { broken }
    }

    test("MobSF: a provider key in its secrets list blocks; each exported provider is its own blocking finding") {
        val stripe = "sk_" + "live_" + "Q".repeat(24)
        val maps = "AIza" + "B".repeat(35)
        val raw = """{"secrets":["\"stripe_key\" : \"$stripe\"","\"google_maps_key\" : \"$maps\"","\"app_secret_label\" : \"Secret\""],""" +
            """"manifest_analysis":{"manifest_findings":[""" +
            """{"rule":"explicitly_exported","severity":"warning","title":"<strong>Content Provider</strong> (a.One) is not Protected. <br>[android:exported=true]","description":"A Content Provider is found to be shared with other apps on the device."},""" +
            """{"rule":"explicitly_exported","severity":"warning","title":"<strong>Content Provider</strong> (a.Two) is not Protected. <br>[android:exported=true]","description":"A Content Provider is found to be shared with other apps on the device."},""" +
            """{"rule":"explicitly_exported","severity":"warning","title":"<strong>Activity</strong> (a.Share) is not Protected. <br>[android:exported=true]","description":"An Activity is found to be shared with other apps on the device."}""" +
            """]},"code_analysis":{"findings":{}},"android_api":{"api_ipc":{}}}"""
        val safe = MobSfReport.sanitize(raw)
        check(!safe.contains(stripe) && !safe.contains(maps)) { "values are redacted" }
        val findings = MobSfNormalizer.decode(safe, Path.of("/tmp"))
        val secrets = findings.filter { it.ruleId == "mobsf_secret_in_apk" }
        check(secrets.size == 1 && secrets[0].message.contains("Stripe")) { secrets.map { it.message } }
        check(SeverityPolicy.map(secrets[0]).let { it == Severity.SEV1 || it == Severity.SEV2 }) { "a provider key in the APK blocks" }
        val exported = findings.filter { it.ruleId == "explicitly_exported" }
        check(exported.size == 3) { "one finding per component: ${exported.map { it.message }}" }
        val providers = exported.filter { it.properties["assay.ruleClass"] == "exported-component-no-permission" }
        check(providers.size == 2 && providers.all { "Content Provider" in it.message && SeverityPolicy.map(it) == Severity.SEV2 }) { providers.map { it.message } }
        check(ReleaseCheck.mobSfManifestLines(safe).size == 3 && ReleaseCheck.mobSfManifestLines(safe)[0].contains("a.One"))
    }

    test("a Supabase anon key blocks until marked not a secret; a service-role key stays a key to rotate") {
        fun b64(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        val header = b64("""{"alg":"HS256","typ":"JWT"}""")
        fun jwt(role: String) = header + "." + b64("""{"iss":"supabase","ref":"abcdefghijklmnop","role":"$role","iat":1700000000,"exp":2000000000}""") + "." + "S".repeat(43)
        // Gitleaks runs with --redact=100, so its snippet never holds the key: the role is read from the line on disk.
        val gitleaks = """{"version":"2.1.0","runs":[{"tool":{"driver":{"name":"gitleaks","rules":[]}},"results":[{"ruleId":"jwt","message":{"text":"jwt has detected secret for file app/src/main/java/Supa.kt."},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"app/src/main/java/Supa.kt"},"region":{"startLine":3,"snippet":{"text":"REDACTED"}}}}]}]}]}"""
        fun decodeWith(line: String): Finding {
            val root = Files.createTempDirectory("assay-supabase")
            Files.createDirectories(root.resolve("app/src/main/java"))
            Files.writeString(root.resolve("app/src/main/java/Supa.kt"), "package a\nobject SupabaseConfig {\n$line\n}\n")
            return GitleaksAdapter.normalize(gitleaks, root).single()
        }
        val anon = decodeWith("    const val ANON_KEY = \"${jwt("anon")}\"")
        check(anon.ruleId == SupabaseAnonKey.RULE_ID && SeverityPolicy.isLowConfidenceSecret(anon) && SeverityPolicy.map(anon) == Severity.SEV2) { anon.ruleId }
        check(!anon.context.contains("eyJ")) { "the key never reaches the finding" }
        val service = decodeWith("    const val SERVICE_KEY = \"${jwt("service_role")}\"")
        check(service.ruleId == "jwt" && SeverityPolicy.map(service) == Severity.SEV1) { service.ruleId }
        val both = decodeWith("    val keys = listOf(\"${jwt("anon")}\", \"${jwt("service_role")}\")")
        check(both.ruleId == "jwt") { "a line that also holds a service-role key stays a key to rotate" }
    }

    test("every blocking code rule is one ReleaseCheck.BLOCKING_SUBJECTS was written for") {
        // A new blocking Kotlin, Java or JSON rule must have its subject added to BLOCKING_SUBJECTS, or a parse error
        // in a file holding only that subject would not be a gap. Update this list when you do.
        val known = setOf(
            "assay.android.gradle.release-debuggable", "assay.android.gradle.signing-password-committed",
            "assay.android.java.hostname-verifier-always-true", "assay.android.java.trust-all-certificates",
            "assay.android.java.webview-file-url-access", "assay.android.java.webview-loads-intent-data",
            "assay.android.java.webview-ssl-error-proceed", "assay.android.java.world-readable-file",
            "assay.android.kotlin.hostname-verifier-always-true", "assay.android.kotlin.pending-intent-mutable-implicit",
            "assay.android.kotlin.trust-all-certificates", "assay.android.kotlin.webview-file-url-access",
            "assay.android.kotlin.webview-javascript-interface", "assay.android.kotlin.webview-loads-intent-data",
            "assay.android.kotlin.webview-loads-intent-data-idiom", "assay.android.kotlin.webview-ssl-error-proceed",
            "assay.android.kotlin.world-readable-file", "assay.android.webview-javascript-interface",
            "assay.backend.admin-key-in-client", "assay.backend.service-account-key-file",
            "assay.android.java.pending-intent-mutable-implicit", "assay.backend.java.admin-key-in-client",
        )
        val rules = Files.readString(Path.of("rules/android-baseline.yml")).split(Regex("(?m)^  - id: ")).drop(1)
        val blockingCode = rules.filter { block ->
            Regex("(?m)^    severity: ERROR\\s*$").containsMatchIn(block) &&
                Regex("(?m)^    languages: \\[([^\\]]*)\\]").find(block)?.groupValues?.get(1).orEmpty().split(',').map(String::trim).any { it in setOf("kotlin", "java", "json") }
        }.map { it.lineSequence().first().trim() }.toSet()
        check(blockingCode == known) { "blocking code rules changed; update BLOCKING_SUBJECTS and this list: ${blockingCode - known} added, ${known - blockingCode} removed" }
    }

    test("assay audit CLI rejects an unknown --apk-variant") {
        val (repo, commit) = repoWith("cli", mapOf("README.md" to "x\n"))
        val code = AuditCli.run(
            arrayOf(
                "audit", "--repo", repo.toString(), "--commit", commit, "--remote", "https://github.com/o/r.git",
                "--output-branch", "assay/output", "--tool-lock", lock().toString(), "--scanners", "mobsf",
                "--mobsf-image", "img", "--mobsf-report", base.resolve("mobsf.json").toString(), "--apk-variant", "beta",
                "--work-dir", base.resolve("work-cli").toString(),
            ),
        )
        check(code == AuditExit.FAILED) { "exit $code" }
    }

    println("$passed release-check assertions passed")
}

private fun sarifResults(result: AuditResult): List<JsonValue.Obj> =
    Json.parse(Files.readString(result.outputRoot.resolve(".assay/runs/${result.runId}/findings.sarif"))).requireObject()
        .required("runs").requireArray().values.single().requireObject().required("results").requireArray().values
        .map { it.requireObject() }

private fun sarifOf(rule: String, file: String, level: String): String =
    """{"version":"2.1.0","runs":[{"tool":{"driver":{"name":"fake","rules":[]}},"results":[{"ruleId":"$rule","level":"$level","message":{"text":"fixture finding $rule"},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"$file"},"region":{"startLine":1}}}],"properties":{}}]}]}"""

/** Honours the real adapters' argument shapes; with `--format json` it writes [json] instead of the SARIF. */
private fun fakeScanner(version: String, sarif: String, json: String?): String = """#!/bin/sh
if [ "${'$'}1" = "--version" ]; then printf '%s\n' '$version'; exit 0; fi
out=""; fmt=""
while [ ${'$'}# -gt 0 ]; do
  case "${'$'}1" in
    --report-path|--output|--output-file) out="${'$'}2"; shift;;
    --exit-code) leak="${'$'}2"; shift;;
    --format) fmt="${'$'}2"; shift;;
  esac
  shift
done
if [ "${'$'}fmt" = "json" ]; then
cat > "${'$'}out" <<'JSON_EOF'
${json ?: "{}"}
JSON_EOF
exit 1
fi
cat > "${'$'}out" <<'SARIF_EOF'
$sarif
SARIF_EOF
if [ -n "${'$'}leak" ]; then exit ${'$'}leak; fi
exit 1
"""

private fun pinOf(version: String, path: Path): JsonValue.Obj = Json.obj(
    "version" to Json.str(version),
    "sha256" to Json.str(Fingerprints.sha256(Files.readAllBytes(path))),
)

private fun runGit(dir: Path, vararg args: String): String {
    val process = ProcessBuilder(listOf("git", "-C", dir.toString()) + args).redirectErrorStream(true).start()
    val output = process.inputStream.use { it.readAllBytes() }.toString(Charsets.UTF_8).trim()
    check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.toList()} failed: $output" }
    return output
}
