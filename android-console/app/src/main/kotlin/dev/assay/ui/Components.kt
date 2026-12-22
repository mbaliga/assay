package dev.assay.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.assay.RunDisplay

/** Shapes that carry state. Drawn on a canvas so they never depend on font coverage. */
enum class Glyph {
    DIAMOND_FILLED, DIAMOND_OUTLINE, TRIANGLE, CIRCLE_OUTLINE, CIRCLE_DASHED, PLAY, CHECK_CIRCLE,
    HALF_CIRCLE, CROSS, QUESTION, CLOCK, DOT,
}

@Composable
fun GlyphMark(glyph: Glyph, color: Color, modifier: Modifier = Modifier) {
    // 14sp so the mark scales with the user's font size, like the label beside it.
    val side = with(LocalDensity.current) { 14.sp.toDp() }
    Canvas(modifier.size(side)) { drawGlyph(glyph, color) }
}

/**
 * A plant cell: a hexagon with straight walls and softly rounded junctions, not a circle. Every mark that used to be a
 * circle is now this shape, so marks read as cells of one tissue. [corner] is how much of each wall the junction takes.
 */
internal fun cellPath(c: Offset, r: Float, corner: Float = 0.26f): Path {
    val pts = List(6) { i ->
        val a = Math.toRadians(-90.0 + 60.0 * i)
        Offset(c.x + (r * 1.08f) * Math.cos(a).toFloat(), c.y + (r * 1.08f) * Math.sin(a).toFloat())
    }
    fun toward(from: Offset, to: Offset) = Offset(from.x + (to.x - from.x) * corner, from.y + (to.y - from.y) * corner)
    return Path().apply {
        for (i in 0 until 6) {
            val prev = pts[(i + 5) % 6]; val v = pts[i]; val next = pts[(i + 1) % 6]
            val start = toward(v, prev); val end = toward(v, next)
            if (i == 0) moveTo(start.x, start.y) else lineTo(start.x, start.y)
            quadraticTo(v.x, v.y, end.x, end.y)
        }
        close()
    }
}

internal fun DrawScope.drawGlyph(glyph: Glyph, color: Color) {
    val s = size.minDimension
    val stroke = Stroke(width = s * 0.14f, cap = StrokeCap.Round)
    val c = Offset(size.width / 2, size.height / 2)
    val r = s * 0.42f
    fun diamond(): Path = Path().apply {
        moveTo(c.x, c.y - r); lineTo(c.x + r, c.y); lineTo(c.x, c.y + r); lineTo(c.x - r, c.y); close()
    }
    when (glyph) {
        Glyph.DIAMOND_FILLED -> drawPath(diamond(), color, style = Fill)
        Glyph.DIAMOND_OUTLINE -> drawPath(diamond(), color, style = stroke)
        Glyph.TRIANGLE -> drawPath(
            Path().apply {
                moveTo(c.x, c.y - r); lineTo(c.x + r, c.y + r * 0.8f); lineTo(c.x - r, c.y + r * 0.8f); close()
            },
            color,
            style = Fill,
        )
        Glyph.CIRCLE_OUTLINE -> drawPath(cellPath(c, r), color, style = stroke)
        Glyph.CIRCLE_DASHED -> drawPath(
            cellPath(c, r), color,
            style = Stroke(width = s * 0.14f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(s * 0.18f, s * 0.14f))),
        )
        Glyph.PLAY -> drawPath(
            Path().apply { moveTo(c.x - r * 0.6f, c.y - r); lineTo(c.x + r, c.y); lineTo(c.x - r * 0.6f, c.y + r); close() },
            color,
            style = Fill,
        )
        Glyph.CHECK_CIRCLE -> {
            drawPath(cellPath(c, r), color, style = stroke)
            drawPath(
                Path().apply { moveTo(c.x - r * 0.45f, c.y); lineTo(c.x - r * 0.1f, c.y + r * 0.4f); lineTo(c.x + r * 0.5f, c.y - r * 0.35f) },
                color,
                style = stroke,
            )
        }
        Glyph.HALF_CIRCLE -> {
            drawPath(cellPath(c, r), color, style = stroke)
            clipRect(left = c.x, top = 0f, right = size.width, bottom = size.height) { drawPath(cellPath(c, r), color, style = Fill) }
        }
        Glyph.CROSS -> {
            drawLine(color, Offset(c.x - r * 0.7f, c.y - r * 0.7f), Offset(c.x + r * 0.7f, c.y + r * 0.7f), stroke.width, StrokeCap.Round)
            drawLine(color, Offset(c.x + r * 0.7f, c.y - r * 0.7f), Offset(c.x - r * 0.7f, c.y + r * 0.7f), stroke.width, StrokeCap.Round)
        }
        Glyph.QUESTION -> {
            drawPath(cellPath(c, r), color, style = stroke)
            drawCircle(color, s * 0.06f, Offset(c.x, c.y + r * 0.35f), style = Fill)
            drawLine(color, Offset(c.x, c.y - r * 0.5f), Offset(c.x, c.y + r * 0.05f), stroke.width, StrokeCap.Round)
        }
        Glyph.CLOCK -> {
            drawPath(cellPath(c, r), color, style = stroke)
            drawLine(color, c, Offset(c.x, c.y - r * 0.6f), stroke.width, StrokeCap.Round)
            drawLine(color, c, Offset(c.x + r * 0.45f, c.y), stroke.width, StrokeCap.Round)
        }
        Glyph.DOT -> drawPath(cellPath(c, r * 0.55f), color, style = Fill)
    }
}

/** Label + shape + luminance: the only way state is shown. */
@Composable
private fun StateChip(
    glyph: Glyph,
    label: String,
    describedAs: String,
    modifier: Modifier = Modifier,
    luminance: Float = 1f,
    dashed: Boolean = false,
    filled: Boolean = false,
    strike: Boolean = false,
    life: CellLife = CellLife.NONE,
) {
    val on = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(50)
    val borderModifier = if (dashed) {
        Modifier.drawDashedOutline(on)
    } else {
        Modifier.border(1.5.dp, on, shape)
    }
    Row(
        modifier
            .clearAndSetSemantics { contentDescription = describedAs }
            .then(borderModifier)
            .let { if (filled) it.background(on.copy(alpha = 0.14f), shape) else it }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.alpha(luminance).cellLife(life)) { GlyphMark(glyph, on) }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = on,
            textDecoration = if (strike) TextDecoration.LineThrough else null,
        )
    }
}

@Composable
fun StatusChip(display: RunDisplay, modifier: Modifier = Modifier) {
    val glyph = when (display) {
        RunDisplay.QUEUED -> Glyph.CIRCLE_DASHED
        RunDisplay.RUNNING -> Glyph.PLAY
        RunDisplay.COMPLETE -> Glyph.CHECK_CIRCLE
        RunDisplay.PARTIAL -> Glyph.HALF_CIRCLE
        RunDisplay.FAILED -> Glyph.CROSS
        RunDisplay.UNVERIFIED, RunDisplay.UNKNOWN -> Glyph.QUESTION
    }
    StateChip(
        glyph = glyph,
        label = display.label,
        describedAs = "Run status: ${display.label}",
        dashed = display == RunDisplay.QUEUED,
        filled = display == RunDisplay.COMPLETE,
        life = when (display) { RunDisplay.RUNNING -> CellLife.RUNNING; RunDisplay.FAILED -> CellLife.FAILED; else -> CellLife.NONE },
        modifier = modifier,
    )
}

@Composable
fun SeverityChip(severity: String, modifier: Modifier = Modifier) {
    val (glyph, step) = when (severity) {
        "SEV1" -> Glyph.DIAMOND_FILLED to 0
        "SEV2" -> Glyph.DIAMOND_OUTLINE to 1
        "SEV3" -> Glyph.TRIANGLE to 2
        else -> Glyph.CIRCLE_OUTLINE to 3
    }
    StateChip(glyph, severity, "Severity $severity", luminance = HyleTokens.severityLuminance[step], modifier = modifier)
}

/** Candidate lifecycle: proposed dashed, proof_passed solid + check, approved filled, rejected struck + ✕, stale dimmed + clock. */
@Composable
fun LifecycleChip(lifecycle: String, modifier: Modifier = Modifier) {
    val label = lifecycle.replace('_', ' ')
    when (lifecycle) {
        "proposed" -> StateChip(Glyph.CIRCLE_DASHED, label, "Candidate $label", dashed = true, modifier = modifier)
        "proof_passed" -> StateChip(Glyph.CHECK_CIRCLE, label, "Candidate $label", modifier = modifier)
        "approved", "applied" -> StateChip(Glyph.DOT, label, "Candidate $label", filled = true, modifier = modifier)
        "rejected" -> StateChip(Glyph.CROSS, label, "Candidate $label", strike = true, modifier = modifier)
        "stale" -> StateChip(Glyph.CLOCK, label, "Candidate $label", luminance = 0.6f, modifier = modifier)
        else -> StateChip(Glyph.CIRCLE_OUTLINE, label, "Candidate $label", modifier = modifier)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .padding(top = 28.dp, bottom = 10.dp)
            .semantics { heading() },
    )
}

@Composable
fun Hairline() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
}

@Composable
fun Mono(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/** A short line with an info toggle; the explanation lives behind it instead of cluttering the page. */
@Composable
fun InfoLine(headline: String, info: String, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(headline, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(role = Role.Button, onClickLabel = if (open) "Hide details" else "Show details") { open = !open }
                    .semantics { contentDescription = if (open) "Hide details about $headline" else "Show details about $headline" },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(24.dp).border(1.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Text("i", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
            }
        }
        if (open) Muted(info, Modifier.padding(bottom = 8.dp))
    }
}

@Composable
fun VerticalGap(height: Int = 12) {
    Spacer(Modifier.height(height.dp))
}

@Composable
fun MessageLine(text: String, isError: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.padding(top = 3.dp)) { GlyphMark(if (isError) Glyph.CROSS else Glyph.CHECK_CIRCLE, MaterialTheme.colorScheme.onSurface) }
        Text(
            (if (isError) "Error: " else "") + text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { contentDescription = (if (isError) "Error: " else "") + text },
        )
    }
}

/**
 * A switch with its label as ONE control: TalkBack reads "<label>, switch, on/off" and the whole row
 * is the tap target. A bare Switch next to a Text would be announced without its label.
 */
@Composable
fun LabeledSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Hyle's toggle draws the state (thumb position, then fill); the row is the one control TalkBack reads.
        com.asystemofcells.hyle.component.HyleToggle(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** One choice among several. Shape (an outline and the word "selected") and weight carry the state, not colour. */
@Composable
fun ChoiceRow(label: String, description: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
    Column(
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .padding(vertical = 4.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .then(if (selected) Modifier.border(1.5.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label + if (selected) " (selected)" else "", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Muted(description, Modifier.padding(top = 2.dp))
    }
}

/**
 * Hyle's button with the Button role, so TalkBack says what it is. Primary (violet) for the one thing to do on a
 * screen, secondary (raised, hairline edge) for the rest. Labels are kept short: Hyle's button is one line.
 */
@Composable
fun AssayButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, secondary: Boolean = false) {
    com.asystemofcells.hyle.cells.HyleButton(
        text = text,
        onClick = onClick,
        modifier = modifier.semantics { role = Role.Button },
        enabled = enabled,
        secondary = secondary,
    )
}

/** Hyle's chip for one choice among several. Selected says so in shape (a check) and words, not only in colour. */
@Composable
fun ChoiceChip(selected: Boolean, onClick: () -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    com.asystemofcells.hyle.cells.HyleChip(
        selected = selected,
        onClick = onClick,
        label = if (selected) "\u2713 $label" else label,
        modifier = modifier.semantics { this.selected = selected },
        enabled = enabled,
    )
}

/** A check box drawn as a mark: an outlined cell, filled with a check when ticked. The row around it is the control. */
@Composable
fun CheckMark(checked: Boolean, enabled: Boolean, modifier: Modifier = Modifier) {
    val on = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    val side = with(LocalDensity.current) { 20.sp.toDp() }
    Canvas(modifier.size(side)) {
        val s = size.minDimension
        val stroke = Stroke(width = s * 0.1f, cap = StrokeCap.Round)
        val inset = s * 0.08f
        val rect = Size(s - inset * 2, s - inset * 2)
        if (checked) {
            drawRoundRect(on, Offset(inset, inset), rect, androidx.compose.ui.geometry.CornerRadius(s * 0.18f), style = Fill)
            val tick = Path().apply { moveTo(s * 0.28f, s * 0.52f); lineTo(s * 0.44f, s * 0.68f); lineTo(s * 0.74f, s * 0.34f) }
            drawPath(tick, tickColour(on), style = stroke)
        } else {
            drawRoundRect(on, Offset(inset, inset), rect, androidx.compose.ui.geometry.CornerRadius(s * 0.18f), style = stroke)
        }
    }
}

/** The tick inside a filled check box: the background colour cut out of the fill, so it reads in any theme. */
private fun tickColour(fill: Color): Color = if (fill.luminance() > 0.5f) Color.Black else Color.White

/** A release-check verdict: shape, word and weight. Ready is a filled cell with a check; Not ready a cross; Not checked a dashed question. */
@Composable
fun VerdictChip(verdict: dev.assay.Verdict, modifier: Modifier = Modifier) {
    when (verdict) {
        dev.assay.Verdict.READY -> StateChip(Glyph.CHECK_CIRCLE, verdict.label, "Release check: ${verdict.label}", filled = true, modifier = modifier)
        dev.assay.Verdict.NOT_READY -> StateChip(Glyph.CROSS, verdict.label, "Release check: ${verdict.label}", modifier = modifier)
        dev.assay.Verdict.NOT_CHECKED -> StateChip(Glyph.QUESTION, verdict.label, "Release check: ${verdict.label}", dashed = true, luminance = 0.75f, modifier = modifier)
    }
}
