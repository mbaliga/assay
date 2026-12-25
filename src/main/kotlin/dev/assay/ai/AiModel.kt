package dev.assay.ai

import dev.assay.Redaction
import dev.assay.Scanner
import dev.assay.Severity

/**
 * The AI layer's types. By construction nothing here can carry or build a `Finding`: the layer takes an
 * [AiFindingInput] (a read-only view of a finding a scanner already produced) and returns text-shaped
 * results ([Triage], [Explanation], [PatchProposal], [ProvingTestSource]). BUILD-SPEC rule 1.
 */
enum class ProviderKind { LOCAL, CLOUD, FAKE }

/** Where a completion came from. Cloud is a "watched object": it is always labelled, never silent. */
data class Provenance(val kind: ProviderKind, val providerId: String, val model: String) {
    init {
        require(providerId.matches(ID) && model.matches(MODEL)) { "invalid provenance" }
    }

    fun label(): String = when (kind) {
        ProviderKind.LOCAL -> "on-device ($providerId, $model)"
        ProviderKind.CLOUD -> "cloud ($providerId, $model)"
        ProviderKind.FAKE -> "FAKE test provider ($model), not a real model"
    }

    companion object {
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,63}")
        private val MODEL = Regex("[A-Za-z0-9._:/-]{1,128}")
    }
}

data class Completion(val text: String, val provenance: Provenance)

class AiException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** One method, no vendor SDK. Implementations are in [Providers]. */
interface ModelProvider {
    val provenance: Provenance
    fun complete(system: String, user: String, maxTokens: Int = 1024): Completion
}

/**
 * What the model is allowed to see about a finding. Built from a scanner's finding, never the other
 * way round. Gitleaks findings are refused outright: a secret's location, message and context never
 * leave the runner, whatever provider is configured.
 */
data class AiFindingInput(
    val fingerprint: String,
    val scanner: Scanner,
    val ruleId: String,
    val severity: Severity,
    val message: String,
    val file: String,
    val line: Int,
    val snippet: String,
) {
    companion object {
        const val MAX_FIELD = 2_000

        fun of(
            fingerprint: String,
            scanner: Scanner,
            ruleId: String,
            severity: Severity,
            message: String,
            file: String,
            line: Int,
            context: String,
        ): AiFindingInput {
            if (scanner == Scanner.GITLEAKS) throw AiRefusal("Secret findings are never sent to a model.")
            if (dev.assay.CredentialRules.isCredential(scanner, ruleId)) {
                throw AiRefusal("This finding is about a password or key, so it is never sent to a model.")
            }
            return AiFindingInput(
                fingerprint, scanner, ruleId, severity,
                Redaction.sanitize(message).take(MAX_FIELD), file, line, Redaction.sanitize(context).take(MAX_FIELD),
            )
        }
    }
}

/** A refusal by policy, not a failure: the caller skips the finding and carries on. */
class AiRefusal(message: String) : Exception(message)

enum class Exploitability { LIKELY, UNLIKELY, UNKNOWN }

/**
 * An opinion about a finding. It never changes the finding's severity: SeverityPolicy (and its pinned
 * floors) stays the only authority, so [agreesWithSeverity] is recorded as a note, not applied.
 */
data class Triage(val exploitability: Exploitability, val agreesWithSeverity: Boolean, val note: String, val provenance: Provenance)

data class Explanation(val text: String, val provenance: Provenance)

data class PatchProposal(val unifiedDiff: String, val rationale: String, val provenance: Provenance)

enum class TestKind { REGRESSION, EXPLOIT_POC }

data class ProvingTestSource(val kind: TestKind, val language: String, val source: String, val provenance: Provenance)
