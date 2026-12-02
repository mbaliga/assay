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

    println("$passed accepted-risk assertions passed")
}
