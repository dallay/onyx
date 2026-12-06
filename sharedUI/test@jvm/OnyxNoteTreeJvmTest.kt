package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The notes pane's tree: folders derived from note paths, the rows that are visible for a given set
 * of open folders, and the folders that hold the selected note.
 *
 * The rows are asserted as whole lists, so the order, the depth, the counts and whether a folder is
 * open are all pinned by one expectation instead of a property test that a wrong tree could pass.
 */
class OnyxNoteTreeJvmTest {
    @Test
    fun `an empty vault has no rows`() {
        assertEquals(emptyList(), noteTreeRows(emptyList()))
    }

    @Test
    fun `paths without a separator stay one flat list in the shared order`() {
        val notes = listOf(
            note("Alpine", "alpine.md"),
            note("Boreal", "boreal.md"),
            note("charlie", "charlie.md"),
        )

        val rows = noteTreeRows(notes, expandedFolders = emptySet<String>())

        assertEquals(
            listOf(
                NoteTreeRow.Note(notes[0], depth = 0),
                NoteTreeRow.Note(notes[1], depth = 0),
                NoteTreeRow.Note(notes[2], depth = 0),
            ),
            rows,
        )
        assertTrue(rows.none { it is NoteTreeRow.Folder }, "no folder is derived from a flat path")
    }

    @Test
    fun `folders nest by path and hold every note below them`() {
        val intro = note("Intro", "projects/onyx/intro.md")
        val deep = note("Deep", "projects/onyx/deep/deep.md")
        val other = note("Other", "projects/other.md")

        val rows = noteTreeRows(
            listOf(intro, deep, other),
            expandedFolders = setOf("projects", "projects/onyx", "projects/onyx/deep"),
        )

        assertEquals(
            listOf(
                folderRow("projects", depth = 0, noteCount = 3, expanded = true),
                folderRow("projects/onyx", depth = 1, noteCount = 2, expanded = true),
                folderRow("projects/onyx/deep", depth = 2, noteCount = 1, expanded = true),
                NoteTreeRow.Note(deep, depth = 3),
                NoteTreeRow.Note(intro, depth = 2),
                NoteTreeRow.Note(other, depth = 1),
            ),
            rows,
        )
    }

    @Test
    fun `a closed folder shows itself and hides its notes under a count`() {
        val root = note("Root", "root.md")
        val intro = note("Intro", "projects/onyx/intro.md")

        val rows = noteTreeRows(listOf(root, intro))

        assertEquals(
            listOf(
                folderRow("projects", depth = 0, noteCount = 1, expanded = false),
                NoteTreeRow.Note(root, depth = 0),
            ),
            rows,
            "the root level is open, the folder inside it is not, and the root note stays visible",
        )
    }

    @Test
    fun `sibling folders are ordered by name without case and notes keep the order they were given`() {
        // The list is already in the shared order when it arrives; this function must not re-sort
        // the notes, only place them under their folders.
        val beta = note("Beta", "Zeta/beta.md")
        val second = note("AlphaTwo", "alpha/z.md")
        val first = note("Alpha", "alpha/a.md")
        val gamma = note("Gamma", "Beta/gamma.md")

        val rows = noteTreeRows(listOf(beta, second, first, gamma), setOf("Zeta", "alpha", "Beta"))

        assertEquals(
            listOf("alpha", "Beta", "Zeta"),
            rows.filterIsInstance<NoteTreeRow.Folder>().map { it.path },
        )
        assertEquals(
            listOf(second, first, gamma, beta),
            rows.filterIsInstance<NoteTreeRow.Note>().map { it.note },
        )
    }

    @Test
    fun `a note at the root sits beside the folders, after them`() {
        val root = note("Zebra", "zebra.md")
        val nested = note("Alpha", "a/alpha.md")

        val rows = noteTreeRows(listOf(nested, root), setOf("a"))

        assertEquals(
            listOf(
                folderRow("a", depth = 0, noteCount = 1, expanded = true),
                NoteTreeRow.Note(nested, depth = 1),
                NoteTreeRow.Note(root, depth = 0),
            ),
            rows,
        )
    }

    @Test
    fun `a deeply nested path contributes every one of its folders`() {
        val rows = noteTreeRows(
            listOf(note("Deep", "a/b/c/d.md")),
            expandedFolders = setOf("a", "a/b", "a/b/c"),
        )

        assertEquals(
            listOf("a", "a/b", "a/b/c"),
            rows.filterIsInstance<NoteTreeRow.Folder>().map { it.path },
        )
        assertEquals(listOf(0, 1, 2, 3), rows.map { it.depth })
    }

    @Test
    fun `the folders that hold a note are all of its path prefixes but the note itself`() {
        assertEquals(emptySet(), folderAncestorsOf(null))
        assertEquals(emptySet(), folderAncestorsOf("root.md"))
        assertEquals(setOf("a"), folderAncestorsOf("a/note.md"))
        assertEquals(setOf("a", "a/b", "a/b/c"), folderAncestorsOf("a/b/c/note.md"))
    }

    private fun note(title: String, path: String): NoteRef =
        NoteRef(id = title.lowercase(), title = title, kind = "Note", path = path)

    private fun folderRow(
        path: String,
        depth: Int,
        noteCount: Int,
        expanded: Boolean,
    ): NoteTreeRow.Folder = NoteTreeRow.Folder(
        path = path,
        name = path.substringAfterLast('/'),
        depth = depth,
        noteCount = noteCount,
        expanded = expanded,
    )
}
