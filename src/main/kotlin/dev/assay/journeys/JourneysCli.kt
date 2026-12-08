package dev.assay.journeys

import com.networknt.schema.InputFormat
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Validates a journey report against the bundled `schemas/journeys/journey-report.v1.schema.json` before it is written. */
object JourneySchemas {
    private val schema by lazy {
        val resource = "/schemas/journeys/journey-report.v1.schema.json"
        val text = JourneySchemas::class.java.getResourceAsStream(resource)?.use { it.readAllBytes().toString(Charsets.UTF_8) }
            ?: error("schema resource $resource is not bundled")
        JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(text)
    }

    fun validate(document: String) {
        val errors = schema.validate(document, InputFormat.JSON)
        require(errors.isEmpty()) { "journey report violates its schema: " + errors.joinToString("; ") { it.message }.take(2_000) }
    }
}

/**
 * `assay journeys-run`: install an APK on a device and run its Maestro flows. Exit 0 when every journey passed, 1 when
 * at least one failed, 2 when at least one could not be run (no claim is made for it). The report is written in every
 * case, so a failure can be read.
 */
object JourneysCli {
    private const val COMMAND = "journeys-run"
    fun handles(command: String?): Boolean = command == COMMAND

    fun run(args: Array<String>): Int {
        val options = parse(args.drop(1))
        val runId = options["--run-id"] ?: (DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).format(Instant.now()))
        val report = JourneyRunner().run(
            JourneyRunConfig(
                apk = Path.of(options.required("--apk")),
                appId = options.required("--app-id"),
                flowsDir = Path.of(options.required("--flows")),
                outDir = Path.of(options.required("--out")),
                runId = runId,
                deviceSerial = options["--device"],
                maestro = Path.of(options["--maestro"] ?: "maestro"),
                adb = Path.of(options["--adb"] ?: "adb"),
                sourceCommit = options["--source-commit"]?.also { require(Regex("^[0-9a-f]{40}$").matches(it)) { "--source-commit must be a full commit id" } },
                flowTimeout = Duration.ofSeconds(options["--timeout-seconds"]?.toLongOrNull()?.coerceIn(30, 3_600) ?: 600),
            ),
        )
        report.journeys.forEach { j ->
            println("${j.result.name.padEnd(6)} ${j.id}" + (j.failure?.let { f -> "  at ${f.step ?: "start"}: ${f.message.take(160)}" } ?: ""))
        }
        println("${report.outcome}: ${report.device.model} (${report.device.kind}), run ${report.runId}, report in runs/${report.runId}/${report.device.deviceKey}/${JourneyReport.FILE_NAME}")
        return when (report.outcome) {
            Outcome.ALL_PASSED -> 0
            Outcome.SOME_FAILED -> 1
            Outcome.ERROR -> 2
        }
    }

    private fun Map<String, String>.required(name: String) = this[name] ?: error("missing $name")

    private fun parse(args: List<String>): Map<String, String> {
        val parsed = linkedMapOf<String, String>()
        var i = 0
        while (i < args.size) {
            val name = args[i]
            require(name in KNOWN) { "unknown option '$name'" }
            require(i + 1 < args.size) { "missing value for $name" }
            require(name !in parsed) { "duplicate option $name" }
            parsed[name] = args[i + 1]
            i += 2
        }
        return parsed
    }

    private val KNOWN = setOf("--apk", "--app-id", "--flows", "--out", "--run-id", "--device", "--maestro", "--adb", "--source-commit", "--timeout-seconds")
}
