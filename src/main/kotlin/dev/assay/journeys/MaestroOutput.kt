package dev.assay.journeys

import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.Redaction

/**
 * Reads the `commands.json` Maestro (2.13) writes into `--test-output-dir`: a list of
 * `{ "command": { "<name>Command": {...} }, "metadata": { "status": ..., "error": { "message": ... }, ... } }`.
 * Tolerant by design: an unknown or malformed file yields no steps rather than an error, because the exit code, not
 * this file, decides whether a journey passed.
 */
object MaestroCommands {
    /**
     * [failedStep] is the innermost failure: Maestro marks the enclosing runFlow/repeat/retry FAILED too, so the deepest
     * FAILED entry (by `metadata.depth`; the last one on a tie) names the step that actually broke.
     * [failedScreenshots] are the file names Maestro recorded as that step's SCREENSHOT artifacts.
     */
    data class Parsed(
        val steps: List<JourneyStep>,
        val failedStep: JourneyStep?,
        val failureMessage: String?,
        val failedScreenshots: Set<String> = emptySet(),
        /** File names of takeScreenshot shots in the order the flow took them (TAKE_SCREENSHOT artifacts). */
        val takenInOrder: List<String> = emptyList(),
    )

    fun parse(text: String?): Parsed {
        if (text.isNullOrBlank()) return Parsed(emptyList(), null, null)
        val root = runCatching { Json.parse(text) }.getOrNull() as? JsonValue.Arr ?: return Parsed(emptyList(), null, null)
        var failed: JourneyStep? = null
        var failedDepth = -1
        var message: String? = null
        var shots: Set<String> = emptySet()
        val taken = mutableListOf<String>()
        val steps = root.values.take(MAX_STEPS).mapIndexedNotNull { i, entry ->
            val obj = entry as? JsonValue.Obj ?: return@mapIndexedNotNull null
            val metadata = obj.values["metadata"] as? JsonValue.Obj
            val status = (metadata?.values?.get("status") as? JsonValue.Str)?.value ?: "UNKNOWN"
            val step = JourneyStep(i + 1, label(obj.values["command"]), status)
            taken += artifactNames(metadata?.values?.get("artifacts"), "TAKE_SCREENSHOT").filter { it !in taken }
            val depth = (metadata?.values?.get("depth") as? JsonValue.Num)?.value?.toInt() ?: 0
            if (status == "FAILED" && depth >= failedDepth) {
                failed = step
                failedDepth = depth
                val error = metadata?.values?.get("error") as? JsonValue.Obj
                message = (error?.values?.get("message") as? JsonValue.Str)?.value ?: message
                shots = artifactNames(metadata?.values?.get("artifacts"), "SCREENSHOT").toSet()
            }
            step
        }
        return Parsed(steps, failed, message?.let { clean(it) }, shots, taken)
    }

    private fun artifactNames(artifacts: JsonValue?, wanted: String): List<String> =
        (artifacts as? JsonValue.Arr)?.values.orEmpty().mapNotNull { a ->
            val o = a as? JsonValue.Obj ?: return@mapNotNull null
            val kind = ((o.values["type"] ?: o.values["kind"]) as? JsonValue.Str)?.value
            val path = (o.values["path"] as? JsonValue.Str)?.value ?: return@mapNotNull null
            if (kind != null && kind != wanted) null else path.substringAfterLast('/')
        }

    /** "assertConditionCommand {condition: ...}" becomes "assertCondition {...}", short, redacted, on one line. */
    fun label(command: JsonValue?): String {
        val obj = command as? JsonValue.Obj ?: return "unknown step"
        val (name, args) = obj.values.entries.firstOrNull() ?: return "unknown step"
        val short = name.removeSuffix("Command")
        val detail = when {
            // Maestro puts every MAESTRO_* environment variable (and the device id) into defineVariables: names only.
            short == "defineVariables" && args is JsonValue.Obj ->
                (args.values["env"] as? JsonValue.Obj)?.values?.keys?.sorted()?.joinToString(", ", " ") ?: ""
            args is JsonValue.Obj -> args.values.filterKeys { it != "optional" && it != "label" && it != "sourceDescription" }
                .let { if (it.isEmpty()) "" else " " + Json.stringify(JsonValue.Obj(LinkedHashMap(it))) }
            else -> ""
        }
        return clean(short + detail).take(160)
    }

    fun clean(text: String): String = Redaction.sanitize(text).replace(Regex("\\s+"), " ").trim().take(500)

    private const val MAX_STEPS = 500
}
