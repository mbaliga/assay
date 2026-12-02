package dev.assay.ai

/**
 * `--ai off|fake|asom|cloud:<provider>`. Keys come from the environment (`ASSAY_MODEL_KEY`), never from a
 * file in the repository, and are sent only to the chosen provider's own host.
 */
object AiConfig {
    const val ASOM_BASE = "http://127.0.0.1:11435/v1"

    private val cloudBases = mapOf(
        "openai" to "https://api.openai.com/v1",
        "deepseek" to "https://api.deepseek.com/v1",
        "grok" to "https://api.x.ai/v1",
        "gemini" to "https://generativelanguage.googleapis.com/v1beta/openai",
    )
    private val defaultModels = mapOf(
        "anthropic" to "claude-sonnet-5-5",
        "openai" to "gpt-4o-mini",
        "deepseek" to "deepseek-chat",
        "grok" to "grok-2",
        "gemini" to "gemini-2.0-flash",
    )

    fun isValidSpec(spec: String): Boolean =
        spec == "off" || spec == "fake" || spec == "asom" ||
            (spec.startsWith("cloud:") && spec.removePrefix("cloud:") in (cloudBases.keys + "anthropic"))

    /** Null for `off`. Throws [AiException] when a cloud key is missing, never falls back silently. */
    fun resolve(spec: String, env: Map<String, String>): ModelProvider? {
        require(isValidSpec(spec)) { "unknown --ai '$spec' (use off, fake, asom or cloud:<${(cloudBases.keys + "anthropic").sorted().joinToString("|")}>)" }
        val model = env["ASSAY_MODEL"]?.takeIf { it.isNotBlank() }
        return when {
            spec == "off" -> null
            spec == "fake" -> FakeProvider()
            spec == "asom" -> OpenAiCompatProvider(ASOM_BASE, null, model ?: "asom-default", ProviderKind.LOCAL, "asom")
            else -> {
                val provider = spec.removePrefix("cloud:")
                val key = env["ASSAY_MODEL_KEY"]?.takeIf { it.isNotBlank() }
                    ?: throw AiException("--ai $spec needs the ASSAY_MODEL_KEY environment variable")
                val chosen = model ?: defaultModels.getValue(provider)
                if (provider == "anthropic") AnthropicProvider(key, chosen)
                else OpenAiCompatProvider(cloudBases.getValue(provider), key, chosen, ProviderKind.CLOUD, provider)
            }
        }
    }
}
