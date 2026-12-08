package dev.assay

import dev.assay.journeys.Exec
import dev.assay.journeys.JourneyReport
import dev.assay.journeys.JourneyRunConfig
import dev.assay.journeys.JourneyRunner
import dev.assay.journeys.JourneySchemas
import dev.assay.journeys.JourneyStatus
import dev.assay.journeys.MaestroCommands
import dev.assay.journeys.Outcome
import dev.assay.journeys.Png
import dev.assay.journeys.PlayStoreScreenshotRules
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/**
 * Journeys: Maestro flows run on one device, pass or fail decided by Maestro's exit code, a report that says where a
 * journey broke and keeps its screenshots, no hardware serial and no Maestro telemetry. A fake device and a fake Maestro
 * stand in for the real ones here; the emulator workflow (journeys-e2e.yml) runs the real ones.
 */
fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) { body(); passed++; println("PASS $name") }

    fun png(width: Int, height: Int, colorType: Int): ByteArray {
        val b = java.io.ByteArrayOutputStream()
        b.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun int(v: Int) = b.write(byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))
        int(13); b.write("IHDR".toByteArray()); int(width); int(height); b.write(byteArrayOf(8, colorType.toByte(), 0, 0, 0)); int(0)
        int(0); b.write("IEND".toByteArray()); int(0)
        return b.toByteArray()
    }
    val serial = "R58N12ABCDE"

    /** A fake adb and Maestro. Each flow's behaviour comes from its name. */
    class Fake(val devices: List<String> = listOf(serial), val installOk: Boolean = true) : Exec {
        val calls = mutableListOf<Pair<List<String>, Map<String, String>>>()
        override fun run(command: List<String>, env: Map<String, String>, timeout: Duration): Exec.Result {
            calls += command to env
            val tool = Path.of(command[0]).fileName.toString()
            if (tool == "adb") {
                val args = command.drop(1)
                if (args == listOf("devices")) return Exec.Result(0, "List of devices attached\n" + devices.joinToString("\n") { "$it\tdevice" } + "\n")
                val rest = args.drop(2)
                return when {
                    rest.firstOrNull() == "install" -> Exec.Result(if (installOk) 0 else 1, if (installOk) "Success" else "Failure [INSTALL_FAILED_INVALID_APK]")
                    rest.take(3) == listOf("shell", "pm", "path") -> Exec.Result(0, "package:/data/app/base.apk")
                    rest == listOf("shell", "getprop", "ro.product.model") -> Exec.Result(0, "Pixel 8\n")
                    rest == listOf("shell", "getprop", "ro.product.manufacturer") -> Exec.Result(0, "Google\n")
                    rest == listOf("shell", "getprop", "ro.build.version.release") -> Exec.Result(0, "15\n")
                    rest == listOf("shell", "getprop", "ro.build.version.sdk") -> Exec.Result(0, "35\n")
                    rest == listOf("shell", "wm", "size") -> Exec.Result(0, "Physical size: 1080x2400\n")
                    rest == listOf("shell", "wm", "density") -> Exec.Result(0, "Physical density: 420\n")
                    else -> Exec.Result(0, "")
                }
            }
            if (command.getOrNull(1) == "--version") return Exec.Result(0, "2.13.0\n")
            val testOutput = Path.of(command[command.indexOf("--test-output-dir") + 1])
            val flow = Path.of(command.last()).fileName.toString()
            // Maestro 2.13 writes its bundle to <test-output-dir>/<yyyy-MM-dd_HHmmss>/<flowName>/, not to the dir itself.
            val out = Files.createDirectories(testOutput.resolve("2026-12-08_100000").resolve(flow.substringBeforeLast('.')))
            Files.writeString(out.resolve("manifest.json"), "{}")
            // Each step: command JSON, status, depth, screenshot artifact name (or null).
            fun commands(vararg steps: Pair<String, String>, error: String? = null, depths: List<Int> = emptyList(), shots: Map<Int, String> = emptyMap()) = Files.writeString(
                out.resolve("commands.json"),
                steps.toList().mapIndexed { i, (cmd, status) ->
                    val err = if (status == "FAILED" && error != null) ""","error":{"message":${Json.stringify(Json.str(error))}}""" else ""
                    val art = shots[i]?.let { ""","artifacts":[{"type":"SCREEN_HIERARCHY","path":"screen-hierarchy/x.json"},{"type":"SCREENSHOT","path":"screenshots/$it"}]""" } ?: ""
                    """{"command":{$cmd},"metadata":{"status":"$status","sequenceNumber":0,"depth":${depths.getOrElse(i) { 0 }}$err$art}}"""
                }.joinToString(",", "[", "]"),
            )
            return when {
                flow.startsWith("greet") -> {
                    commands(""""launchAppCommand":{"appId":"dev.assayjourney"}""" to "COMPLETED", """"takeScreenshotCommand":{"path":"welcome"}""" to "COMPLETED")
                    Files.createDirectories(out.resolve("takeScreenshot"))
                    Files.write(out.resolve("takeScreenshot/welcome.png"), png(1080, 1920, 2))
                    Exec.Result(0, "Flow greet passed")
                }
                flow.startsWith("checkout") -> {
                    // An optional step that only WARNED, then a runFlow composite that FAILED because its child did.
                    commands(
                        """"launchAppCommand":{"appId":"dev.assayjourney"}""" to "COMPLETED",
                        """"assertConditionCommand":{"condition":{"visible":{"textRegex":"Banner"}},"optional":true}""" to "WARNED",
                        """"runFlowCommand":{"sourceDescription":"pay.yaml"}""" to "FAILED",
                        """"assertConditionCommand":{"condition":{"visible":{"textRegex":"Checkout"}}}""" to "FAILED",
                        """"tapOnElement":{"selector":{"textRegex":"Pay"}}""" to "SKIPPED",
                        error = "Assertion is false: \"Checkout\" is visible (token=ghp_abcdefghijklmnopqrstuvwxyz0123)",
                        depths = listOf(0, 0, 0, 1, 1),
                        shots = mapOf(1 to "step-002-assertCondition-banner.png", 3 to "step-004-assertCondition.png"),
                    )
                    Files.createDirectories(out.resolve("screenshots"))
                    Files.write(out.resolve("screenshots/step-002-assertCondition-banner.png"), png(1080, 2400, 6))
                    Files.write(out.resolve("screenshots/step-004-assertCondition.png"), png(1080, 2400, 6))
                    Exec.Result(1, "Flow checkout failed")
                }
                flow.startsWith("long-names") -> {
                    commands(""""takeScreenshotCommand":{"path":"x"}""" to "COMPLETED", """"assertConditionCommand":{}""" to "FAILED", error = "nope")
                    Files.createDirectories(out.resolve("takeScreenshot"))
                    Files.write(out.resolve("takeScreenshot/" + "a".repeat(120) + ".PNG"), png(1080, 1920, 2))
                    Files.createDirectories(out.resolve("screenshots"))
                    // No artifacts recorded in commands.json: the last step shot of a failed run is taken as the failure.
                    Files.write(out.resolve("screenshots/step-001.png"), png(1080, 1920, 2))
                    Files.write(out.resolve("screenshots/step-002.png"), png(1080, 1920, 2))
                    Exec.Result(1, "failed")
                }
                // The serial sits where a naive cut at 600 characters would leave half of it.
                flow.startsWith("crashes-maestro") -> Exec.Result(1, "Device $serial not found by Maestro" + "x".repeat(600 - 5 - "not found by Maestro".length))
                flow.startsWith("hangs") -> Exec.Result(null, "")
                flow.startsWith("lies") -> {
                    commands(""""assertConditionCommand":{}""" to "FAILED", error = "x")
                    Exec.Result(0, "")
                }
                else -> error("unexpected flow $flow")
            }
        }
    }

    fun workspace(vararg flows: String): Triple<Path, Path, Path> {
        val root = Files.createTempDirectory("assay-journeys-")
        val apk = root.resolve("app.apk").also { Files.write(it, byteArrayOf(1, 2, 3)) }
        val dir = Files.createDirectories(root.resolve("flows"))
        flows.forEach { Files.writeString(dir.resolve(it), "appId: dev.assayjourney\n---\n- launchApp\n") }
        Files.writeString(dir.resolve("config.yaml"), "flows: ['*']\n")
        Files.writeString(dir.resolve("README.md"), "not a flow")
        return Triple(apk, dir, root.resolve("out"))
    }
    var tick = Instant.parse("2026-12-08T10:00:00Z")
    val clock = { tick.also { tick = tick.plusSeconds(3) } }
    fun config(ws: Triple<Path, Path, Path>, device: String? = null) = JourneyRunConfig(
        apk = ws.first, appId = "dev.assayjourney", flowsDir = ws.second, outDir = ws.third, runId = "run-1",
        deviceSerial = device, maestro = Path.of("/opt/maestro/bin/maestro"), adb = Path.of("/sdk/platform-tools/adb"),
        sourceCommit = "c".repeat(40),
    )

    test("a passing and a failing journey: exit codes decide, the failing step and its screenshot are named") {
        val ws = workspace("greet.yaml", "checkout.yaml")
        val fake = Fake()
        val report = JourneyRunner(fake, clock).run(config(ws))
        check(report.outcome == Outcome.SOME_FAILED) { report.outcome }
        val greet = report.journeys.single { it.id == "greet" }
        val checkout = report.journeys.single { it.id == "checkout" }
        check(greet.result == JourneyStatus.PASSED && greet.failure == null && greet.exitCode == 0)
        check(checkout.result == JourneyStatus.FAILED && checkout.exitCode == 1)
        val f = checkout.failure!!
        // The innermost failure is named, not the runFlow that wraps it.
        check(f.stepIndex == 4 && f.step!!.startsWith("assertCondition") && f.step!!.contains("Checkout")) { f }
        check(f.message.contains("Checkout") && !f.message.contains("ghp_") && f.message.contains("[REDACTED]")) { f.message }
        check(f.screenshot == "checkout/screenshots/02-step-004-assertCondition.png") { f.screenshot!! }
        // The WARNED optional step's shot is kept but not called the failure.
        check(checkout.screenshots.map { it.source } == listOf("step", "failure")) { checkout.screenshots }
        check(checkout.steps.map { it.status } == listOf("COMPLETED", "WARNED", "FAILED", "FAILED", "SKIPPED"))
        check(!checkout.stepsDisagreeWithExitCode && !greet.stepsDisagreeWithExitCode)
        // Only flows run; config.yaml and README.md are not journeys.
        check(report.journeys.map { it.id } == listOf("checkout", "greet"))
    }

    test("the report is written next to its screenshots, valid against its schema, and the files match their digests") {
        val ws = workspace("greet.yaml", "checkout.yaml")
        val report = JourneyRunner(Fake(), clock).run(config(ws))
        val dir = ws.third.resolve("runs/run-1/${report.device.deviceKey}")
        val text = Files.readString(dir.resolve(JourneyReport.FILE_NAME))
        JourneySchemas.validate(text)
        report.journeys.flatMap { it.screenshots }.forEach { s ->
            val file = dir.resolve(s.path)
            check(Files.isRegularFile(file)) { "missing ${s.path}" }
            check(Fingerprints.sha256(Files.readAllBytes(file)) == s.sha256)
        }
        check(text.contains("\"outcome\": \"SOME_FAILED\""))
        check(report.tool.version == "2.13.0")
    }

    test("device facts are recorded, and the hardware serial is never written") {
        val ws = workspace("greet.yaml")
        val report = JourneyRunner(Fake(), clock).run(config(ws))
        val d = report.device
        check(d.model == "Pixel 8" && d.manufacturer == "Google" && d.androidRelease == "15" && d.sdkInt == 35)
        check(d.screenWidthPx == 1080 && d.screenHeightPx == 2400 && d.densityDpi == 420 && d.kind == "physical")
        check(d.deviceKey.startsWith("google-pixel-8-") && !d.deviceKey.contains(serial))
        val all = Files.walk(ws.third).use { s -> s.filter { Files.isRegularFile(it) && it.toString().endsWith(".json") }.toList() }
        all.forEach { check(!Files.readString(it).contains(serial)) { "serial leaked into $it" } }
    }

    test("every Maestro call has its telemetry, update check and API switched off") {
        val ws = workspace("greet.yaml", "checkout.yaml")
        val fake = Fake()
        JourneyRunner(fake, clock).run(config(ws))
        val maestroCalls = fake.calls.filter { Path.of(it.first[0]).fileName.toString() == "maestro" }
        check(maestroCalls.size == 3) // --version and two flows
        maestroCalls.forEach { (cmd, env) ->
            check(env["MAESTRO_CLI_NO_ANALYTICS"] == "1" && env["MAESTRO_DISABLE_UPDATE_CHECK"] == "true")
            check(env["MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED"] == "true" && env["MAESTRO_API_URL"] == "http://127.0.0.1:9")
            if (cmd[1] == "test") check(cmd[cmd.indexOf("--api-url") + 1] == "http://127.0.0.1:9" && cmd[cmd.indexOf("--device") + 1] == serial)
        }
    }

    test("a flow Maestro could not start and a flow that timed out are ERROR, claiming neither pass nor fail") {
        val ws = workspace("crashes-maestro.yaml", "hangs.yaml")
        val report = JourneyRunner(Fake(), clock).run(config(ws))
        check(report.outcome == Outcome.ERROR)
        val crash = report.journeys.single { it.id == "crashes-maestro" }
        val m = crash.failure!!.message
        check(crash.result == JourneyStatus.ERROR && m.contains("without running the flow") && !m.contains(serial) && !m.contains(serial.takeLast(4))) { m }
        val hang = report.journeys.single { it.id == "hangs" }
        check(hang.result == JourneyStatus.ERROR && hang.exitCode == null && hang.failure!!.message.contains("did not finish"))
    }

    test("an exit code of 0 wins over a FAILED step in the log, and the disagreement is flagged") {
        val ws = workspace("lies.yaml")
        val report = JourneyRunner(Fake(), clock).run(config(ws))
        val j = report.journeys.single()
        check(j.result == JourneyStatus.PASSED && j.stepsDisagreeWithExitCode)
    }

    test("device selection: none connected, several without --device, and a named one") {
        val e1 = runCatching { JourneyRunner(Fake(devices = emptyList()), clock).run(config(workspace("greet.yaml"))) }.exceptionOrNull()
        check(e1 != null && e1.message!!.contains("no Android device"))
        val e2 = runCatching { JourneyRunner(Fake(devices = listOf("a", "b")), clock).run(config(workspace("greet.yaml"))) }.exceptionOrNull()
        check(e2 != null && e2.message!!.contains("name one with --device"))
        val named = JourneyRunner(Fake(devices = listOf("a", "b")), clock).run(config(workspace("greet.yaml"), device = "b"))
        check(named.outcome == Outcome.ALL_PASSED)
    }

    test("a failed install stops the run before any flow, and bad input is refused") {
        val fake = Fake(installOk = false)
        val e = runCatching { JourneyRunner(fake, clock).run(config(workspace("greet.yaml"))) }.exceptionOrNull()
        check(e != null && e.message!!.contains("adb install failed"))
        check(fake.calls.none { it.first.getOrNull(1) == "test" })
        val ws = workspace("greet.yaml")
        check(runCatching { JourneyRunner(Fake(), clock).run(config(ws).copy(appId = "not an id")) }.isFailure)
        check(runCatching { JourneyRunner(Fake(), clock).run(config(ws).copy(runId = "../escape")) }.isFailure)
        val empty = workspace()
        check(runCatching { JourneyRunner(Fake(), clock).run(config(empty)) }.exceptionOrNull()!!.message!!.contains("no Maestro flows"))
    }

    test("Play Store screenshot checks flag ratio, size and alpha, and pass a plain 1080x1920") {
        check(PlayStoreScreenshotRules.check(Png.read(png(1080, 1920, 2))).ready)
        val tall = PlayStoreScreenshotRules.check(Png.read(png(1080, 2400, 6)))
        check(!tall.ready && tall.issues.any { "2:1" in it } && tall.issues.any { "alpha" in it })
        check(PlayStoreScreenshotRules.check(Png.read(png(200, 300, 2))).issues.any { "under 320" in it })
        check(PlayStoreScreenshotRules.check(Png.read(png(2000, 4000, 2))).issues.any { "over 3840" in it })
        check(!PlayStoreScreenshotRules.check(Png.read("not a png".toByteArray())).ready)
    }

    test("long screenshot names keep .png, and a failed run without artifact names points at its last step shot") {
        val ws = workspace("long-names.yaml")
        val report = JourneyRunner(Fake(), clock).run(config(ws))
        val j = report.journeys.single()
        check(j.result == JourneyStatus.FAILED)
        check(j.screenshots.all { it.path.endsWith(".png") && it.path.substringAfterLast('/').length <= 80 }) { j.screenshots }
        check(j.screenshots.map { it.source } == listOf("takeScreenshot", "step", "failure")) { j.screenshots }
        check(j.failure!!.screenshot!!.endsWith("03-step-002.png")) { j.failure!! }
    }

    test("flow files whose names give the same journey id are refused before anything runs") {
        val fake = Fake()
        val e = runCatching { JourneyRunner(fake, clock).run(config(workspace("a b.yaml", "a_b.yml"))) }.exceptionOrNull()
        check(e != null && e.message!!.contains("share a journey id")) { e.toString() }
        check(fake.calls.isEmpty())
    }

    test("a PNG with an absurd chunk length is read, not thrown on") {
        val b = png(1080, 1920, 2).copyOf()
        // Corrupt the IHDR chunk length so the walk would overflow an Int.
        b[8] = 0x7F; b[9] = 0xFF.toByte(); b[10] = 0xFF.toByte(); b[11] = 0xF0.toByte()
        check(Png.read(b)?.width == 1080)
    }

    test("the step log of a real Maestro 2.13.0 failure (CI emulator run) names the failing step and its screenshot") {
        val text = Files.readString(Path.of("fixtures/journeys/maestro-2.13.0-failed-commands.json"))
        val parsed = MaestroCommands.parse(text)
        check(parsed.steps.size == 5 && parsed.failedStep?.index == 5) { parsed }
        check(parsed.failedStep!!.label.startsWith("assertCondition") && parsed.failedStep!!.label.contains("Checkout")) { parsed.failedStep!! }
        check(parsed.failureMessage == "Assertion is false: \"Checkout\" is visible") { parsed.failureMessage!! }
        check(parsed.failedScreenshots == setOf("step-005-assertCondition-Checkout.png")) { parsed.failedScreenshots }
        // defineVariables carries Maestro's environment (values, and the device id): only the names are kept.
        val first = parsed.steps.first().label
        check(first.startsWith("defineVariables") && first.contains("MAESTRO_API_URL") && !first.contains("127.0.0.1") && !first.contains("emulator-")) { first }
    }

    test("takeScreenshot shots keep the order the flow took them in (real Maestro 2.13.0 log)") {
        val parsed = MaestroCommands.parse(Files.readString(Path.of("fixtures/journeys/maestro-2.13.0-passed-commands.json")))
        check(parsed.failedStep == null && parsed.takenInOrder == listOf("welcome.png", "greeted.png")) { parsed.takenInOrder }
    }

    test("the step log parser tolerates junk and never throws") {
        check(MaestroCommands.parse(null).steps.isEmpty())
        check(MaestroCommands.parse("{not json").steps.isEmpty())
        check(MaestroCommands.parse("{\"a\":1}").steps.isEmpty())
        check(MaestroCommands.parse("[1, {\"metadata\":{}}]").steps.single().label == "unknown step")
    }

    println("$passed journeys acceptance tests passed")
}
