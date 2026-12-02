package dev.assay.ai

/** Builds a [ModelProvider] from a spec string such as `off`, `asom`, `cloud:openai` or `fake`. */
object ProviderFactory {
    const val ASOM_BASE_URL = "http://127.0.0.1:11435/v1"
    const val ANTHROPIC_DEFAULT_MODEL = "claude-sonnet-5-5"

    private val openAiPresets = mapOf(
        "openai" to "https://api.openai.com/v1",
        "deepseek" to "https://api.deepseek.com/v1",
        "grok" to "https://api.x.ai/v1",
        "gemini" to "https://generativelanguage.googleapis.com/v1beta/openai",
    )
    private const val VALID_SPECS =
        "off, asom, cloud:anthropic, cloud:openai, cloud:deepseek, cloud:grok, cloud:gemini, fake (CI only)"

    /** Returns null for `off`; throws [AiException] (NOT_CONFIGURED) for anything unusable. */
    fun fromSpec(spec: String, env: Map<String, String> = System.getenv()): ModelProvider? {
        val s = spec.trim()
        return when {
            s == "off" -> null
            s == "asom" -> OpenAiCompatProvider(
                ASOM_BASE_URL,
                env["ASSAY_MODEL"]?.takeIf { it.isNotBlank() } ?: "asom-default",
                null, ProvenanceKind.LOCAL, "asom",
            )
            s == "fake" -> {
                if (env["ASSAY_FAKE_MODEL"] != "1") {
                    throw AiException("fake provider requires ASSAY_FAKE_MODEL=1 (CI only)", AiException.Kind.NOT_CONFIGURED)
                }
                FakeProvider()
            }
            s.startsWith("cloud:") -> cloud(s.removePrefix("cloud:"), env)
            else -> throw AiException("unknown model spec; valid specs: $VALID_SPECS", AiException.Kind.NOT_CONFIGURED)
        }
    }

    private fun cloud(name: String, env: Map<String, String>): ModelProvider {
        if (name != "anthropic" && name !in openAiPresets) {
            throw AiException("unknown cloud provider; valid specs: $VALID_SPECS", AiException.Kind.NOT_CONFIGURED)
        }
        val key = env["ASSAY_MODEL_KEY"]?.trim().orEmpty()
        if (key.isEmpty()) {
            throw AiException("cloud:$name requires ASSAY_MODEL_KEY", AiException.Kind.NOT_CONFIGURED)
        }
        val model = env["ASSAY_MODEL"]?.trim().orEmpty()
        if (name == "anthropic") {
            return AnthropicProvider(key, model.ifEmpty { ANTHROPIC_DEFAULT_MODEL })
        }
        if (model.isEmpty()) throw AiException("cloud:$name requires ASSAY_MODEL", AiException.Kind.NOT_CONFIGURED)
        return OpenAiCompatProvider(openAiPresets.getValue(name), model, key, ProvenanceKind.CLOUD, name)
    }
}
