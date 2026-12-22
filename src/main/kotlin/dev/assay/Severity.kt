package dev.assay

object SeverityPolicy {
    const val VERSION = "sev-map-v1"

    fun map(finding: Finding): Severity {
        val generic = finding.securitySeverity?.let {
            when {
                it >= 9.0 -> Severity.SEV1
                it >= 7.0 -> Severity.SEV2
                it >= 4.0 -> Severity.SEV3
                it > 0.0 -> Severity.SEV4
                else -> Severity.SEV4
            }
        } ?: when (finding.level) {
            SarifLevel.ERROR -> Severity.SEV2
            SarifLevel.WARNING -> Severity.SEV3
            SarifLevel.NOTE, SarifLevel.NONE -> Severity.SEV4
        }

        val floor = when {
            finding.scanner == Scanner.GITLEAKS &&
                (finding.properties["assay.ruleClass"] == "committed-live-secret" ||
                    !finding.properties["commit"].isNullOrBlank()) -> Severity.SEV1
            finding.scanner == Scanner.OSV &&
                finding.properties["cisaKev"].equals("true", ignoreCase = true) -> Severity.SEV1
            finding.scanner == Scanner.MOBSF &&
                finding.properties["assay.ruleClass"] == "exported-component-no-permission" -> Severity.SEV2
            else -> null
        }
        // Release-check context (ReleaseCheck): a debug-build-only MobSF finding, or an npm package installed from a
        // non-registry tarball whose version is past the advisory's own stated affected range. Both keep the finding,
        // lowered to SEV4 with the reason in assay.severityReason. A floor above (committed secret, CISA KEV) still wins.
        val context = when {
            finding.scanner == Scanner.MOBSF &&
                finding.properties[ReleaseCheck.EXPECTED_IN_DEBUG_BUILD] == "true" -> Severity.SEV4
            finding.scanner == Scanner.OSV &&
                finding.properties[ReleaseCheck.VERSION_PAST_ADVISORY_RANGE] == "true" -> Severity.SEV4
            else -> null
        }
        val adjusted = context ?: generic
        return if (floor == null) adjusted else moreSevere(adjusted, floor)
    }

    private fun moreSevere(a: Severity, b: Severity): Severity = if (a.ordinal <= b.ordinal) a else b
}
