package dev.assay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CallerWorkflowTest {
    private val sha = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun `the template is weekly and manual, pins by sha, and runs the full release check by default`() {
        val text = CallerWorkflow.render(sha)
        assertTrue(text.contains("schedule:") && text.contains("workflow_dispatch:"))
        assertTrue(text.contains("assay-audit.yml@$sha"))
        assertTrue(text.contains("assay_ref: $sha"))
        // Every scanner, the release APK for MobSF (scheduled runs too) and the dependency check: a release check.
        assertTrue(text.contains("scanners: \${{ inputs.scanners || 'gitleaks,semgrep,osv,mobsf' }}"))
        assertTrue(text.contains("default: gitleaks,semgrep,osv,mobsf"))
        assertTrue(text.contains("build_apk: \${{ github.event_name == 'schedule' || inputs.build_apk }}"))
        assertTrue(text.contains("resolve_dependencies: true"))
        assertFalse(text.contains("@@") || text.contains("§"))
    }

    @Test
    fun `the console template has the engine template's jobs and inputs`() {
        val text = CallerWorkflow.render(sha)
        listOf(
            "output_branch:", "scanners:", "build_apk:", "runs_on:", "decision:", "candidate_id:", "candidate_revision:", "finding:", "ai:",
        ).forEach { assertTrue("input $it", text.contains("      $it\n        description:")) }
        listOf("  audit:", "  decide:", "  propose:").forEach { assertTrue("job $it", text.contains("$it\n")) }
        assertEquals("one resolve_dependencies, on the audit job", 1, Regex("resolve_dependencies: true").findAll(text).count())
    }

    @Test
    fun `runs_on defaults to hosted and takes a self-hosted label`() {
        assertTrue(CallerWorkflow.render(sha).contains("runs_on: \${{ inputs.runs_on || 'ubuntu-latest' }}"))
        val own = CallerWorkflow.render(sha, "self-hosted")
        assertTrue(own.contains("runs_on: \${{ inputs.runs_on || 'self-hosted' }}"))
        assertTrue(own.contains("default: self-hosted"))
    }

    @Test
    fun `bad refs and runner labels are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { CallerWorkflow.render("a b") }
        assertThrows(IllegalArgumentException::class.java) { CallerWorkflow.render(sha, "x; rm -rf /") }
        assertThrows(IllegalArgumentException::class.java) { CallerWorkflow.render(sha, "") }
    }

    @Test
    fun `the pinned console ref is a full commit sha`() {
        assertTrue(ConsoleViewModel.ASSAY_REF.matches(Regex("[0-9a-f]{40}")))
    }

    @Test
    fun `the caller can record a candidate decision, and auditing is skipped when it does`() {
        val text = CallerWorkflow.render(sha)
        assertTrue(text.contains("decision:") && text.contains("candidate_id:") && text.contains("candidate_revision:"))
        assertTrue(text.contains("assay-decide.yml@$sha"))
        assertTrue(text.contains("if: \${{ !inputs.decision }}"))
        assertTrue(text.contains("if: \${{ inputs.decision == 'approve' || inputs.decision == 'reject' }}"))
        assertTrue(text.contains("if: \${{ inputs.decision == 'propose' }}") && text.contains("assay-propose.yml@$sha"))
        assertTrue(text.contains("finding_fingerprint: \${{ inputs.finding }}") && text.contains("ASSAY_MODEL_KEY: \${{ secrets.ASSAY_MODEL_KEY }}") && !text.contains("secrets: inherit"))
        assertTrue(text.contains("decision: \${{ inputs.decision }}"))
        // The actor is never an input: the workflow takes the triggering login itself.
        assertFalse(text.contains("actor:"))
        // A weekly scheduled run has no decision, so it audits.
        assertTrue(text.contains("schedule:"))
    }
}
