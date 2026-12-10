package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef

/**
 * The tag pane's data, aggregated from the vault the engine already lists.
 *
 * The engine publishes each note's `tags` in every `list` answer (`{id, title, kind, path, tags}`),
 * so the pane never asks a second command of the engine: it aggregates the listing the explorer and
 * the quick switcher already draw with. A tag no note carries cannot exist here, because the
 * aggregation walks notes, not tags.
 */

/** One row of the Tags section: the tag, how many notes carry it, and which ones. */
data class TagSummary(
    /** The tag as the frontmatter wrote it. */
    val tag: String,
    /** How many notes of the vault carry [tag]; a note that lists it twice is one note. */
    val count: Int,
    /** The notes that carry [tag], in the order they were given, which is the pane order. */
    val paths: List<String>,
)

/**
 * Aggregates [notes] into the tags of the vault: one summary per distinct tag, sorted by the tag's
 * name without case — the way a reader looks a tag up — with the case of the first spelling kept.
 *
 * Every count is notes, never occurrences: a note whose frontmatter lists the same tag twice is
 * still one note carrying it. The paths of a summary follow the order [notes] arrived in, so a
 * caller that feeds the pane's own ordered listing gets the paths in that same order.
 */
fun aggregateTags(notes: List<NoteRef>): List<TagSummary> {
    data class Bucket(val tag: String, val paths: MutableList<String>)

    val buckets = LinkedHashMap<String, Bucket>()
    notes.forEach { note ->
        val seen = HashSet<String>()
        note.tags.forEach { tag ->
            val key = tag.trim()
            if (key.isEmpty() || !seen.add(key.lowercase())) return@forEach
            buckets.getOrPut(key.lowercase()) { Bucket(key, mutableListOf()) }.paths += note.path
        }
    }
    return buckets.values
        .sortedWith(compareBy({ it.tag.lowercase() }, { it.tag }))
        .map { TagSummary(it.tag, it.paths.size, it.paths) }
}

/**
 * The notes of [notes] that carry [tag], without case, in exactly the order they arrived.
 *
 * Filtering never re-sorts: the caller feeds the list in the shared pane order
 * (`notesInPaneOrder`) and this preserves it, so a filtered list is the same list with fewer rows.
 */
fun notesTagged(notes: List<NoteRef>, tag: String): List<NoteRef> {
    val key = tag.trim()
    if (key.isEmpty()) return emptyList()
    return notes.filter { note -> note.tags.any { it.equals(key, ignoreCase = true) } }
}
