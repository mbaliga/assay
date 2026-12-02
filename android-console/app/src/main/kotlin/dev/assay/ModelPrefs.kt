package dev.assay

import android.content.Context

/** Which model "Propose a fix" asks the repository's runner to use. A choice, never a key. */
interface ModelPrefs {
    fun provider(): String
    fun setProvider(spec: String)
}

object ModelChoices {
    const val DEFAULT = "cloud:anthropic"
    const val ASOM = "asom"
    const val ASOM_ADDRESS = "127.0.0.1:11435"
    val CLOUD = listOf("cloud:anthropic", "cloud:openai", "cloud:deepseek", "cloud:grok", "cloud:gemini")
    val ALL = CLOUD + ASOM + "fake"

    /** The single host each cloud provider's key is sent to. It mirrors the engine's own provider table. */
    private val hosts = mapOf(
        "cloud:anthropic" to "api.anthropic.com",
        "cloud:openai" to "api.openai.com",
        "cloud:deepseek" to "api.deepseek.com",
        "cloud:grok" to "api.x.ai",
        "cloud:gemini" to "generativelanguage.googleapis.com",
    )

    fun isValid(spec: String) = spec in ALL

    fun isCloud(spec: String) = spec.startsWith("cloud:")

    fun isLocal(spec: String) = spec == ASOM

    /** Where the runner sends the finding for this choice, or null for the test provider. */
    fun host(spec: String): String? = when {
        isCloud(spec) -> hosts[spec]
        isLocal(spec) -> ASOM_ADDRESS
        else -> null
    }

    private val names = mapOf(
        "cloud:anthropic" to "Anthropic", "cloud:openai" to "OpenAI", "cloud:deepseek" to "DeepSeek",
        "cloud:grok" to "Grok (xAI)", "cloud:gemini" to "Gemini (Google)",
    )

    fun title(spec: String): String = when {
        isCloud(spec) -> names[spec] ?: spec.removePrefix("cloud:")
        isLocal(spec) -> "ASOM"
        else -> "Test provider"
    }

    /** What the person is told they are sending code details to. */
    fun describe(spec: String): String = when {
        spec == "fake" -> "the FAKE test provider (no real model; it writes a placeholder patch)"
        isLocal(spec) -> "ASOM, a local model on your self-hosted runner ($ASOM_ADDRESS); nothing leaves that machine"
        isCloud(spec) -> "a cloud model (${spec.removePrefix("cloud:")}), an outside service"
        else -> spec
    }
}

class InMemoryModelPrefs(private var value: String = ModelChoices.DEFAULT) : ModelPrefs {
    override fun provider(): String = value
    override fun setProvider(spec: String) { if (ModelChoices.isValid(spec)) value = spec }
}

class PreferencesModelPrefs(context: Context) : ModelPrefs {
    private val prefs = context.applicationContext.getSharedPreferences("assay_models", Context.MODE_PRIVATE)
    override fun provider(): String = prefs.getString("provider", null)?.takeIf { ModelChoices.isValid(it) } ?: ModelChoices.DEFAULT
    override fun setProvider(spec: String) {
        if (ModelChoices.isValid(spec)) prefs.edit().putString("provider", spec).apply()
    }
}
