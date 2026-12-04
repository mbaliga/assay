package dev.assay.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Where a rung of the proof ladder stands. Every state has a word and a shape, never only a colour. */
enum class StepState(val word: String) { DONE("done"), PENDING("not yet"), FAILED("failed"), UNKNOWN("no longer applies") }

data class LadderStep(val label: String, val state: StepState)

/**
 * The proof ladder for a candidate's ledger state: proposed, proven, decided by a person, applied. It is read from the
 * lifecycle alone, so it can never claim more than the ledger says. Only `proof_passed` and later states say the proof passed.
 */
fun ladderSteps(lifecycle: String): List<LadderStep> {
    val done = StepState.DONE
    val no = StepState.PENDING
    return when (lifecycle) {
        "detected" -> listOf("Fix proposed" to no, "Proof passed" to no, "Approved by a person" to no, "Applied" to no)
        "proposed" -> listOf("Fix proposed" to done, "Proof passed" to no, "Approved by a person" to no, "Applied" to no)
        "proof_failed" -> listOf("Fix proposed" to done, "Proof passed" to StepState.FAILED, "Approved by a person" to no, "Applied" to no)
        "proof_passed" -> listOf("Fix proposed" to done, "Proof passed" to done, "Approved by a person" to no, "Applied" to no)
        "approved" -> listOf("Fix proposed" to done, "Proof passed" to done, "Approved by a person" to done, "Applied" to no)
        "applied" -> listOf("Fix proposed" to done, "Proof passed" to done, "Approved by a person" to done, "Applied" to done)
        "rejected" -> listOf("Fix proposed" to done, "Proof passed" to done, "Rejected by a person" to StepState.FAILED, "Applied" to no)
        else -> listOf("Fix proposed" to StepState.UNKNOWN, "Proof passed" to StepState.UNKNOWN, "Approved by a person" to StepState.UNKNOWN, "Applied" to StepState.UNKNOWN)
    }.map { LadderStep(it.first, it.second) }
}

/** True from the moment the engine's proof gate passed. The words about the proof are only ever shown when this is true. */
fun proofPassed(lifecycle: String) = lifecycle in setOf("proof_passed", "approved", "applied", "rejected")

private fun glyphFor(state: StepState) = when (state) {
    StepState.DONE -> Glyph.CHECK_CIRCLE
    StepState.PENDING -> Glyph.CIRCLE_DASHED
    StepState.FAILED -> Glyph.CROSS
    StepState.UNKNOWN -> Glyph.CLOCK
}

/** The ladder as a picture: one rung per line, each a shape, its label and its state in words. */
@Composable
fun ProofLadder(lifecycle: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ladderSteps(lifecycle).forEach { step ->
            val spoken = "${step.label}: ${step.state.word}"
            Row(
                Modifier.semantics(mergeDescendants = true) { contentDescription = spoken },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlyphMark(glyphFor(step.state), MaterialTheme.colorScheme.onSurface)
                Text(step.label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (step.state == StepState.DONE) FontWeight.SemiBold else FontWeight.Normal)
                Text(step.state.word, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The ladder as one compact row for the Expert view. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProofLadderRow(lifecycle: String, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ladderSteps(lifecycle).forEach { step ->
            Row(
                Modifier.semantics(mergeDescendants = true) { contentDescription = "${step.label}: ${step.state.word}" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                GlyphMark(glyphFor(step.state), MaterialTheme.colorScheme.onSurface)
                Text("${step.label.substringBefore(' ')} ${step.state.word}", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

const val HOLD_MILLIS = 600

/**
 * A control that acts only when held for [HOLD_MILLIS] ms. A ring around the cell fills while it is held, and letting go
 * early cancels. For TalkBack and switch users the same action is a long-click on the control, so nobody needs a
 * timed hold to use it. A plain tap does nothing except tell the person to hold.
 */
@Composable
fun HoldToConfirmButton(label: String, enabled: Boolean, onConfirm: () -> Unit, modifier: Modifier = Modifier) {
    var progress by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onConfirm)
    val onSurface = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier
            .defaultMinSize(minHeight = 48.dp)
            .border(1.5.dp, if (enabled) onSurface else MaterialTheme.colorScheme.outline, shape)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "$label; hold to confirm"
                if (enabled) onLongClick(label = label) { latest(); true }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = {
                    val job = scope.launch {
                        animate(0f, 1f, animationSpec = tween(HOLD_MILLIS, easing = LinearEasing)) { v, _ -> progress = v }
                        latest()
                    }
                    tryAwaitRelease()
                    val completed = progress >= 1f
                    if (!completed) job.cancel()
                    progress = 0f
                })
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(26.dp)) {
                val w = 3.dp.toPx()
                val inset = w / 2
                drawCircle(onSurface.copy(alpha = 0.35f), radius = size.minDimension / 2 - inset, style = Stroke(width = 1.5.dp.toPx()))
                drawArc(
                    color = onSurface, startAngle = -90f, sweepAngle = 360f * progress, useCenter = false,
                    topLeft = Offset(inset, inset), size = Size(size.width - w, size.height - w), style = Stroke(width = w, cap = StrokeCap.Round),
                )
            }
        }
        Text("$label (hold)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}
