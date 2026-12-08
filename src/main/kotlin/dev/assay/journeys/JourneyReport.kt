package dev.assay.journeys

import dev.assay.Json
import dev.assay.JsonValue

/**
 * A journey report: what happened when one app's scripted user journeys ran on one device.
 *
 * This is Assay's own contract, kept apart from both the ratified `.assay/` output that Fonebrew Core reads and the
 * internal trust-engine bus (CLAUDE.md rule 10). It lives under `journeys/` on its own output branch and is described
 * by `schemas/journeys/journey-report.v1.schema.json`. A journey is never a Finding (rule 1): only the four scanners
 * create those. Whether a journey passed is decided by Maestro's exit code alone, the same way proof is decided by
 * exit codes (rule 2); the parsed steps and screenshots only explain what happened.
 */
data class JourneyReport(
    val runId: String,
    val startedAt: String,
    val finishedAt: String,
    val app: AppUnderTest,
    val device: DeviceFacts,
    val tool: ToolInfo,
    val journeys: List<JourneyResult>,
) {
    val outcome: Outcome
        get() = when {
            journeys.isEmpty() -> Outcome.ERROR
            journeys.any { it.result == JourneyStatus.ERROR } -> Outcome.ERROR
            journeys.any { it.result == JourneyStatus.FAILED } -> Outcome.SOME_FAILED
            else -> Outcome.ALL_PASSED
        }

    companion object {
        const val SCHEMA_VERSION = "1.0.0"
        const val FILE_NAME = "journey-report.v1.json"
    }
}

enum class Outcome { ALL_PASSED, SOME_FAILED, ERROR }

/** PASSED and FAILED come from Maestro's exit code. ERROR: the flow could not be run at all, so nothing is claimed. */
enum class JourneyStatus { PASSED, FAILED, ERROR }

data class AppUnderTest(val appId: String, val apkSha256: String, val sourceCommit: String?)

data class DeviceFacts(
    /** Model slug plus a hash of the serial. The serial itself is a hardware identifier and is never written. */
    val deviceKey: String,
    val kind: String,
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdkInt: Int?,
    val screenWidthPx: Int?,
    val screenHeightPx: Int?,
    val densityDpi: Int?,
)

data class ToolInfo(val name: String, val version: String)

data class JourneyStep(val index: Int, val label: String, val status: String)

data class JourneyFailure(val stepIndex: Int?, val step: String?, val message: String, val screenshot: String?)

data class Screenshot(
    val path: String,
    val source: String,
    val sha256: String,
    val widthPx: Int?,
    val heightPx: Int?,
    val play: PlayCheck,
)

data class JourneyResult(
    val id: String,
    val file: String,
    val result: JourneyStatus,
    val exitCode: Int?,
    val durationMs: Long,
    val steps: List<JourneyStep>,
    val failure: JourneyFailure?,
    val screenshots: List<Screenshot>,
    /** True when the step log disagrees with the exit code (a FAILED step but exit 0, or the reverse). The exit code still decides. */
    val stepsDisagreeWithExitCode: Boolean,
)

object JourneyReportCodec {
    fun encode(report: JourneyReport): String {
        fun opt(value: String?): JsonValue = value?.let { Json.str(it) } ?: Json.nullValue
        fun optInt(value: Number?): JsonValue = value?.let { Json.num(it) } ?: Json.nullValue
        val root = Json.obj(
            "schemaVersion" to Json.str(JourneyReport.SCHEMA_VERSION),
            "kind" to Json.str("assay-journeys"),
            "runId" to Json.str(report.runId),
            "startedAt" to Json.str(report.startedAt),
            "finishedAt" to Json.str(report.finishedAt),
            "outcome" to Json.str(report.outcome.name),
            "app" to Json.obj(
                "appId" to Json.str(report.app.appId),
                "apkSha256" to Json.str(report.app.apkSha256),
                "sourceCommit" to opt(report.app.sourceCommit),
            ),
            "device" to Json.obj(
                "deviceKey" to Json.str(report.device.deviceKey),
                "kind" to Json.str(report.device.kind),
                "manufacturer" to Json.str(report.device.manufacturer),
                "model" to Json.str(report.device.model),
                "androidRelease" to Json.str(report.device.androidRelease),
                "sdkInt" to optInt(report.device.sdkInt),
                "screenWidthPx" to optInt(report.device.screenWidthPx),
                "screenHeightPx" to optInt(report.device.screenHeightPx),
                "densityDpi" to optInt(report.device.densityDpi),
            ),
            "tool" to Json.obj("name" to Json.str(report.tool.name), "version" to Json.str(report.tool.version)),
            "summary" to Json.obj(
                "passed" to Json.num(report.journeys.count { it.result == JourneyStatus.PASSED }),
                "failed" to Json.num(report.journeys.count { it.result == JourneyStatus.FAILED }),
                "errored" to Json.num(report.journeys.count { it.result == JourneyStatus.ERROR }),
            ),
            "journeys" to Json.arr(report.journeys.map { j ->
                Json.obj(
                    "id" to Json.str(j.id),
                    "file" to Json.str(j.file),
                    "result" to Json.str(j.result.name),
                    "exitCode" to optInt(j.exitCode),
                    "durationMs" to Json.num(j.durationMs),
                    "stepsDisagreeWithExitCode" to Json.bool(j.stepsDisagreeWithExitCode),
                    "steps" to Json.arr(j.steps.map { s ->
                        Json.obj("index" to Json.num(s.index), "label" to Json.str(s.label), "status" to Json.str(s.status))
                    }),
                    "failure" to (j.failure?.let { f ->
                        Json.obj(
                            "stepIndex" to optInt(f.stepIndex),
                            "step" to opt(f.step),
                            "message" to Json.str(f.message),
                            "screenshot" to opt(f.screenshot),
                        )
                    } ?: Json.nullValue),
                    "screenshots" to Json.arr(j.screenshots.map { s ->
                        Json.obj(
                            "path" to Json.str(s.path),
                            "source" to Json.str(s.source),
                            "sha256" to Json.str(s.sha256),
                            "widthPx" to optInt(s.widthPx),
                            "heightPx" to optInt(s.heightPx),
                            "playStoreReady" to Json.bool(s.play.ready),
                            "playStoreIssues" to Json.arr(s.play.issues.map { Json.str(it) }),
                        )
                    }),
                )
            }),
        )
        return Json.stringify(root, pretty = true) + "\n"
    }
}
