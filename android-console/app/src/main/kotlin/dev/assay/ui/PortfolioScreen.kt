package dev.assay.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.assay.Portfolio
import dev.assay.PortfolioCell

/**
 * The Bench zoomed out: every repository as one cell. With a single repository the Bench already is the portfolio, so
 * this says so instead of drawing a lonely cell. Tapping a cell zooms back in with that repository selected.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PortfolioScreen(targets: List<dev.assay.TargetState>, onZoomIn: () -> Unit, onOpen: (String) -> Unit) {
    ScreenTitle("Portfolio")
    Muted("Every repository at a glance. Bring two fingers together on the Bench to get here, spread them to go back, or use the buttons.")
    OutlinedButton(onClick = onZoomIn) { Text("Zoom in to the Bench") }
    VerticalGap(8)
    if (!Portfolio.hasOverview(targets)) {
        Muted(
            if (targets.isEmpty()) "Nothing to overview yet. Add a repository in Repos."
            else "You have one repository, so the Bench already is the portfolio. There is nothing more to zoom out to.",
        )
        return
    }
    Portfolio.cells(targets).forEach { PortfolioCellRow(it) { onOpen(it.key) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PortfolioCellRow(cell: PortfolioCell, onOpen: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(onClickLabel = "Open ${cell.slug} on the Bench", role = Role.Button, onClick = onOpen)
            .padding(vertical = 12.dp),
    ) {
        Text(cell.slug, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        VerticalGap(6)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusChip(cell.display)
            Text(candidatesWords(cell), style = MaterialTheme.typography.bodyMedium)
            cell.findings?.let { Text("$it finding${if (it == 1) "" else "s"}", style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

private fun candidatesWords(cell: PortfolioCell): String = when {
    cell.readyCandidates > 0 -> "${cell.readyCandidates} ready for your decision"
    cell.openCandidates > 0 -> "${cell.openCandidates} open candidate${if (cell.openCandidates == 1) "" else "s"}"
    else -> "no open candidates"
}
