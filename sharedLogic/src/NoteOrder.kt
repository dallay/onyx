package com.dallay.onyx.engine

/**
 * The one order every Onyx client lists notes in: the title without its case first, then the path.
 *
 * A title is what a reader looks for, so it leads; the path breaks ties between two notes that share
 * a title, which is what makes the order total and stable when a vault holds `Intro` twice.
 *
 * **Case.** Titles are compared through [String.lowercase], which is locale-independent, so the
 * order is the same on every machine and in every language. This is deliberately not a collation:
 * `Zebra` sorts before `écrit`, exactly as the desktop pane has always shown it.
 *
 * **One rule, shared.** The desktop window and the iOS app both call this function instead of
 * sorting notes themselves. Changing the order is an edit here, not two edits that can drift apart.
 *
 * ```kotlin
 * val ordered = notesInPaneOrder(listed.notes)
 * ```
 */
fun notesInPaneOrder(notes: List<NoteRef>): List<NoteRef> =
    notes.sortedWith(compareBy({ it.title.lowercase() }, { it.path }))
