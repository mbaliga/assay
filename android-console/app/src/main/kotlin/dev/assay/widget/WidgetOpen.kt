package dev.assay.widget

import android.content.Intent
import com.asystemofcells.widgetkit.WidgetKit
import dev.assay.ConsoleUiState
import dev.assay.FindingsFilter
import dev.assay.FindingsLoad
import dev.assay.FindingsView

/** The only screens a widget press can open. Each is a place to look or to start something by hand; none starts anything. */
enum class WidgetOpen(val word: String) {
    BENCH("bench"),
    RELEASE("release"),
    FINDINGS("findings"),
    CHANGES("changes"),
    RUNS("runs"),
    REPOS("repos"),

    /** The file picker for the check on this phone. Choosing a file is what starts it. */
    SCAN("scan");

    companion object {
        /** Null for anything that is not a widget press with a word from this list. */
        fun of(intent: Intent?): WidgetOpen? =
            if (intent?.action != Intent.ACTION_VIEW) null else intent.getStringExtra(WidgetKit.EXTRA_OPEN)?.let { word -> entries.firstOrNull { it.word == word } }

        /** [ui] with every open screen closed and, when there is only one app, that app's own screen open. No network. */
        fun apply(open: WidgetOpen, ui: ConsoleUiState): ConsoleUiState {
            val clear = ui.copy(
                overlay = null, picker = null, findingsView = null, candidateView = null, runDetailKey = null, modelsOpen = false,
                releaseKey = null, pro = ui.pro.copy(open = false),
            )
            val only = ui.targets.singleOrNull() ?: return clear
            val key = only.target.key
            return when (open) {
                RELEASE -> clear.copy(releaseKey = key)
                FINDINGS -> if (only.findings == null) clear else clear.copy(findingsView = FindingsView(key))
                CHANGES -> if ((only.findings as? FindingsLoad.Ready)?.snapshot?.diff == null) clear else clear.copy(findingsView = FindingsView(key, FindingsFilter(onlyNew = true)))
                BENCH, RUNS, REPOS, SCAN -> clear
            }
        }
    }
}
