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

    @Test
    fun `whole vault filters combine node types search and connected edges`() {
        val graph = filterableVault()
        val positions = positions(graph.nodes.size)

        val defaults = wholeVaultPicture(graph, positions)
        val allTypes = wholeVaultPicture(
            graph,
            positions,
            filters = WholeVaultFilters(
                showAttachments = true,
                showTags = true,
                showUnresolved = true,
            ),
        )
        val matching = wholeVaultPicture(
            graph,
            positions,
            filters = WholeVaultFilters(
                showAttachments = true,
                showTags = true,
                showUnresolved = true,
                showOrphans = false,
                searchQuery = "ReSeArCh",
            ),
        )
        val matchingHashtag = wholeVaultPicture(
            graph,
            positions,
            filters = WholeVaultFilters(showTags = true, searchQuery = "#RESEARCH"),
        )

        assertEquals(listOf("a.md", "b.md", "orphan.md"), defaults.nodes.map { it.id })
        assertEquals(listOf("a.md" to "b.md"), defaults.edges.map { it.sourceId to it.targetId })
        assertEquals(3, defaults.totalNodes)
        assertEquals(1, defaults.totalEdges)

        assertEquals(6, allTypes.drawnNodes)
        assertEquals(4, allTypes.drawnEdges)
        assertEquals(listOf("a.md" to "b.md", "a.md" to "assets/photo.png", "a.md" to "tag:research", "b.md" to "unresolved:missing"), allTypes.edges.map { it.sourceId to it.targetId })

        assertEquals(listOf("a.md", "tag:research"), matching.nodes.map { it.id })
        assertEquals(listOf("a.md" to "tag:research"), matching.edges.map { it.sourceId to it.targetId })
        assertEquals(listOf("a.md", "tag:research"), matchingHashtag.nodes.map { it.id })

        val empty = wholeVaultPicture(graph, positions, filters = WholeVaultFilters(searchQuery = "not found"))
        assertTrue(empty.isEmpty)
        assertEquals(0, empty.drawnEdges)
    }

    @Test
    fun `clearing whole vault filters restores nodes from the original graph`() {
        val graph = filterableVault()
        val positions = positions(graph.nodes.size)

        val filtered = wholeVaultPicture(
            graph,
            positions,
            filters = WholeVaultFilters(searchQuery = "Alpha"),
        )
        val restored = wholeVaultPicture(graph, positions)

        assertEquals(listOf("a.md"), filtered.nodes.map { it.id })
        assertEquals(listOf("a.md", "b.md", "orphan.md"), restored.nodes.map { it.id })
        assertEquals(1, restored.totalEdges)
    }

    @Test
    fun `filterable nodes without layout coordinates sit beside connected notes`() {
        val graph = filterableVault()
        val picture = wholeVaultPicture(
            graph,
            floatArrayOf(0.1f, 0.2f, 0.8f, 0.7f, 0.5f, 0.5f),
            filters = WholeVaultFilters(showAttachments = true, showTags = true, showUnresolved = true),
        )
        val alpha = picture.nodes.first { it.id == "a.md" }.position
        val photo = picture.nodes.first { it.id == "assets/photo.png" }.position
        val tag = picture.nodes.first { it.id == "tag:research" }.position
        val missing = picture.nodes.first { it.id == "unresolved:missing" }.position

        assertTrue(photo.x in 0f..1f && photo.y in 0f..1f)
        assertTrue(tag.x in 0f..1f && tag.y in 0f..1f)
        assertTrue(missing.x in 0f..1f && missing.y in 0f..1f)
        assertTrue(photo != GraphPoint(0.5f, 0.5f))
        assertTrue(tag != GraphPoint(0.5f, 0.5f))
        assertTrue(missing != GraphPoint(0.5f, 0.5f))
        assertTrue(photo != alpha)
        assertTrue(tag != alpha)
        assertTrue(missing != picture.nodes.first { it.id == "b.md" }.position)
    }

    @Test
    fun `orphans are evaluated after node type filters`() {
        val graph = VaultGraph(
            nodes = listOf(
                VaultNote(0, "tagged.md", "Tagged", "Note", tags = listOf("research")),
                VaultNote(1, "tag:research", "research", "Tag", tags = listOf("research"), type = VaultNodeType.Tag),
            ),
            edges = listOf(VaultEdge(0, 1, "TAG")),
        )

        val withoutTags = wholeVaultPicture(
            graph,
            floatArrayOf(0.2f, 0.3f),
            filters = WholeVaultFilters(showOrphans = false),
        )
        val withTags = wholeVaultPicture(
            graph,
            floatArrayOf(0.2f, 0.3f),
            filters = WholeVaultFilters(showTags = true, showOrphans = false),
        )

        assertTrue(withoutTags.isEmpty)
        assertEquals(listOf("tagged.md", "tag:research"), withTags.nodes.map { it.id })
    }

    @Test
    fun `engine query results override literal search and empty results match no notes`() {
        val graph = filterableVault()
        val positions = positions(graph.nodes.size)

        val engineMatches = wholeVaultPicture(
            graph,
            positions,
            filters = WholeVaultFilters(searchQuery = "Research"),
            queryMatches = listOf(WholeVaultQueryMatches("Research", setOf("b.md"))),
        )
        val emptyMatches = wholeVaultPicture(
            graph,
            positions,
            filters = WholeVaultFilters(showTags = true, searchQuery = "No literal match"),
            queryMatches = listOf(WholeVaultQueryMatches("No literal match", emptySet())),
        )

        assertEquals(listOf("b.md"), engineMatches.nodes.map { it.id })
        assertTrue(emptyMatches.isEmpty)
        assertTrue(emptyMatches.edges.isEmpty())
    }

    @Test
    fun `engine tag matches retain only synthetic nodes that match their own metadata`() {
        val graph = filterableVault()
        val picture = wholeVaultPicture(
            graph,
            positions(graph.nodes.size),
            filters = WholeVaultFilters(showAttachments = true, showTags = true, searchQuery = "tag:research"),
            queryMatches = listOf(WholeVaultQueryMatches("tag:research", setOf("a.md"))),
        )

        assertEquals(listOf("a.md", "tag:research"), picture.nodes.map { it.id })
        assertEquals(listOf("a.md" to "tag:research"), picture.edges.map { it.sourceId to it.targetId })
    }

    @Test
    fun `the first matching color group wins when groups overlap`() {
        val graph = vault(
            noteCount = 3,
            edges = listOf(Triple(0, 1, 0), Triple(1, 2, 0), Triple(2, 0, 1)),
        )
        val groups = listOf(
            WholeVaultColorGroup("priority", "first", "coral", visible = true),
            WholeVaultColorGroup("secondary", "second", "blue", visible = true),
        )

        val picture = wholeVaultPicture(
            graph,
            positions(3),
            filters = WholeVaultFilters(colorGroups = groups),
            queryMatches = listOf(
                WholeVaultQueryMatches("first", setOf("a.md", "b.md")),
                WholeVaultQueryMatches("second", setOf("b.md", "c.md")),
            ),
        )

        assertEquals(listOf("group:coral", "group:coral", "group:blue"), picture.nodes.map { it.styleKey })
    }

    @Test
    fun `an invisible first group hides its matches and removes their edges`() {
        val graph = vault(
            noteCount = 3,
            edges = listOf(Triple(0, 1, 0), Triple(1, 2, 0), Triple(2, 0, 1)),
        )

        val picture = wholeVaultPicture(
            graph,
            positions(3),
            filters = WholeVaultFilters(
                colorGroups = listOf(
                    WholeVaultColorGroup("hidden", "hidden-query", "red", visible = false),
                    WholeVaultColorGroup("shown", "shown-query", "green", visible = true),
                ),
            ),
            queryMatches = listOf(
                WholeVaultQueryMatches("hidden-query", setOf("a.md")),
                WholeVaultQueryMatches("shown-query", setOf("a.md", "b.md")),
            ),
        )

        assertEquals(listOf("b.md", "c.md"), picture.nodes.map { it.id })
        assertEquals(listOf("b.md" to "c.md"), picture.edges.map { it.sourceId to it.targetId })
        assertEquals("group:green", picture.nodes.first().styleKey)
    }

    @Test
    fun `a missing group query result does not hide or style notes`() {
        val graph = vault(noteCount = 2, edges = listOf(Triple(0, 1, 0)))

        val picture = wholeVaultPicture(
            graph,
            positions(2),
            filters = WholeVaultFilters(
                colorGroups = listOf(WholeVaultColorGroup("not-ready", "missing", "red", visible = false)),
            ),
        )

        assertEquals(listOf("a.md", "b.md"), picture.nodes.map { it.id })
        assertEquals(listOf("Note", "Project"), picture.nodes.map { it.styleKey })
    }

    @Test
    fun `timelapse orders dated notes by earliest timestamp then path and leaves missing dates last`() {
        val graph = VaultGraph(
            nodes = listOf(
                VaultNote(0, "z.md", "Z", "Note", createdAt = 40, modifiedAt = 10),
                VaultNote(1, "b.md", "B", "Note", createdAt = 10, modifiedAt = 10),
                VaultNote(2, "a.md", "A", "Note", modifiedAt = 10),
                VaultNote(3, "missing.md", "Missing", "Note"),
                VaultNote(4, "later.md", "Later", "Note", createdAt = 15),
            ),
            edges = emptyList(),
        )

        assertEquals(listOf(2, 1, 0, 4, 3), wholeVaultTimelapseNoteIndices(graph))
    }

    @Test
    fun `timelapse rate clamps low and high link counts and reveal count stays bounded`() {
        val lowRateGraph = VaultGraph(
            nodes = (0 until 10).map { index ->
                VaultNote(index, "$index.md", "$index", "Note")
            },
            edges = emptyList(),
        )
        val highRateGraph = vault(
            noteCount = 3,
            edges = List(400) { Triple(0, 1, it % 2) },
        )

        assertEquals(5.0, wholeVaultTimelapseNotesPerSecond(0))
        assertEquals(5.0, wholeVaultTimelapseNotesPerSecond(100))
        assertEquals(50.0, wholeVaultTimelapseNotesPerSecond(10_000))
        assertEquals(100.0, wholeVaultTimelapseNotesPerSecond(1_000_000))
        assertEquals(0, wholeVaultTimelapseRevealCount(lowRateGraph, elapsedMillis = 0))
        assertEquals(0, wholeVaultTimelapseRevealCount(lowRateGraph, elapsedMillis = 199))
        assertEquals(1, wholeVaultTimelapseRevealCount(lowRateGraph, elapsedMillis = 200))
        assertEquals(10, wholeVaultTimelapseRevealCount(lowRateGraph, elapsedMillis = 2_000))
        assertEquals(3, wholeVaultTimelapseRevealCount(highRateGraph, elapsedMillis = 1_000))
    }

    @Test
    fun `timelapse selection reveals notes in order and progressively reveals only connected synthetics and edges`() {
        val graph = VaultGraph(
            nodes = listOf(
                VaultNote(0, "a.md", "A", "Note", createdAt = 1),
                VaultNote(1, "b.md", "B", "Note", createdAt = 2),
                VaultNote(2, "c.md", "C", "Note", createdAt = 3),
                VaultNote(3, "image.png", "Image", "Attachment", type = VaultNodeType.Attachment),
                VaultNote(4, "tag:topic", "Topic", "Tag", type = VaultNodeType.Tag),
            ),
            edges = listOf(
                VaultEdge(0, 1, "LINKS"),
                VaultEdge(1, 2, "LINKS"),
                VaultEdge(2, 0, "LINKS"),
                VaultEdge(1, 3, "EMBEDS"),
                VaultEdge(2, 4, "TAG"),
            ),
        )
        val filters = WholeVaultFilters(showAttachments = true, showTags = true)
        val firstNote = wholeVaultTimelapseVisibleNoteIndices(graph, revealCount = 1)
        val firstPicture = wholeVaultPicture(graph, positions(5), filters = filters, visibleNoteIndices = firstNote)
        val secondNotes = wholeVaultTimelapseVisibleNoteIndices(graph, revealCount = 2)
        val secondPicture = wholeVaultPicture(graph, positions(5), filters = filters, visibleNoteIndices = secondNotes)
        val allNotes = wholeVaultTimelapseVisibleNoteIndices(graph, revealCount = 10)
        val fullPicture = wholeVaultPicture(graph, positions(5), filters = filters, visibleNoteIndices = allNotes)

        assertEquals(setOf(0), firstNote)
        assertEquals(listOf("a.md"), firstPicture.nodes.map { it.id })
        assertTrue(firstPicture.edges.isEmpty())
        assertEquals(setOf(0, 1), secondNotes)
        assertEquals(listOf("a.md", "b.md", "image.png"), secondPicture.nodes.map { it.id })
        assertEquals(listOf("a.md" to "b.md", "b.md" to "image.png"), secondPicture.edges.map { it.sourceId to it.targetId })
        assertEquals(listOf("a.md", "b.md", "c.md", "image.png", "tag:topic"), fullPicture.nodes.map { it.id })
        assertEquals(5, fullPicture.edges.size)
    }

    private fun positions(count: Int): FloatArray = FloatArray(count * 2) { index ->
        if (index % 2 == 0) 0.1f + 0.1f * (index / 2) else 0.5f
    }

    private fun filterableVault(): VaultGraph = VaultGraph(
        nodes = listOf(
            VaultNote(0, "a.md", "Alpha", "Note", tags = listOf("research")),
            VaultNote(1, "b.md", "Beta", "Note"),
            VaultNote(2, "orphan.md", "Orphan", "Note"),
            VaultNote(3, "assets/photo.png", "Photo", "Attachment", type = VaultNodeType.Attachment),
            VaultNote(4, "tag:research", "#research", "Tag", tags = listOf("research"), type = VaultNodeType.Tag),
            VaultNote(5, "unresolved:missing", "Missing", "Unresolved", type = VaultNodeType.Unresolved),
        ),
        edges = listOf(
            VaultEdge(0, 1, "LINKS"),
            VaultEdge(0, 3, "EMBEDS"),
            VaultEdge(0, 4, "TAG"),
            VaultEdge(1, 5, "LINKS"),
        ),
    )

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
