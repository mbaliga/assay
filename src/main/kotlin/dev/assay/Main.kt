package dev.assay

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories

fun main(args: Array<String>) {
    if (CandidateCli.handles(args.firstOrNull())) {
        CandidateCli.run(args)
        return
    }
    if (CandidateBranchCli.handles(args.firstOrNull())) {
        CandidateBranchCli.run(args)
        return
    }
    if (RemoteBusCli.handles(args.firstOrNull())) {
        RemoteBusCli.run(args)
        return
    }
    if (AssayOutputCli.handles(args.firstOrNull())) {
        AssayOutputCli.run(args)
        return
    }
    if (MobSfExecutionCli.handles(args.firstOrNull())) {
        MobSfExecutionCli.run(args)
        return
    }
    if (IntegrationCli.handles(args.firstOrNull())) {
        IntegrationCli.run(args)
        return
    }
    if (RunnerPreflightCli.handles(args.firstOrNull())) {
        RunnerPreflightCli.run(args)
        return
    }
    if (dev.assay.ai.AiCli.handles(args.firstOrNull())) {
        dev.assay.ai.AiCli.run(args)
        return
    }
    if (dev.assay.prove.ProveRecordCli.handles(args.firstOrNull())) {
        dev.assay.prove.ProveRecordCli.run(args)
        return
    }
    if (InitActionsCli.handles(args.firstOrNull())) {
        InitActionsCli.run(args)
        return
    }
    if (AuditCli.handles(args.firstOrNull())) {
        val code = AuditCli.run(args)
        if (code != 0) kotlin.system.exitProcess(code)
        return
    }
    when (args.firstOrNull()) {
        "fixture-scan" -> scanFixture(args)
        "normalize" -> normalize(args)
        "merge" -> merge(args)
        "verify-bus" -> verifyBus(args)
        "print-command" -> printCommand(args)
        "run-scanner" -> runScanner(args)
        "verify-tool-lock" -> verifyToolLock(args)
        "fixture" -> createFixture(args)
        null, "help", "--help", "-h" -> usage()
        else -> error("unknown command '${args.first()}'")
    }
}

private fun scanFixture(args: Array<String>) {
    val repo = Path.of(required(args, "--repo"))
    val bus = Path.of(required(args, "--bus"))
    val sourceRepo = required(args, "--source-repo")
    val sourceCommit = required(args, "--source-commit")
    val findings = DeterministicSecretScanner.scan(repo)
    val record = BusWriter(bus).publish(sourceRepo, sourceCommit, findings, Instant.now())
    println("published ${record.runId}: ${findings.size} finding(s)")
}

private fun normalize(args: Array<String>) {
    val scanner = Scanner.fromWireName(required(args, "--scanner"))
    val input = Path.of(required(args, "--input"))
    val root = Path.of(required(args, "--root"))
    val output = Path.of(required(args, "--output"))
    val raw = Files.readString(input)
    val findings = when (scanner) {
        Scanner.GITLEAKS -> GitleaksAdapter.normalize(Redaction.sanitize(raw), root)
        Scanner.SEMGREP -> SemgrepAdapter.normalize(Redaction.sanitize(raw), root)
        Scanner.OSV -> OsvAdapter.normalize(Redaction.sanitize(raw), root)
        Scanner.MOBSF -> MobSfAdapter.normalize(Redaction.sanitize(raw), root)
    }
    Files.createDirectories(output.toAbsolutePath().parent)
    Files.writeString(output, Sarif.encode(findings))
    println("normalized ${findings.size} ${scanner.wireName} finding(s)")
}

private fun merge(args: Array<String>) {
    val root = Path.of(required(args, "--root"))
    val output = Path.of(required(args, "--output"))
    val inputs = values(args, "--input")
    require(inputs.isNotEmpty()) { "at least one --input scanner=path is required" }
    val findings = inputs.flatMap { input ->
        val parts = input.split('=', limit = 2)
        require(parts.size == 2) { "invalid --input '$input'; expected scanner=path" }
        val scanner = Scanner.fromWireName(parts[0])
        val raw = Redaction.sanitize(Files.readString(Path.of(parts[1])))
        when (scanner) {
            Scanner.GITLEAKS -> GitleaksAdapter.normalize(raw, root)
            Scanner.SEMGREP -> SemgrepAdapter.normalize(raw, root)
            Scanner.OSV -> OsvAdapter.normalize(raw, root)
            Scanner.MOBSF -> MobSfAdapter.normalize(raw, root)
        }
    }
    val merged = Sarif.merge(findings)
    Files.createDirectories(output.toAbsolutePath().parent)
    Files.writeString(output, Sarif.encode(merged))
    println("merged ${merged.size} canonical finding(s)")
}

private fun verifyBus(args: Array<String>) {
    val expected = optional(args, "--expected-source-commit")
    val state = BusReader(Path.of(required(args, "--bus"))).read(expected)
    println(state)
    if (state !is BusState.Ready) error("bus is not ready")
}

private fun printCommand(args: Array<String>) {
    val scanner = Scanner.fromWireName(required(args, "--scanner"))
    require(scanner != Scanner.MOBSF) { "MobSF is an HTTP/container report source, not a local CLI adapter" }
    val context = ScannerCommandContext(
        executable = Path.of(required(args, "--tool")),
        target = Path.of(required(args, "--target")),
        output = Path.of(required(args, "--output")),
        config = optional(args, "--config")?.let(Path::of),
        offline = !hasFlag(args, "--online"),
    )
    val command = when (scanner) {
        Scanner.GITLEAKS -> GitleaksAdapter.command(context)
        Scanner.SEMGREP -> SemgrepAdapter.command(context)
        Scanner.OSV -> OsvAdapter.command(context)
        Scanner.MOBSF -> error("unreachable")
    }
    println((listOf(command.executable.toString()) + command.arguments).joinToString(" ") { shellQuote(it) })
}

private fun runScanner(args: Array<String>) {
    val scanner = Scanner.fromWireName(required(args, "--scanner"))
    require(scanner != Scanner.MOBSF) { "MobSF reports are ingested through the HTTP/container adapter" }
    val lock = ToolLock.parse(
        Files.readString(Path.of(required(args, "--tool-lock"))),
        requiredScanners = setOf(scanner),
    )
    val installation = ToolInstallation(lock.require(scanner), Path.of(required(args, "--tool")))
    val target = Path.of(required(args, "--target"))
    val rawOutput = Path.of(required(args, "--raw-output"))
    val canonicalOutput = Path.of(required(args, "--canonical-output"))
    val config = optional(args, "--config")?.let(Path::of)
    val adapter = when (scanner) {
        Scanner.GITLEAKS -> GitleaksAdapter
        Scanner.SEMGREP -> SemgrepAdapter
        Scanner.OSV -> OsvAdapter
        Scanner.MOBSF -> error("unreachable")
    }
    when (
        val outcome = ScannerOrchestrator(JvmCommandRunner()).execute(
            adapter = adapter,
            installation = installation,
            target = target,
            output = rawOutput,
            config = config,
            offline = !hasFlag(args, "--online"),
        )
    ) {
        is ScannerOutcome.Success -> {
            Files.createDirectories(canonicalOutput.toAbsolutePath().parent)
            Files.writeString(canonicalOutput, Sarif.encode(outcome.artifact.findings))
            println("${scanner.wireName}: ${outcome.artifact.findings.size} finding(s)")
        }
        is ScannerOutcome.Unavailable -> error("${scanner.wireName} unavailable: ${outcome.reason}")
        is ScannerOutcome.Failed -> error("${scanner.wireName} failed: ${outcome.reason}")
    }
}

private fun verifyToolLock(args: Array<String>) {
    val lock = ToolLock.parse(Files.readString(Path.of(required(args, "--file"))))
    Scanner.entries.forEach { scanner ->
        val pin = lock.require(scanner)
        println("${scanner.wireName} ${pin.version} ${pin.sha256}")
    }
}

private fun createFixture(args: Array<String>) {
    val root = Path.of(required(args, "--root")).createDirectories()
    root.resolve("app.properties").toFile().writeText("api_key=FAKE_CREDENTIAL_FOR_ASSAY_TEST_ONLY\n")
    println(root)
}

private fun usage() {
    println("Assay v1.1.0")
    println("commands:")
    println("  audit --repo PATH --commit SHA --output-branch NAME --remote URL --tool-lock FILE --tools DIR [--scanners gitleaks,semgrep,osv,mobsf] [--semgrep-config FILE] [--apk FILE] [--online] [--ai off] [--push]   (exit 0 complete, 2 partial, 3 failed)")
    println("  triage|explain --assay-dir DIR --ai SPEC [--finding FP | --max N]   (advisory AI evidence for existing findings)")
    println("  propose --repo PATH --assay-dir DIR --store PATH --source-repo SLUG --finding FP --ai SPEC [--test-kind REGRESSION|EXPLOIT_POC]")
    println("  proving-refresh --assay-dir DIR --store PATH   (regenerates proving-tests.v1.json from real candidates)")
    println("  publish-assay-tree --repo PATH --branch NAME --tree DIR --expected-remote SHA|absent|auto [--remote NAME] [--message TEXT]")
    println("  prove-record --store PATH --candidate ID --runner plain-jvm|python --test-file FILE --after-ref SHA --before-exit N --before-output FILE (x2+) --after-exit N --after-output FILE (x2+) --replay-before SARIF --replay-after SARIF --scanner-config-digest SHA --toolchain TEXT --output FILE")
    println("  init-actions --repo PATH [--assay-ref REF] [--force]   (writes .github/workflows/assay.yml)")
    println("  fixture-scan --repo PATH --bus PATH --source-repo SLUG --source-commit SHA")
    println("  normalize --scanner NAME --input FILE --root PATH --output FILE")
    println("  merge --root PATH --input scanner=FILE [--input scanner=FILE...] --output FILE")
    println("  verify-bus --bus PATH [--expected-source-commit SHA]")
    println("  publish-bus-git --repo PATH --bus PATH --source-commit SHA --expected-remote SHA|absent [--remote NAME]")
    println("  publish-output-git --repo PATH --branch NAME --run-id ID --git-remote URL --source-commit SHA --tool-name NAME --tool-version VERSION --started-at INSTANT --finished-at INSTANT --findings-sarif FILE --expected-remote SHA|absent [--remote NAME] [--fonebrew-project-hint HINT] [--completeness COMPLETE|PARTIAL|FAILED] [--explanation TEXT] [--proving-test testId|targetFindingRef|testKind|sourcePath|status|lastRunAtUtcOrNull]...")
    println("  print-command --scanner NAME --tool PATH --target PATH --output FILE [--config FILE] [--online]")
    println("  run-scanner --scanner NAME --tool PATH --tool-lock FILE --target PATH --raw-output FILE --canonical-output FILE [--config FILE] [--online]")
    println("  run-mobsf --base-uri URI --api-key-file FILE --application FILE --source-root PATH --version VERSION --image IMAGE@sha256:DIGEST --raw-output FILE --canonical-output FILE")
    println("  print-mobsf-container-command --runtime FILE --state PATH --version VERSION --image IMAGE@sha256:DIGEST [--port PORT] [--name NAME]")
    println("  console-snapshot [--bus PATH] [--candidates PATH] [--expected-source-commit SHA] [--output FILE]")
    println("  orrery-status [--bus PATH] [--candidates PATH] [--expected-source-commit SHA] [--output FILE]")
    println("  fonebrew-propose --bus PATH --candidates PATH --source-commit SHA --finding-fingerprint SHA256 --patch-digest SHA256 --test-digest SHA256")
    println("  runner-preflight --work-root PATH --tool-lock FILE --gitleaks FILE --semgrep FILE --osv FILE --git FILE --container-runtime FILE [--minimum-usable-bytes N] [--output FILE]")
    println("  verify-tool-lock --file FILE")
    println("  fixture --root PATH")
    println("  candidate-create --store PATH --source-repo SLUG --source-commit SHA --finding-fingerprint SHA256 --proving-id ID --patch-digest SHA256 --test-digest SHA256 [--at INSTANT]")
    println("  bus-restore --repo PATH --branch NAME --remote NAME --into DIR   (prints the branch tip sha, or 'absent', as the last line)")
    println("  candidate-persist --store PATH --bus DIR")
    println("  candidate-restore --store PATH (--bus DIR | --from-branch NAME --repo PATH --remote NAME)")
    println("  candidate-list --store PATH")
    println("  candidate-show --store PATH --candidate ID")
    println("  candidate-propose --store PATH --candidate ID --revision N --actor ACTOR [--at INSTANT]")
    println("  candidate-prepare --store PATH --candidate ID --repo PATH --patch FILE")
    println("  candidate-proof --store PATH --candidate ID --revision N --repo PATH --proof FILE [--at INSTANT]")
    println("  candidate-approve --store PATH --candidate ID --revision N --actor human:NAME [--at INSTANT]")
    println("  candidate-reject --store PATH --candidate ID --revision N --actor human:NAME [--at INSTANT]")
    println("  candidate-apply --store PATH --candidate ID --revision N --repo PATH [--at INSTANT]")
    println("  candidate-stale --store PATH --candidate ID --revision N --current-source-commit SHA [--at INSTANT]")
}

private fun required(args: Array<String>, name: String): String = optional(args, name)
    ?: error("missing $name")

private fun optional(args: Array<String>, name: String): String? {
    val index = args.indexOf(name)
    if (index < 0) return null
    require(index + 1 < args.size && !args[index + 1].startsWith("--")) { "missing value for $name" }
    return args[index + 1]
}

private fun hasFlag(args: Array<String>, name: String): Boolean = args.any { it == name }

private fun values(args: Array<String>, name: String): List<String> = args.indices
    .filter { args[it] == name }
    .map { index ->
        require(index + 1 < args.size && !args[index + 1].startsWith("--")) { "missing value for $name" }
        args[index + 1]
    }

private fun shellQuote(value: String): String = if (value.matches(Regex("[A-Za-z0-9_./:=+-]+"))) value
else "'${value.replace("'", "'\\''")}'"
