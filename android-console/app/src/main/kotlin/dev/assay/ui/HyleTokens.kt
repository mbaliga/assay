package dev.assay.ui

import androidx.compose.ui.graphics.Color

/**
 * What Assay adds to the Hyle design system. Surfaces, text, outline and the violet ramp now come from Hyle itself
 * (`com.asystemofcells:hyle`, see AssayTheme); only the provenance glows from the rooms design and the severity
 * luminance steps are Assay's. Cyan #08FED5 is retired and must not be used.
 */
object HyleTokens {
    /** On-device / local provenance glow. */
    val radium = Color(0xFFCCEC75)

    /** Cloud provenance glow: the watched-object mark. */
    val alien = Color(0xFF3ED4FF)

    /** Luminance steps for SEV1..SEV4 glyphs, as a fraction of on-surface. */
    val severityLuminance = floatArrayOf(1.0f, 0.8f, 0.6f, 0.4f)
}
