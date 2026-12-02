package dev.assay.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.lerp
import com.asystemofcells.hyle.theme.HyleColors
import com.asystemofcells.hyle.theme.LocalHyleColors
import com.asystemofcells.hyle.theme.darkHyleColors
import com.asystemofcells.hyle.theme.lightHyleColors

/**
 * Hyle's palette, mapped onto Material roles. Hyle's own outline and hairline are meant for crisp 1dp edges on OLED
 * and are too faint for a control's border (3:1 is the floor), so [outline] leans toward Hyle's mid-text colour.
 */
private fun scheme(c: HyleColors, dark: Boolean): ColorScheme {
    val outline = lerp(c.outline, c.textMid, if (dark) 0.5f else 0.6f)
    return if (dark) {
        darkColorScheme(
            primary = c.violet, onPrimary = c.onViolet, primaryContainer = c.raised, onPrimaryContainer = c.textHigh,
            background = c.ink, onBackground = c.textHigh, surface = c.ink, onSurface = c.textHigh,
            surfaceVariant = c.raised, onSurfaceVariant = c.textMid, surfaceContainer = c.raised, surfaceContainerHigh = c.inset,
            outline = outline, outlineVariant = outline,
            // Errors are marked by a cross and the word "Error", never by red: colour never carries state alone.
            error = c.textHigh, onError = c.ink,
        )
    } else {
        lightColorScheme(
            primary = c.violet, onPrimary = c.raised, primaryContainer = c.inset, onPrimaryContainer = c.textHigh,
            background = c.ink, onBackground = c.textHigh, surface = c.ink, onSurface = c.textHigh,
            surfaceVariant = c.inset, onSurfaceVariant = c.textMid, surfaceContainer = c.raised, surfaceContainerHigh = c.inset,
            outline = outline, outlineVariant = outline,
            error = c.textHigh, onError = c.raised,
        )
    }
}

/** Dark is primary. Hyle's components read [LocalHyleColors], so it is provided here from the same palette. */
@Composable
fun AssayTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val hyle = if (darkTheme) darkHyleColors() else lightHyleColors()
    CompositionLocalProvider(LocalHyleColors provides hyle) {
        MaterialTheme(colorScheme = scheme(hyle, darkTheme), content = content)
    }
}
