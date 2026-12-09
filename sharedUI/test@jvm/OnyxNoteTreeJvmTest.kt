package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.TreeEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The explorer's tree: the structure the `tree` command reports arranged into folders and leaf
 * rows, the rows that are visible for a given set of open folders, and the folders that hold the
 * selected note.
 *
 * The rows are asserted as whole lists, so the order, the depth, the counts and whether a folder is
 * open are all pinned by one expectation instead of a property test that a wrong tree could pass.
 */
class OnyxNoteTreeJvmTest {
    @Test
    fun `an empty vault has no rows`() {
        assertEquals(emptyList(), vaultTreeRows(emptyList(), emptyList()))
    }

    @Test
    fun `paths without a separator stay one flat list`() {
        val notes = listOf(
            note("Alpine", "alpine.md"),
            note("Boreal", "boreal.md"),
            note("charlie", "charlie.md"),
        )

        val rows = vaultTreeRows(emptyList(), notes, expandedFolders = emptySet<String>())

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

        val rows = vaultTreeRows(
            entries = entries(
                folder("projects"),
                folder("projects/onyx"),
                folder("projects/onyx/deep"),
                noteEntry("projects/onyx/intro.md"),
                noteEntry("projects/onyx/deep/deep.md"),
                noteEntry("projects/other.md"),
            ),
            notes = listOf(intro, deep, other),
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
    fun `an empty folder is part of the structure`() {
        val root = note("Root", "root.md")

        val rows = vaultTreeRows(
            entries = entries(folder("projects"), folder("projects/archive"), noteEntry("root.md")),
            notes = listOf(root),
        )

        assertEquals(
            listOf(
                folderRow("projects", depth = 0, noteCount = 0, expanded = false),
                NoteTreeRow.Note(root, depth = 0),
            ),
            rows,
            "the empty folder is a row of its own: a place to create a note",
        )
    }

    @Test
    fun `folders come before notes at every level`() {
        val rows = vaultTreeRows(
            entries = entries(
                noteEntry("aaa.md"),
                folder("zzz"),
                noteEntry("zzz/b.md"),
                folder("mmm"),
            ),
            notes = emptyList(),
            expandedFolders = setOf("zzz"),
        )

        assertEquals(
            listOf("folder:mmm", "folder:zzz", "note:zzz/b.md", "note:aaa.md"),
            rows.map { it.key },
            "folders first, then files, at the root and inside every folder",
        )
    }

    @Test
    fun `names sort naturally, so a number is not read left to right`() {
        val rows = vaultTreeRows(
            entries = entries(
                noteEntry("plan 10.md"),
                noteEntry("plan 2.md"),
                noteEntry("plan.md"),
                folder("session 10"),
                folder("session 2"),
            ),
            notes = emptyList(),
        )

        assertEquals(
            listOf(
                "folder:session 2",
                "folder:session 10",
                "note:plan 2.md",
                "note:plan 10.md",
                "note:plan.md",
            ),
            rows.map { it.key },
            "`2` before `10`: the digit runs are read as numbers, not left to right",
        )
    }

    @Test
    fun `case without difference is one tie, and the case itself breaks it`() {
        val rows = vaultTreeRows(
            entries = entries(noteEntry("alpha.md"), noteEntry("Alpha.md")),
            notes = emptyList(),
        )

        assertEquals(listOf("note:Alpha.md", "note:alpha.md"), rows.map { it.key })
    }

    @Test
    fun `the order never depends on the order the entries arrive in`() {
        val first = vaultTreeRows(
            entries = entries(folder("b"), noteEntry("b/n.md"), folder("a"), noteEntry("a/m.md")),
            notes = emptyList(),
            expandedFolders = setOf("a", "b"),
        )
        val second = vaultTreeRows(
            entries = entries(noteEntry("a/m.md"), folder("a"), noteEntry("b/n.md"), folder("b")),
            notes = emptyList(),
            expandedFolders = setOf("a", "b"),
        )

        assertEquals(first, second)
    }

    @Test
    fun `a closed folder shows itself and hides its notes under a count`() {
        val root = note("Root", "root.md")
        val intro = note("Intro", "projects/onyx/intro.md")

        val rows = vaultTreeRows(
            entries = entries(
                folder("projects"),
                folder("projects/onyx"),
                noteEntry("projects/onyx/intro.md"),
                noteEntry("root.md"),
            ),
            notes = listOf(root, intro),
        )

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
    fun `a note keeps the title and kind the listing gave it, not the file name`() {
        val listed = note("Deep Space", "projects/deep.md")
        val unlisted = note("Fresh", "fresh.md")

        val rows = vaultTreeRows(
            entries = entries(noteEntry("projects/deep.md"), noteEntry("fresh.md")),
            notes = listOf(listed, unlisted),
            expandedFolders = setOf("projects"),
        )

        assertEquals(
            listOf(
                folderRow("projects", depth = 0, noteCount = 1, expanded = true),
                NoteTreeRow.Note(listed, depth = 1),
                NoteTreeRow.Note(unlisted, depth = 0),
            ),
            rows,
            "the row is labeled from the listing: the title is not the file name",
        )
    }

    @Test
    fun `a note the listing knows but the structure does not is still drawn`() {
        val listed = note("Only", "only.md")

        val rows = vaultTreeRows(
            entries = entries(folder("projects")),
            notes = listOf(listed),
            expandedFolders = setOf("projects"),
        )

        assertEquals(
            listOf(
                folderRow("projects", depth = 0, noteCount = 0, expanded = true),
                NoteTreeRow.Note(listed, depth = 0),
            ),
            rows,
            "the listing and the structure read the same vault; a note is never dropped",
        )
    }

    @Test
    fun `a note with no listing entry draws the file name as its title`() {
        val rows = vaultTreeRows(
            entries = entries(noteEntry("projects/plan.md")),
            notes = emptyList(),
            expandedFolders = setOf("projects"),
        )

        val row = rows.filterIsInstance<NoteTreeRow.Note>().single()
        assertEquals("plan", row.note.title)
        assertEquals("projects/plan.md", row.note.path)
    }

    @Test
    fun `sibling folders are ordered by name without case and notes by their file name`() {
        val beta = note("Beta", "Zeta/beta.md")
        val second = note("AlphaTwo", "alpha/z.md")
        val first = note("Alpha", "alpha/a.md")
        val gamma = note("Gamma", "Beta/gamma.md")

        val rows = vaultTreeRows(
            entries = entries(
                folder("Zeta"),
                folder("alpha"),
                folder("Beta"),
                noteEntry("Zeta/beta.md"),
                noteEntry("alpha/z.md"),
                noteEntry("alpha/a.md"),
                noteEntry("Beta/gamma.md"),
            ),
            notes = listOf(beta, second, first, gamma),
            setOf("Zeta", "alpha", "Beta"),
        )

        assertEquals(
            listOf("alpha", "Beta", "Zeta"),
            rows.filterIsInstance<NoteTreeRow.Folder>().map { it.path },
        )
        assertEquals(
            listOf(first, second, gamma, beta),
            rows.filterIsInstance<NoteTreeRow.Note>().map { it.note },
            "within a folder, the file name decides, not the title and not the arrival order",
        )
    }

    @Test
    fun `a note at the root sits beside the folders, after them`() {
        val root = note("Zebra", "zebra.md")
        val nested = note("Alpha", "a/alpha.md")

        val rows = vaultTreeRows(
            entries = entries(folder("a"), noteEntry("a/alpha.md"), noteEntry("zebra.md")),
            notes = listOf(nested, root),
            setOf("a"),
        )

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
    fun `attachment files are leaf rows of their own, after the notes of their folder`() {
        val plan = note("Plan", "projects/plan.md")

        val rows = vaultTreeRows(
            entries = entries(
                folder("projects"),
                noteEntry("projects/plan.md"),
                fileEntry("projects/img.png"),
                fileEntry("projects/song.mp3"),
                fileEntry("root-attachment.txt"),
            ),
            notes = listOf(plan),
            expandedFolders = setOf("projects"),
        )

        assertEquals(
            listOf(
                folderRow("projects", depth = 0, noteCount = 1, expanded = true),
                NoteTreeRow.Note(plan, depth = 1),
                NoteTreeRow.File(path = "projects/img.png", name = "img.png", depth = 1),
                NoteTreeRow.File(path = "projects/song.mp3", name = "song.mp3", depth = 1),
                NoteTreeRow.File(path = "root-attachment.txt", name = "root-attachment.txt", depth = 0),
            ),
            rows,
        )
    }

    @Test
    fun `files sort naturally among themselves and never before a note`() {
        val rows = vaultTreeRows(
            entries = entries(
                folder("a"),
                noteEntry("a/zzz.md"),
                fileEntry("a/img 10.png"),
                fileEntry("a/img 2.png"),
                fileEntry("a/A first.txt"),
            ),
            notes = emptyList(),
            expandedFolders = setOf("a"),
        )

        assertEquals(
            listOf(
                "folder:a",
                "note:a/zzz.md",
                "file:a/A first.txt",
                "file:a/img 2.png",
                "file:a/img 10.png",
            ),
            rows.map { it.key },
            "the folder first, then its notes, then its files in natural order: `2` before `10`, without case first",
        )
    }

    @Test
    fun `a file entry is never a note row and is not selectable as a note`() {
        val rows = vaultTreeRows(
            entries = entries(fileEntry("media/logo.png")),
            notes = emptyList(),
            expandedFolders = setOf("media"),
        )

        val file = rows.filterIsInstance<NoteTreeRow.File>().single()
        assertEquals("file:media/logo.png", file.key)
        assertEquals("logo.png", file.name)
        assertTrue(rows.filterIsInstance<NoteTreeRow.Note>().isEmpty(), "no note row carries an attachment")
    }

    @Test
    fun `a folder's count counts only its notes, not its attachments`() {
        val rows = vaultTreeRows(
            entries = entries(
                folder("media"),
                noteEntry("media/plan.md"),
                fileEntry("media/a.png"),
                fileEntry("media/b.mp3"),
            ),
            notes = emptyList(),
            expandedFolders = setOf("media"),
        )

        assertEquals(1, rows.filterIsInstance<NoteTreeRow.Folder>().single().noteCount)
    }

    @Test
    fun `a deeply nested path contributes every one of its folders`() {
        val rows = vaultTreeRows(
            entries = entries(
                folder("a"),
                folder("a/b"),
                folder("a/b/c"),
                noteEntry("a/b/c/d.md"),
            ),
            notes = emptyList(),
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

    @Test
    fun `a vault the structure cannot describe degrades to the paths of the listing`() {
        val notes = listOf(note("Deep", "a/b/deep.md"), note("Root", "root.md"))

        val rows = noteTreeRows(notes, setOf("a", "a/b"))

        assertEquals(
            listOf(
                folderRow("a", depth = 0, noteCount = 1, expanded = true),
                folderRow("a/b", depth = 1, noteCount = 1, expanded = true),
                NoteTreeRow.Note(notes[0], depth = 2),
                NoteTreeRow.Note(notes[1], depth = 0),
            ),
            rows,
        )
    }

    private fun note(title: String, path: String): NoteRef =
        NoteRef(id = title.lowercase(), title = title, kind = "Note", path = path)

    private fun folder(path: String): TreeEntry = TreeEntry(kind = "folder", path = path)

    private fun noteEntry(path: String): TreeEntry = TreeEntry(kind = "note", path = path)

    private fun fileEntry(path: String): TreeEntry = TreeEntry(kind = "file", path = path)

    private fun entries(vararg entry: TreeEntry): List<TreeEntry> = entry.toList()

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
