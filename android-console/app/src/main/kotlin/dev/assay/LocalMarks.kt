package dev.assay

import android.content.Context

/**
 * Things a person marks on this phone only: candidates bookmarked for later, Bench lines snoozed until the next run,
 * and the note given when rejecting. Nothing here is sent anywhere or written to the ledger.
 */
data class LocalMarks(
    val bookmarks: Set<String> = emptySet(),
    /** Snooze key to the marker (the latest run id) it was snoozed at; a different run brings the line back. */
    val snoozed: Map<String, String> = emptyMap(),
    /** "candidateId@revision" to the reason typed when rejecting. */
    val notes: Map<String, String> = emptyMap(),
) {
    fun isSnoozed(key: String, marker: String): Boolean = snoozed[key] == marker

    companion object {
        const val MAX_NOTE = 500
        const val MAX_ENTRIES = 500
        fun noteKey(candidateId: String, revision: Int) = "$candidateId@$revision"
    }
}

interface MarksStore {
    fun load(): LocalMarks
    fun save(marks: LocalMarks)
}

class InMemoryMarksStore(private var value: LocalMarks = LocalMarks()) : MarksStore {
    override fun load() = value
    override fun save(marks: LocalMarks) { value = marks }
}

class PreferencesMarksStore(context: Context) : MarksStore {
    private val prefs = context.applicationContext.getSharedPreferences("assay_marks", Context.MODE_PRIVATE)
    private val sep = "\u0001"

    private fun pairs(name: String): Map<String, String> = (prefs.getStringSet(name, emptySet()) ?: emptySet())
        .mapNotNull { it.split(sep, limit = 2).takeIf { p -> p.size == 2 }?.let { p -> p[0] to p[1] } }.toMap()

    override fun load() = LocalMarks(
        bookmarks = prefs.getStringSet("bookmarks", emptySet()).orEmpty().toSet(),
        snoozed = pairs("snoozed"),
        notes = pairs("notes"),
    )

    override fun save(marks: LocalMarks) {
        prefs.edit()
            .putStringSet("bookmarks", marks.bookmarks.take(LocalMarks.MAX_ENTRIES).toSet())
            .putStringSet("snoozed", marks.snoozed.entries.take(LocalMarks.MAX_ENTRIES).map { "${it.key}$sep${it.value}" }.toSet())
            .putStringSet("notes", marks.notes.entries.take(LocalMarks.MAX_ENTRIES).map { "${it.key}$sep${it.value}" }.toSet())
            .apply()
    }
}

/** How much the proof view shows by default: a picture and plain words, the working, or the raw facts. */
enum class Guidance(val label: String, val storageKey: String, val blurb: String) {
    GUIDE("Guide", "guide", "The proof as a picture, plain words, and the diff behind a tap."),
    WORK("Work", "work", "The proof, what it checked, and the first files of the diff."),
    EXPERT("Expert", "expert", "The diff first, the proof as one row, and the identifiers.");

    companion object {
        fun from(key: String?): Guidance = entries.firstOrNull { it.storageKey == key } ?: GUIDE
    }
}
