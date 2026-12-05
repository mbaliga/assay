package dev.assay.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.asystemofcells.hyle.cells.rememberHyleHaptics

/** The three touch responses the console gives, in Hyle's vocabulary. Off means every call does nothing. */
interface Feedback {
    /** A room parked after a swipe, pull, key or action. */
    fun settle()

    /** A hold-to-approve completed. */
    fun confirm()

    /** A rejection was confirmed. */
    fun reject()

    companion object {
        val None = object : Feedback {
            override fun settle() = Unit
            override fun confirm() = Unit
            override fun reject() = Unit
        }
    }
}

/** Hyle's haptics when [enabled]; nothing when not. [sink] lets tests record what would have been felt. */
@Composable
fun rememberFeedback(enabled: Boolean, sink: Feedback? = null): Feedback {
    val haptics = rememberHyleHaptics()
    return remember(enabled, sink, haptics) {
        if (!enabled) Feedback.None
        else sink ?: object : Feedback {
            override fun settle() { haptics.settle() }
            override fun confirm() { haptics.confirm() }
            override fun reject() { haptics.reject() }
        }
    }
}

/** True when the person has turned animations off in the phone's settings. The loader then only fades. */
@Composable
fun reducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}

const val LOADER_MILLIS = 800

/**
 * One cell with a nucleus divides into the five cells that are the rooms (west, north, the Bench at the centre, east,
 * south), which settle and fade into the screen. Under a second, and a tap skips it. With animations off in the phone's
 * settings it is a short fade of the finished cells instead.
 */
@Composable
fun CellGrowthLoader(onDone: () -> Unit) {
    val reduced = reducedMotion()
    val progress = remember { Animatable(0f) }
    LaunchedEffect(reduced) {
        progress.animateTo(1f, tween(if (reduced) 160 else LOADER_MILLIS, easing = LinearEasing))
        onDone()
    }
    val ink = MaterialTheme.colorScheme.onSurface
    val violet = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .fillMaxSize()
            .clickable(role = Role.Button, onClickLabel = "Skip") { onDone() }
            .semantics { contentDescription = "Starting Assay. Tap to skip." },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(220.dp).alpha(if (progress.value > 0.85f) (1f - progress.value) / 0.15f else 1f)) {
            val t = if (reduced) 1f else progress.value
            val c = Offset(size.width / 2, size.height / 2)
            val unit = size.minDimension * 0.30f
            // 0 to 0.3: the first cell and its nucleus grow. 0.3 to 0.85: it divides and the cells settle into the compass.
            val grow = (t / 0.3f).coerceIn(0f, 1f)
            val split = ((t - 0.3f) / 0.55f).coerceIn(0f, 1f)
            val offsets = listOf(Offset(-1f, 0f), Offset(0f, -1f), Offset(1f, 0f), Offset(0f, 1f))
            val cellR = size.minDimension * (0.10f + 0.04f * grow) * (1f - 0.18f * split)
            drawPath(cellPath(c, cellR), ink, style = Stroke(width = 3.dp.toPx()))
            offsets.forEach { o ->
                val at = Offset(c.x + o.x * unit * split, c.y + o.y * unit * split)
                if (split > 0f) drawPath(cellPath(at, cellR), ink.copy(alpha = split), style = Stroke(width = 3.dp.toPx()))
            }
            drawPath(cellPath(c, cellR * 0.38f), violet, style = Fill)
        }
    }
}

/** Density, provided once at the root. */
val LocalDensityChoice = compositionLocalOf { dev.assay.Density.COMFORTABLE }

/** A list line's vertical padding: [comfortable] normally, [compact] when the person chose Compact. */
@Composable
fun lineGap(comfortable: Dp, compact: Dp): Dp = if (LocalDensityChoice.current == dev.assay.Density.COMPACT) compact else comfortable

/**
 * A swipe on one list line: left and right each do one thing, or nothing when null. The line takes the drag, so a
 * swipe that starts on a line does not also move rooms; a swipe that starts elsewhere still does. Every action here
 * also exists as a visible control (overflow menu, Review, Bookmark).
 */
@Composable
internal fun Modifier.lineSwipes(onLeft: (() -> Unit)?, onRight: (() -> Unit)?): Modifier {
    if (onLeft == null && onRight == null) return this
    val left by rememberUpdatedState(onLeft)
    val right by rememberUpdatedState(onRight)
    return pointerInput(Unit) {
        var total = 0f
        val threshold = 72.dp.toPx()
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragCancel = { total = 0f },
            onDragEnd = {
                when {
                    total <= -threshold -> left?.invoke()
                    total >= threshold -> right?.invoke()
                }
                total = 0f
            },
        ) { _, amount -> total += amount }
    }
}

/** How a mark shows life. Always finite, so nothing animates forever, and still when animations are off. */
enum class CellLife { NONE, RUNNING, FAILED }

/** Running: the mark swells and settles three times. Failed: it contracts once and relaxes. Nothing else moves. */
@Composable
internal fun Modifier.cellLife(life: CellLife): Modifier {
    if (life == CellLife.NONE) return this
    val reduced = reducedMotion()
    val scale = remember { Animatable(1f) }
    LaunchedEffect(life, reduced) {
        if (reduced) return@LaunchedEffect
        when (life) {
            CellLife.RUNNING -> repeat(3) {
                scale.animateTo(1.2f, tween(450))
                scale.animateTo(1f, tween(450))
            }
            CellLife.FAILED -> {
                scale.animateTo(0.7f, tween(220))
                scale.animateTo(1f, tween(320))
            }
            CellLife.NONE -> Unit
        }
    }
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}
