package dev.assay

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AcceptedRiskTest {
    private val fp = "a".repeat(64)
    private val other = "b".repeat(64)

    private fun entry(fingerprint: String = fp, reason: String = "Only loads bundled pages") =
        AcceptedRiskEntry(fingerprint, reason, "human:octocat", "2026-12-02", "2027-03-02")

    private fun report(accepted: String = "", expired: String = "", source: String = """{"file":".assay-accepted-risk.json","present":true,"sha256":"${"1".repeat(64)}"}""") =
        """{"schemaVersion":"1.0.0","evaluatedOn":"2026-12-02","source":$source,"accepted":[$accepted],"expired":[$expired],"unmatched":[],"refused":[]}"""

    private fun json(fingerprint: String = fp) =
        """{"fingerprint":"$fingerprint","reason":"Only loads bundled pages","acceptedBy":"human:octocat","acceptedAt":"2026-12-02","expires":"2027-03-02"}"""

    @Test
    fun `the engine's report parses into live and expired acceptances`() {
        val parsed = AcceptedRiskReport.parse(report(accepted = json(fp), expired = json(other)))
        assertEquals(setOf(fp), parsed.accepted.keys)
        assertEquals(setOf(other), parsed.expired.keys)
        assertEquals("Only loads bundled pages", parsed.accepted.getValue(fp).reason)
        assertTrue(parsed.present)
        assertEquals(null, parsed.error)
        val ignored = AcceptedRiskReport.parse(report(source = """{"file":"x","present":true,"error":"the file is not valid JSON"}"""))
        assertTrue(ignored.accepted.isEmpty() && ignored.error!!.contains("JSON"))
        assertFalse(AcceptedRiskReport.parse(report(source = """{"file":"x","present":false}""")).present)
    }

    @Test
    fun `a report that is not exactly what the engine writes is not trusted`() {
        listOf(
            "not json",
            report().replace("1.0.0", "9.9"),
            report(accepted = json("short")),
            report(accepted = json().replace("2026-12-02", "yesterday")),
            report(accepted = json().replace("\"acceptedBy\"", "\"x\"")),
            report().replace("\"accepted\":[]", "\"accepted\":{}"),
            " ".repeat(AcceptedRiskReport.MAX_BYTES + 1),
        ).forEach { assertThrows(it.take(30), FindingsFormatException::class.java) { AcceptedRiskReport.parse(it) } }
    }

    @Test
    fun `adding an entry creates the file, keeps the others sorted, and replaces the same fingerprint`() {
        val created = JSONObject(AcceptedRiskEdit.addEntry(null, entry(other)))
        assertEquals("1.0.0", created.getString("schemaVersion"))
        assertEquals(1, created.getJSONArray("accepted").length())
        val two = AcceptedRiskEdit.addEntry(AcceptedRiskEdit.addEntry(null, entry(other)), entry(fp))
        val items = JSONObject(two).getJSONArray("accepted")
        assertEquals(listOf(fp, other), List(items.length()) { items.getJSONObject(it).getString("fingerprint") })
        assertTrue(two.endsWith("\n"))
        val replaced = JSONObject(AcceptedRiskEdit.addEntry(two, entry(fp, reason = "A newer, better reason")))
        assertEquals(2, replaced.getJSONArray("accepted").length())
        assertEquals("A newer, better reason", replaced.getJSONArray("accepted").getJSONObject(0).getString("reason"))
        // Every entry carries exactly the engine's five keys.
        assertEquals(setOf("fingerprint", "reason", "acceptedBy", "acceptedAt", "expires"), items.getJSONObject(0).keys().asSequence().toSet())
    }

    @Test
    fun `a broken existing file is never silently replaced, and the reason must say something`() {
        assertThrows(IllegalArgumentException::class.java) { AcceptedRiskEdit.addEntry("{broken", entry()) }
        assertThrows(IllegalArgumentException::class.java) { AcceptedRiskEdit.addEntry("""{"schemaVersion":"2.0.0","accepted":[]}""", entry()) }
        assertThrows(IllegalArgumentException::class.java) { AcceptedRiskEdit.addEntry(null, entry(reason = "too short")) }
        assertThrows(IllegalArgumentException::class.java) { AcceptedRiskEdit.addEntry(null, entry().copy(expires = "soon")) }
    }

    @Test
    fun `the accept draft is valid only with a real reason and an offered period`() {
        assertFalse(AcceptDraft().valid)
        assertFalse(AcceptDraft("short").valid)
        assertTrue(AcceptDraft("Only loads bundled pages").valid)
        assertFalse(AcceptDraft("Only loads bundled pages", days = 500).valid)
    }

    @Test
    fun `a not-a-secret mark round-trips through the accepted-risk file and report`() {
        val e = AcceptedRiskEntry("c".repeat(64), "public sample value from the docs", "human:octocat", "2026-12-01", "2027-03-01", notASecret = true)
        val text = AcceptedRiskEdit.addEntry(null, e)
        assertTrue(text.contains("\"notASecret\": true"))
        val plain = AcceptedRiskEdit.addEntry(null, e.copy(notASecret = false))
        assertFalse(plain.contains("notASecret"))
        val report = """{"schemaVersion":"1.0.0","source":{"present":true},"accepted":[{"fingerprint":"${"c".repeat(64)}","reason":"public sample value from the docs","acceptedBy":"human:octocat","acceptedAt":"2026-12-01","expires":"2027-03-01","notASecret":true}],"expired":[]}"""
        assertTrue(AcceptedRiskReport.parse(report).accepted.values.single().notASecret)
    }

    @Test
    fun `the scanner record parses strictly and names the scanners that did not run`() {
        val ok = ScannerCoverage.parse("""{"schemaVersion":"1.0.0","scanners":{"gitleaks":"ran","semgrep":"ran","osv":"failed","mobsf":"not-run"}}""")
        assertEquals(listOf("OSV-Scanner", "MobSF"), ok.notRun)
        assertEquals(listOf("MobSF"), ok.notRequested)
        assertTrue(ScannerCoverage.ALL.notRun.isEmpty())
        assertThrows(FindingsFormatException::class.java) { ScannerCoverage.parse("""{"schemaVersion":"1.0.0","scanners":{"gitleaks":"ran"}}""") }
        assertThrows(FindingsFormatException::class.java) {
            ScannerCoverage.parse("""{"schemaVersion":"1.0.0","scanners":{"gitleaks":"yes","semgrep":"ran","osv":"ran","mobsf":"ran"}}""")
        }
    }
}
