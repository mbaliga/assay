package dev.assay

import android.content.Context

/** Dark is the primary theme; light is for print and bright rooms; System follows the phone. */
enum class ThemeChoice(val label: String, val storageKey: String) {
    DARK("Dark", "dark"),
    LIGHT("Light", "light"),
    SYSTEM("Follow the phone", "system");

    companion object {
        fun from(key: String?): ThemeChoice = entries.firstOrNull { it.storageKey == key } ?: DARK
    }
}

/** How much room a list line takes. Compact fits more on a screen; tap targets stay at least 48 dp either way. */
enum class Density(val label: String, val storageKey: String, val blurb: String) {
    COMFORTABLE("Comfortable", "comfortable", "Roomy lines. The default."),
    COMPACT("Compact", "compact", "Tighter lines, so more fit on a screen. Controls keep their size.");

    companion object {
        fun from(key: String?): Density = entries.firstOrNull { it.storageKey == key } ?: COMFORTABLE
    }
}

/** How the person wants the console to look. Local to this phone; never sent anywhere. */
data class Appearance(val theme: ThemeChoice = ThemeChoice.DARK, val guidance: Guidance = Guidance.GUIDE,
    /** Chrome hidden: no compass bar, system bars out of the way. Rooms are reached by swipes, keys or TalkBack actions. */
    val immersive: Boolean = false,
    /** Null means the default: haptics on in regular mode, off in immersive mode. A choice overrides it either way. */
    val hapticsChoice: Boolean? = null,
    val density: Density = Density.COMFORTABLE,
) {
    val haptics: Boolean get() = hapticsChoice ?: !immersive
}

interface AppearanceStore {
    fun load(): Appearance
    fun save(value: Appearance)
}

class InMemoryAppearanceStore(private var value: Appearance = Appearance()) : AppearanceStore {
    override fun load() = value
    override fun save(value: Appearance) { this.value = value }
}

class PreferencesAppearanceStore(context: Context) : AppearanceStore {
    private val prefs = context.applicationContext.getSharedPreferences("assay_appearance", Context.MODE_PRIVATE)
    override fun load() = Appearance(
        theme = ThemeChoice.from(prefs.getString("theme", null)),
        guidance = Guidance.from(prefs.getString("guidance", null)),
        immersive = prefs.getBoolean("immersive", false),
        hapticsChoice = if (prefs.contains("haptics")) prefs.getBoolean("haptics", true) else null,
        density = Density.from(prefs.getString("density", null)),
    )
    override fun save(value: Appearance) {
        prefs.edit().putString("theme", value.theme.storageKey).putString("guidance", value.guidance.storageKey).putBoolean("immersive", value.immersive).putString("density", value.density.storageKey).also { e -> value.hapticsChoice?.let { e.putBoolean("haptics", it) } ?: e.remove("haptics") }.apply()
    }
}

/**
 * The scanner versions and digests the hosted audit installs, shown read-only in Settings. They mirror the pins in
 * `.github/workflows/assay-audit.yml`; `ScannerPinsTest` fails if the two ever differ, so this is never a second source
 * of truth that can quietly drift. The engine owns the policy; the console only displays it.
 */
object ScannerPins {
    data class Pin(val tool: String, val version: String, val sha256: String?, val how: String)

    val pins = listOf(
        Pin("Gitleaks", "8.30.1", "551f6fc83ea457d62a0d98237cbad105af8d557003051f41f3e7ca7b3f2470eb", "release archive, SHA-256 checked"),
        Pin("OSV-Scanner", "2.3.8", "bc98e15319ed0d515e3f9235287ba53cdc5535d576d24fd573978ecfe9ab92dc", "release binary, SHA-256 checked"),
        Pin("Semgrep", "1.164.0", null, "exact version from PyPI (no digest pin)"),
    )

    const val DEFAULT_SEMGREP_CONFIG = "rules/android-baseline.yml"
}

/** Every host this app can contact. Shown in Settings, About, and asserted by the network-policy test. */
object ContactableHosts {
    data class Host(val host: String, val why: String)

    val all = listOf(
        Host("api.github.com", "your repositories, workflow runs and candidates, and the token check; only when you tap a button that says GitHub"),
        Host("github.com", "opens a page in your browser, only when you tap a link"),
        Host(
            "Google Play, through the Play Store app on this phone",
            "the price of Assay Pro and whether you own it, when the app starts and when you tap Buy or Restore; Google Play takes the payment",
        ),
    )
}
