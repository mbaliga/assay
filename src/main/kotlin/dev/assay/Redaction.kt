package dev.assay

object Redaction {
    private val assignment = Regex(
        "(?i)(api[_-]?key|access[_-]?token|auth[_-]?token|token|client[_-]?secret|secret|password|passwd)" +
            "\\s*[:=]\\s*['\"]?([A-Za-z0-9_\\-/.+=]{8,})",
    )
    private val standalone = listOf(
        Regex("AKIA[0-9A-Z]{16}"),
        Regex("ASIA[0-9A-Z]{16}"),
        Regex("gh[pousr]_[A-Za-z0-9]{20,}"),
        Regex("glpat-[A-Za-z0-9_-]{20,}"),
        Regex("sk-(?:proj-)?[A-Za-z0-9_-]{20,}"),
        Regex("xox[baprs]-[A-Za-z0-9-]{10,}"),
        Regex("ASSAY_TEST_SECRET_[A-Z0-9]{20}"),
        Regex("-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----[\\s\\S]*?-----END (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"),
    )

    // Same key-like names, but the value must be a QUOTED literal: `API_KEY = "abc123xyz"` yes,
    // `API_KEY = System.getenv(...)` no. For AI-written code and prose, where mutating text would corrupt it.
    private val quotedAssignment = Regex(
        "(?i)(api[_-]?key|access[_-]?token|auth[_-]?token|token|client[_-]?secret|secret|password|passwd)" +
            "\\s*[:=]\\s*['\"]([A-Za-z0-9_\\-/.+=]{8,})['\"]",
    )

    fun sanitize(text: String): String {
        var result = assignment.replace(text) { match ->
            val label = match.groups[1]?.value ?: "credential"
            "$label=[REDACTED]"
        }
        standalone.forEach { pattern -> result = pattern.replace(result, "[REDACTED]") }
        return result
    }

    /**
     * Replaces only the secret VALUES with `{{ASSAY_MASKED_n}}`, keeping the surrounding source valid, and
     * returns the masked text plus placeholder -> original value. The placeholder is built so it does not
     * match [containsSecret] (its first character is `{`, outside the value character class).
     */
    fun maskSecrets(text: String): Pair<String, Map<String, String>> {
        val mapping = linkedMapOf<String, String>()
        fun placeholder(value: String): String =
            mapping.entries.firstOrNull { it.value == value }?.key
                ?: "{{ASSAY_MASKED_${mapping.size + 1}}}".also { mapping[it] = value }
        var result = assignment.replace(text) { match ->
            val value = match.groups[2]!!
            val start = value.range.first - match.range.first
            match.value.substring(0, start) + placeholder(value.value) + match.value.substring(start + value.value.length)
        }
        standalone.forEach { pattern -> result = pattern.replace(result) { placeholder(it.value) } }
        return result to mapping
    }

    /** Secret-shaped LITERALS only (quoted values and known token formats); see [quotedAssignment]. */
    fun containsLiteralSecret(text: String): Boolean =
        quotedAssignment.containsMatchIn(text) || standalone.any { it.containsMatchIn(text) }

    fun containsSecret(text: String): Boolean =
        assignment.containsMatchIn(text) || standalone.any { it.containsMatchIn(text) }
}
