package dev.assay

import android.content.Context

/** Which model "Propose a fix" asks the repository's runner to use. A choice, never a key. */
interface ModelPrefs {
    fun provider(): String
    fun setProvider(spec: String)
}

object ModelChoices {
    const val DEFAULT = "cloud:anthropic"
    val ALL = listOf("cloud:anthropic", "cloud:openai", "cloud:deepseek", "cloud:grok", "cloud:gemini", "fake")

    fun isValid(spec: String) = spec in ALL

    fun isCloud(spec: String) = spec.startsWith("cloud:")

    /** What the person is told they are sending code details to. */
    fun describe(spec: String): String = when {
        spec == "fake" -> "the FAKE test provider (no real model; it writes a placeholder patch)"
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
