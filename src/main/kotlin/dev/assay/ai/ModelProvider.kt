package dev.assay.ai

/**
 * Where a completion came from. [FAKE] exists only for CI and is never produced by a real provider;
 * artifacts carrying it must never be mistaken for model output.
 */
enum class ProvenanceKind { LOCAL, CLOUD, FAKE }

/** Who produced AI text, recorded in every AI artifact next to the prompt version. */
data class AiProvenance(val kind: ProvenanceKind, val providerId: String, val model: String) {
    init {
        require(providerId.matches(Regex("[a-z0-9][a-z0-9._-]{0,63}"))) { "invalid provider id" }
        require(model.isNotBlank() && model.length <= 200 && model.none { it.isISOControl() }) { "invalid model name" }
    }
}

data class CompletionParams(
    val maxTokens: Int = 4096,
    val temperature: Double = 0.0,
    val timeoutSeconds: Long = 120,
) {
    init {
        require(maxTokens in 1..32_768) { "invalid maxTokens" }
        require(temperature in 0.0..2.0) { "invalid temperature" }
        require(timeoutSeconds in 1..600) { "invalid timeout" }
    }
}

data class Completion(val text: String, val provenance: AiProvenance)

/**
 * Typed AI failures. Messages never contain keys, prompts or response bodies beyond a short
 * provider-supplied error message. There is no silent retry and no fallback to another provider.
 */
class AiException(message: String, val kind: Kind) : RuntimeException(message) {
    enum class Kind { NOT_CONFIGURED, NETWORK, HTTP, INVALID_RESPONSE, POLICY }
}

/**
 * The one seam between Assay and a language model. Implementations: [OpenAiCompatProvider]
 * (ASOM, OpenAI, DeepSeek, Grok, Gemini's compatible endpoint), [AnthropicProvider], and the
 * CI-only [FakeProvider]. A provider only turns text into text: it has no access to findings,
 * the candidate ledger or the proof gate.
 */
interface ModelProvider {
    /** What this provider will report as the source of every completion it returns. */
    val provenance: AiProvenance

    fun complete(system: String, user: String, params: CompletionParams = CompletionParams()): Completion
}
