package dev.assay.journeys

import dev.assay.Fingerprints
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/** Runs a command and reports its exit code and output. Null exit code: it did not finish in time. */
fun interface Exec {
    data class Result(val exitCode: Int?, val output: String)

    fun run(command: List<String>, env: Map<String, String>, timeout: Duration): Result

    companion object {
        val SYSTEM = Exec { command, env, timeout ->
            val process = ProcessBuilder(command).redirectErrorStream(true).also { it.environment().putAll(env) }.start()
            val output = StringBuilder()
            val reader = Thread { process.inputStream.bufferedReader().use { r -> r.lineSequence().forEach { if (output.length < 200_000) output.appendLine(it) } } }
            reader.isDaemon = true
            reader.start()
            val finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)
            if (!finished) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
            reader.join(2_000)
            Exec.Result(if (finished) process.exitValue() else null, output.toString())
        }
    }
}

data class JourneyRunConfig(
    val apk: Path,
    val appId: String,
    val flowsDir: Path,
    val outDir: Path,
    val runId: String,
    val deviceSerial: String?,
    val maestro: Path,
    val adb: Path,
    val sourceCommit: String?,
    val flowTimeout: Duration = Duration.ofMinutes(10),
)

/**
 * Installs an APK on one device and runs each Maestro flow in a directory against it, one Maestro process per flow,
 * writing a [JourneyReport] and the screenshots it names. It runs the app and the flows; it never builds the app or
 * runs anything from the app's repository in this process (CLAUDE.md rule 4): Maestro is a separate, pinned program.
 */
class JourneyRunner(private val exec: Exec = Exec.SYSTEM, private val clock: () -> Instant = Instant::now) {

    fun run(config: JourneyRunConfig): JourneyReport {
        require(APP_ID.matches(config.appId)) { "app id '${config.appId}' is not an Android application id" }
        require(RUN_ID.matches(config.runId)) { "run id must be 1-64 letters, digits, dots, dashes or underscores" }
        require(Files.isRegularFile(config.apk)) { "APK ${config.apk} does not exist" }
        require(Files.isDirectory(config.flowsDir)) { "flows directory ${config.flowsDir} does not exist" }
        val flows = Files.list(config.flowsDir).use { s ->
            s.filter { it.isRegularFile() && it.extension in setOf("yaml", "yml") && it.name !in setOf("config.yaml", "config.yml") }
                .sorted().toList()
        }
        require(flows.isNotEmpty()) { "no Maestro flows (*.yaml) in ${config.flowsDir}" }
        val startedAt = clock()

        val serial = config.deviceSerial ?: onlyDevice(config.adb)
        val device = deviceFacts(config.adb, serial)
        val install = adb(config.adb, serial, "install", "-r", "-t", config.apk.toAbsolutePath().toString())
        check(install.exitCode == 0) { "adb install failed: ${MaestroCommands.clean(install.output).take(300)}" }
        val path = adb(config.adb, serial, "shell", "pm", "path", config.appId)
        check(path.exitCode == 0 && path.output.contains("package:")) {
            "${config.appId} is not installed after installing the APK; is --app-id the APK's application id?"
        }
        val version = exec.run(listOf(config.maestro.toString(), "--version"), MAESTRO_ENV, Duration.ofMinutes(2))
            .output.lineSequence().map { it.trim() }.lastOrNull { VERSION.matches(it) } ?: "unknown"

        val deviceDir = config.outDir.resolve("runs").resolve(config.runId).resolve(device.deviceKey)
        Files.createDirectories(deviceDir)
        val results = flows.map { flow -> runFlow(config, serial, flow, deviceDir) }
        val report = JourneyReport(
            runId = config.runId,
            startedAt = startedAt.toString(),
            finishedAt = clock().toString(),
            app = AppUnderTest(config.appId, Fingerprints.sha256(Files.readAllBytes(config.apk)), config.sourceCommit),
            device = device,
            tool = ToolInfo("maestro", version),
            journeys = results,
        )
        val encoded = JourneyReportCodec.encode(report)
        JourneySchemas.validate(encoded)
        Files.writeString(deviceDir.resolve(JourneyReport.FILE_NAME), encoded)
        return report
    }

    private fun runFlow(config: JourneyRunConfig, serial: String, flow: Path, deviceDir: Path): JourneyResult {
        val id = flow.fileName.toString().substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
        val journeyDir = deviceDir.resolve(id)
        val raw = journeyDir.resolve("maestro")
        Files.createDirectories(raw)
        val began = clock()
        val outcome = exec.run(
            listOf(
                config.maestro.toString(), "test",
                "--device", serial,
                "--test-output-dir", raw.toAbsolutePath().toString(),
                "--format", "junit", "--output", raw.resolve("junit.xml").toAbsolutePath().toString(),
                // Points Maestro's own service calls (error reports, sign-in) at a closed local port: rule 5.
                "--api-url", BLACKHOLE,
                flow.toAbsolutePath().toString(),
            ),
            MAESTRO_ENV,
            config.flowTimeout,
        )
        val durationMs = Duration.between(began, clock()).toMillis().coerceAtLeast(0)
        val commandsFile = raw.resolve("commands.json")
        // The serial is a hardware identifier: it is taken out of everything Maestro wrote before it reaches the report.
        val parsed = MaestroCommands.parse(if (Files.isRegularFile(commandsFile)) Files.readString(commandsFile).replace(serial, "[device]") else null)
        val screenshots = collectScreenshots(raw, journeyDir)
        val status = when {
            outcome.exitCode == null -> JourneyStatus.ERROR
            outcome.exitCode == 0 -> JourneyStatus.PASSED
            // Maestro exits non-zero both when a step fails and when it cannot start. No step log means it never ran.
            parsed.steps.isEmpty() -> JourneyStatus.ERROR
            else -> JourneyStatus.FAILED
        }
        val failureShot = screenshots.firstOrNull { it.source == "failure" } ?: screenshots.lastOrNull { it.source == "final" }
        val failure = when (status) {
            JourneyStatus.PASSED -> null
            JourneyStatus.ERROR -> JourneyFailure(
                null, null,
                if (outcome.exitCode == null) "Maestro did not finish within ${config.flowTimeout.toSeconds()} s; the flow was stopped."
                else "Maestro exited ${outcome.exitCode} without running the flow: " + MaestroCommands.clean(outcome.output.takeLast(600).replace(serial, "[device]")),
                failureShot?.path,
            )
            JourneyStatus.FAILED -> JourneyFailure(
                parsed.failedStep?.index,
                parsed.failedStep?.label,
                parsed.failureMessage ?: "Maestro exited ${outcome.exitCode}; no failing step was recorded.",
                failureShot?.path,
            )
        }
        val disagree = (status == JourneyStatus.PASSED && parsed.failedStep != null) ||
            (status == JourneyStatus.FAILED && parsed.failedStep == null)
        return JourneyResult(
            id = id,
            file = config.flowsDir.relativize(flow).toString(),
            result = status,
            exitCode = outcome.exitCode,
            durationMs = durationMs,
            steps = parsed.steps,
            failure = failure,
            screenshots = screenshots,
            stepsDisagreeWithExitCode = disagree,
        )
    }

    /**
     * Copies Maestro's screenshots next to the report under stable names, in order: the flow's own takeScreenshot
     * shots, then the failed step, then the final screen. Paths in the report are relative to the report.
     */
    private fun collectScreenshots(raw: Path, journeyDir: Path): List<Screenshot> {
        val shotsDir = journeyDir.resolve("screenshots")
        fun pngs(dir: Path): List<Path> = if (!Files.isDirectory(dir)) emptyList() else Files.walk(dir).use { s ->
            s.filter { it.isRegularFile() && it.extension.equals("png", true) && !Files.isSymbolicLink(it) }.sorted().toList()
        }
        val taken = pngs(raw.resolve("takeScreenshot")).map { it to "takeScreenshot" }
        val steps = pngs(raw.resolve("screenshots")).map { it to if (it.name.startsWith("final")) "final" else "failure" }
        val all = (taken + steps.sortedBy { it.second == "final" }).take(MAX_SHOTS)
        if (all.isEmpty()) return emptyList()
        Files.createDirectories(shotsDir)
        return all.mapIndexed { i, (source, kind) ->
            val name = "%02d-%s".format(i + 1, source.name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80))
            val target = shotsDir.resolve(name)
            Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            val bytes = Files.readAllBytes(target)
            val info = Png.read(bytes)
            Screenshot(
                path = journeyDir.parent.relativize(target).toString().replace('\\', '/'),
                source = kind,
                sha256 = Fingerprints.sha256(bytes),
                widthPx = info?.width,
                heightPx = info?.height,
                play = PlayStoreScreenshotRules.check(info),
            )
        }
    }

    private fun onlyDevice(adb: Path): String {
        val listed = exec.run(listOf(adb.toString(), "devices"), emptyMap(), Duration.ofMinutes(1))
        check(listed.exitCode == 0) { "adb devices failed" }
        val ready = listed.output.lines().drop(1).map { it.trim().split(Regex("\\s+")) }
            .filter { it.size >= 2 && it[1] == "device" }.map { it[0] }
        check(ready.isNotEmpty()) { "no Android device is connected and authorised (adb devices lists none in state 'device')" }
        check(ready.size == 1) { "${ready.size} devices are connected; name one with --device" }
        return ready.single()
    }

    private fun deviceFacts(adb: Path, serial: String): DeviceFacts {
        fun prop(name: String) = adb(adb, serial, "shell", "getprop", name).output.trim().take(80)
        val model = prop("ro.product.model").ifBlank { "unknown" }
        val manufacturer = prop("ro.product.manufacturer").ifBlank { "unknown" }
        val emulator = prop("ro.kernel.qemu") == "1" || prop("ro.boot.qemu") == "1" || serial.startsWith("emulator-")
        val size = adb(adb, serial, "shell", "wm", "size").output
        // An override (set with `wm size`) is what apps draw at, so it wins over the physical size.
        val dims = (Regex("Override size:\\s*(\\d+)x(\\d+)").find(size) ?: Regex("Physical size:\\s*(\\d+)x(\\d+)").find(size))
        val density = adb(adb, serial, "shell", "wm", "density").output.let {
            (Regex("Override density:\\s*(\\d+)").find(it) ?: Regex("Physical density:\\s*(\\d+)").find(it))?.groupValues?.get(1)?.toIntOrNull()
        }
        val slug = "$manufacturer-$model".lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifBlank { "device" }
        return DeviceFacts(
            deviceKey = "$slug-${Fingerprints.sha256(serial.toByteArray()).take(8)}",
            kind = if (emulator) "emulator" else "physical",
            manufacturer = manufacturer,
            model = model,
            androidRelease = prop("ro.build.version.release").ifBlank { "unknown" },
            sdkInt = prop("ro.build.version.sdk").toIntOrNull(),
            screenWidthPx = dims?.groupValues?.get(1)?.toIntOrNull(),
            screenHeightPx = dims?.groupValues?.get(2)?.toIntOrNull(),
            densityDpi = density,
        )
    }

    private fun adb(adb: Path, serial: String, vararg args: String): Exec.Result =
        exec.run(listOf(adb.toString(), "-s", serial) + args, emptyMap(), Duration.ofMinutes(5))

    companion object {
        const val BLACKHOLE = "http://127.0.0.1:9"

        /** Maestro's analytics, update check and analysis prompt are all switched off; its API is pointed nowhere. */
        val MAESTRO_ENV = mapOf(
            "MAESTRO_CLI_NO_ANALYTICS" to "1",
            "MAESTRO_DISABLE_UPDATE_CHECK" to "true",
            "MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED" to "true",
            "MAESTRO_API_URL" to BLACKHOLE,
        )

        private val APP_ID = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
        private val RUN_ID = Regex("^[A-Za-z0-9._-]{1,64}$")
        private val VERSION = Regex("^\\d+\\.\\d+\\.\\d+.*$")
        private const val MAX_SHOTS = 50
    }
}
