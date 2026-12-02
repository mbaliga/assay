package dev.assay

import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import dev.assay.FindingsFixtures as F

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FindingsTest {
    private lateinit var server: MockWebServer
    private val repo = RepoRef("octo", "widget")

    @Before fun start() { server = MockWebServer().also { it.start() } }
    @After fun stop() { server.shutdown() }

    private fun client() = GitHubClient({ "github_pat_11TESTTOKEN0123456789" }, baseUrl = server.url("/").toString().trimEnd('/'))

    private fun load(vararg runs: F.Run): FindingsLoad {
        server.dispatcher = F.dispatcher(runs.toList())
        return client().loadFindings(repo, "assay/output")
    }

    private fun run(letter: Char, id: String, sarif: String, completeness: String = "COMPLETE", explanation: String? = null) =
        F.Run(id, F.sha(letter), F.index(sarif, id, completeness, explanation), sarif)

    // ---- parser: the real 70-finding fixture ----

    @Test
    fun `the 70-finding fixture parses with the engine's own counts`() {
        val sarif = F.sample70()
        val index = FindingsParser.parseIndex(F.index(sarif, "20261104T035532Z-cccbd69"))
        val findings = FindingsParser.parseFindings(sarif, index)
        assertEquals(70, findings.size)
        val snapshot = FindingsSnapshot(index, findings, null, null)
        assertEquals(mapOf("SEV1" to 12, "SEV2" to 45, "SEV3" to 13, "SEV4" to 0), snapshot.countBySeverity())
        assertEquals(mapOf("OSV-Scanner" to 64, "MobSF" to 3, "Semgrep" to 2, "Gitleaks" to 1), findings.groupingBy { it.scanner }.eachCount())
        val secret = findings.single { it.isSecret }
        assertEquals("generic-api-key", secret.ruleId)
        assertEquals("REDACTED", secret.snippet)
        assertEquals(70, findings.map { it.fingerprint }.toSet().size)
    }

    @Test
    fun `a changed byte in the findings file is rejected by the digest`() {
        val sarif = F.sample70()
        val index = FindingsParser.parseIndex(F.index(sarif, "r1"))
        val error = assertThrows(FindingsFormatException::class.java) { FindingsParser.parseFindings(sarif.replace("SEV3", "SEV4"), index) }
        assertTrue(error.message!!.contains("SHA-256"))
    }

    @Test
    fun `a tampered index is rejected for a wrong digest, a wrong count or bad shapes`() {
        val sarif = F.sample70()
        val wrongDigest = FindingsParser.parseIndex(F.index(sarif, "r1", digest = "0".repeat(64)))
        assertThrows(FindingsFormatException::class.java) { FindingsParser.parseFindings(sarif, wrongDigest) }
        val wrongCount = FindingsParser.parseIndex(F.index(sarif, "r1", count = 69))
        assertTrue(assertThrows(FindingsFormatException::class.java) { FindingsParser.parseFindings(sarif, wrongCount) }.message!!.contains("count"))
        assertThrows(FindingsFormatException::class.java) { FindingsParser.parseIndex("""{"completeness":"COMPLETE"}""") }
        assertThrows(FindingsFormatException::class.java) { FindingsParser.parseIndex(F.index(sarif, "../escape")) }
        assertThrows(FindingsFormatException::class.java) { FindingsParser.parseIndex(F.index(sarif, "r1", completeness = "PARTIAL")) } // partial needs an explanation
        assertThrows(FindingsFormatException::class.java) { FindingsParser.parseIndex("not json") }
    }

    private fun mutated(change: (org.json.JSONObject) -> Unit): String {
        val root = org.json.JSONObject(F.sample70())
        change(root.getJSONArray("runs").getJSONObject(0).getJSONArray("results").getJSONObject(0))
        return root.toString()
    }

    @Test
    fun `a result missing a field, with an unknown severity or a duplicate fingerprint is rejected`() {
        fun parse(text: String) = FindingsParser.parseFindings(text, FindingsParser.parseIndex(F.index(text, "r1")))
        assertEquals(70, parse(mutated { }).size) // the untouched round trip is accepted
        assertThrows(FindingsFormatException::class.java) { parse(mutated { it.getJSONObject("properties").put("assaySeverity", "SEV9") }) }
        assertThrows(FindingsFormatException::class.java) { parse(mutated { it.getJSONObject("properties").put("scannerName", "Nope") }) }
        assertThrows(FindingsFormatException::class.java) { parse(mutated { it.remove("locations") }) }
        assertThrows(FindingsFormatException::class.java) { parse(mutated { it.remove("partialFingerprints") }) }
        assertThrows(FindingsFormatException::class.java) { parse(mutated { it.put("ruleId", "") }) }
        assertThrows(FindingsFormatException::class.java) {
            parse(mutated { it.getJSONArray("locations").getJSONObject(0).getJSONObject("physicalLocation").getJSONObject("artifactLocation").put("uri", "../../etc/passwd") })
        }
        assertThrows(FindingsFormatException::class.java) { parse(org.json.JSONObject(F.sample70()).put("version", "9.9").toString()) }
        val first = JSONFirstFingerprint.of(F.sample70())
        assertThrows(FindingsFormatException::class.java) {
            parse(mutated { it.getJSONObject("partialFingerprints").put("assayFingerprint/v1", "%064x".format(1)) }.let { once ->
                // Make a second result share the first one's fingerprint.
                val root = org.json.JSONObject(once)
                val results = root.getJSONArray("runs").getJSONObject(0).getJSONArray("results")
                results.getJSONObject(1).getJSONObject("partialFingerprints").put("assayFingerprint/v1", "%064x".format(1))
                root.toString()
            })
        }
        assertTrue(first.length == 64)
    }

    // ---- the diff ----

    @Test
    fun `new since last run is computed from fingerprints`() {
        val index = FindingsParser.parseIndex(F.index(F.sample70(), "now"))
        val current = FindingsParser.parseFindings(F.sample70(), index)
        val older = F.sarif(keep = { it >= 5 })
        val previous = FindingsParser.parseFindings(older, FindingsParser.parseIndex(F.index(older, "before")))
        val diff = FindingsComparer.compare(current, true, "before", previous)
        assertEquals(5, diff.newFingerprints.size)
        assertEquals(0, diff.resolvedCount)
        // Running again with nothing changed: nothing is new.
        assertTrue(FindingsComparer.compare(current, true, "before", current).newFingerprints.isEmpty())
        // Findings that disappeared count as resolved only when the current run is complete.
        val moreInPrevious = FindingsParser.parseFindings(F.sarif(extra = 3), FindingsParser.parseIndex(F.index(F.sarif(extra = 3), "x")))
        assertEquals(3, FindingsComparer.compare(current, true, "x", moreInPrevious).resolvedCount)
        assertNull(FindingsComparer.compare(current, false, "x", moreInPrevious).resolvedCount)
    }

    // ---- loading through the contents API ----

    @Test
    fun `a complete run is compared with the previous complete run, every read pinned to a commit`() {
        val now = run('a', "run-2", F.sample70())
        val before = run('b', "run-1", F.sarif(keep = { it >= 5 }))
        val ready = load(now, before) as FindingsLoad.Ready
        assertEquals(70, ready.snapshot.findings.size)
        assertEquals(5, ready.snapshot.diff!!.newFingerprints.size)
        assertEquals("run-1", ready.snapshot.diff!!.previousRunId)
        val paths = generateSequence { server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS) }.map { it.path!! }.toList()
        assertTrue(paths.filter { it.contains("/contents/") }.all { it.contains("?ref=${F.sha('a')}") || it.contains("?ref=${F.sha('b')}") })
    }

    @Test
    fun `running again with the same results leaves new since last run empty`() {
        val ready = load(run('a', "run-2", F.sample70()), run('b', "run-1", F.sample70())) as FindingsLoad.Ready
        assertTrue(ready.snapshot.diff!!.newFingerprints.isEmpty())
        assertEquals(0, ready.snapshot.diff!!.resolvedCount)
    }

    @Test
    fun `a partial run shows its findings and the engine's explanation, and does not claim resolutions`() {
        val partial = run('a', "run-2", F.sarif(keep = { it % 2 == 0 }), "PARTIAL", "semgrep failed: scanner process failed")
        val ready = load(partial, run('b', "run-1", F.sample70())) as FindingsLoad.Ready
        assertEquals("PARTIAL", ready.snapshot.index.completeness)
        assertEquals("semgrep failed: scanner process failed", ready.snapshot.index.explanation)
        assertNull(ready.snapshot.diff!!.resolvedCount)
    }

    @Test
    fun `a failed run is the engine's own state, not an empty list`() {
        val failed = F.Run("run-2", F.sha('a'), F.index(null, "run-2", "FAILED", "all scanners failed"), null)
        val result = load(failed)
        assertTrue(result is FindingsLoad.EngineFailed)
        assertEquals("all scanners failed", (result as FindingsLoad.EngineFailed).index.explanation)
    }

    @Test
    fun `a tampered current run fails closed`() {
        val sarif = F.sample70()
        val tampered = F.Run("run-2", F.sha('a'), F.index(sarif, "run-2"), sarif.replace("SEV3", "SEV4"))
        val result = load(tampered)
        assertTrue(result is FindingsLoad.Rejected)
        assertTrue((result as FindingsLoad.Rejected).reason.contains("SHA-256"))
    }

    @Test
    fun `a tampered or missing findings file is rejected, and a tampered index too`() {
        val sarif = F.sample70()
        assertTrue(load(F.Run("run-2", F.sha('a'), F.index(sarif, "run-2"), null)) is FindingsLoad.Rejected)
        assertTrue(load(F.Run("run-2", F.sha('a'), F.index(sarif, "run-2", digest = "f".repeat(64)), sarif)) is FindingsLoad.Rejected)
        assertTrue(load(F.Run("run-2", F.sha('a'), "{\"completeness\":", sarif)) is FindingsLoad.Rejected)
    }

    @Test
    fun `an earlier run that fails validation is skipped and never used for the comparison`() {
        val sarif = F.sample70()
        val badPrevious = F.Run("run-1", F.sha('b'), F.index(sarif, "run-1", digest = "0".repeat(64)), sarif)
        val ready = load(run('a', "run-2", sarif), badPrevious) as FindingsLoad.Ready
        assertNull(ready.snapshot.diff)
        assertTrue(ready.snapshot.diffNote!!.contains("unavailable"))
        assertTrue(ready.snapshot.diffNote!!.contains("skipped"))
    }

    @Test
    fun `with no earlier complete run the comparison is unavailable, not everything new`() {
        val ready = load(run('a', "run-2", F.sample70())) as FindingsLoad.Ready
        assertNull(ready.snapshot.diff)
        assertFalse(ready.snapshot.isNew(ready.snapshot.findings.first()))
        // An earlier PARTIAL run is not a baseline either.
        val partialBefore = run('b', "run-1", F.sarif(keep = { it < 10 }), "PARTIAL", "osv failed")
        assertNull((load(run('a', "run-2", F.sample70()), partialBefore) as FindingsLoad.Ready).snapshot.diff)
    }

    @Test
    fun `the accepted-risk report is read at the pinned commit, and a missing or untrusted one means no acceptances`() {
        val sarif = F.sample70()
        val fp = FindingsParser.parseFindings(sarif, FindingsParser.parseIndex(F.index(sarif, "run-2"))).first { it.scanner == "Semgrep" }.fingerprint
        val risk = """{"schemaVersion":"1.0.0","evaluatedOn":"2026-12-02","source":{"file":"x","present":true,"sha256":"${"1".repeat(64)}"},
            "accepted":[{"fingerprint":"$fp","reason":"Only loads bundled pages","acceptedBy":"human:octocat","acceptedAt":"2026-12-01","expires":"2027-03-01"}],
            "expired":[],"unmatched":[],"refused":[]}"""
        val ready = load(F.Run("run-2", F.sha('a'), F.index(sarif, "run-2"), sarif, risk)) as FindingsLoad.Ready
        val finding = ready.snapshot.findings.first { it.fingerprint == fp }
        assertEquals("human:octocat", ready.snapshot.acceptanceFor(finding)!!.acceptedBy)
        assertEquals(null, ready.snapshot.acceptanceFor(ready.snapshot.findings.first { it.scanner == "Gitleaks" }))
        assertEquals(70, ready.snapshot.findings.size) // acceptance never removes a finding
        val paths = generateSequence { server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS) }.map { it.path!! }.toList()
        assertTrue(paths.any { it.contains("accepted-risk.v1.json?ref=${F.sha('a')}") })
        // No report, and a report that is not in the engine's shape, both mean "nothing is accepted".
        assertTrue((load(run('a', "run-2", sarif)) as FindingsLoad.Ready).snapshot.risk.accepted.isEmpty())
        val bad = load(F.Run("run-2", F.sha('a'), F.index(sarif, "run-2"), sarif, """{"schemaVersion":"1.0.0"}""")) as FindingsLoad.Ready
        assertTrue(bad.snapshot.risk.accepted.isEmpty() && bad.snapshot.findings.size == 70)
    }

    @Test
    fun `no output branch yet is its own state`() {
        assertTrue(load() is FindingsLoad.NoOutput)
    }

    @Test
    fun `links and issue text point at the audited commit and keep secrets out`() {
        val index = FindingsParser.parseIndex(F.index(F.sample70(), "r1"))
        val findings = FindingsParser.parseFindings(F.sample70(), index)
        val osv = findings.first { it.scanner == "OSV-Scanner" }
        assertEquals("https://github.com/octo/widget/blob/${F.SOURCE}/app/gradle.lockfile#L${osv.startLine}", FindingLinks.blob(repo, F.SOURCE, osv))
        val body = IssueText.body(repo, index, osv)
        assertTrue(body.contains(osv.ruleId) && body.contains(F.SOURCE))
        assertTrue(findings.single { it.isSecret }.isRepositoryFile)
        assertFalse(findings.first { it.scanner == "MobSF" }.isRepositoryFile)
    }
}


@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiExplanationTest {
    private val header = "<!-- assay-ai v1 kind=CLOUD provider=anthropic model=claude-sonnet-5-5 -->\n"

    @Test
    fun `a published explanation parses with its provenance`() {
        val e = AiExplanation.parse(header + "AI-generated explanation, not a scanner result.\n\nTurn JavaScript off.\n")
        assertTrue(e.isCloud && !e.isFake)
        assertEquals("anthropic", e.provider)
        assertTrue(e.label().startsWith("cloud model"))
        assertTrue(e.text.contains("Turn JavaScript off."))
        assertTrue(AiExplanation.parse("<!-- assay-ai v1 kind=FAKE provider=fake model=assay-fake-1 -->\nbody").label().contains("not a real model"))
    }

    @Test
    fun `text without the engine's header, or with a malformed one, is not shown`() {
        listOf(
            "Just some text",
            "<!-- assay-ai v1 kind=ORACLE provider=x model=y -->\nbody",
            "<!-- assay-ai v1 kind=CLOUD provider=x model=y -->",
            "<!-- assay-ai v1 kind=CLOUD provider=X model=y -->\nbody",
            header + "x".repeat(20_000),
        ).forEach { assertThrows(it.take(30), FindingsFormatException::class.java) { AiExplanation.parse(it) } }
    }

    @Test
    fun `the path is under the run's evidence directory`() {
        assertEquals(".assay/runs/r1/evidence/${"a".repeat(64)}.explanation.md", AiExplanation.path("r1", "a".repeat(64)))
    }
}

private object JSONFirstFingerprint {
    fun of(sarif: String): String = Regex("\"assayFingerprint/v1\"\\s*:\\s*\"([0-9a-f]{64})\"").find(sarif)!!.groupValues[1]
}
