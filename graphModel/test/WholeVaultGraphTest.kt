package com.dallay.onyx.graphmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The whole-vault picture: fitting the engine's coordinates into the frame, and cutting a vault the
 * canvas cannot show usefully without lying about how much of it is on screen.
 */
class WholeVaultGraphTest {
    @Test
    fun `fitting maps the layout's extent onto the frame and keeps its shape`() {
        val fitted = fittedPositions(floatArrayOf(2f, 4f, 6f, 9f), inset = 0f)

        assertEquals(listOf(0f, 0f, 1f, 1f), fitted.toList())
        // A tall picture keeps its taller axis: the extent is what is mapped, not a square.
        val tall = fittedPositions(floatArrayOf(0f, 0f, 1f, 10f), inset = 0f)
        assertEquals(listOf(0f, 0f, 1f, 1f), tall.toList())
        val sameHeight = fittedPositions(floatArrayOf(0f, 5f, 1f, 5f), inset = 0f)
        assertEquals(listOf(0f, 0.5f, 1f, 0.5f), sameHeight.toList())
    }

    @Test
    fun `fitting keeps the picture inside the inset and out of a division by zero`() {
        val fitted = fittedPositions(floatArrayOf(-4f, -8f, 4f, 8f))

        assertEquals(WHOLE_VAULT_FRAME_INSET, fitted[0])
        assertEquals(1f - WHOLE_VAULT_FRAME_INSET, fitted[2])
        assertEquals(WHOLE_VAULT_FRAME_INSET, fitted[1])
        assertEquals(1f - WHOLE_VAULT_FRAME_INSET, fitted[3])

        // One note has no extent at all: it sits in the middle instead of becoming NaN.
        assertEquals(listOf(0.5f, 0.5f), fittedPositions(floatArrayOf(3f, 7f)).toList())
        assertTrue(fittedPositions(FloatArray(0)).isEmpty())
    }

    @Test
    fun `a vault under the cap is drawn whole and in its own order`() {
        val picture = wholeVaultPicture(vault(noteCount = 4, edges = listOf(Triple(0, 1, 0), Triple(2, 3, 1))), positions(4))

        assertEquals(4, picture.drawnNodes)
        assertEquals(2, picture.drawnEdges)
        assertFalse(picture.truncated)
        assertEquals(listOf("a.md", "b.md", "c.md", "d.md"), picture.nodes.map { it.id })
        assertEquals(listOf("LINKS", "USES"), picture.edges.map { it.label })
        assertEquals(listOf("Note", "Project"), picture.kinds)
        assertEquals(4, picture.totalNodes)
        assertEquals(2, picture.totalEdges)
    }

    @Test
    fun `a vault over the cap keeps the best connected notes and says how many it left out`() {
        // a—b, a—c: a and b and c carry relationships, d does not.
        val graph = vault(
            noteCount = 4,
            edges = listOf(Triple(0, 1, 0), Triple(0, 2, 1)),
        )
        val picture = wholeVaultPicture(graph, positions(4), cap = 2)

        assertEquals(2, picture.drawnNodes)
        assertTrue(picture.truncated)
        assertEquals(2, picture.hiddenNodes)
        assertEquals(4, picture.totalNodes)
        // The two best connected are kept, in the vault's own order rather than ranked.
        assertEquals(listOf("a.md", "b.md"), picture.nodes.map { it.id })
        // The cap took c away, so a—c is no longer a relationship this picture can draw.
        assertEquals(listOf("a.md" to "b.md"), picture.edges.map { it.sourceId to it.targetId })
    }

    @Test
    fun `the cap is a rule of its own and two runs of one vault pick the same notes`() {
        val graph = vault(
            noteCount = 6,
            edges = listOf(
                Triple(0, 1, 0),
                Triple(1, 2, 0),
                Triple(1, 3, 0),
                Triple(4, 5, 1),
            ),
        )

        val first = wholeVaultPicture(graph, positions(6), cap = 3)
        val second = wholeVaultPicture(graph, positions(6), cap = 3)

        assertEquals(first.nodes.map { it.id }, second.nodes.map { it.id })
        // b is the hub: a, b and one of its neighbours come first, and the tie is broken by order.
        assertEquals(listOf("a.md", "b.md", "c.md"), first.nodes.map { it.id })
        assertEquals(3, first.hiddenNodes)
    }

    @Test
    fun `a note with no position is drawn in the middle instead of nowhere`() {
        val picture = wholeVaultPicture(vault(noteCount = 2, edges = emptyList()), FloatArray(0))

        assertEquals(2, picture.drawnNodes)
        picture.nodes.forEach { node -> assertEquals(GraphPoint(0.5f, 0.5f), node.position) }
    }

    @Test
    fun `a name is drawn away from the middle of the picture`() {
        val picture = wholeVaultPicture(vault(noteCount = 2, edges = emptyList()), floatArrayOf(0.1f, 0.5f, 0.9f, 0.5f))

        assertEquals(GraphLabelSide.Left, picture.nodes[0].labelSide)
        assertEquals(GraphLabelSide.Right, picture.nodes[1].labelSide)
        assertEquals("Note · a.md", picture.nodes[0].detail)
    }

    private fun positions(count: Int): FloatArray = FloatArray(count * 2) { index ->
        if (index % 2 == 0) 0.1f + 0.1f * (index / 2) else 0.5f
    }

    /** A vault of [noteCount] notes, one per kind and path, with edges as `(source, target, predicate)`. */
    private fun vault(noteCount: Int, edges: List<Triple<Int, Int, Int>>): VaultGraph {
        val names = listOf("a", "b", "c", "d", "e", "f")
        val notes = (0 until noteCount).map { index ->
            VaultNote(
                index = index,
                path = "${names[index]}.md",
                title = names[index].uppercase(),
                kind = if (index % 2 == 0) "Note" else "Project",
            )
        }
        val predicates = listOf("LINKS", "USES")
        return VaultGraph(
            nodes = notes,
            edges = edges.map { (source, target, predicate) ->
                VaultEdge(source, target, predicates[predicate])
            },
        )
    }
}
