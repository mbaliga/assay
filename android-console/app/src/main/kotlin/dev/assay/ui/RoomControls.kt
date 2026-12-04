package dev.assay.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Vertical room moves: pulling the Bench's content down past its top reveals the room to the north, pulling it up past
 * its end reveals the south, and the same pull in a room goes back. Only the leftover of a drag counts, after the
 * content has scrolled as far as it can, so ordinary scrolling never moves rooms.
 */
@Composable
internal fun Modifier.verticalRoomPulls(enabled: Boolean, tab: Tab, onRefresh: () -> Unit = {}, onMove: (Tab) -> Unit): Modifier {
    val threshold = with(LocalDensity.current) { 110.dp.toPx() }
    val refresh by androidx.compose.runtime.rememberUpdatedState(onRefresh)
    val connection = remember(tab, threshold) {
        object : NestedScrollConnection {
            var pulled = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) pulled += available.y
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val total = pulled
                pulled = 0f
                val target = when {
                    total >= threshold -> roomMove(tab, Direction.NORTH)
                    total <= -threshold -> roomMove(tab, Direction.SOUTH)
                    else -> null
                }
                if (target != null) onMove(target)
                // A pull down in Runs or Candidates has no room to reach, so it refreshes (the Refresh button is the parity).
                else if (total >= threshold && (tab == Tab.RUNS || tab == Tab.CANDIDATES)) refresh()
                return Velocity.Zero
            }
        }
    }
    return if (enabled) nestedScroll(connection) else this
}

/** Alt with an arrow key moves to that room, and Esc returns to the Bench. */
internal fun Modifier.roomKeys(enabled: Boolean, tab: Tab, onMove: (Tab) -> Unit): Modifier =
    if (!enabled) this else onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val direction = if (event.isAltPressed) when (event.key) {
            Key.DirectionLeft -> Direction.WEST
            Key.DirectionRight -> Direction.EAST
            Key.DirectionUp -> Direction.NORTH
            Key.DirectionDown -> Direction.SOUTH
            else -> null
        } else null
        val target = when {
            direction != null -> roomMove(tab, direction)
            event.key == Key.Escape && tab != Tab.HOME -> Tab.HOME
            else -> null
        }
        if (target != null) { onMove(target); true } else false
    }

/** What a TalkBack or switch user can do in place of a swipe or a pinch: move to each reachable room, and zoom. */
internal fun roomActionLabels(tab: Tab): List<Pair<Direction, String>> = Direction.entries.mapNotNull { d ->
    roomMove(tab, d)?.let { target -> d to (if (target == Tab.HOME) "Go to the Bench" else "Go to ${target.label}") + ", ${d.label}" }
}

internal fun Modifier.roomActions(enabled: Boolean, tab: Tab, zoomedOut: Boolean, onMove: (Tab) -> Unit, onZoom: (Boolean) -> Unit): Modifier =
    if (!enabled) this else semantics {
        val actions = ArrayList<CustomAccessibilityAction>()
        if (tab == Tab.HOME) actions += CustomAccessibilityAction(if (zoomedOut) "Zoom in to the Bench" else "Zoom out to the Portfolio") { onZoom(!zoomedOut); true }
        if (!(tab == Tab.HOME && zoomedOut)) roomActionLabels(tab).forEach { (d, label) ->
            actions += CustomAccessibilityAction(label) { roomMove(tab, d)?.let(onMove); true }
        }
        customActions = actions
    }

/**
 * The margin line shown instead of the compass in immersive mode: where you are and how many things need you, plus
 * the one tap that brings the controls back. Status is in words, in the margin, never only a colour.
 */
@Composable
fun ImmersiveStrip(roomName: String, needsYou: Int, onShowControls: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().defaultMinSize(minHeight = 48.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "$roomName · " + if (needsYou == 0) "nothing needs you" else "$needsYou need${if (needsYou == 1) "s" else ""} you",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onShowControls) { Text("Show controls") }
    }
}

/** Hides the system bars while immersive mode is on and restores them when it ends or the screen goes away. */
@Composable
fun ImmersiveSystemBars(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled, view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (enabled) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else controller?.show(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
