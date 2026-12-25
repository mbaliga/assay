package dev.assay

import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Exit codes of `assay audit`. */
object AuditExit {
    const val COMPLETE = 0
    const val PARTIAL = 2
    const val FAILED = 3
}

/** Typed configuration error: the audit refuses to start rather than guess. */
class AuditConfigException(message: String) : IllegalArgumentException(message)

data class MobSfAuditInput(
    val image: String,
    val application: Path?,
    val baseUri: URI?,
    val apiKeyFile: Path?,
    val reportFile: Path?,
    /** Which APK MobSF scans: release or debug (null: not stated). Recorded on every MobSF finding. */
    val apkVariant: String? = null,
    /** Other APKs of that build (another module or flavour) that MobSF did not scan, by path. */
    val apksNotScanned: List<String> = emptyList(),
)

data class AuditConfig(
    val repo: Path,
    val commit: String,
    val sourceRepo: String,
    val gitRemoteUrl: String,
    val outputBranch: String,
    val toolLock: Path,
    val toolPaths: Map<Scanner, Path>,
    val scanners: Set<Scanner>,
    val workDir: Path,
    val semgrepConfig: Path? = null,
    val gitleaksConfig: Path? = null,
    val online: Boolean = false,
    val mobSf: MobSfAuditInput? = null,
    val ai: String = "off",
    val push: Boolean = false,
    val remoteName: String = "origin",
    val internalBranch: String = "assay/audit",
    val fonebrewProjectHint: String? = null,
    /** TSV written by the workflow's Gradle lockfile step (rules/gradle/assay-lockfiles.init.gradle). */
    val gradleLockReport: Path? = null,
    /** Why the workflow did not run the target's build (no APK, no resolved lockfiles); null when it ran or was not asked for. */
    val targetNotBuilt: String? = null,
    /** The folder of the Gradle build, relative to the repository; null: the root, or android/ (see ReleaseCheck.gradleRoot). */
    val gradleDir: String? = null,
)

data class AuditResult(
    val exitCode: Int,
    val completeness: AssayCompletenessV1,
    val explanation: String?,
    val runId: String,
    val outcomes: List<ScannerOutcome>,
    val findingCount: Int,
    val outputRoot: Path,
    val internalBusRoot: Path?,
    val pushedOutputCommit: String?,
    val pushedInternalCommit: String?,
    val aiPass: dev.assay.ai.AiPassResult? = null,
    val acceptedRisk: dev.assay.risk.RiskSummary? = null,
    /** Dependency or build coverage that was missing although the scanner ran (each makes the audit PARTIAL). */
    val coverageGaps: List<String> = emptyList(),
)

/**
 * `assay audit`: scanners -> fail-closed bundle -> internal bus -> ratified `.assay/` tree -> push.
 *
 * Findings come only from [ScannerOutcome]s produced by the four deterministic scanners. Nothing
 * in this file constructs a [Finding].
 */
class AuditRunner(
    private val commandRunner: CommandRunner = JvmCommandRunner(),
    private val clock: () -> Instant = { Instant.now() },
    /** Resolves `--ai`. Null means off. Overridable so tests never touch the network or the environment. */
    private val aiResolver: (String) -> dev.assay.ai.ModelProvider? = { spec -> dev.assay.ai.AiConfig.resolve(spec, System.getenv()) },
) {
    fun run(config: AuditConfig): AuditResult {
        validate(config)
        val startedAt = clock()
        val runId = BusWriter.runIdFor(startedAt, config.commit)
        val cliScanners = config.scanners - Scanner.MOBSF
        val lock = if (cliScanners.isEmpty()) null else ToolLock.parse(Files.readString(config.toolLock), cliScanners)

        val work = config.workDir.toAbsolutePath().normalize()
        Files.createDirectories(work)
        val rawDir = work.resolve("raw").also { Files.createDirectories(it) }
        val outputRoot = work.resolve("output")
        val busRoot = work.resolve("bus")
        require(!Files.exists(outputRoot) && !Files.exists(busRoot)) { "work directory already holds an audit" }

        val orchestrator = ScannerOrchestrator(commandRunner)
        val rawOutcomes = config.scanners.sortedBy { it.wireName }.map { scanner ->
            when (scanner) {
                Scanner.MOBSF -> runMobSf(config)
                else -> {
                    val adapter = adapterFor(scanner)
                    val tool = config.toolPaths[scanner]
                        ?: return@map ScannerOutcome.Unavailable(scanner, "no executable configured")
                    orchestrator.execute(
                        adapter = adapter,
                        installation = ToolInstallation(requireNotNull(lock).require(scanner), tool),
                        target = config.repo,
                        output = rawDir.resolve("${scanner.wireName}.sarif"),
                        config = when (scanner) {
                            Scanner.SEMGREP -> config.semgrepConfig
                            Scanner.GITLEAKS -> config.gitleaksConfig
                            else -> null
                        },
                        offline = !config.online,
                    )
                }
            }
        }

        val outcomes = annotateForRelease(rawOutcomes, config, lock, orchestrator, rawDir)
        val successes = outcomes.filterIsInstance<ScannerOutcome.Success>()
        val problems = outcomes.filter { it !is ScannerOutcome.Success }
        // A scanner that ran but could not see part of what ships (Gradle dependencies without a lockfile) is a gap:
        // the run is PARTIAL, never COMPLETE, and the explanation says what was not checked.
        val coverageGaps = listOfNotNull(config.targetNotBuilt?.let {
            "build: the target was not built because $it, so its APK and resolved dependencies were not checked " +
                "(build on GitHub's runners, or on a self-hosted runner that takes one job, with ephemeral_runner: true)"
        }) + (if (successes.any { it.scanner == Scanner.OSV }) {
            val repo = config.repo.toAbsolutePath().normalize()
            ReleaseCheck.gradleGaps(ReleaseCheck.gradleRoot(repo, config.gradleDir), config.gradleLockReport).map { "osv: $it" }
        } else {
            emptyList()
        }) + (if (successes.any { it.scanner == Scanner.MOBSF }) {
            // What ships is the release build. A debug APK (or one whose build was not stated) says nothing about it,
            // so the run is PARTIAL and the release check reads Not checked, never Ready.
            listOfNotNull(
                ReleaseCheck.apkGap(config.mobSf?.apkVariant)?.let { "mobsf: $it" },
                ReleaseCheck.mobSfCodeGap(successes.first { it.scanner == Scanner.MOBSF }.artifact.content)?.let { "mobsf: $it" },
                ReleaseCheck.otherApksGap(config.mobSf?.apksNotScanned.orEmpty())?.let { "mobsf: $it" },
            )
        } else {
            emptyList()
        }) + (if (successes.any { it.scanner == Scanner.SEMGREP }) {
            val raw = rawDir.resolve("${Scanner.SEMGREP.wireName}.sarif").let { if (Files.isRegularFile(it)) runCatching { Files.readString(it) }.getOrNull() else null }
            listOfNotNull(ReleaseCheck.semgrepGap(raw, config.repo)?.let { "semgrep: $it" })
        } else {
            emptyList()
        }) + (if (successes.any { it.scanner == Scanner.GITLEAKS }) {
            listOfNotNull(ReleaseCheck.gitleaksIgnoreGap(config.repo)?.let { "gitleaks: $it" })
        } else {
            emptyList()
        })
        val completeness = when {
            successes.isEmpty() -> AssayCompletenessV1.FAILED
            problems.isNotEmpty() || coverageGaps.isNotEmpty() -> AssayCompletenessV1.PARTIAL
            else -> AssayCompletenessV1.COMPLETE
        }
        val explanation = if (problems.isEmpty() && coverageGaps.isEmpty()) null else (problems.map { outcome ->
            val reason = when (outcome) {
                is ScannerOutcome.Failed -> "failed: ${outcome.reason}"
                is ScannerOutcome.Unavailable -> "unavailable: ${outcome.reason}"
                is ScannerOutcome.Success -> ""
            }
            "${outcome.scanner.wireName} $reason"
        } + coverageGaps).joinToString("; ").let { Redaction.sanitize(it) }

        val bundle: ScanBundle? = if (successes.isEmpty()) null else {
            ScanPipeline.bundle(
                sourceRepo = config.sourceRepo,
                sourceCommit = config.commit,
                outcomes = successes,
                requiredScanners = successes.map { it.scanner }.toSet(),
            ).getOrThrow()
        }
        val findings = bundle?.findings.orEmpty()
        require(findings.none { it.properties["assay.fixtureScanner"] == "true" }) {
            "fixture scanner output is rejected by audit"
        }

        // The internal trust-engine bus is fail-closed: it only records fully complete runs.
        val internalBus = if (completeness == AssayCompletenessV1.COMPLETE && bundle != null) {
            BusWriter(busRoot).publish(bundle, startedAt)
            busRoot
        } else {
            null
        }

        val finishedAt = clock()
        AssayOutputWriterV1(outputRoot).write(
            runId = runId,
            projectRef = AssayProjectRefV1(config.gitRemoteUrl, config.fonebrewProjectHint),
            sourceCommit = config.commit,
            assayCommitPlaceholder = AssayOutputWriterV1.ASSAY_COMMIT_PLACEHOLDER,
            tool = AssayToolRefV1("assay", TOOL_VERSION),
            startedAt = startedAt,
            finishedAt = if (finishedAt < startedAt) startedAt else finishedAt,
            findings = findings,
            completeness = completeness,
            explanation = explanation,
        )

        // Optional AI pass: explanations for the worst findings, written next to the evidence. It runs after
        // the ratified tree is written, can only add files under evidence/, and never changes completeness.
        val aiPass = runAiPass(config, outputRoot, runId, findings)
        val acceptedRisk = writeAcceptedRisk(config, outputRoot, runId, findings, finishedAt)
        Files.writeString(outputRoot.resolve(".assay/runs/$runId/${ScannerCoverage.FILE}"), ScannerCoverage.encode(outcomes))

        var outputCommit: String? = null
        var internalCommit: String? = null
        if (config.push) {
            val outputPublisher = GitBusPublisher(config.repo, config.outputBranch)
            outputCommit = outputPublisher.publishV1(
                busRoot = outputRoot,
                remote = config.remoteName,
                expectedRemoteCommit = outputPublisher.observedRemoteHead(config.remoteName),
                indexRelativePath = ".assay/assay-index.v1.json",
                assayCommitPlaceholder = AssayOutputWriterV1.ASSAY_COMMIT_PLACEHOLDER,
                commitMessage = "Assay output $runId ${config.commit}",
            )
            if (internalBus != null) {
                val internalPublisher = GitBusPublisher(config.repo, config.internalBranch)
                internalCommit = internalPublisher.publish(
                    busRoot = internalBus,
                    remote = config.remoteName,
                    expectedRemoteCommit = internalPublisher.observedRemoteHead(config.remoteName),
                    expectedSourceCommit = config.commit,
                )
            }
        }

        val exit = when (completeness) {
            AssayCompletenessV1.COMPLETE -> AuditExit.COMPLETE
            AssayCompletenessV1.PARTIAL -> AuditExit.PARTIAL
            AssayCompletenessV1.FAILED -> AuditExit.FAILED
        }
        return AuditResult(
            exitCode = exit,
            completeness = completeness,
            explanation = explanation,
            runId = runId,
            outcomes = outcomes,
            findingCount = findings.size,
            outputRoot = outputRoot,
            internalBusRoot = internalBus,
            pushedOutputCommit = outputCommit,
            pushedInternalCommit = internalCommit,
            aiPass = aiPass,
            acceptedRisk = acceptedRisk,
            coverageGaps = coverageGaps,
        )
    }

    /**
     * Release-check annotations on successful outcomes (see [ReleaseCheck]). Properties only: the findings, their
     * locations and fingerprints are the scanners' own.
     */
    private fun annotateForRelease(
        outcomes: List<ScannerOutcome>,
        config: AuditConfig,
        lock: ToolLock?,
        orchestrator: ScannerOrchestrator,
        rawDir: Path,
    ): List<ScannerOutcome> = outcomes.map { outcome ->
        if (outcome !is ScannerOutcome.Success) return@map outcome
        val findings = outcome.artifact.findings
        val annotated = when (outcome.scanner) {
            Scanner.MOBSF -> ReleaseCheck.annotateApkVariant(findings, config.mobSf?.apkVariant)
            Scanner.OSV -> {
                val repo = config.repo.toAbsolutePath().normalize()
                val lockfiles = ReleaseCheck.lockfilesNeedingAdvisories(findings, repo)
                if (lockfiles.isEmpty()) {
                    ReleaseCheck.annotateBuildToolMetadata(findings)
                } else {
                    val tool = config.toolPaths[Scanner.OSV]
                    val installation = if (tool != null && lock != null) ToolInstallation(lock.require(Scanner.OSV), tool) else null
                    val details = lockfiles.withIndex().associate { (i, rel) ->
                        rel to installation?.let {
                            val out = rawDir.resolve("osv-advisories-$i.json")
                            val args = mutableListOf(
                                "scan", "source", "--no-ignore", "--lockfile", repo.resolve(rel).toString(),
                                "--format", "json", "--output-file", out.toAbsolutePath().toString(), "--verbosity", "error",
                            )
                            if (!config.online) args += "--offline"
                            orchestrator.runAuxiliary(OsvAdapter, it, args, repo, out)
                        }
                    }
                    ReleaseCheck.annotateBuildToolMetadata(ReleaseCheck.annotateNonRegistryPackages(findings, repo, details))
                }
            }
            else -> findings
        }
        if (annotated == findings) outcome else ScannerOutcome.Success(outcome.scanner, outcome.artifact.copy(findings = annotated))
    }

    /**
     * Evaluates the scanned repository's accepted-risk file and publishes the result beside the run's evidence. It
     * never changes a finding: a missing, malformed or expired file simply means every finding is open.
     */
    private fun writeAcceptedRisk(
        config: AuditConfig,
        outputRoot: Path,
        runId: String,
        findings: List<Finding>,
        at: Instant,
    ): dev.assay.risk.RiskSummary? {
        val today = at.atZone(java.time.ZoneOffset.UTC).toLocalDate()
        val source = dev.assay.risk.AcceptedRisk.load(config.repo)
        if (source == dev.assay.risk.AcceptedRiskSource.Missing) return null
        val evaluation = (source as? dev.assay.risk.AcceptedRiskSource.Loaded)?.let { dev.assay.risk.AcceptedRisk.evaluate(it.entries, findings, today) }
        val runDir = outputRoot.resolve(".assay/runs/$runId")
        Files.writeString(runDir.resolve("accepted-risk.v1.json"), dev.assay.risk.AcceptedRisk.report(source, evaluation, today))
        return dev.assay.risk.RiskSummary(
            accepted = evaluation?.accepted?.size ?: 0,
            expired = evaluation?.expired?.size ?: 0,
            unmatched = evaluation?.unmatched?.size ?: 0,
            refused = evaluation?.refused?.size ?: 0,
            error = (source as? dev.assay.risk.AcceptedRiskSource.Invalid)?.reason,
        )
    }

    private fun runAiPass(config: AuditConfig, outputRoot: Path, runId: String, findings: List<Finding>): dev.assay.ai.AiPassResult? {
        if (config.ai == "off" || findings.isEmpty()) return null
        return try {
            val provider = aiResolver(config.ai) ?: return null
            dev.assay.ai.AiPass.run(
                dev.assay.ai.AiAssistant(provider), findings, outputRoot.resolve(".assay/runs/$runId/evidence"),
            )
        } catch (e: dev.assay.ai.AiException) {
            // A missing key or an unreachable model is reported, never fatal: AI is not on the critical path.
            System.err.println("ai pass skipped: ${Redaction.sanitize(e.message.orEmpty())}")
            null
        }
    }

    private fun runMobSf(config: AuditConfig): ScannerOutcome {
        val input = config.mobSf
            ?: return ScannerOutcome.Unavailable(Scanner.MOBSF, "no --apk or MobSF report supplied")
        return try {
            val pin = MobSfContainerPin(ToolCatalog.MOBSF_VERSION, input.image)
            when {
                input.baseUri != null -> {
                    val application = requireNotNull(input.application) { "MobSF live analysis needs --apk" }
                    val keyFile = requireNotNull(input.apiKeyFile) { "MobSF live analysis needs --mobsf-api-key-file" }
                    val artifact = MobSfApiClient(MobSfApiConfig(input.baseUri, readSecret(keyFile)))
                        .analyze(application, config.repo, pin)
                    ScannerOutcome.Success(Scanner.MOBSF, artifact)
                }
                input.reportFile != null -> {
                    val report = Files.readString(input.reportFile)
                    ScanPipeline.mobSfOutcome(
                        report = report,
                        sourceRoot = config.repo,
                        pin = ToolPin(Scanner.MOBSF, pin.version, pin.imageDigest),
                        configDigest = Fingerprints.sha256("mobsf-report-file|${pin.version}".toByteArray()),
                        reportedVersion = pin.version,
                    )
                }
                else -> ScannerOutcome.Unavailable(Scanner.MOBSF, "no MobSF endpoint or report supplied")
            }
        } catch (e: Exception) {
            ScannerOutcome.Failed(Scanner.MOBSF, Redaction.sanitize(e.message ?: e::class.simpleName.orEmpty()))
        }
    }

    private fun readSecret(path: Path): String {
        val absolute = path.toAbsolutePath().normalize()
        require(Files.isRegularFile(absolute, LinkOption.NOFOLLOW_LINKS)) { "MobSF API key file is not a regular file" }
        return Files.readString(absolute).trim()
    }

    private fun adapterFor(scanner: Scanner): ExternalScannerAdapter = when (scanner) {
        Scanner.GITLEAKS -> GitleaksAdapter
        Scanner.SEMGREP -> SemgrepAdapter
        Scanner.OSV -> OsvAdapter
        Scanner.MOBSF -> error("MobSF is not a local CLI adapter")
    }

    private fun validate(config: AuditConfig) {
        if (!dev.assay.ai.AiConfig.isValidSpec(config.ai)) {
            throw AuditConfigException("--ai ${config.ai} is not valid: use off, fake, asom or cloud:<provider>")
        }
        if (config.scanners.isEmpty()) throw AuditConfigException("at least one scanner is required")
        if (!config.commit.matches(Regex("[0-9a-f]{40}"))) throw AuditConfigException("--commit must be a full SHA-1")
        if (config.sourceRepo.isBlank()) throw AuditConfigException("source repo is blank")
        if (config.gitRemoteUrl.isBlank()) throw AuditConfigException("--remote is blank")
        val repo = config.repo.toAbsolutePath().normalize()
        if (!Files.isDirectory(repo, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(repo)) {
            throw AuditConfigException("--repo must be a real directory")
        }
        val head = git(repo, "rev-parse", "HEAD") ?: throw AuditConfigException("--repo is not a Git worktree")
        if (head != config.commit) {
            throw AuditConfigException("--commit ${config.commit} does not match repository HEAD $head")
        }
        if (config.workDir.toAbsolutePath().normalize().startsWith(repo)) {
            throw AuditConfigException("work directory must not be inside the scanned repository")
        }
    }

    private fun git(repo: Path, vararg args: String): String? = runCatching {
        val process = ProcessBuilder(listOf("git", "-C", repo.toString()) + args)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.use { it.readAllBytes() }.toString(Charsets.UTF_8).trim()
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            null
        } else if (process.exitValue() == 0) output else null
    }.getOrNull()

    companion object {
        // The engine's own version, published as tool.version in every index. The console reads it and treats a
        // result from an engine older than the one it was built for as Not checked (strict review round 2, M6).
        // Raise it whenever what the engine checks changes.
        const val TOOL_VERSION = "1.16.0"
    }
}

object AuditCli {
    private const val COMMAND = "audit"

    fun handles(command: String?): Boolean = command == COMMAND

    /** Returns the process exit code: 0 complete, 2 partial, 3 failed. */
    fun run(args: Array<String>): Int {
        return try {
            val config = parse(Options(args.drop(1)))
            val result = AuditRunner().run(config)
            println("audit ${result.runId}: ${result.completeness} (${result.findingCount} finding(s))")
            result.outcomes.forEach { outcome ->
                val state = when (outcome) {
                    is ScannerOutcome.Success -> "ok"
                    is ScannerOutcome.Failed -> "failed: ${outcome.reason}"
                    is ScannerOutcome.Unavailable -> "unavailable: ${outcome.reason}"
                }
                println("  ${outcome.scanner.wireName}: $state")
            }
            config.mobSf?.apkVariant?.let { println("apk scanned by mobsf: $it build") }
            result.outcomes.filterIsInstance<ScannerOutcome.Success>().firstOrNull { it.scanner == Scanner.MOBSF }?.let {
                println("  mobsf report: ${ReleaseCheck.mobSfShape(it.artifact.content)}")
                ReleaseCheck.mobSfLogLines(it.artifact.content).forEach { line -> println("  mobsf log: $line") }
                ReleaseCheck.mobSfManifestLines(it.artifact.content).forEach { line -> println("  mobsf manifest: $line") }
            }
            config.workDir.toAbsolutePath().normalize().resolve("raw/${Scanner.SEMGREP.wireName}.sarif").takeIf { Files.isRegularFile(it) }?.let { raw ->
                ReleaseCheck.semgrepParseErrors(Files.readString(raw), config.repo).forEach { println("  semgrep could not parse: $it") }
            }
            result.coverageGaps.forEach { println("  not checked: $it") }
            result.explanation?.let { println("explanation: $it") }
            println("output: ${result.outputRoot}")
            result.pushedOutputCommit?.let { println("pushed output branch ${config.outputBranch}: $it") }
            result.pushedInternalCommit?.let { println("pushed internal bus ${config.internalBranch}: $it") }
            result.acceptedRisk?.let {
                println(
                    "accepted risk: ${it.accepted} accepted, ${it.expired} expired, ${it.unmatched} unmatched, ${it.refused} refused" +
                        (it.error?.let { reason -> " (file ignored: $reason)" } ?: ""),
                )
            }
            result.aiPass?.let { println("ai pass (${it.provenance.label()}): ${it.written} explanation(s) written, ${it.refused} refused, ${it.failed} failed") }
            result.exitCode
        } catch (e: Exception) {
            System.err.println("audit failed: ${Redaction.sanitize(e.message ?: e::class.simpleName.orEmpty())}")
            AuditExit.FAILED
        }
    }

    internal fun parse(options: Options): AuditConfig {
        val scannerNames = options.optional("--scanners")
        val apk = options.optional("--apk")?.let(Path::of)
        val mobSfReport = options.optional("--mobsf-report")?.let(Path::of)
        val mobSfBase = options.optional("--mobsf-base-uri")?.let(URI::create)
        val scanners = if (scannerNames != null) {
            scannerNames.split(',').map { Scanner.fromWireName(it.trim()) }.toSet()
        } else {
            setOf(Scanner.GITLEAKS, Scanner.SEMGREP, Scanner.OSV) +
                (if (apk != null || mobSfReport != null) setOf(Scanner.MOBSF) else emptySet())
        }
        val tools = options.optional("--tools")?.let(Path::of)
        fun tool(option: String, default: String): Path? =
            options.optional(option)?.let(Path::of) ?: tools?.resolve(default)
        val remoteUrl = options.required("--remote")
        return AuditConfig(
            repo = Path.of(options.required("--repo")),
            commit = options.required("--commit"),
            sourceRepo = options.optional("--source-repo") ?: slugFrom(remoteUrl),
            gitRemoteUrl = remoteUrl,
            outputBranch = options.required("--output-branch"),
            toolLock = Path.of(options.required("--tool-lock")),
            toolPaths = listOfNotNull(
                tool("--gitleaks", "gitleaks")?.let { Scanner.GITLEAKS to it },
                tool("--semgrep", "semgrep")?.let { Scanner.SEMGREP to it },
                tool("--osv", "osv-scanner")?.let { Scanner.OSV to it },
            ).toMap(),
            scanners = scanners,
            workDir = options.optional("--work-dir")?.let(Path::of) ?: Files.createTempDirectory("assay-audit-"),
            semgrepConfig = options.optional("--semgrep-config")?.let(Path::of),
            gitleaksConfig = options.optional("--gitleaks-config")?.let(Path::of),
            online = options.flag("--online"),
            mobSf = if (apk != null || mobSfReport != null || mobSfBase != null) {
                MobSfAuditInput(
                    image = options.required("--mobsf-image"),
                    application = apk,
                    baseUri = mobSfBase,
                    apiKeyFile = options.optional("--mobsf-api-key-file")?.let(Path::of),
                    reportFile = mobSfReport,
                    apkVariant = options.optional("--apk-variant")?.also {
                        if (it !in ReleaseCheck.APK_VARIANTS) throw AuditConfigException("--apk-variant must be release or debug")
                    },
                    apksNotScanned = options.optional("--apk-not-scanned").orEmpty().split(',').map(String::trim).filter(String::isNotEmpty),
                )
            } else {
                null
            },
            ai = options.optional("--ai") ?: "off",
            push = options.flag("--push"),
            remoteName = options.optional("--remote-name") ?: "origin",
            fonebrewProjectHint = options.optional("--fonebrew-project-hint"),
            gradleLockReport = options.optional("--gradle-lock-report")?.let(Path::of),
            gradleDir = options.optional("--gradle-dir")?.takeIf { it.isNotBlank() && it != "." }?.also {
                if (!it.matches(Regex("[A-Za-z0-9._/-]{1,200}")) || it.split('/').any { part -> part == ".." } || it.startsWith("/")) {
                    throw AuditConfigException("--gradle-dir takes a folder inside the repository")
                }
            },
            targetNotBuilt = options.optional("--target-not-built")?.also {
                if (!it.matches(Regex("[A-Za-z0-9 ,.'()-]{1,200}"))) throw AuditConfigException("--target-not-built takes a short plain reason")
            },
        )
    }

    private fun slugFrom(remote: String): String {
        val parts = remote.removeSuffix(".git").trimEnd('/').split('/', ':').filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[parts.size - 2]}/${parts.last()}" else remote
    }

    internal class Options(args: List<String>) {
        private val values = linkedMapOf<String, String?>()

        init {
            var index = 0
            while (index < args.size) {
                val name = args[index]
                require(name.startsWith("--")) { "unexpected argument '$name'" }
                require(name !in values) { "duplicate option $name" }
                val isFlag = name in FLAGS
                if (isFlag) {
                    values[name] = null
                    index += 1
                } else {
                    require(index + 1 < args.size && !args[index + 1].startsWith("--")) { "missing value for $name" }
                    values[name] = args[index + 1]
                    index += 2
                }
            }
        }

        fun required(name: String): String = values[name] ?: error("missing $name")
        fun optional(name: String): String? = values[name]
        fun flag(name: String): Boolean = name in values

        private companion object {
            val FLAGS = setOf("--online", "--push")
        }
    }
}
