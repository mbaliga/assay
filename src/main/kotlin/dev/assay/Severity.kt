package dev.assay

object SeverityPolicy {
    const val VERSION = "sev-map-v1"

    /**
     * Gitleaks rules that match on a keyword plus entropy rather than a provider's own key shape. Their matches are
     * still treated as secrets (SEV2, blocking) until a person marks one "not a secret" in the accepted-risk file.
     * Every other Gitleaks rule is provider-specific (AWS, GitHub, Stripe, private keys, ...) and is floored at SEV1.
     */
    val LOW_CONFIDENCE_SECRET_RULES: Set<String> = setOf(
        "generic-api-key", "assay-android-xml-secret-string", "assay-android-buildconfig-secret", "assay-android-manifest-secret", "assay-android-manifest-secret-value-first", "assay-android-placeholder-secret", "assay-android-header-secret", "assay-android-typed-secret", "assay-android-pair-secret", "assay-android-auth-header-token", "assay-android-basic-credentials", "assay-supabase-anon-key", "assay-android-key-assignment", "assay-android-call-arg-secret", "assay-android-url-query-secret", "assay-android-password-assignment", "assay-android-pass-assignment", "assay-android-positional-password", "assay-android-app-password", "assay-android-xml-password", "assay-android-password-property", "assay-android-random-resource", "assay-android-short-key", "assay-android-buildconfig-value", "assay-android-xml-defaults-secret", "assay-android-basic-auth-literal", "assay-android-native-key", "assay-android-random-config-hex", "assay-android-random-config-value", "assay-android-named-value", "assay-android-secret-key-spec", "assay-android-key-line-value", "assay-android-key-getter-value", "assay-android-random-hex-literal", "assay-android-random-literal", "facebook-secret", "mapbox-api-token", "algolia-api-key", "assay-committed-truststore", "assay-committed-debug-keystore", "assay-url-credentials",
    )

    fun isLowConfidenceSecret(finding: Finding): Boolean =
        finding.scanner == Scanner.GITLEAKS &&
            (finding.ruleId in LOW_CONFIDENCE_SECRET_RULES || isFirebaseClientKey(finding.ruleId, finding.location.file))

    /**
     * The Google API key in a Firebase app's google-services.json. Firebase ships it in every APK and documents it as
     * an identifier, not a secret, so it could never be rotated away: like a low-confidence match it blocks until a
     * person marks it "not a secret" with a reason (ideally after restricting the key in Google Cloud). Anywhere else
     * an AIza... key is a provider-format key and must be rotated.
     */
    fun isFirebaseClientKey(ruleId: String, file: String): Boolean =
        (ruleId == "gcp-api-key" || ruleId == "assay-android-gcp-api-key") &&
            (file == "google-services.json" || file.endsWith("/google-services.json"))

    fun map(finding: Finding): Severity {
        val scored = finding.securitySeverity?.let {
            when {
                it >= 9.0 -> Severity.SEV1
                it >= 7.0 -> Severity.SEV2
                it >= 4.0 -> Severity.SEV3
                it > 0.0 -> Severity.SEV4
                else -> Severity.SEV4
            }
        } ?: when {
            // OSV-Scanner writes level "warning" on every advisory and a score only when the advisory carries a CVSS
            // vector. An advisory with no score (OpenSSF malicious-package records, advisories rated only by name) is
            // of unknown severity, so it blocks until a person accepts it with a reason; it never passes as SEV3.
            finding.scanner == Scanner.OSV -> Severity.SEV2
            finding.level == SarifLevel.ERROR -> Severity.SEV2
            finding.level == SarifLevel.WARNING -> Severity.SEV3
            else -> Severity.SEV4
        }
        // Every library advisory blocks until the library is updated or a person accepts it with a reason, whatever its
        // CVSS score: a moderate advisory (okio's GzipSource, commons-io's path traversal) shipped while the app said
        // Ready is the failure Assay exists to prevent. A higher score keeps SEV1 (CVSS 9.0 or more).
        val generic = if (finding.scanner == Scanner.OSV) moreSevere(scored, Severity.SEV2) else scored

        // Every Gitleaks match is a secret in the scanned tree and blocks a release. Gitleaks' SARIF carries no level
        // (and, in dir mode, no commit), so without this floor a real key would read as SEV3 and not block.
        val floor = when {
            finding.scanner == Scanner.GITLEAKS && isLowConfidenceSecret(finding) &&
                finding.properties["assay.ruleClass"] != "committed-live-secret" -> Severity.SEV2
            finding.scanner == Scanner.GITLEAKS -> Severity.SEV1
            finding.scanner == Scanner.OSV &&
                finding.properties["cisaKev"].equals("true", ignoreCase = true) -> Severity.SEV1
            // A known malicious package (OpenSSF MAL- record), whatever else the advisory says.
            finding.scanner == Scanner.OSV && isMaliciousPackage(finding) -> Severity.SEV1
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
            finding.scanner == Scanner.OSV &&
                finding.properties[ReleaseCheck.BUILD_TOOL_METADATA] == "true" -> Severity.SEV4
            else -> null
        }
        val adjusted = context ?: generic
        return if (floor == null) adjusted else moreSevere(adjusted, floor)
    }

    private val MALICIOUS_ID = Regex("""\bMAL-\d{4}-\d+\b""")

    fun isMaliciousPackage(finding: Finding): Boolean =
        finding.ruleId.startsWith("MAL-") || MALICIOUS_ID.containsMatchIn(finding.message)

    private fun moreSevere(a: Severity, b: Severity): Severity = if (a.ordinal <= b.ordinal) a else b
}
