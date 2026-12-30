package dev.assay

/** The "Add from GitHub" picker: loaded repositories, the search text and the selection. */
data class PickerState(
    val items: List<RepoSummary> = emptyList(),
    val nextPage: Int? = null,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val query: String = "",
    val selected: Set<String> = emptySet(),
    val selfHostedPrivate: Boolean = false,
    val runnerLabel: String = DEFAULT_SELF_HOSTED_LABEL,
    /** The self-hosted runner takes one job and is then destroyed; only then does Assay build the app there. */
    val ephemeralRunner: Boolean = false,
    val results: List<FleetResult>? = null,
    val message: UiMessage? = null,
) {
    /** Loaded repositories whose name contains the search text, case-insensitively. */
    val visible: List<RepoSummary>
        get() = query.trim().let { q -> if (q.isEmpty()) items else items.filter { it.ref.slug.contains(q, ignoreCase = true) } }

    companion object {
        const val DEFAULT_SELF_HOSTED_LABEL = "self-hosted"

        /**
         * Archived repositories cannot take a pull request, and without push access nor can the rest. Private
         * repositories are part of Assay Pro.
         */
        fun selectable(item: RepoSummary, pro: Boolean = true): Boolean = !item.archived && item.canPush && (pro || !item.isPrivate)
    }
}
