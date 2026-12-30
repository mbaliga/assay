package dev.assay

import dev.assay.risk.AcceptedEntry
import dev.assay.risk.AcceptedRisk
import dev.assay.risk.AcceptedRiskException
import dev.assay.risk.AcceptedRiskFile
import dev.assay.risk.AcceptedRiskSource
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate

/** The accepted-risk file: strict data, dated and expiring, never able to hide a finding or accept a secret. */
fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) {
        body()
        passed++
        println("PASS $name")
    }
    fun rejects(text: String, why: String) {
        val e = runCatching { AcceptedRiskFile.parse(text) }.exceptionOrNull()
        check(e is AcceptedRiskException && e.message!!.contains(why)) { "expected '$why', got ${e?.message ?: "success"}" }
    }

    val fpA = "a".repeat(64)
    val fpB = "b".repeat(64)
    fun entry(fp: String, at: String = "2026-12-01", exp: String = "2027-03-01", reason: String = "Third-party SDK, no exposure path") =
        """{"fingerprint":"$fp","reason":"$reason","acceptedBy":"human:octocat","acceptedAt":"$at","expires":"$exp"}"""
    fun file(vararg entries: String) = """{"schemaVersion":"1.0.0","accepted":[${entries.joinToString(",")}]}"""

    test("a valid file parses and re-encodes canonically, sorted by fingerprint") {
        val entries = AcceptedRiskFile.parse(file(entry(fpB), entry(fpA)))
        check(entries.map { it.fingerprint } == listOf(fpB, fpA))
        val text = AcceptedRiskFile.encode(entries)
        check(AcceptedRiskFile.parse(text) == entries.sortedBy { it.fingerprint }) { "encode then parse returns the same entries, sorted" }
        check(text.indexOf(fpA) < text.indexOf(fpB) && text.endsWith("\n"))
        check(AcceptedRiskFile.parse(AcceptedRiskFile.encode(AcceptedRiskFile.parse(text))).map { it.fingerprint } == listOf(fpA, fpB))
        check(AcceptedRiskFile.parse("""{"schemaVersion":"1.0.0","accepted":[]}""").isEmpty())
    }

    test("the file is strict: shape, fields, reasons, dates and the one-year limit") {
        rejects("not json", "not valid JSON")
        rejects("""{"schemaVersion":"2.0.0","accepted":[]}""", "schemaVersion")
        rejects("""{"schemaVersion":"1.0.0","accepted":[],"extra":1}""", "unknown field")
        rejects("""{"schemaVersion":"1.0.0"}""", "array")
        rejects(file(entry("short")), "fingerprint")
        rejects(file(entry(fpA), entry(fpA)), "repeats")
        rejects(file(entry(fpA, reason = "too short")), "reason")
        rejects(file(entry(fpA, reason = "x".repeat(501))), "reason")
        rejects(file(entry(fpA).replace("human:octocat", "")), "acceptedBy")
        rejects(file(entry(fpA, at = "yesterday")), "date")
        rejects(file(entry(fpA, at = "2026-12-01", exp = "2026-12-01")), "after acceptedAt")
        rejects(file(entry(fpA, at = "2026-12-01", exp = "2028-01-01")), "more than a year")
        rejects(file(entry(fpA).replace("}", ",\"note\":\"x\"}")), "unknown field")
        rejects(" ".repeat(AcceptedRiskFile.MAX_BYTES + 1), "512 KB")
    }

    fun finding(scanner: Scanner, rule: String, fingerprint: String) =
        Finding(scanner, rule, "message", Location("app/A.kt", 3), "context", SarifLevel.WARNING, fingerprint = fingerprint)
    val today = LocalDate.parse("2026-12-02")

    test("evaluation: accepted, expired, unmatched, refused; a secret can never be accepted") {
        val fpSecret = "c".repeat(64)
        val fpExpired = "d".repeat(64)
        val fpFuture = "e".repeat(64)
        val entries = AcceptedRiskFile.parse(
            file(
                entry(fpA), entry(fpSecret), entry(fpExpired, at = "2026-01-01", exp = "2026-12-02"), entry(fpFuture, at = "2026-12-10", exp = "2027-01-10"),
                entry("f".repeat(64)),
            ),
        )
        val findings = listOf(
            finding(Scanner.OSV, "GHSA-1", fpA), finding(Scanner.GITLEAKS, "generic-api-key", fpSecret),
            finding(Scanner.SEMGREP, "r", fpExpired), finding(Scanner.SEMGREP, "r2", fpFuture),
        )
        val result = AcceptedRisk.evaluate(entries, findings, today)
        check(result.accepted.map { it.fingerprint } == listOf(fpA))
        check(result.expired.map { it.fingerprint } == listOf(fpExpired)) { "an entry is live only before its expiry date" }
        check(result.unmatched.map { it.fingerprint } == listOf("f".repeat(64)))
        val refused = result.refused.associate { it.first.fingerprint to it.second }
        check(refused[fpSecret]!!.contains("rotated") && refused[fpFuture]!!.contains("future"))
        // Evaluating never changes the findings it was given.
        check(findings.size == 4 && findings.map { it.fingerprint } == listOf(fpA, fpSecret, fpExpired, fpFuture))
    }

    test("loading: missing is not an error, a bad file is reported and ignored, links are not followed") {
        val repo = Files.createTempDirectory("assay-risk")
        check(AcceptedRisk.load(repo) == AcceptedRiskSource.Missing)
        Files.writeString(repo.resolve(AcceptedRiskFile.NAME), file(entry(fpA)))
        val loaded = AcceptedRisk.load(repo) as AcceptedRiskSource.Loaded
        check(loaded.entries.size == 1 && loaded.sha256.matches(Regex("[0-9a-f]{64}")))
        Files.writeString(repo.resolve(AcceptedRiskFile.NAME), "{broken")
        check(AcceptedRisk.load(repo) is AcceptedRiskSource.Invalid)
        Files.delete(repo.resolve(AcceptedRiskFile.NAME))
        val outside = Files.writeString(Files.createTempFile("assay-risk-target", ".json"), file(entry(fpA)))
        Files.createSymbolicLink(repo.resolve(AcceptedRiskFile.NAME), outside)
        check(AcceptedRisk.load(repo) is AcceptedRiskSource.Invalid) { "a symlinked accepted-risk file is not read" }
    }

    test("the published report names its source and lists each group, with the error when the file was ignored") {
        val entries = AcceptedRiskFile.parse(file(entry(fpA), entry(fpB)))
        val evaluation = AcceptedRisk.evaluate(entries, listOf(finding(Scanner.OSV, "GHSA-1", fpA)), today)
        val report = Json.parse(AcceptedRisk.report(AcceptedRiskSource.Loaded(entries, "1".repeat(64)), evaluation, today)).requireObject()
        check(report.string("evaluatedOn") == "2026-12-02")
        check(report.required("source").requireObject().string("sha256") == "1".repeat(64))
        check(report.required("accepted").requireArray().values.size == 1 && report.required("unmatched").requireArray().values.size == 1)
        val bad = Json.parse(AcceptedRisk.report(AcceptedRiskSource.Invalid("the file is not valid JSON"), null, today)).requireObject()
        check(bad.required("source").requireObject().string("error").contains("JSON"))
        check(bad.required("accepted").requireArray().values.isEmpty())
    }

    // Real-shaped Gitleaks 8.30.1 SARIF from `gitleaks dir`: no level on the result or rule, and the
    // commit fields in partialFingerprints are empty because dir mode reads the tree, not history.
    fun gitleaksSarif(rule: String, file: String, line: Int = 7) = """{"${'$'}schema":"https://json.schemastore.org/sarif-2.1.0.json","version":"2.1.0","runs":[{"tool":{"driver":{"name":"gitleaks","semanticVersion":"v8.30.1","informationUri":"https://github.com/gitleaks/gitleaks","rules":[{"id":"$rule","shortDescription":{"text":"$rule"}}]}},"results":[{"message":{"text":"$rule has detected secret for file $file."},"ruleId":"$rule","locations":[{"physicalLocation":{"artifactLocation":{"uri":"$file"},"region":{"startLine":$line,"startColumn":18,"endLine":$line,"endColumn":58,"snippet":{"text":"REDACTED"}}}}],"partialFingerprints":{"commitSha":"","email":"","author":"","date":"","commitMessage":""},"properties":{"tags":[]}}]}]}"""

    test("a secret in real Gitleaks dir-mode output blocks: a provider key is SEV1, a low-confidence match SEV2") {
        val aws = Sarif.decode(Scanner.GITLEAKS, gitleaksSarif("aws-access-token", "app/src/main/Keys.kt")).single()
        check(aws.severity == Severity.SEV1) { "a provider-format key must be SEV1, was ${aws.severity}" }
        val generic = Sarif.decode(Scanner.GITLEAKS, gitleaksSarif("generic-api-key", "app/src/main/Config.kt")).single()
        check(generic.severity == Severity.SEV2) { "a low-confidence secret must still block (SEV2), was ${generic.severity}" }
        check(SeverityPolicy.isLowConfidenceSecret(generic) && !SeverityPolicy.isLowConfidenceSecret(aws))
    }

    test("a committed keystore, which Gitleaks reports by file name on line 0, is read as a SEV1 secret on line 1") {
        val sarif = gitleaksSarif("assay-committed-keystore", "release.jks")
            .replace("\"startLine\":7,\"startColumn\":18,\"endLine\":7,\"endColumn\":58", "\"startLine\":0,\"startColumn\":0,\"endLine\":0,\"endColumn\":0")
        check(sarif.contains("\"startLine\":0"))
        val keystore = Sarif.decode(Scanner.GITLEAKS, sarif).single()
        check(keystore.location.startLine == 1 && keystore.location.endLine == 1) { "line 0 is placed on line 1" }
        check(keystore.severity == Severity.SEV1 && !SeverityPolicy.isLowConfidenceSecret(keystore))
    }

    test("a committed password or key found by Semgrep or MobSF cannot be accepted; other findings can") {
        val password = finding(Scanner.SEMGREP, "assay.android.gradle-properties-signing-password", "7".repeat(64))
        val keystore = finding(Scanner.MOBSF, "mobsf_file_private_key_or_keystore", "6".repeat(64))
        val webview = finding(Scanner.SEMGREP, "assay.android.kotlin.webview-javascript-interface", "5".repeat(64))
        val parsed = AcceptedRiskFile.parse(file(entry(password.fingerprint), entry(keystore.fingerprint), entry(webview.fingerprint)))
        val result = AcceptedRisk.evaluate(parsed, listOf(password, keystore, webview), today)
        check(result.accepted.map { it.fingerprint } == listOf(webview.fingerprint)) { result.accepted.toString() }
        check(result.refused.size == 2 && result.refused.all { it.second.contains("rotate") })
    }

    test("only a low-confidence secret can be marked not a secret, and that mark still expires") {
        val generic = Sarif.decode(Scanner.GITLEAKS, gitleaksSarif("generic-api-key", "app/src/main/Config.kt")).single()
        val aws = Sarif.decode(Scanner.GITLEAKS, gitleaksSarif("aws-access-token", "app/src/main/Keys.kt")).single()
        val osv = finding(Scanner.OSV, "GHSA-2", "9".repeat(64))
        fun marked(fp: String, exp: String = "2027-03-01") = entry(fp, exp = exp, reason = "Public sample value from the vendor docs").replace("}", ",\"notASecret\":true}")
        val parsed = AcceptedRiskFile.parse(file(marked(generic.fingerprint), marked(aws.fingerprint), marked(osv.fingerprint)))
        check(parsed.all { it.notASecret })
        val result = AcceptedRisk.evaluate(parsed, listOf(generic, aws, osv), today)
        check(result.accepted.map { it.fingerprint } == listOf(generic.fingerprint)) { "only the low-confidence match is accepted" }
        val refused = result.refused.associate { it.first.fingerprint to it.second }
        check(refused[aws.fingerprint]!!.contains("rotate")) { "a provider key stays refused even when marked not a secret" }
        check(refused[osv.fingerprint]!!.contains("secret-scanner")) { "notASecret is refused on a non-secret finding" }
        // Without the mark, a low-confidence secret is still refused: accepting a risk is not the same as saying it is not a secret.
        val plain = AcceptedRisk.evaluate(AcceptedRiskFile.parse(file(entry(generic.fingerprint))), listOf(generic), today)
        check(plain.accepted.isEmpty() && plain.refused.single().second.contains("rotated"))
        // The mark expires like any acceptance.
        val old = AcceptedRisk.evaluate(AcceptedRiskFile.parse(file(marked(generic.fingerprint, exp = "2026-12-02"))), listOf(generic), today)
        check(old.expired.size == 1 && old.accepted.isEmpty())
        // It round-trips through the file and the published report; an unmarked entry is written without the field.
        val text = AcceptedRiskFile.encode(parsed)
        check(AcceptedRiskFile.parse(text) == parsed.sortedBy { it.fingerprint })
        check(!AcceptedRiskFile.encode(AcceptedRiskFile.parse(file(entry(fpA)))).contains("notASecret"))
        val report = AcceptedRisk.report(AcceptedRiskSource.Loaded(parsed, "1".repeat(64)), result, today)
        check(report.contains("\"notASecret\": true") || report.contains("\"notASecret\":true"))
        rejects(file(entry(fpA).replace("}", ",\"notASecret\":\"yes\"}")), "true or false")
    }

    test("an accepted code finding ends when the code around it changes, such as a guard removed, but not when it moves") {
        val repo = Files.createTempDirectory("assay-around")
        val file = Files.createDirectories(repo.resolve("app/src/main/java")).resolve("Web.kt")
        val rule = "assay.android.kotlin.webview-ssl-error-proceed"
        fun sarif(line: Int) = """{"version":"2.1.0","runs":[{"tool":{"driver":{"name":"Semgrep OSS","rules":[{"id":"$rule","defaultConfiguration":{"level":"error"}}]}},"results":[{"ruleId":"$rule","level":"error","message":{"text":"proceed() ignores the TLS error"},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"app/src/main/java/Web.kt"},"region":{"startLine":$line,"endLine":$line,"snippet":{"text":"handler?.proceed()"}}}}]}]}]}"""
        val guarded = "class C : WebViewClient() {\n    override fun onReceivedSslError(v: WebView?, handler: SslErrorHandler?, e: SslError?) {\n" +
            "        if (BuildConfig.DEBUG && e?.url?.startsWith(\"https://10.0.2.2\") == true) {\n            handler?.proceed()\n        } else {\n            handler?.cancel()\n        }\n    }\n}\n"
        val filler = (1..12).joinToString("") { "import a.b.C$it\n" }
        Files.writeString(file, filler + guarded)
        val first = SemgrepAdapter.normalize(sarif(16), repo).single()
        check(first.context.startsWith("handler?.proceed() [around ")) { first.context }
        val accepted = AcceptedRiskFile.parse(file(entry(first.fingerprint, reason = "Only proceeds for the emulator dev server in debug builds")))
        check(AcceptedRisk.evaluate(accepted, listOf(first), today).accepted.size == 1)
        // Moved down by unrelated lines far above, and re-indented: the same finding, still accepted.
        Files.writeString(file, (1..20).joinToString("") { "// header $it\n" } + filler + guarded.replace("    ", "  "))
        val moved = SemgrepAdapter.normalize(sarif(36), repo).single()
        check(moved.fingerprint == first.fingerprint) { "moving the code must keep the finding" }
        // The guard and the cancel() removed around the same line: a new finding, and the acceptance no longer covers it.
        Files.writeString(file, filler + "class C : WebViewClient() {\n    override fun onReceivedSslError(v: WebView?, handler: SslErrorHandler?, e: SslError?) {\n        handler?.proceed()\n    }\n}\n")
        val unguarded = SemgrepAdapter.normalize(sarif(15), repo).single()
        check(unguarded.fingerprint != first.fingerprint) { "removing the guard must end the acceptance" }
        val result = AcceptedRisk.evaluate(accepted, listOf(unguarded), today)
        check(result.accepted.isEmpty() && result.unmatched.size == 1) { result.toString() }
        check(unguarded.severity == Severity.SEV2) { "and it blocks again" }
    }

    test("a not-a-secret mark is tied to the value: a different key on the same line is a new, unaccepted finding") {
        val repo = Files.createTempDirectory("assay-value")
        val file = Files.createDirectories(repo.resolve("app/src/main")).resolve("Config.kt")
        fun write(value: String) = Files.writeString(file, (1..6).joinToString("") { "// line $it\n" } + "const val mapsApiKey = \"$value\"\n")
        write("Zq81placeholderValueFromDocs0000")
        val first = GitleaksAdapter.normalize(gitleaksSarif("generic-api-key", "app/src/main/Config.kt"), repo).single()
        check(first.context.startsWith("REDACTED [value ")) { first.context }
        check(GitleaksAdapter.normalize(gitleaksSarif("generic-api-key", "app/src/main/Config.kt"), repo).single().fingerprint == first.fingerprint) { "same value, same finding" }
        val marked = AcceptedRiskFile.parse(file(entry(first.fingerprint, reason = "Public sample value from the vendor docs").replace("}", ",\"notASecret\":true}")))
        check(AcceptedRisk.evaluate(marked, listOf(first), today).accepted.size == 1)
        write("Rk29realLookingKeyPastedLater7777")
        val second = GitleaksAdapter.normalize(gitleaksSarif("generic-api-key", "app/src/main/Config.kt"), repo).single()
        check(second.fingerprint != first.fingerprint) { "a new key on the same line must not reuse the fingerprint" }
        val result = AcceptedRisk.evaluate(marked, listOf(second), today)
        check(result.accepted.isEmpty() && result.unmatched.size == 1) { "the old mark no longer applies" }
        check(second.severity == Severity.SEV2) { "and the new key blocks" }
        // A line added above the marked value leaves it the same finding: the mark still applies.
        write("Zq81placeholderValueFromDocs0000")
        Files.writeString(file, "import a.B\n" + Files.readString(file))
        val moved = GitleaksAdapter.normalize(gitleaksSarif("generic-api-key", "app/src/main/Config.kt", line = 8), repo).single()
        check(moved.fingerprint == first.fingerprint) { "a line added above must not make a new finding" }
        check(AcceptedRisk.evaluate(marked, listOf(moved), today).accepted.size == 1) { "the mark survives a line added above" }
        // A second key of the same kind in the same file is its own finding, and the mark on the first does not cover it.
        Files.writeString(file, Files.readString(file) + "const val paymentsApiKey = \"Pq73otherKeyAddedBelowTheMark42\"\n")
        val both = """{"version":"2.1.0","runs":[{"tool":{"driver":{"name":"gitleaks","rules":[]}},"results":[""" +
            listOf(8, 9).joinToString(",") { line -> """{"ruleId":"generic-api-key","message":{"text":"generic-api-key has detected secret for file app/src/main/Config.kt."},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"app/src/main/Config.kt"},"region":{"startLine":$line,"endLine":$line,"snippet":{"text":"REDACTED"}}}}]}""" } +
            "]}]}"
        val two = GitleaksAdapter.normalize(both, repo)
        check(two.size == 2) { "two keys in one file must stay two findings, got ${two.size}" }
        val evaluated = AcceptedRisk.evaluate(marked, two, today)
        check(evaluated.accepted.size == 1) { "only the marked key is covered" }
        check(two.count { f -> evaluated.accepted.none { it.fingerprint == f.fingerprint } } == 1) { "the new key still blocks" }
        // A keystore matched by name is bound to the whole file: a different keystore at the same path is a new finding.
        val ks = Files.createDirectories(repo.resolve("keystore")).resolve("debug.jks")
        val header = ByteArray(64) { 0x30 }
        Files.write(ks, header + ByteArray(200) { 1 })
        val ksSarif = """{"version":"2.1.0","runs":[{"tool":{"driver":{"name":"gitleaks","rules":[]}},"results":[{"ruleId":"assay-committed-debug-keystore","message":{"text":"assay-committed-debug-keystore has detected secret for file keystore/debug.jks."},"locations":[{"physicalLocation":{"artifactLocation":{"uri":"keystore/debug.jks"},"region":{"startLine":1,"endLine":1,"snippet":{"text":"REDACTED"}}}}]}]}]}"""
        val ks1 = GitleaksAdapter.normalize(ksSarif, repo).single()
        Files.write(ks, header + ByteArray(200) { 2 })
        val ks2 = GitleaksAdapter.normalize(ksSarif, repo).single()
        check(ks1.fingerprint != ks2.fingerprint) { "a different keystore with the same first bytes must be a new finding" }
        // The published context round-trips, so the fingerprint survives canonical decoding.
        check(Sarif.decodeCanonical(Sarif.encode(listOf(second))).single().fingerprint == second.fingerprint)
        // A line that cannot be read never matches an acceptance.
        val missing = GitleaksAdapter.normalize(gitleaksSarif("generic-api-key", "app/src/main/Gone.kt"), repo).single()
        check(missing.fingerprint != GitleaksAdapter.normalize(gitleaksSarif("generic-api-key", "app/src/main/Gone.kt"), repo).single().fingerprint)
    }

    println("$passed accepted-risk assertions passed")
}
