package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.notesInPaneOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The tag pane's rules, before anything is drawn: how the vault's notes aggregate into tags with
 * counts, and how a tag filters the notes list without disturbing the order it was already in.
 *
 * All of it is pure, so the pane composes it and the tests pin it: the aggregation reads the same
 * listing the explorer and the switcher draw with (each note's own `tags`, exactly as the `list`
 * answer carries them), and the filter is a selection over an already-ordered list, never a sort
 * of its own.
 */
class TagsJvmTest {
    // -- Aggregation ------------------------------------------------------------------------

    @Test
    fun `the tags of a nested vault aggregate with the notes that carry them`() {
        val notes = listOf(
            NoteRef("a", "Alpine", "Note", "alpine.md", tags = listOf("language", "jvm")),
            NoteRef("b", "Boreal", "Project", "forest/boreal.md", tags = listOf("language")),
            NoteRef("c", "Cortex", "Note", "cortex.md", tags = emptyList()),
        )

        assertEquals(
            listOf(
                TagSummary("jvm", 1, listOf("alpine.md")),
                TagSummary("language", 2, listOf("alpine.md", "forest/boreal.md")),
            ),
            aggregateTags(notes),
        )
    }

    @Test
    fun `tags sort without case, the way the vault reads them`() {
        val notes = listOf(
            NoteRef("a", "Alpine", "Note", "alpine.md", tags = listOf("zebra")),
            NoteRef("b", "Boreal", "Note", "boreal.md", tags = listOf("Alpha")),
        )

        assertEquals(
            listOf("Alpha", "zebra"),
            aggregateTags(notes).map { it.tag },
        )
    }

    @Test
    fun `a tag repeated on one note counts once, because the count is notes`() {
        val notes = listOf(
            NoteRef("a", "Alpine", "Note", "alpine.md", tags = listOf("language", "language")),
        )

        assertEquals(listOf(TagSummary("language", 1, listOf("alpine.md"))), aggregateTags(notes))
    }

    @Test
    fun `a vault with no tags aggregates to nothing`() {
        assertTrue(aggregateTags(emptyList()).isEmpty())
        assertTrue(aggregateTags(listOf(NoteRef("a", "Alpine", "Note", "alpine.md"))).isEmpty())
    }

    // -- Filtering --------------------------------------------------------------------------

    @Test
    fun `a tag filters the notes to the ones carrying it, in the order they were listed`() {
        val notes = notesInPaneOrder(
            listOf(
                NoteRef("c", "charlie", "Note", "c.md", tags = listOf("language")),
                NoteRef("a", "Alpine", "Project", "a.md", tags = listOf("language")),
                NoteRef("b", "Boreal", "Note", "b.md", tags = listOf("winter")),
            ),
        )

        assertEquals(
            listOf("a.md", "c.md"),
            notesTagged(notes, "language").map { it.path },
        )
    }

    @Test
    fun `a tag matches without case`() {
        val notes = listOf(
            NoteRef("a", "Alpine", "Note", "a.md", tags = listOf("Language")),
        )

        assertEquals(listOf("a.md"), notesTagged(notes, "language").map { it.path })
        assertEquals(listOf("a.md"), notesTagged(notes, "LANGUAGE").map { it.path })
    }

    @Test
    fun `a tag no note carries filters to nothing`() {
        val notes = listOf(
            NoteRef("a", "Alpine", "Note", "a.md", tags = listOf("language")),
        )

        assertTrue(notesTagged(notes, "nowhere").isEmpty())
    }
}
