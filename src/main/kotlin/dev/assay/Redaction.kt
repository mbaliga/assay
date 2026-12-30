package dev.assay

object Redaction {
    // A credential-named key (password, STORE_PASS, keyPassword, api_key, client_secret, ...) assigned a value, in
    // code, properties or env files. Any value of three or more characters is redacted, quoted or not, symbols
    // included (strict review m2: short and symbol passwords slipped through).
    // Strong names match anywhere in a key (clientSecret, RELEASE_KEYSTORE_PASSWORD); the short ones (pass, pwd)
    // only as a whole word or after a separator or store/key prefix (STORE_PASS, keyPass), so bypass or compass
    // stay readable. Bounded repetition only, so no input can make the match slow.
    private val keyName = "(?:api[_.-]?key|access[_.-]?token|auth[_.-]?token|token|secret|password|passwd|passphrase|credentials?|private[_.-]?key|" +
        "(?<![A-Za-z0-9])(?:[A-Za-z0-9]{0,30}[_.-])?(?:store|key|keystore)?(?:pass|pwd))"
    private val assignment = Regex(
        "(?i)($keyName)\\s*[:=]\\s*(?:(['\"])([^'\"\\\\\\n]{3,200}?)\\2|([^\\s'\",;)\\]}\\\\]{3,200}))",
    )
    // A value never takes a backslash: redaction runs on raw JSON and SARIF too, and dropping half of an escape such
    // as \" would break the document.
    // Any other key-named value that looks random (16+ characters with a letter and a digit): ENCRYPTION_KEY = "...",
    // "key": "...", maps.key=..., @Headers("X-Api-Key: ..."). Names and routes (no digit, or words only) stay readable.
    private val keyedRandom = Regex(
        "(?i)([A-Za-z0-9_.-]{0,40}(?:key|secret|token|bearer|app[_-]?id))([\"']?\\s*[:=]\\s*[\"']?)([A-Za-z0-9_+/=-]{16,200})",
    )
    private val wordPart = Regex("[a-z]{1,12}|[A-Z]{1,12}[0-9]{0,3}|[A-Z]?[a-z]{1,12}(?:[A-Z][a-z]{1,12})*[0-9]{0,4}|[vV]?[0-9]{1,4}|[0-9]{1,4}[a-z]{1,3}|[a-z]{2,12}[0-9]{1,2}")
    private fun looksRandom(value: String) = value.any(Char::isDigit) && value.any(Char::isLetter) && !value.startsWith("REDACTED") &&
        !value.split('_', '.', '/', ':', '-').filter { it.isNotEmpty() }.all { wordPart.matches(it) }

    // A strongly named secret (a password, an admin, master, server or service-role key) assigned a quoted value: the
    // value is redacted whatever it looks like, words included (CorrectPurpleMasterKey, blue-river-...).
    private val strongNamed = Regex(
        "(?i)([A-Za-z0-9_.-]{0,30}(?:secret|password|passwd|passphrase|(?:admin|master|server|root)[_.-]?(?:key|secret|token)|service[_.-]?role)[A-Za-z0-9_.-]{0,30})" +
            "([\"']?\\s*[:=]\\s*)([\"'])([^\"'\\\\\\n]{3,200})\\3",
    )
    // A fallback value after a key-like name on the same line: storePassword = System.getenv("X") ?: "...",
    // getProperty("x", "..."), .ifEmpty { "..." }.
    private val fallback = Regex(
        "(?i)((?:key|secret|token|passw|pwd)[A-Za-z0-9_]*[^\\n\"']{0,120}?(?:\"[^\"\\n]{0,60}\"[^\\n\"']{0,40}?)?" +
            "(?:\\?:|\\|\\||getOrElse\\(|orElse\\(|getOrDefault\\([^,\\n]*,|getProperty\\([^,\\n]*,|ifEmpty\\s*\\{)\\s*\\{?\\s*)([\"'])([^\"'\\\\\\n]{3,200})\\2",
    )
    // A password in a URL's user part: scheme://user:password@host.
    private val urlPassword = Regex("([A-Za-z][A-Za-z0-9+.-]{1,20}://[^\\s:/@\"'\\\\]{1,64}:)([^\\s@/\"'\\\\]{1,128})(@)")

    // Groovy's call style: storePassword "x" / keyPassword 'x'.
    private val groovyCall = Regex("(?i)($keyName)\\s+(['\"])([^'\"\\\\\\n]{3,200}?)\\2")
    private val standalone = listOf(
        Regex("AKIA[0-9A-Z]{16}"),
        Regex("ASIA[0-9A-Z]{16}"),
        Regex("gh[pousr]_[A-Za-z0-9]{20,}"),
        Regex("github_pat_[A-Za-z0-9_]{20,}"),
        Regex("glpat-[A-Za-z0-9_-]{20,}"),
        Regex("sk-(?:proj-|ant-)?[A-Za-z0-9_-]{20,}"),
        Regex("(?:sk|rk)_(?:live|test)_[A-Za-z0-9]{10,}"),
        Regex("AIza[0-9A-Za-z_-]{35}"),
        Regex("ya29\\.[0-9A-Za-z_-]{20,}"),
        Regex("xox[baprs]-[A-Za-z0-9-]{10,}"),
        Regex("eyJ[A-Za-z0-9_-]{10,}\\.eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}"),
        Regex("ASSAY_TEST_SECRET_[A-Z0-9]{20}"),
        Regex("SG\\.[A-Za-z0-9_-]{16,32}\\.[A-Za-z0-9_-]{16,64}"),
        Regex("https://hooks\\.slack\\.com/(?:services|workflows)/[A-Za-z0-9/_-]{20,}"),
        Regex("\\b[0-9]{8,10}:AA[0-9A-Za-z_-]{33}\\b"),
        Regex("shp(?:at|ca|pa|ss)_[a-fA-F0-9]{32}"),
        Regex("https://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/api/webhooks/[0-9]{17,20}/[A-Za-z0-9_-]{60,72}"),
        Regex("AAAA[A-Za-z0-9_-]{7}:APA91b[A-Za-z0-9_-]{134}"),
        Regex("(?:MII[A-Za-z0-9+/]{3}IBA(?:DAN|AK)|MIG[A-Za-z0-9+/]AgEAM|M[HD][A-Za-z]CAQEE)[A-Za-z0-9+/]{40,}={0,2}"),
        // A key block never holds a quote. Without that limit, a header in one JSON string and an END line in another
        // (MobSF quotes both from an app's code) matched across them, and redacting it broke the report.
        Regex("-----BEGIN PGP PRIVATE KEY BLOCK-----[^\"]*?-----END PGP PRIVATE KEY BLOCK-----"),
        Regex("-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----[^\"]*?-----END (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----"),
    )

    fun sanitize(text: String): String {
        // Idempotent: an already redacted value is left as it is, so sanitizing twice gives the same text.
        var result = assignment.replace(text) { match ->
            val value = match.groups[3]?.value ?: match.groups[4]?.value.orEmpty()
            if (value.startsWith("[REDACTED")) match.value else "${match.groups[1]?.value ?: "credential"}=[REDACTED]"
        }
        result = groovyCall.replace(result) { match ->
            if (match.groups[3]?.value.orEmpty().startsWith("[REDACTED")) match.value else "${match.groups[1]?.value ?: "credential"} [REDACTED]"
        }
        result = strongNamed.replace(result) { match ->
            if (match.groupValues[4].startsWith("[REDACTED")) match.value
            else match.groupValues[1] + match.groupValues[2] + match.groupValues[3] + "[REDACTED]" + match.groupValues[3]
        }
        result = fallback.replace(result) { match ->
            if (match.groupValues[3].startsWith("[REDACTED")) match.value
            else match.groupValues[1] + match.groupValues[2] + "[REDACTED]" + match.groupValues[2]
        }
        result = urlPassword.replace(result) { match ->
            if (match.groupValues[2].startsWith("[REDACTED")) match.value else match.groupValues[1] + "[REDACTED]" + match.groupValues[3]
        }
        result = keyedRandom.replace(result) { match ->
            if (looksRandom(match.groupValues[3])) match.groupValues[1] + match.groupValues[2] + "[REDACTED]" else match.value
        }
        standalone.forEach { pattern -> result = pattern.replace(result, "[REDACTED]") }
        return result
    }

    // Any quoted value that looks random, whatever its name: what goes to a model must not carry a key that the
    // scanners missed. Wider than [sanitize], which also runs on scanner reports and must keep their digests readable.
    private val quotedRandom = Regex("([\"'])([A-Za-z0-9_+/=-]{16,200})\\1")

    private val algorithmName = Regex("^[A-Za-z0-9]*[Ww]ith(?:Hmac|RSA|SHA|ECDSA)[A-Za-z0-9]*$|^Hmac(?:SHA|MD)[0-9]{1,3}$|^Android(?:KeyStore|OpenSSL)$|^[A-Z0-9]{2,10}/[A-Z0-9]{2,6}/[A-Za-z0-9-]{4,40}$")

    // A password passed by position (JavaMail, an FTP login, KeyStore.load) or under a PIN name: word-like values
    // (Sunshine2024) that neither the names above nor the random-looking test would catch.
    private val positional = Regex(
        "((?:PasswordAuthentication\\(|\\.login\\(|\\.load\\()\\s*[^,()\\n]{1,80},\\s*|\\.connect\\(\\s*[^,()\\n]{1,80},\\s*(?:[^,()\\n]{1,20},\\s*)?[^,()\\n]{1,80},\\s*)\"([^\"\\n]{3,200})\"",
    )
    private val pinNamed = Regex(
        "((?:^|[^A-Za-z0-9])(?:[A-Za-z0-9_]*_PIN|PIN|[A-Za-z0-9_]*[a-z0-9]Pin|pin)(?:_[A-Za-z0-9_]*|[A-Z][a-z][A-Za-z0-9]*)?\\s*(?::\\s*String\\??\\s*)?=\\s*)\"([^\"\\n]{3,200})\"",
    )

    /** [sanitize], then every random-looking quoted value: for text that is sent to a model. */
    fun forModel(text: String): String = quotedRandom.replace(
        pinNamed.replace(positional.replace(sanitize(text)) { it.groupValues[1] + "\"[REDACTED]\"" }) { it.groupValues[1] + "\"[REDACTED]\"" },
    ) { match ->
        val value = match.groupValues[2]
        if (algorithmName.containsMatchIn(value)) {
            match.value
        } else if (looksRandom(value) || (value.length >= 32 && value.any(Char::isLetter) && !value.contains('/'))) {
            match.groupValues[1] + "[REDACTED]" + match.groupValues[1]
        } else {
            match.value
        }
    }

    /** What kind of credential [containsSecret] saw, by pattern only and never the value, for an error message. */
    fun secretKinds(text: String): List<String> =
        (assignment.findAll(text).filterNot { it.value.contains("[REDACTED") }.map { "a value assigned to ${it.groupValues[1].take(40)}" } +
            groovyCall.findAll(text).map { "a value after ${it.groupValues[1].take(40)}" } +
            keyedRandom.findAll(text).filter { looksRandom(it.groupValues[3]) }.map { "a random-looking value named ${it.groupValues[1].takeLast(40)}" } +
            standalone.filter { it.containsMatchIn(text) }.map { "a key shaped like ${it.pattern.take(24)}" }).distinct().take(3).toList()

    fun containsSecret(text: String): Boolean =
        assignment.findAll(text).any { !it.value.contains("[REDACTED") } || groovyCall.containsMatchIn(text) ||
            keyedRandom.findAll(text).any { looksRandom(it.groupValues[3]) } || standalone.any { it.containsMatchIn(text) } ||
            strongNamed.findAll(text).any { !it.groupValues[4].startsWith("[REDACTED") } ||
            fallback.findAll(text).any { !it.groupValues[3].startsWith("[REDACTED") } ||
            urlPassword.findAll(text).any { !it.groupValues[2].startsWith("[REDACTED") }
}

/**
 * Findings whose evidence is a credential. Their text, and the file around them, are never sent to a model
 * (strict review M2): every Gitleaks finding, Assay's rules that match a committed password or key, and any rule
 * whose id names one.
 */
object CredentialRules {
    val RULES = setOf(
        "assay.android.gradle.signing-password-committed",
        "assay.android.gradle.groovy-signing-password-committed",
        "assay.android.gradle-properties-signing-password",
        "assay.android.gradle.signing-password-fallback",
        "assay.backend.service-role-jwt",
        "assay.backend.service-account-key-file",
        "assay.backend.admin-key-in-client",
        "assay.backend.java.admin-key-in-client",
    )
    private val NAMED = Regex("(?i)(secret|password|passwd|credential|api[_.-]?key|private[_.-]?key|token|hardcoded)")

    fun isCredential(scanner: Scanner, ruleId: String): Boolean =
        scanner == Scanner.GITLEAKS || ruleId in RULES || NAMED.containsMatchIn(ruleId)

    /**
     * A committed password, key or keystore that Semgrep or MobSF found: like a Gitleaks secret it must be removed and
     * rotated, so it can never be accepted. Narrower than [isCredential], which also keeps files away from a model.
     */
    fun isCommittedCredential(scanner: Scanner, ruleId: String): Boolean =
        ruleId in RULES || (scanner == Scanner.MOBSF && NAMED.containsMatchIn(ruleId))
}
