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
            is JsonValue.Obj -> files.values.toSortedMap().map { (path, lines) ->
                normalizePath(path, section, sourceRoot) to (FIRST_NUMBER.find(lines.stringOrNull().orEmpty())?.value?.toIntOrNull()?.coerceAtLeast(1) ?: 1)
            }
            is JsonValue.Arr -> files.values.mapNotNull { it.stringOrNull() }.map { normalizePath(it, section, sourceRoot) to 1 }
            else -> emptyList()
        }.ifEmpty { listOf("mobsf/$section.json" to 1) }
        return places.map { (file, line) -> build(ruleId, message, severity, file, line, section) }
    }

    /**
     * One finding per bundled file, rated by what the file can hold: a keystore or private key (.jks, .keystore, .p12,
     * .pfx, .key, .pem) lets anyone sign or decrypt as the app and blocks; a truststore (.bks) is a warning; a
     * certificate on its own (.cer, .crt, .der, used for pinning) is public and informational.
     */
    private fun decodeFileFinding(value: JsonValue.Obj, finding: String, section: String, sourceRoot: Path): List<Finding> {
        val files = (value.value("files") as? JsonValue.Arr)?.values.orEmpty().mapNotNull { f ->
            (f as? JsonValue.Obj)?.let { o -> listOf("file_path", "file", "path").firstNotNullOfOrNull { o.stringOrNull(it) } } ?: f.stringOrNull()
        }.ifEmpty { listOf("") }
        return files.map { raw ->
            val ext = raw.substringAfterLast('.', "").lowercase()
            val (rule, severity) = when (ext) {
                "jks", "keystore", "p12", "pfx", "key", "pem" -> "mobsf_file_private_key_or_keystore" to "high"
                "bks" -> "mobsf_file_truststore" to "warning"
                "cer", "crt", "der" -> "mobsf_file_certificate" to "info"
                else -> "mobsf_file_private_key_or_keystore" to "high"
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
        val message = listOf("description", "message", "title", "name")
            .firstNotNullOfOrNull { value.stringOrNull(it) }
            ?.takeIf { it.isNotBlank() }
            ?: return null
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
        return build(ruleId, message, severityLabel, file, line, section)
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
        if ("exported" in combined && "permission" in combined &&
            ("no permission" in combined || "without permission" in combined || "not protected" in combined)
        ) {
            properties["assay.ruleClass"] = "exported-component-no-permission"
        }
        return Finding(
            scanner = Scanner.MOBSF,
            ruleId = ruleId,
            message = Redaction.sanitize(message),
            location = Location(file, line),
            context = Redaction.sanitize(message),
            level = when (severityLabel) {
                "critical", "high" -> SarifLevel.ERROR
                "warning", "medium" -> SarifLevel.WARNING
                else -> SarifLevel.NOTE
            },
            securitySeverity = securitySeverity,
            properties = properties,
        )
    }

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
    fun sanitize(raw: String): String {
        val strict = nonFiniteToNull(raw)
        val parsed = Json.parse(strict)
        val redacted = Json.stringify(redact(parsed))
        if (!Redaction.containsSecret(redacted)) return redacted
        // A credential that only shows once the report is written out (split across a key and its value): redact the
        // written text as well, and keep it only if it still parses.
        val whole = Redaction.sanitize(redacted)
        Json.parse(whole)
        return whole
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
