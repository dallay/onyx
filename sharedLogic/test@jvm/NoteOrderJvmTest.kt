package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The one ordering rule the desktop window and the iOS app share.
 *
 * The assertions are the pane's own behaviour, pinned: titles first and without their case, the
 * path as the tie-break, and an empty vault an empty list. If the rule moves, both clients move with
 * it; that is the point of this test living in `sharedLogic`.
 */
class NoteOrderJvmTest {
    @Test
    fun `an empty vault has nothing to order`() {
        assertEquals(emptyList(), notesInPaneOrder(emptyList()))
    }

    @Test
    fun `titles decide the order and their case does not`() {
        val ordered = notesInPaneOrder(
            listOf(
                note("charlie", "charlie.md"),
                note("Alpine", "alpine.md"),
                note("Boreal", "boreal.md"),
            ),
        )

        assertEquals(
            listOf("Alpine/alpine.md", "Boreal/boreal.md", "charlie/charlie.md"),
            ordered.map { "${it.title}/${it.path}" },
        )
    }

    @Test
    fun `a title that differs only in case falls back to the path`() {
        val ordered = notesInPaneOrder(
            listOf(
                note("Alpine", "notes/z-alpine.md"),
                note("alpine", "notes/a-alpine.md"),
            ),
        )

        assertEquals(
            listOf("alpine", "Alpine"),
            ordered.map { it.title },
            "the two titles differ only in case, so the path is what orders them",
        )
        assertEquals(
            listOf("notes/a-alpine.md", "notes/z-alpine.md"),
            ordered.map { it.path },
        )
    }

    @Test
    fun `accented titles are compared by their base letters, not by a collation`() {
        val ordered = notesInPaneOrder(
            listOf(
                note("écrit", "ecrit.md"),
                note("Zebra", "zebra.md"),
                note("École", "ecole.md"),
            ),
        )

        // `z` (U+007A) sorts before `é` (U+00E9): the rule is a lowercase comparison, and this
        // pins that it stays one instead of drifting to a locale-aware collation on one platform.
        assertEquals(
            listOf("Zebra", "École", "écrit"),
            ordered.map { it.title },
        )
    }

    @Test
    fun `accented titles equal after lowercasing fall back to the path`() {
        // `ÉCOLE`.lowercase() is `école`, so the accents and the case are both gone from the first
        // key and only the path can order these two.
        val ordered = notesInPaneOrder(
            listOf(
                note("École", "notes/z.md"),
                note("ÉCOLE", "notes/a.md"),
            ),
        )

        assertEquals(listOf("notes/a.md", "notes/z.md"), ordered.map { it.path })
    }

    @Test
    fun `the order keeps every note and is stable for equal titles and paths`() {
        val first = note("Same", "same.md", kind = "Note")
        val second = note("Same", "same.md", kind = "Project")

        assertEquals(2, notesInPaneOrder(listOf(first, second)).size)
        // A stable sort keeps the input order when both keys are equal, so the list never churns.
        assertEquals(
            listOf("Note", "Project"),
            notesInPaneOrder(listOf(first, second)).map { it.kind },
        )
    }

    private fun note(title: String, path: String, kind: String = "Note"): NoteRef =
        NoteRef(title = title, kind = kind, path = path)
}
