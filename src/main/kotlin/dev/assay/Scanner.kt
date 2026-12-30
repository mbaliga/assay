package dev.assay

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.io.path.isRegularFile

object ToolCatalog {
    const val GITLEAKS_VERSION = "8.30.1"
    const val SEMGREP_VERSION = "1.164.0"
    const val OSV_VERSION = "2.3.8"
    const val MOBSF_VERSION = "4.5.1"
}

data class ScannerCommandContext(
    val executable: Path,
    val target: Path,
    val output: Path,
    val config: Path? = null,
    val offline: Boolean = true,
    val timeout: Duration = Duration.ofMinutes(10),
)

interface ExternalScannerAdapter {
    val scanner: Scanner
    val expectedVersion: String
    val outputFormat: String

    /** A plain reason for an exit code the adapter knows, or null for the generic message. */
    fun failureReason(exitCode: Int): String? = null

    /** The exit code as the run record states it: 0 clean, 1 findings (bus 1.1.0 allows only those two). */
    fun recordedExitCode(exitCode: Int): Int = exitCode

    fun versionCommand(executable: Path, workingDirectory: Path): ScannerCommand = ScannerCommand(
        executable = executable,
        arguments = listOf("--version"),
        workingDirectory = workingDirectory,
        allowedExitCodes = setOf(0),
        timeout = Duration.ofSeconds(30),
    )

    fun versionMatches(result: CommandResult): Boolean {
        if (result.exitCode != 0) return false
        val combined = result.stdout + "\n" + result.stderr
        val pattern = Regex("(?<![0-9.])v?${Regex.escape(expectedVersion)}(?![0-9.])", RegexOption.IGNORE_CASE)
        return pattern.containsMatchIn(combined)
    }

    fun command(context: ScannerCommandContext): ScannerCommand
    fun normalize(raw: String, sourceRoot: Path): List<Finding>

    /** Normalisation with knowledge of the scanner config, for scanners that decorate rule ids. */
    fun normalize(raw: String, sourceRoot: Path, config: Path?): List<Finding> = normalize(raw, sourceRoot)
}

object GitleaksAdapter : ExternalScannerAdapter {
    override val scanner = Scanner.GITLEAKS
    override val expectedVersion = ToolCatalog.GITLEAKS_VERSION
    override val outputFormat = "sarif"

    /** The exit code Gitleaks is told to use when it found leaks (`--exit-code`). */
    const val LEAKS_FOUND = 7

    override fun recordedExitCode(exitCode: Int): Int = if (exitCode == LEAKS_FOUND) 1 else exitCode

    override fun failureReason(exitCode: Int): String? = when (exitCode) {
        1 -> "Gitleaks stopped before it finished (it timed out or hit an error), so secrets were not fully checked"
        else -> null
    }

    override fun command(context: ScannerCommandContext): ScannerCommand {
        val args = mutableListOf(
            "dir",
            "--no-banner",
            "--no-color",
            "--redact=100",
            "--report-format", "sarif",
            "--report-path", context.output.toAbsolutePath().toString(),
            "--timeout", context.timeout.seconds.toString(),
            // Gitleaks exits 1 both for "leaks found" and for an error or a timeout, and on a timeout it writes a valid
            // report of whatever it scanned. Found leaks get their own code, so 1 can only mean it did not finish.
            "--exit-code", LEAKS_FOUND.toString(),
        )
        // The scanned repository must not be able to silence the check (strict review C4). Always pass Assay's own
        // config, or a scanned .gitleaks.toml (or GITLEAKS_CONFIG) would be used; ignore inline gitleaks:allow
        // comments; and point the ignore-file path at an empty folder Assay owns. Gitleaks still reads a
        // .gitleaksignore at the scanned root whatever the flag says, so the audit records that as a coverage gap.
        val config = context.config ?: AssayOwnedFiles.write(context.output, "assay-gitleaks-default.toml", "[extend]\nuseDefault = true\n")
        args += listOf("--config", config.toAbsolutePath().toString())
        args += "--ignore-gitleaks-allow"
        args += listOf("--gitleaks-ignore-path", AssayOwnedFiles.emptyDir(context.output, "assay-gitleaks-ignore").toAbsolutePath().toString())
        args += context.target.toAbsolutePath().toString()
        return ScannerCommand(
            executable = context.executable,
            arguments = args,
            workingDirectory = context.target,
            allowedExitCodes = setOf(0, LEAKS_FOUND),
            timeout = context.timeout,
        )
    }

    /**
     * Gitleaks redacts the value (`--redact=100`), so its snippet is the same for any key on a line. The finding is
     * tied to the value: a digest of the scanned line goes into its context, and so into its fingerprint. A different
     * key at the same place is a new, unaccepted finding, so a "not a secret" mark can never cover it. The digest is a
     * truncated SHA-256 of the whole line; the line holds a high-entropy match, so it cannot be turned back into the key.
     * A line that cannot be read gets a one-off digest that no acceptance can ever match.
     */
    override fun normalize(raw: String, sourceRoot: Path): List<Finding> =
        Sarif.merge(onePerLine(Sarif.decodeUnmerged(scanner, raw, sourceRoot).map { bindToValue(it, sourceRoot) }))

    /**
     * Several rules often match the same key (a key-named value, a random-looking literal, Gitleaks' generic rule).
     * One key is one finding: per file and line, a provider-format rule is kept over a low-confidence one, then the
     * first rule id in order, so a not-a-secret mark is made once.
     */
    fun onePerLine(findings: List<Finding>): List<Finding> = findings
        .groupBy { Triple(it.location.file, it.location.startLine, it.location.endLine) }
        .values
        .map { same -> same.sortedWith(compareBy<Finding>({ SeverityPolicy.isLowConfidenceSecret(it) }, { it.ruleId in BROAD_RULES }, { it.ruleId })).first() }

    /** Rules that match any key-like value; a more specific rule on the same line names the finding instead. */
    private val BROAD_RULES = setOf(
        "generic-api-key", "assay-android-named-value", "assay-android-key-line-value", "assay-android-key-getter-value",
        "assay-android-random-literal", "assay-android-random-hex-literal",
    )

    fun bindToValue(finding: Finding, sourceRoot: Path): Finding {
        val lines = readLines(sourceRoot, finding.location)
        // A committed keystore is matched by its name alone and is binary: its first "line" is a fixed header for any
        // key, so a mark is bound to the whole file instead.
        val wholeFile = if (finding.ruleId.startsWith("assay-committed-")) fileDigest(sourceRoot, finding.location.file) else null
        val digest = wholeFile ?: lines?.let { Fingerprints.sha256(it.toByteArray(Charsets.ISO_8859_1)) }
            ?: ("unread-" + java.util.UUID.randomUUID().toString().replace("-", ""))
        // Gitleaks' snippet is redacted, so whether a JWT is a Supabase anon key is read from the line on disk. The
        // line itself never leaves this function; only the rule id changes.
        val ruleId = if (finding.ruleId == "jwt" && lines != null && SupabaseAnonKey.isAnonKey(lines)) SupabaseAnonKey.RULE_ID else finding.ruleId
        return Finding(
            scanner = finding.scanner, ruleId = ruleId, message = finding.message, location = finding.location,
            context = "${finding.context} [value ${digest.take(32)}]", level = finding.level,
            securitySeverity = finding.securitySeverity, properties = finding.properties,
        )
    }

    private fun fileDigest(sourceRoot: Path, relative: String): String? = runCatching {
        val root = sourceRoot.toAbsolutePath().normalize()
        val file = root.resolve(relative).normalize()
        if (!file.startsWith(root) || !Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return@runCatching null
        if (Files.size(file) > 50L * 1024 * 1024) return@runCatching null
        Fingerprints.sha256(Files.readAllBytes(file))
    }.getOrNull()

    private fun readLines(sourceRoot: Path, location: Location): String? = runCatching {
        val root = sourceRoot.toAbsolutePath().normalize()
        val file = root.resolve(location.file).normalize()
        if (!file.startsWith(root) || !Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return@runCatching null
        if (Files.size(file) > 50L * 1024 * 1024) return@runCatching null
        val lines = Files.readAllBytes(file).toString(Charsets.ISO_8859_1).split('\n')
        if (location.endLine > lines.size) return@runCatching null
        lines.subList(location.startLine - 1, location.endLine).joinToString("\n")
    }.getOrNull()
}

/**
 * Files and folders Assay writes beside a scanner's output to override what the scanned repository could set. They
 * live in Assay's work directory, never in the scanned repository.
 */
object AssayOwnedFiles {
    fun write(output: Path, name: String, text: String): Path {
        val dir = Files.createDirectories(output.toAbsolutePath().parent)
        return Files.writeString(dir.resolve(name), text)
    }

    fun emptyDir(output: Path, name: String): Path {
        val dir = Files.createDirectories(output.toAbsolutePath().parent.resolve(name))
        Files.list(dir).use { entries -> check(entries.findAny().isEmpty) { "$dir must be empty" } }
        return dir
    }
}

object SemgrepAdapter : ExternalScannerAdapter {
    override val scanner = Scanner.SEMGREP
    override val expectedVersion = ToolCatalog.SEMGREP_VERSION
    override val outputFormat = "sarif"

    /**
     * Semgrep prefixes every rule id with the dotted directory of the config file it loaded
     * (`/tmp/rules/a.yml` -> `tmp.rules.<id>`). That prefix depends on where the runner put the
     * file, so it would give the same finding a different fingerprint on every host. Strip it so
     * the rule id is the one the rule file declares.
     */
    fun rulePrefix(config: Path): String? {
        val parent = config.toAbsolutePath().normalize().parent ?: return null
        return parent.joinToString(".") { it.toString() }.takeIf { it.isNotBlank() }
    }

    override fun normalize(raw: String, sourceRoot: Path, config: Path?): List<Finding> {
        val findings = normalize(raw, sourceRoot)
        val prefix = config?.let(::rulePrefix)?.let { "$it." } ?: return findings
        return Sarif.merge(
            findings.map { f ->
                if (!f.ruleId.startsWith(prefix) || f.ruleId.length == prefix.length) {
                    f
                } else {
                    Finding(
                        scanner = f.scanner,
                        ruleId = f.ruleId.removePrefix(prefix),
                        message = f.message,
                        location = f.location,
                        context = f.context,
                        level = f.level,
                        securitySeverity = f.securitySeverity,
                        properties = f.properties,
                    )
                }
            },
        )
    }

    // Semgrep asks the network for a newer version unless told not to; with no network that can take longer than the
    // version check's timeout and fail the scan.
    override fun versionCommand(executable: Path, workingDirectory: Path): ScannerCommand = ScannerCommand(
        executable = executable,
        arguments = listOf("--version", "--disable-version-check"),
        workingDirectory = workingDirectory,
        environment = mapOf("SEMGREP_ENABLE_VERSION_CHECK" to "0", "SEMGREP_SEND_METRICS" to "off"),
        allowedExitCodes = setOf(0),
        timeout = Duration.ofSeconds(60),
    )

    override fun command(context: ScannerCommandContext): ScannerCommand {
        val config = requireNotNull(context.config) { "Semgrep requires a pinned local rule configuration" }
        val args = listOf(
            "scan",
            "--config", config.toAbsolutePath().toString(),
            "--sarif",
            "--output", context.output.toAbsolutePath().toString(),
            "--metrics", "off",
            "--disable-version-check",
            "--error",
            // The scanned repository must not be able to silence the check (strict review C4): its .semgrepignore
            // files and inline nosemgrep comments are not honoured. Every file is checked whatever its size (Semgrep
            // otherwise skips files over 1 MB without saying so) and whatever its folder is called: a source package
            // named build is still source. The audit job's checkout holds no build output (the target is built in a
            // separate job), so nothing is left out but installed npm packages and Gradle's own cache folder. A
            // check Semgrep could not finish is reported in its SARIF and read as a gap (ReleaseCheck.semgrepGap).
            // Not limited to Git's own file list: Semgrep's Git-aware targeting skips a checked-out submodule, so with
            // scan_submodules on its code was never read. The audit's checkout holds only committed files.
            "--no-git-ignore",
            "--x-ignore-semgrepignore-files",
            "--disable-nosem",
            "--max-target-bytes", "0",
            "--timeout", "60",
            "--exclude", "node_modules",
            "--exclude", ".gradle",
            context.target.toAbsolutePath().toString(),
        )
        return ScannerCommand(
            executable = context.executable,
            arguments = args,
            workingDirectory = context.target,
            environment = mapOf(
                "SEMGREP_SEND_METRICS" to "off",
                "SEMGREP_ENABLE_VERSION_CHECK" to "0",
            ),
            allowedExitCodes = setOf(0, 1),
            timeout = context.timeout,
        )
    }

    override fun normalize(raw: String, sourceRoot: Path): List<Finding> =
        Sarif.merge(Sarif.decodeUnmerged(scanner, raw, sourceRoot).map { bindToSurroundings(it, sourceRoot) })

    /**
     * A code finding's identity includes the code around it, not only the matched line. Whether `handler.proceed()` or
     * `isDebuggable = true` is safe often depends on a guard a few lines up (an `if (BuildConfig.DEBUG)`, the block it
     * sits in), so an acceptance must end when that code changes. The window is the [BEFORE] lines above the match
     * and [AFTER] below it, compared with indentation and blank lines removed, so moving the code keeps it the same
     * finding. Any edit inside the window ends an acceptance; the person accepts it again if it still holds.
     */
    fun bindToSurroundings(finding: Finding, sourceRoot: Path): Finding {
        val window = SourceLines.window(sourceRoot, finding.location, BEFORE, AFTER) ?: return finding
        val digest = Fingerprints.sha256(window.toByteArray(Charsets.UTF_8))
        return Finding(
            scanner = finding.scanner, ruleId = finding.ruleId, message = finding.message, location = finding.location,
            context = "${finding.context} [around ${digest.take(32)}]", level = finding.level,
            securitySeverity = finding.securitySeverity, properties = finding.properties,
        )
    }

    const val BEFORE = 10
    const val AFTER = 5
}

/** Reads lines of a scanned file, never outside the source root and never through a link. */
object SourceLines {
    fun window(sourceRoot: Path, location: Location, before: Int, after: Int): String? = runCatching {
        val root = sourceRoot.toAbsolutePath().normalize()
        val file = root.resolve(location.file).normalize()
        if (!file.startsWith(root) || !Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return@runCatching null
        if (Files.size(file) > 50L * 1024 * 1024) return@runCatching null
        val lines = Files.readAllBytes(file).toString(Charsets.UTF_8).split('\n')
        if (location.startLine < 1 || location.startLine > lines.size) return@runCatching null
        val from = (location.startLine - 1 - before).coerceAtLeast(0)
        val to = (maxOf(location.endLine, location.startLine) + after).coerceAtMost(lines.size)
        lines.subList(from, to).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }.getOrNull()
}

object OsvAdapter : ExternalScannerAdapter {
    override val scanner = Scanner.OSV
    override val expectedVersion = ToolCatalog.OSV_VERSION
    override val outputFormat = "sarif"

    // OSV-Scanner 2.x exits 128 when it found no package inventory. That is not a pass: the
    // dependencies were never checked. Gradle builds are only readable from a lockfile.
    override fun failureReason(exitCode: Int): String? = when (exitCode) {
        128 -> "no dependency file it can read (Gradle needs gradle.lockfile or gradle/verification-metadata.xml), so dependencies were not checked"
        else -> null
    }

    override fun versionCommand(executable: Path, workingDirectory: Path): ScannerCommand = ScannerCommand(
        executable = executable,
        arguments = listOf("--version"),
        workingDirectory = workingDirectory,
        allowedExitCodes = setOf(0),
        timeout = Duration.ofSeconds(30),
    )

    override fun command(context: ScannerCommandContext): ScannerCommand {
        val args = mutableListOf(
            "scan", "source",
            "--recursive",
            // OSV-Scanner skips every path the scanned repository's .gitignore matches, committed or not, so a
            // .gitignore line could hide a lockfile while the audit counts it as checked.
            "--no-ignore",
            "--format", "sarif",
            "--output-file", context.output.toAbsolutePath().toString(),
            "--verbosity", "error",
        )
        if (context.offline) args += "--offline"
        // An osv-scanner.toml in the scanned repository can ignore advisories. Always pass Assay's own (empty)
        // config, which overrides every per-directory one (strict review C4).
        val config = context.config ?: AssayOwnedFiles.write(context.output, "assay-osv-scanner.toml", "")
        args += listOf("--config", config.toAbsolutePath().toString())
        args += context.target.toAbsolutePath().toString()
        return ScannerCommand(
            executable = context.executable,
            arguments = args,
            workingDirectory = context.target,
            allowedExitCodes = setOf(0, 1),
            timeout = context.timeout,
        )
    }

    override fun normalize(raw: String, sourceRoot: Path): List<Finding> = Sarif.decode(scanner, raw, sourceRoot)
}

object MobSfAdapter {
    val scanner = Scanner.MOBSF
    val expectedVersion = ToolCatalog.MOBSF_VERSION
    val outputFormat = "json"

    fun normalize(raw: String, sourceRoot: Path): List<Finding> = MobSfNormalizer.decode(raw, sourceRoot)
}

interface CommandRunner {
    fun run(command: ScannerCommand): CommandResult
}

class JvmCommandRunner(private val maxCapturedBytes: Long = 4L * 1024 * 1024) : CommandRunner {
    override fun run(command: ScannerCommand): CommandResult {
        require(command.executable.isRegularFile()) { "scanner executable is unavailable" }
        val stdout = Files.createTempFile("assay-scanner-stdout", ".log")
        val stderr = Files.createTempFile("assay-scanner-stderr", ".log")
        val started = Instant.now()
        try {
            val processBuilder = ProcessBuilder(listOf(command.executable.toString()) + command.arguments)
                .directory(command.workingDirectory.toFile())
                .redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile())
            val env = processBuilder.environment()
            val path = env["PATH"].orEmpty()
            env.clear()
            if (path.isNotBlank()) env["PATH"] = path
            env["LANG"] = "C"
            env["LC_ALL"] = "C"
            env["NO_COLOR"] = "1"
            command.environment.forEach { (key, value) ->
                require(key.matches(Regex("[A-Z0-9_]+"))) { "unsafe environment key" }
                env[key] = value
            }
            val process = processBuilder.start()
            if (!process.waitFor(command.timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                process.waitFor(5, TimeUnit.SECONDS)
                error("scanner timed out after ${command.timeout}")
            }
            val stdoutText = readBounded(stdout)
            val stderrText = readBounded(stderr)
            return CommandResult(
                exitCode = process.exitValue(),
                stdout = Redaction.sanitize(stdoutText),
                stderr = Redaction.sanitize(stderrText),
                duration = Duration.between(started, Instant.now()),
            )
        } finally {
            Files.deleteIfExists(stdout)
            Files.deleteIfExists(stderr)
        }
    }

    private fun readBounded(path: Path): String {
        require(Files.size(path) <= maxCapturedBytes) { "scanner output exceeded capture limit" }
        return Files.readString(path)
    }
}

class ScannerOrchestrator(
    private val runner: CommandRunner,
    private val maxArtifactBytes: Long = 32L * 1024 * 1024,
) {
    fun execute(
        adapter: ExternalScannerAdapter,
        installation: ToolInstallation,
        target: Path,
        output: Path,
        config: Path? = null,
        offline: Boolean = true,
    ): ScannerOutcome {
        return try {
            val pin = installation.pin
            require(pin.scanner == adapter.scanner) { "scanner pin mismatch" }
            require(pin.version == adapter.expectedVersion) {
                "${adapter.scanner.wireName} version ${pin.version} is not the pinned ${adapter.expectedVersion}"
            }
            val targetPath = target.toAbsolutePath().normalize()
            val outputPath = output.toAbsolutePath().normalize()
            require(Files.isDirectory(targetPath)) { "scan target is unavailable" }
            val executablePath = installation.executable.toAbsolutePath().normalize().toRealPath()
            require(Files.isRegularFile(executablePath)) { "scanner executable is unavailable" }
            val executableDigest = Fingerprints.sha256(Files.readAllBytes(executablePath))
            require(executableDigest == pin.sha256) { "scanner executable digest mismatch" }
            val configPath = config?.toAbsolutePath()?.normalize()?.toRealPath()
            configPath?.let { require(Files.isRegularFile(it)) { "scanner config is unavailable" } }
            val configDigest = configPath?.let { Fingerprints.sha256(Files.readAllBytes(it)) }
                ?: Fingerprints.sha256(ByteArray(0))
            val versionResult = runner.run(adapter.versionCommand(executablePath, targetPath))
            if (!adapter.versionMatches(versionResult)) {
                return ScannerOutcome.Failed(
                    adapter.scanner,
                    "scanner reported a version other than pinned ${adapter.expectedVersion}",
                    versionResult.exitCode,
                )
            }
            Files.createDirectories(outputPath.parent)
            Files.deleteIfExists(outputPath)
            val command = adapter.command(
                ScannerCommandContext(
                    executable = executablePath,
                    target = targetPath,
                    output = outputPath,
                    config = configPath,
                    offline = offline,
                ),
            )
            val result = runner.run(command)
            if (result.exitCode !in command.allowedExitCodes) {
                val reason = adapter.failureReason(result.exitCode) ?: "scanner process failed (exit ${result.exitCode})"
                return ScannerOutcome.Failed(adapter.scanner, reason, result.exitCode)
            }
            if (!Files.isRegularFile(outputPath)) {
                return ScannerOutcome.Failed(adapter.scanner, "scanner produced no report", result.exitCode)
            }
            if (Files.size(outputPath) > maxArtifactBytes) {
                return ScannerOutcome.Failed(adapter.scanner, "scanner report exceeds size limit", result.exitCode)
            }
            val safeRaw = Redaction.sanitize(Files.readString(outputPath))
            if (Redaction.containsSecret(safeRaw)) {
                return ScannerOutcome.Failed(adapter.scanner, "scanner report contains an unredacted secret", result.exitCode)
            }
            replaceWithSanitizedReport(outputPath, safeRaw)
            val findings = adapter.normalize(safeRaw, targetPath, configPath)
            val artifact = ScannerArtifact(
                scanner = adapter.scanner,
                version = pin.version,
                executableDigest = executableDigest,
                configDigest = configDigest,
                exitCode = adapter.recordedExitCode(result.exitCode),
                format = adapter.outputFormat,
                content = safeRaw,
                findings = findings,
            )
            ScannerOutcome.Success(adapter.scanner, artifact)
        } catch (e: Exception) {
            ScannerOutcome.Failed(adapter.scanner, e.message ?: e::class.simpleName.orEmpty())
        }
    }

    /**
     * A second, read-only run of an already pinned scanner (same digest and version checks) that returns its sanitized
     * output, or null when it cannot run. Used for detail the first run's format leaves out; it never yields findings.
     */
    fun runAuxiliary(
        adapter: ExternalScannerAdapter,
        installation: ToolInstallation,
        arguments: List<String>,
        workingDirectory: Path,
        output: Path,
        allowedExitCodes: Set<Int> = setOf(0, 1),
    ): String? = runCatching {
        val pin = installation.pin
        require(pin.scanner == adapter.scanner && pin.version == adapter.expectedVersion) { "scanner pin mismatch" }
        val executablePath = installation.executable.toAbsolutePath().normalize().toRealPath()
        require(Fingerprints.sha256(Files.readAllBytes(executablePath)) == pin.sha256) { "scanner executable digest mismatch" }
        val outputPath = output.toAbsolutePath().normalize()
        Files.createDirectories(outputPath.parent)
        Files.deleteIfExists(outputPath)
        val result = runner.run(
            ScannerCommand(
                executable = executablePath,
                arguments = arguments,
                workingDirectory = workingDirectory,
                allowedExitCodes = allowedExitCodes,
                timeout = Duration.ofMinutes(5),
            ),
        )
        require(result.exitCode in allowedExitCodes) { "auxiliary run failed (exit ${result.exitCode})" }
        require(Files.isRegularFile(outputPath) && Files.size(outputPath) <= maxArtifactBytes) { "auxiliary run produced no usable output" }
        val safe = Redaction.sanitize(Files.readString(outputPath))
        require(!Redaction.containsSecret(safe)) { "auxiliary output contains an unredacted secret" }
        replaceWithSanitizedReport(outputPath, safe)
        safe
    }.getOrNull()

    private fun replaceWithSanitizedReport(output: Path, safeRaw: String) {
        val temp = Files.createTempFile(output.parent, output.fileName.toString(), ".redacted")
        try {
            Files.writeString(temp, safeRaw)
            runCatching {
                Files.move(
                    temp,
                    output,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            }.getOrElse {
                Files.move(temp, output, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}

object DeterministicSecretScanner {
    private val candidate = Regex(
        "(?i)(api[_-]?key|token|secret|password)\\s*[:=]\\s*['\"]?([A-Za-z0-9_\\-/.+=]{8,})",
    )

    fun scan(root: Path): List<Finding> {
        val findings = mutableListOf<Finding>()
        Files.walk(root).use { stream ->
            stream.filter { it.isRegularFile() }
                .filter { !it.toString().replace('\\', '/').contains("/.git/") }
                .filter { !it.fileName.toString().endsWith(".sarif") }
                .sorted()
                .forEach { file ->
                    Files.readAllLines(file).forEachIndexed { index, line ->
                        if (candidate.containsMatchIn(line)) {
                            val relative = Fingerprints.normalizePath(root.relativize(file).toString())
                            findings += Finding(
                                scanner = Scanner.GITLEAKS,
                                ruleId = "generic-hardcoded-secret",
                                message = "Potential hardcoded credential",
                                location = Location(relative, index + 1),
                                context = Redaction.sanitize(line),
                                level = SarifLevel.ERROR,
                                properties = mapOf("assay.fixtureScanner" to "true"),
                            )
                        }
                    }
                }
        }
        return Sarif.merge(findings)
    }
}
