package com.dallay.onyx.graphmodel

import com.dallay.onyx.engine.GraphEdge as EngineGraphEdge
import com.dallay.onyx.engine.LocalGraphEdgeResult
import com.dallay.onyx.engine.LocalGraphNodeResult
import com.dallay.onyx.engine.LocalGraphResult
import com.dallay.onyx.engine.NoteRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The note pane's local graph: the neighbourhood of one note assembled from one `graph <focus>`
 * answer, and where that neighbourhood is drawn.
 *
 * The edges are built the way the engine publishes them — `{source, predicate, target}` — so a test
 * says which direction a link points by which end it puts the focus on. Positions are asserted as
 * whole numbers of the graph's own space, which is the contract the drawing layer scales; a layout
 * change is therefore a visible test change rather than a silent drift in the pane.
 *
 * It lives beside the layout because the layout is all this module does with it: the desktop pane
 * and the iOS canvas both call `localNoteGraph`, so one test covers one implementation for all three
 * hosts.
 */
class LocalNoteGraphTest {
    @Test
    fun `a note with no relationships is the whole graph`() {
        val graph = localNoteGraph(ALPINE, emptyList())

        assertEquals(listOf(ALPINE), graph.nodes.map { it.note })
        assertEquals(GraphPoint.Centre, graph.nodes.single().position)
        assertTrue(graph.nodes.single().focused)
        assertEquals(emptyList(), graph.edges)
        assertEquals(0, graph.neighbourCount)
        assertFalse(graph.hasNeighbours)
        assertFalse(graph.truncated)
        assertFalse(graph.hasSelfLink)
        assertEquals(listOf("Note"), graph.kinds)
    }

    @Test
    fun `outgoing links put their targets around the note`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "LINKS", BOREAL),
                edge(ALPINE, "USES", CYAN),
            ),
        )

        assertEquals(listOf(ALPINE, BOREAL, CYAN), graph.nodes.map { it.note })
        assertEquals(2, graph.neighbourCount)
        assertTrue(graph.hasNeighbours)
        assertEquals(
            listOf(LocalGraphEdge(ALPINE, "LINKS", BOREAL), LocalGraphEdge(ALPINE, "USES", CYAN)),
            graph.edges,
        )
    }

    @Test
    fun `incoming links put their sources around the note`() {
        val graph = localNoteGraph(ALPINE, listOf(edge(BOREAL, "LINKS", ALPINE)))

        assertEquals(listOf(ALPINE, BOREAL), graph.nodes.map { it.note })
        assertTrue(graph.nodes[1].position != GraphPoint.Centre, "a neighbour is never the centre")
        assertEquals(listOf(LocalGraphEdge(BOREAL, "LINKS", ALPINE)), graph.edges)
    }

    @Test
    fun `a note that links out and is linked to keeps both directions`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "LINKS", BOREAL),
                edge(CYAN, "MENTIONS", ALPINE),
            ),
        )

        assertEquals(listOf(ALPINE, BOREAL, CYAN), graph.nodes.map { it.note })
        assertEquals(2, graph.neighbourCount)
        // The source and the target of each edge are kept, so the pane can draw an arrowhead on the
        // end the relationship points at.
        assertEquals(
            listOf(
                LocalGraphEdge(ALPINE, "LINKS", BOREAL),
                LocalGraphEdge(CYAN, "MENTIONS", ALPINE),
            ),
            graph.edges,
        )
    }

    @Test
    fun `a self-link is a loop on the focused note and never a second node`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "LINKS", ALPINE),
                edge(ALPINE, "links", ALPINE),
            ),
        )

        assertEquals(listOf(ALPINE), graph.nodes.map { it.note })
        assertEquals(0, graph.neighbourCount)
        assertFalse(graph.hasNeighbours, "a note that only points at itself has no neighbourhood")
        assertTrue(graph.hasSelfLink)
        assertEquals(1, graph.edges.size, "the same loop twice is one loop")
    }

    @Test
    fun `the same relationship published twice is one edge and one neighbour`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "LINKS", BOREAL),
                // The engine compares predicates without case, so this is the same relationship.
                edge(ALPINE, "links", BOREAL),
                // A second spelling of the target note is still the same note.
                edge(ALPINE, "LINKS", BOREAL.copy(tags = listOf("saas"))),
            ),
        )

        assertEquals(listOf(ALPINE, BOREAL), graph.nodes.map { it.note })
        assertEquals(1, graph.neighbourCount)
        assertEquals(listOf(LocalGraphEdge(ALPINE, "LINKS", BOREAL)), graph.edges)
        assertEquals("LINKS", graph.edges.single().predicate, "the first spelling is kept")
    }

    @Test
    fun `two predicates between the same pair are two typed edges of one neighbour`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "LINKS", BOREAL),
                edge(ALPINE, "USES", BOREAL),
            ),
        )

        assertEquals(1, graph.neighbourCount)
        assertEquals(listOf("LINKS", "USES"), graph.edges.map { it.predicate })
    }

    @Test
    fun `a neighbour the vault does not hold is drawn as unknown`() {
        val ghost = NoteRef(id = null, title = "Ghost", kind = "Note", path = "ghost.md")
        val graph = localNoteGraph(
            ALPINE,
            listOf(edge(ALPINE, "LINKS", BOREAL), edge(ALPINE, "LINKS", ghost)),
            knownNotes = listOf(ALPINE, BOREAL),
        )

        assertEquals(
            listOf(BOREAL, ghost),
            graph.nodes.filter { !it.focused }.map { it.note },
            "an unknown neighbour keeps its place in the ring",
        )
        assertEquals(listOf(false, false, true), graph.nodes.map { it.unknown })
    }

    @Test
    fun `a neighbour named without a path is unknown even with no listing`() {
        val titleOnly = NoteRef(id = null, title = "Title only", kind = "Note", path = "")

        val graph = localNoteGraph(ALPINE, listOf(edge(ALPINE, "LINKS", titleOnly)))

        assertTrue(graph.nodes.single { !it.focused }.unknown)
        assertFalse(
            localNoteGraph(ALPINE, listOf(edge(ALPINE, "LINKS", BOREAL))).nodes.last().unknown,
            "without a listing a neighbour with a path is not marked unknown",
        )
    }

    @Test
    fun `the cap draws the first neighbours in the shared order and counts the rest`() {
        val many = (1..13).map { index ->
            NoteRef(id = "n$index", title = "Note ${index.toString().padStart(2, '0')}", kind = "Note", path = "n$index.md")
        }

        val graph = localNoteGraph(ALPINE, many.map { edge(ALPINE, "LINKS", it) }, cap = 10)

        assertEquals(10, graph.drawnNeighbours)
        assertEquals(13, graph.neighbourCount)
        assertTrue(graph.truncated)
        assertEquals(3, graph.hiddenNeighbours)
        assertEquals(
            many.take(10).map { it.title },
            graph.nodes.filter { !it.focused }.map { requireNotNull(it.note).title },
        )
        // A relationship to a neighbour the cap left out is not drawn: the pane has no node for it.
        assertEquals(10, graph.edges.size)
    }

    @Test
    fun `a cap of zero leaves only the focused note and says what it dropped`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(edge(ALPINE, "LINKS", BOREAL), edge(CYAN, "LINKS", ALPINE)),
            cap = 0,
        )

        assertEquals(listOf(ALPINE), graph.nodes.map { it.note })
        assertEquals(2, graph.neighbourCount)
        assertEquals(2, graph.hiddenNeighbours)
        assertTrue(graph.truncated)
        assertEquals(emptyList(), graph.edges)
    }

    @Test
    fun `a full ring fits the cap without being called truncated`() {
        val ten = (1..10).map { NoteRef(id = "n$it", title = "N$it", kind = "Note", path = "n$it.md") }

        val graph = localNoteGraph(ALPINE, ten.map { edge(ALPINE, "LINKS", it) })

        assertEquals(10, graph.drawnNeighbours)
        assertFalse(graph.truncated)
        assertEquals(0, graph.hiddenNeighbours)
    }

    @Test
    fun `one neighbour sits above the note and four fill the ring`() {
        val one = localNoteGraph(ALPINE, listOf(edge(ALPINE, "LINKS", BOREAL)))
        assertPoint(0.5f, 0.5f - LOCAL_GRAPH_RING_Y, one.nodes[1].position)
        assertEquals(GraphLabelSide.Above, one.nodes[1].labelSide)

        val four = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "LINKS", note("Boreal", "b.md")),
                edge(ALPINE, "LINKS", note("Cyan", "c.md")),
                edge(ALPINE, "LINKS", note("Dune", "d.md")),
                edge(ALPINE, "LINKS", note("Elm", "e.md")),
            ),
        )

        val ring = four.nodes.drop(1).map { it.position }
        assertPoint(0.5f, 0.5f - LOCAL_GRAPH_RING_Y, ring[0])
        assertPoint(0.5f + LOCAL_GRAPH_RING_X, 0.5f, ring[1])
        assertPoint(0.5f, 0.5f + LOCAL_GRAPH_RING_Y, ring[2])
        assertPoint(0.5f - LOCAL_GRAPH_RING_X, 0.5f, ring[3])
        assertEquals(
            listOf(
                GraphLabelSide.Above,
                GraphLabelSide.Right,
                GraphLabelSide.Below,
                GraphLabelSide.Left,
            ),
            four.nodes.drop(1).map { it.labelSide },
        )
    }

    @Test
    fun `every neighbour sits on the ring and no two share a place`() {
        val neighbours = (1..7).map { note("N$it", "n$it.md") }

        val graph = localNoteGraph(ALPINE, neighbours.map { edge(ALPINE, "LINKS", it) })
        val positions = graph.nodes.drop(1).map { it.position }

        assertEquals(7, positions.toSet().size, "no two nodes are drawn on top of each other")
        positions.forEach { point ->
            assertTrue(point.x in 0f..1f && point.y in 0f..1f, "$point is inside the drawing area")
            val onEllipse = squared(
                (point.x - 0.5f) / LOCAL_GRAPH_RING_X,
            ) + squared((point.y - 0.5f) / LOCAL_GRAPH_RING_Y)
            assertEquals(1.0f, onEllipse, 0.0005f, "$point is on the ring")
        }
        assertEquals(GraphPoint.Centre, graph.nodes.first().position)
    }

    @Test
    fun `the same answer always lays out the same picture`() {
        val edges = listOf(edge(ALPINE, "LINKS", BOREAL), edge(CYAN, "MENTIONS", ALPINE))

        assertEquals(
            localNoteGraph(ALPINE, edges),
            localNoteGraph(ALPINE, edges),
            "the layout depends on the neighbourhood, never on the frame",
        )

        // The engine's edge order is not the layout's: the ring is built from the notes, so a
        // reordered answer puts every node in the same place.
        val reordered = localNoteGraph(ALPINE, edges.reversed())
        assertEquals(localNoteGraph(ALPINE, edges).nodes, reordered.nodes)
        assertEquals(
            edges.map { it.source.title to it.target.title }.toSet(),
            reordered.edges.map {
                requireNotNull(it.sourceNote).title to requireNotNull(it.targetNote).title
            }.toSet(),
        )
    }

    @Test
    fun `notes are identified by path so two notes with one title are two nodes`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "LINKS", note("Same", "one.md")),
                edge(ALPINE, "LINKS", note("Same", "two.md")),
            ),
        )

        assertEquals(2, graph.neighbourCount)
        assertEquals(listOf("path:one.md", "path:two.md"), graph.nodes.drop(1).map { it.key })
    }

    @Test
    fun `an edge between two neighbours is not part of the local graph`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "LINKS", BOREAL),
                // Neither end is the focused note, so this belongs to another picture.
                edge(BOREAL, "LINKS", CYAN),
            ),
        )

        assertEquals(listOf(ALPINE, BOREAL), graph.nodes.map { it.note })
        assertEquals(listOf(LocalGraphEdge(ALPINE, "LINKS", BOREAL)), graph.edges)
        assertNull(graph.node(noteGraphKey(CYAN)))
    }

    @Test
    fun `the kinds of the drawn nodes are ordered for the legend`() {
        val graph = localNoteGraph(
            ALPINE,
            listOf(
                edge(ALPINE, "USES", NoteRef("k", "Kotlin", "Technology", "kotlin.md")),
                edge(ALPINE, "HAS", NoteRef("d", "Decision", "Decision", "decision.md")),
                edge(ALPINE, "USES", NoteRef("p", "Postgres", "Technology", "pg.md")),
            ),
        )

        assertEquals(listOf("Decision", "Note", "Technology"), graph.kinds)
    }

    @Test
    fun `edges of other notes never widen the picture`() {
        // What a big vault's answer looks like if the caller ever asked for too much: thousands of
        // relationships, of which only the focus's own are this picture.
        val others = (1..2_000).map { index -> note("Other $index", "other-$index.md") }
        val noise = others.flatMap { other ->
            listOf(
                edge(other, "LINKS", note("Far", "far.md")),
                edge(note("Far", "far.md"), "LINKS", other),
            )
        }
        val mine = listOf(edge(ALPINE, "LINKS", BOREAL), edge(CYAN, "MENTIONS", ALPINE))

        val crowded = localNoteGraph(ALPINE, noise + mine)
        val plain = localNoteGraph(ALPINE, mine)

        assertEquals(plain, crowded, "the local graph is the focus's neighbourhood, not the payload")
        assertEquals(2, crowded.neighbourCount)
    }

    @Test
    fun `a multi-hop result keeps depth weights while cap and deduplication still apply`() {
        val dune = note("Dune", "dune.md")
        val result = LocalGraphResult(
            nodes = listOf(
                localNodeResult(0, ALPINE, hop = 0, weight = 30f),
                localNodeResult(1, BOREAL, hop = 1, weight = 20f),
                localNodeResult(2, CYAN, hop = 2, weight = 10f),
                localNodeResult(3, dune, hop = 2, weight = 10f),
            ),
            edges = listOf(
                LocalGraphEdgeResult(0, 1, "LINKS"),
                LocalGraphEdgeResult(0, 1, "links"),
                LocalGraphEdgeResult(1, 2, "LINKS"),
                LocalGraphEdgeResult(0, 3, "LINKS"),
                LocalGraphEdgeResult(2, 3, "LINKS"),
            ),
        )

        val graph = localNoteGraph(ALPINE, result, cap = 2)

        assertEquals(listOf(ALPINE, BOREAL, CYAN), graph.nodes.map { it.note })
        assertEquals(listOf(0, 1, 2), graph.nodes.map { it.hop })
        assertEquals(listOf(30f, 20f, 10f), graph.nodes.map { it.weight })
        assertEquals(3, graph.neighbourCount)
        assertEquals(1, graph.hiddenNeighbours)
        assertEquals(
            listOf(
                LocalGraphEdge(ALPINE, "LINKS", BOREAL),
                LocalGraphEdge(BOREAL, "LINKS", CYAN),
            ),
            graph.edges,
        )
    }

    @Test
    fun `typed local graph keeps synthetic nodes and indexed edges without making them openable`() {
        val result = LocalGraphResult(
            nodes = listOf(
                localNodeResult(0, ALPINE, hop = 0, weight = 30f),
                LocalGraphNodeResult(
                    index = 1,
                    id = "tag:shared",
                    path = "tag:shared",
                    title = "shared",
                    kind = "Tag",
                    tags = listOf("shared"),
                    nodeType = "tag",
                    hop = 0,
                    weight = 30f,
                ),
                LocalGraphNodeResult(
                    index = 2,
                    id = "attachment:assets/map.png",
                    path = "assets/map.png",
                    title = "map",
                    kind = "Attachment",
                    nodeType = "attachment",
                    hop = 0,
                    weight = 30f,
                ),
                LocalGraphNodeResult(
                    index = 3,
                    id = "unresolved:Missing",
                    path = "unresolved:Missing",
                    title = "Missing",
                    kind = "Unresolved",
                    nodeType = "unresolved",
                    hop = 0,
                    weight = 30f,
                ),
            ),
            edges = listOf(
                LocalGraphEdgeResult(0, 1, "TAG"),
                LocalGraphEdgeResult(0, 2, "LINKS"),
                LocalGraphEdgeResult(0, 3, "LINKS"),
            ),
        )

        val graph = localNoteGraphPicture(
            focus = ALPINE,
            result = result,
            knownNotes = listOf(ALPINE),
            filters = WholeVaultFilters(showAttachments = true, showTags = true, showUnresolved = true),
        )

        assertEquals(
            setOf(VaultNodeType.Note, VaultNodeType.Tag, VaultNodeType.Attachment, VaultNodeType.Unresolved),
            graph.nodes.mapTo(linkedSetOf()) { it.type },
        )
        assertEquals(setOf("tag:shared", "attachment:assets/map.png", "unresolved:Missing"), graph.nodes.map { it.key }.toSet() - graph.focusKey)
        assertEquals(ALPINE, graph.nodes.single { it.type == VaultNodeType.Note }.note)
        assertTrue(graph.nodes.filter { it.type != VaultNodeType.Note }.all { it.note == null && !it.openable })
        assertEquals(setOf("TAG", "LINKS"), graph.edges.map { it.predicate }.toSet())
        assertEquals(setOf("path:alpine.md"), graph.edges.map { it.sourceKey }.toSet())
        assertTrue(graph.edges.filter { it.targetKey != graph.focusKey }.all { it.targetNote == null })
    }

    @Test
    fun `local filters hide node types and groups while keeping focus and valid edges`() {
        val result = filterableLocalGraph()
        val filters = WholeVaultFilters(
            showAttachments = true,
            showTags = false,
            showOrphans = false,
            showUnresolved = false,
            colorGroups = listOf(WholeVaultColorGroup("focus", "tag:focus", "coral")),
        )

        val graph = localNoteGraphPicture(
            focus = ALPINE,
            result = result,
            knownNotes = listOf(ALPINE, BOREAL),
            filters = filters,
            queryMatches = listOf(WholeVaultQueryMatches("tag:focus", setOf("boreal.md"))),
        )

        assertEquals(setOf(ALPINE, BOREAL), graph.nodes.mapNotNull { it.note }.toSet())
        assertNull(graph.nodes.singleOrNull { it.type == VaultNodeType.Tag })
        assertNull(graph.nodes.singleOrNull { it.type == VaultNodeType.Unresolved })
        assertEquals("group:coral", graph.nodes.single { it.note == BOREAL }.styleKey)
        assertEquals(2, graph.neighbourCount)
        assertTrue(graph.edges.all { edge ->
            graph.nodes.any { it.key == edge.sourceKey } && graph.nodes.any { it.key == edge.targetKey }
        })
    }

    @Test
    fun `local advanced search uses engine matches and keeps the focused note`() {
        val filters = WholeVaultFilters(searchQuery = "line:needle")

        val graph = localNoteGraphPicture(
            focus = ALPINE,
            result = filterableLocalGraph(),
            knownNotes = listOf(ALPINE, BOREAL),
            filters = filters,
            queryMatches = listOf(WholeVaultQueryMatches("line:needle", setOf("boreal.md"))),
        )

        assertEquals(setOf(ALPINE, BOREAL), graph.nodes.mapNotNull { it.note }.toSet())
        assertEquals(1, graph.neighbourCount)
        assertEquals(1, graph.edges.size)
    }

    @Test
    fun `depth weight maps to a visible node-size range`() {
        assertEquals(1f, localGraphWeightScale(30f), 0.0001f)
        assertEquals(0.825f, localGraphWeightScale(15f), 0.0001f)
        assertEquals(0.65f, localGraphWeightScale(0f), 0.0001f)
        assertEquals(0.65f, localGraphWeightScale(Float.NaN), 0.0001f)
        assertEquals(0.65f, localGraphWeightScale(-1f), 0.0001f)
        assertEquals(1f, localGraphWeightScale(31f), 0.0001f)
    }

    private fun edge(source: NoteRef, predicate: String, target: NoteRef) =
        EngineGraphEdge(source = source, predicate = predicate, target = target)

    private fun note(title: String, path: String) =
        NoteRef(id = title.lowercase(), title = title, kind = "Note", path = path)

    private fun localNodeResult(index: Int, note: NoteRef, hop: Int, weight: Float) =
        LocalGraphNodeResult(
            index = index,
            id = noteGraphKey(note),
            noteId = note.id,
            path = note.path,
            title = note.title,
            kind = note.kind,
            tags = note.tags,
            nodeType = "note",
            hop = hop,
            weight = weight,
        )

    private fun filterableLocalGraph() = LocalGraphResult(
        nodes = listOf(
            localNodeResult(0, ALPINE, hop = 0, weight = 30f),
            localNodeResult(1, BOREAL, hop = 1, weight = 0f),
            LocalGraphNodeResult(
                index = 2,
                id = "tag:shared",
                path = "tag:shared",
                title = "shared",
                kind = "Tag",
                tags = listOf("shared"),
                nodeType = "tag",
                hop = 0,
                weight = 30f,
            ),
            LocalGraphNodeResult(
                index = 3,
                id = "attachment:assets/map.png",
                path = "assets/map.png",
                title = "map",
                kind = "Attachment",
                nodeType = "attachment",
                hop = 1,
                weight = 0f,
            ),
            LocalGraphNodeResult(
                index = 4,
                id = "unresolved:Missing",
                path = "unresolved:Missing",
                title = "Missing",
                kind = "Unresolved",
                nodeType = "unresolved",
                hop = 0,
                weight = 30f,
            ),
        ),
        edges = listOf(
            LocalGraphEdgeResult(0, 1, "LINKS"),
            LocalGraphEdgeResult(0, 2, "TAG"),
            LocalGraphEdgeResult(1, 3, "LINKS"),
            LocalGraphEdgeResult(0, 4, "LINKS"),
        ),
    )

    /** A position, compared at the precision a drawing area a few hundred pixels wide has. */
    private fun assertPoint(expectedX: Float, expectedY: Float, actual: GraphPoint) {
        assertEquals(expectedX, actual.x, 0.0001f, "x of $actual")
        assertEquals(expectedY, actual.y, 0.0001f, "y of $actual")
    }

    private fun squared(value: Float): Float = value * value

    private companion object {
        val ALPINE = NoteRef("alpine", "Alpine", "Note", "alpine.md")
        val BOREAL = NoteRef("boreal", "Boreal", "Project", "boreal.md")
        val CYAN = NoteRef("cyan", "Cyan", "Note", "cyan.md")
    }
}
