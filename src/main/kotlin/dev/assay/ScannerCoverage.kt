package dev.assay

/**
 * `runs/<runId>/scanners.v1.json`: which of the four scanners ran in this audit. It sits beside the ratified tree
 * (like `accepted-risk.v1.json`) and does not change it. A release check reads Ready only when every one of the
 * four scanners ran, across the audit's passes; a scanner that was not asked for is recorded as `not-run`, so a run
 * without MobSF can never say "every scanner ran".
 */
object ScannerCoverage {
    const val FILE = "scanners.v1.json"
    const val RAN = "ran"
    const val FAILED = "failed"
    const val UNAVAILABLE = "unavailable"
    const val NOT_RUN = "not-run"

    fun states(outcomes: List<ScannerOutcome>): Map<Scanner, String> = Scanner.entries.associateWith { scanner ->
        when (outcomes.firstOrNull { it.scanner == scanner }) {
            null -> NOT_RUN
            is ScannerOutcome.Success -> RAN
            is ScannerOutcome.Failed -> FAILED
            is ScannerOutcome.Unavailable -> UNAVAILABLE
        }
    }

    fun encode(outcomes: List<ScannerOutcome>): String = Json.stringify(
        Json.obj(
            "schemaVersion" to Json.str("1.0.0"),
            "scanners" to Json.obj(*states(outcomes).map { (scanner, state) -> scanner.wireName to Json.str(state) }.toTypedArray()),
        ),
        pretty = true,
    ) + "\n"
}
