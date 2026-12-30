package dev.assay

import java.nio.file.Path

object MobSfNormalizer {
    private val supportedSections = listOf(
        "manifest_analysis",
        "code_analysis",
        "binary_analysis",
        "certificate_analysis",
        "network_security",
        "file_analysis",
        MobSfReport.SECRET_KINDS_KEY,
    )
    private val findingSeverities = setOf("critical", "high", "warning", "medium", "low", "info")

    fun decode(raw: String, sourceRoot: Path): List<Finding> {
        val root = Json.parse(raw).requireObject()
        val present = supportedSections.filter { root.value(it) != null }
        require(present.isNotEmpty()) { "MobSF report has no supported analysis sections" }
        val findings = mutableListOf<Finding>()
        present.forEach { section ->
            collect(
                value = root.required(section),
                section = section,
                keyPath = listOf(section),
                sourceRoot = sourceRoot,
                sink = findings,
            )
        }
        return Sarif.merge(findings)
    }

    private fun collect(
        value: JsonValue,
        section: String,
        keyPath: List<String>,
        sourceRoot: Path,
        sink: MutableList<Finding>,
        inheritedFile: String? = null,
    ) {
        if (section == MobSfReport.SECRET_KINDS_KEY) {
            (value as? JsonValue.Arr)?.values?.mapNotNull { it.stringOrNull() }?.distinct()?.forEach { kind ->
                sink += build("mobsf_secret_in_apk", "MobSF found $kind in the APK's strings", "high", "mobsf/apk/strings", 1, section)
            }
            return
        }
        when (value) {
            is JsonValue.Obj -> {
                // MobSF 4.x code_analysis: findings.<rule> = { files: { path: "lines" }, metadata: { severity, description } }.
                // The rule is the key and the files sit beside the metadata, so it is read as one finding per file.
                val metadata = value.value("metadata") as? JsonValue.Obj
                if (metadata != null && metadata.stringOrNull("severity") != null) {
                    sink += decodeCodeFinding(value, metadata, section, keyPath, sourceRoot)
                    return
                }
                // MobSF 4.x file_analysis: [{ finding, files: [{ file_path }] }], with no severity. Every entry is key,
                // certificate or keystore material bundled in the APK, so each is read as high.
                val fileFinding = value.stringOrNull("finding")
                if (section == "file_analysis" && fileFinding != null) {
                    sink += decodeFileFinding(value, fileFinding, section, sourceRoot)
                    return
                }
                decodeFinding(value, section, keyPath, sourceRoot, inheritedFile)?.let { sink += it }
                // binary_analysis entries name the library they are about; their checks (nx, pie, ...) are children.
                val childFile = value.stringOrNull("name")?.takeIf { section == "binary_analysis" && ('/' in it || it.endsWith(".so")) }
                    ?.let { "mobsf/apk/" + it.trimStart('/') } ?: inheritedFile
                value.values.toSortedMap().forEach { (key, child) ->
                    collect(child, section, keyPath + key, sourceRoot, sink, childFile)
                }
            }
            is JsonValue.Arr -> value.values.forEachIndexed { index, child ->
                collect(child, section, keyPath + index.toString(), sourceRoot, sink, inheritedFile)
            }
            else -> Unit
        }
    }

    private fun decodeCodeFinding(
        value: JsonValue.Obj,
        metadata: JsonValue.Obj,
        section: String,
        keyPath: List<String>,
        sourceRoot: Path,
    ): List<Finding> {
        val severity = metadata.stringOrNull("severity")!!.lowercase()
        if (severity !in findingSeverities) return emptyList()
        val ruleId = keyPath.lastOrNull { it.toIntOrNull() == null && it != "findings" } ?: "mobsf-code-finding"
        val message = listOf("description", "title").firstNotNullOfOrNull { metadata.stringOrNull(it) }?.takeIf { it.isNotBlank() } ?: ruleId
        val places: List<Pair<String, Int>> = when (val files = value.value("files")) {
            // One finding per line MobSF names ("41,58"), so each instance is accepted on its own.
            is JsonValue.Obj -> files.values.toSortedMap().flatMap { (path, lines) ->
                val file = normalizePath(path, section, sourceRoot)
                FIRST_NUMBER.findAll(lines.stringOrNull().orEmpty()).mapNotNull { it.value.toIntOrNull()?.coerceAtLeast(1) }
                    .distinct().take(200).toList().ifEmpty { listOf(1) }.map { file to it }
            }
            is JsonValue.Arr -> files.values.mapNotNull { it.stringOrNull() }.map { normalizePath(it, section, sourceRoot) to 1 }
            else -> emptyList()
        }.ifEmpty { listOf("mobsf/$section.json" to 1) }
        return places.map { (file, line) -> build(ruleId, message, severity, file, line, section) }
    }

    /**
     * One finding per bundled file, rated by what the file can hold: a keystore or private key (.jks, .keystore, .p12,
     * .pfx, .key) lets anyone sign or decrypt as the app and blocks; a truststore (.bks, or a keystore named trust...)
     * and a .pem are warnings; a certificate or public key on its own (.cer, .crt, .der, .pub) is informational.
     */
    private fun decodeFileFinding(value: JsonValue.Obj, finding: String, section: String, sourceRoot: Path): List<Finding> {
        val files = (value.value("files") as? JsonValue.Arr)?.values.orEmpty().mapNotNull { f ->
            (f as? JsonValue.Obj)?.let { o -> listOf("file_path", "file", "path").firstNotNullOfOrNull { o.stringOrNull(it) } } ?: f.stringOrNull()
        }.ifEmpty { listOf("") }
        return files.map { raw ->
            val ext = raw.substringAfterLast('.', "").lowercase()
            val name = raw.substringAfterLast('/').lowercase()
            val (rule, severity) = when {
                ext == "bks" || (ext in setOf("jks", "keystore", "p12", "pfx") && "trust" in name) -> "mobsf_file_truststore" to "warning"
                ext in setOf("jks", "keystore", "p12", "pfx", "key") -> "mobsf_file_private_key_or_keystore" to "high"
                ext in setOf("cer", "crt", "der", "pub") -> "mobsf_file_certificate" to "info"
                // A .pem (or a file MobSF lists without a known extension) is usually a CA certificate for pinning, as
                // Android's network security guide shows. If it holds a private key, the source pass finds it by its
                // content (Gitleaks' private-key rule) and that finding blocks; here it is a warning.
                else -> "mobsf_file_pem_or_certificate" to "warning"
            }
            val file = if (raw.isBlank()) "mobsf/$section.json" else "mobsf/apk/" + raw.trimStart('/')
            build(rule, finding, severity, file, 1, section)
        }
    }

    private val FIRST_NUMBER = Regex("""\d+""")

    private fun decodeFinding(
        value: JsonValue.Obj,
        section: String,
        keyPath: List<String>,
        sourceRoot: Path,
        inheritedFile: String? = null,
    ): Finding? {
        val severityLabel = listOf("severity", "level", "status")
            .firstNotNullOfOrNull { value.stringOrNull(it) }
            ?.lowercase()
            ?: return null
        if (severityLabel !in findingSeverities) return null
        // A manifest finding's title names the component (and differs per component); its description is shared by
        // every component the rule matched. Both are kept, so two exported components stay two findings.
        val message = (
            if (section == "manifest_analysis") {
                listOfNotNull(value.stringOrNull("title")?.let(::plainText), value.stringOrNull("description")?.let(::plainText))
                    .filter { it.isNotBlank() }.distinct().joinToString(". ").takeIf { it.isNotBlank() }
            } else {
                null
            }
            ) ?: listOf("description", "message", "title", "name")
            .firstNotNullOfOrNull { value.stringOrNull(it) }
            ?.takeIf { it.isNotBlank() }
            ?: return null
        // A network finding applies to the domains in its scope: they are part of what it says, so accepting
        // cleartext for one set of hosts never covers a host added later.
        val scope = (value.value("scope") as? JsonValue.Arr)?.values.orEmpty().mapNotNull { it.stringOrNull()?.trim() }
            .filter { it.isNotBlank() }.distinct().sorted()
        val scopedMessage = if (scope.isEmpty()) message else "$message Domains: ${scope.joinToString(", ").take(500)}"
        val ruleId = listOf("rule", "rule_id", "id", "test")
            .firstNotNullOfOrNull { value.stringOrNull(it) }
            ?.takeIf { it.isNotBlank() }
            ?: keyPath.lastOrNull { it.toIntOrNull() == null }
            ?: "mobsf-finding"
        val file = listOf("file", "path", "filename")
            .firstNotNullOfOrNull { value.stringOrNull(it) }
            ?.let { normalizePath(it, section, sourceRoot) }
            ?: firstFile(value, section, sourceRoot)
            ?: inheritedFile
            ?: "mobsf/$section.json"
        val line = listOf("line", "line_number", "start_line")
            .firstNotNullOfOrNull { value.doubleOrNull(it) }
            ?.toInt()
            ?.coerceAtLeast(1)
            ?: 1
        return build(ruleId, scopedMessage, severityLabel, file, line, section)
    }

    private fun build(ruleId: String, message: String, severityLabel: String, file: String, line: Int, section: String): Finding {
        val securitySeverity = when (severityLabel) {
            "critical" -> 9.5
            "high" -> 8.0
            "warning", "medium" -> 5.0
            "low" -> 2.0
            else -> 0.0
        }
        val combined = (ruleId + " " + message).lowercase()
        val properties = linkedMapOf(
            "mobsf.section" to section,
            "mobsf.severity" to severityLabel,
        )
        // MobSF words this as "Content Provider (name) is not Protected. [android:exported=true]". Only a content provider
        // blocks, as in Assay's own manifest rule: an exported activity or receiver is usually deliberate (a share
        // target, a deep link) and stays a warning.
        if ("exported" in combined && ("content provider" in combined || "provider" in ruleId.lowercase()) &&
            ("no permission" in combined || "without permission" in combined || "not protected" in combined)
        ) {
            properties["assay.ruleClass"] = "exported-component-no-permission"
        }
        return Finding(
            scanner = Scanner.MOBSF,
            ruleId = ruleId,
            message = Redaction.sanitize(message),
            location = Location(file, line),
            // MobSF gives no code text, only a decompiled file and line, so a code finding's identity keeps its line:
            // a second instance of the same rule in the same class is a new finding, and an acceptance covers only the
            // line it was made for (a rebuild that moves the code makes it a new finding, which blocks again).
            context = Redaction.sanitize(if (section == "code_analysis") "$message @ line $line" else message),
            level = when (severityLabel) {
                "critical", "high" -> SarifLevel.ERROR
                "warning", "medium" -> SarifLevel.WARNING
                else -> SarifLevel.NOTE
            },
            securitySeverity = securitySeverity,
            properties = properties,
        )
    }

    private val TAG = Regex("<[^>]{0,200}>")
    private fun plainText(text: String): String = TAG.replace(text, " ").replace(Regex("\\s+"), " ").trim()

    private fun firstFile(value: JsonValue.Obj, section: String, sourceRoot: Path): String? {
        return when (val files = value.value("files")) {
            is JsonValue.Arr -> files.values.firstNotNullOfOrNull { it.stringOrNull() }
            is JsonValue.Obj -> files.values.keys.firstOrNull()
            else -> null
        }?.let { normalizePath(it, section, sourceRoot) }
    }

    private fun normalizePath(raw: String, section: String, sourceRoot: Path): String {
        val candidate = runCatching { Path.of(raw) }.getOrNull() ?: return "mobsf/$section.json"
        return when {
            candidate.isAbsolute -> {
                val root = sourceRoot.toAbsolutePath().normalize()
                val absolute = candidate.toAbsolutePath().normalize()
                if (absolute.startsWith(root)) {
                    Fingerprints.normalizePath(root.relativize(absolute).toString())
                } else {
                    "mobsf/${candidate.fileName ?: Path.of("$section.json")}".replace('\\', '/')
                }
            }
            else -> runCatching { Fingerprints.normalizePath(candidate.normalize().toString()) }
                .getOrElse { "mobsf/$section.json" }
        }
    }
}

/**
 * Makes a MobSF report safe to keep and to parse. MobSF writes its report with Python's json module, which emits the
 * bare tokens NaN and Infinity (not JSON) for a missing score, so those become null. Credentials are then redacted
 * value by value inside the parsed report: redacting the raw text could cut across a string's closing quote and
 * leave a report that no longer parses.
 */
object MobSfReport {
    /** Added by [sanitize]: the kinds of provider key found in MobSF's `secrets` list, before their values are redacted. */
    const val SECRET_KINDS_KEY = "assay_secret_kinds"

    // Keys that are secret wherever they appear. A Google API key (AIza...) is left out: Firebase and Maps put one in
    // every APK on purpose, and it is restricted by package and signature, not kept secret. The rest of MobSF's
    // `secrets` list (strings whose resource name sounds like a key) is too noisy to block on and is not read.
    private val PROVIDER_KEYS = listOf(
        "an AWS access key" to Regex("(?:AKIA|ASIA)[0-9A-Z]{16}"),
        "a GitHub token" to Regex("gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}"),
        "a GitLab token" to Regex("glpat-[A-Za-z0-9_-]{20,}"),
        "an OpenAI or Anthropic key" to Regex("sk-(?:proj-|ant-)[A-Za-z0-9_-]{20,}"),
        "a Stripe secret key" to Regex("(?:sk|rk)_(?:live|test)_[A-Za-z0-9]{10,}"),
        "a Slack token or webhook" to Regex("xox[baprs]-[A-Za-z0-9-]{10,}|https://hooks\\.slack\\.com/(?:services|workflows)/[A-Za-z0-9/_-]{20,}"),
        "a SendGrid key" to Regex("SG\\.[A-Za-z0-9_-]{16,32}\\.[A-Za-z0-9_-]{16,64}"),
        "a Telegram bot token" to Regex("\\b[0-9]{8,10}:AA[0-9A-Za-z_-]{33}\\b"),
        "a Shopify token" to Regex("shp(?:at|ca|pa|ss)_[a-fA-F0-9]{32}"),
        "a private key" to Regex("-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED |PGP )?PRIVATE KEY"),
    )

    fun secretKinds(root: JsonValue): List<String> {
        val secrets = (root as? JsonValue.Obj)?.value("secrets") as? JsonValue.Arr ?: return emptyList()
        val texts = secrets.values.mapNotNull { it.stringOrNull() }
        return PROVIDER_KEYS.filter { (_, pattern) -> texts.any { pattern.containsMatchIn(it) } }.map { it.first }
    }

    fun sanitize(raw: String): String {
        val strict = nonFiniteToNull(raw)
        val original = try {
            Json.parse(strict)
        } catch (e: IllegalStateException) {
            throw IllegalStateException("MobSF's report is not valid JSON (${e.message}${near(strict, e.message)})", e)
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("MobSF's report is not valid JSON (${e.message}${near(strict, e.message)})", e)
        }
        val kinds = secretKinds(original)
        val parsed = if (original is JsonValue.Obj && kinds.isNotEmpty()) {
            JsonValue.Obj(LinkedHashMap(original.values).also { it[SECRET_KINDS_KEY] = JsonValue.Arr(kinds.map { k -> JsonValue.Str(k) }.toMutableList()) })
        } else {
            original
        }
        val redacted = Json.stringify(redact(parsed))
        if (!Redaction.containsSecret(redacted)) return redacted
        // A credential that only shows once the report is written out (split across a key and its value): redact the
        // written text as well, and keep it only if it still parses.
        val whole = Redaction.sanitize(redacted)
        if (runCatching { Json.parse(whole) }.isSuccess) return whole
        // Redacting the written text broke the JSON. Blank every string that names a credential instead, so the match
        // can no longer be made across values, and keep that if nothing is left.
        val blanked = Json.stringify(blankCredentialWords(redact(parsed)))
        check(!Redaction.containsSecret(blanked)) {
            "MobSF's report holds a credential that spans its values (${Redaction.secretKinds(blanked).joinToString()}), so it was not kept"
        }
        return blanked
    }

    private val CREDENTIAL_WORD = Regex("(?i)pass|pwd|secret|token|api[_.-]?key|credential|private[_.-]?key")

    private fun blankCredentialWords(value: JsonValue): JsonValue = when (value) {
        is JsonValue.Str -> if (CREDENTIAL_WORD.containsMatchIn(value.value)) JsonValue.Str("[REDACTED]") else value
        is JsonValue.Arr -> JsonValue.Arr(value.values.map(::blankCredentialWords).toMutableList())
        is JsonValue.Obj -> JsonValue.Obj(LinkedHashMap(value.values.entries.associate { (k, v) ->
            (if (CREDENTIAL_WORD.containsMatchIn(k)) "[REDACTED]-${k.hashCode().toUInt()}" else k) to blankCredentialWords(v)
        }))
        else -> value
    }

    /** The text around a parse error's offset, redacted and with odd characters shown as '?', for the log. */
    private fun near(text: String, message: String?): String {
        val at = Regex("offset (\\d+)").find(message.orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: return ""
        val from = (at - 40).coerceAtLeast(0)
        val to = (at + 40).coerceAtMost(text.length)
        val window = Redaction.sanitize(text.substring(from, to)).map { if (it.code in 0x20..0x7e) it else '?' }.joinToString("")
        return "; near: $window"
    }

    private fun redact(value: JsonValue): JsonValue = when (value) {
        is JsonValue.Str -> JsonValue.Str(Redaction.sanitize(value.value))
        is JsonValue.Arr -> JsonValue.Arr(value.values.map(::redact).toMutableList())
        // Keys too: MobSF keys some maps by URL or string, and a webhook URL or a token can be one.
        is JsonValue.Obj -> JsonValue.Obj(LinkedHashMap(value.values.entries.associate { (k, v) -> Redaction.sanitize(k) to redact(v) }))
        else -> value
    }

    /** Replaces NaN, Infinity and -Infinity outside strings with null. */
    fun nonFiniteToNull(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        var inString = false
        while (i < raw.length) {
            val c = raw[i]
            if (inString) {
                out.append(c)
                if (c == '\\' && i + 1 < raw.length) { out.append(raw[i + 1]); i += 2; continue }
                if (c == '"') inString = false
                i++
                continue
            }
            if (c == '"') { inString = true; out.append(c); i++; continue }
            val token = listOf("-Infinity", "Infinity", "NaN").firstOrNull { raw.startsWith(it, i) }
            if (token != null) { out.append("null"); i += token.length; continue }
            out.append(c); i++
        }
        return out.toString()
    }
}
