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
    data class Parsed(val steps: List<JourneyStep>, val failedStep: JourneyStep?, val failureMessage: String?)

    fun parse(text: String?): Parsed {
        if (text.isNullOrBlank()) return Parsed(emptyList(), null, null)
        val root = runCatching { Json.parse(text) }.getOrNull() as? JsonValue.Arr ?: return Parsed(emptyList(), null, null)
        var failed: JourneyStep? = null
        var message: String? = null
        val steps = root.values.take(MAX_STEPS).mapIndexedNotNull { i, entry ->
            val obj = entry as? JsonValue.Obj ?: return@mapIndexedNotNull null
            val metadata = obj.values["metadata"] as? JsonValue.Obj
            val status = (metadata?.values?.get("status") as? JsonValue.Str)?.value ?: "UNKNOWN"
            val step = JourneyStep(i + 1, label(obj.values["command"]), status)
            if (status == "FAILED" && failed == null) {
                failed = step
                val error = metadata?.values?.get("error") as? JsonValue.Obj
                message = (error?.values?.get("message") as? JsonValue.Str)?.value
            }
            step
        }
        return Parsed(steps, failed, message?.let { clean(it) })
    }

    /** "assertConditionCommand {condition: ...}" becomes "assertCondition {...}", short, redacted, on one line. */
    fun label(command: JsonValue?): String {
        val obj = command as? JsonValue.Obj ?: return "unknown step"
        val (name, args) = obj.values.entries.firstOrNull() ?: return "unknown step"
        val short = name.removeSuffix("Command")
        val detail = when (args) {
            is JsonValue.Obj -> args.values.filterKeys { it != "optional" && it != "label" && it != "sourceDescription" }
                .let { if (it.isEmpty()) "" else " " + Json.stringify(JsonValue.Obj(LinkedHashMap(it))) }
            else -> ""
        }
        return clean(short + detail).take(160)
    }

    fun clean(text: String): String = Redaction.sanitize(text).replace(Regex("\\s+"), " ").trim().take(500)

    private const val MAX_STEPS = 500
}
