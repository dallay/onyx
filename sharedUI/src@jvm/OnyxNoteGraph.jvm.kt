package com.dallay.onyx

import com.dallay.onyx.engine.GraphEdge
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.notesInPaneOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * How many neighbours the note pane's graph draws around the focused note.
 *
 * The graph is the neighbourhood of one note, not the vault, so a handful of nodes is the whole
 * point: past this the ring stops being readable and the panel says how many it left out instead of
 * shrinking every label until none of them can be read.
 */
const val LOCAL_GRAPH_NEIGHBOUR_CAP: Int = 10

/** How far a neighbour sits from the focused note, as a fraction of the drawing area's width. */
const val LOCAL_GRAPH_RING_X: Float = 0.36f

/** How far a neighbour sits from the focused note, as a fraction of the drawing area's height. */
const val LOCAL_GRAPH_RING_Y: Float = 0.30f

/**
 * A point of the graph's own space: `0..1` on both axes, so the layout is computed once and the
 * pane only multiplies by the size it has. `(0.5, 0.5)` is the middle, where the focused note sits.
 *
 * Keeping the layout in this space is what makes it testable without Compose and independent of the
 * window's size: resizing the pane moves nothing in the model, it only scales the drawing.
 */
data class NoteGraphPoint(val x: Float, val y: Float) {
    companion object {
        /** The middle of the drawing area, where the focused note always is. */
        val Centre = NoteGraphPoint(0.5f, 0.5f)
    }
}

/**
 * The side of its node a title is drawn on.
 *
 * Labels fan outwards from the focused note: a neighbour above it is labelled above, one to the
 * right is labelled to the right. Two neighbouring nodes therefore never push their labels into
 * each other, which is what keeps the small graph readable without a collision pass.
 */
enum class NoteGraphLabelSide { Left, Right, Above, Below }

/** One note the local graph draws, with where and how the pane draws it. */
data class LocalGraphNode(
    val note: NoteRef,
    /** Where the note sits in the graph's own space; see [NoteGraphPoint]. */
    val position: NoteGraphPoint,
    /** The side of the node its title is drawn on. */
    val labelSide: NoteGraphLabelSide,
    /** Whether this is the note the graph is centred on. */
    val focused: Boolean,
    /**
     * Whether the vault does not hold this note, so the pane cannot open it.
     *
     * The engine resolves a relation to a note of the vault, so this is the odd case: a payload that
     * names a note by title alone, or one the current listing no longer holds. It is drawn hollow
     * rather than dropped, because a relationship that points nowhere is worth seeing.
     */
    val unknown: Boolean = false,
) {
    /** Identity across two graphs of the same vault: the note's path, else its title. */
    val key: String get() = noteGraphKey(note)
}

/**
 * One relationship of the local graph, kept directed: [source] points at [target] with
 * [predicate].
 *
 * Direction is not flattened into a label because it is the thing the pane draws — an arrowhead on
 * the target end — and an incoming and an outgoing edge between the same two notes are two
 * different facts, drawn as two lines.
 */
data class LocalGraphEdge(val source: NoteRef, val predicate: String, val target: NoteRef) {
    val sourceKey: String get() = noteGraphKey(source)
    val targetKey: String get() = noteGraphKey(target)
}

/**
 * The whole picture the note pane's graph draws: the focused note in the middle, its direct
 * neighbours around it, and the typed relationships between them.
 *
 * Everything a drawing layer needs is here and nothing else is: the drawing layer maps
 * [LocalGraphNode.position] onto pixels, decides colours and handles the pointer. [neighbourCount]
 * is every direct neighbour the engine reported, drawn or not, so the panel can say what it left
 * out rather than silently truncating.
 */
data class LocalNoteGraph(
    val focus: NoteRef,
    val nodes: List<LocalGraphNode>,
    val edges: List<LocalGraphEdge>,
    /** Every distinct direct neighbour of [focus], including those beyond [cap]. */
    val neighbourCount: Int,
    /** The limit that was applied to [neighbourCount]. */
    val cap: Int,
) {
    val focusKey: String get() = noteGraphKey(focus)

    /** How many neighbours are on screen: every node but the focused one. */
    val drawnNeighbours: Int get() = nodes.count { !it.focused }

    /** How many neighbours the cap left out; `0` when the whole neighbourhood fits. */
    val hiddenNeighbours: Int get() = (neighbourCount - drawnNeighbours).coerceAtLeast(0)

    /** Whether the panel has to say that the graph is a partial picture. */
    val truncated: Boolean get() = hiddenNeighbours > 0

    /** Whether there is anything around the focused note at all. */
    val hasNeighbours: Boolean get() = drawnNeighbours > 0

    /** Whether the note has a relationship with itself, which the pane draws as a loop. */
    val hasSelfLink: Boolean get() = edges.any { it.sourceKey == focusKey && it.targetKey == focusKey }

    /** The kinds on screen, ordered, so the legend and the palette agree on one sequence. */
    val kinds: List<String> get() = nodes.map { it.note.kind }.distinct().sorted()

    /** The node of [key], or `null` when the graph does not draw that note. */
    fun node(key: String): LocalGraphNode? = nodes.firstOrNull { it.key == key }
}

/**
 * What identifies a note inside a graph: its path, or its title when the payload names it without
 * one.
 *
 * Paths are what a vault's notes are unique by — a title is not — so the path leads; the title is
 * the fallback that keeps a title-only endpoint a node of its own instead of dropping it.
 */
fun noteGraphKey(note: NoteRef): String =
    if (note.path.isNotBlank()) "path:${note.path}" else "title:${note.title.lowercase()}"

/**
 * Assembles and lays out the neighbourhood of [focus] from the edges of one `graph <focus>` answer.
 *
 * **What is drawn.** Every note at the far end of an edge that touches [focus], in either
 * direction, plus the focus itself: exactly what `graph <note> --direction both` returns. An edge
 * between two other notes is not part of this picture and is dropped, and a relationship a note has
 * with itself never becomes a second node — it is [LocalNoteGraph.hasSelfLink], one loop.
 *
 * **Duplicates.** The engine can report the same relationship twice (a frontmatter relation and the
 * same `[[...]]` in the body). One `source → predicate → target` triple is one edge, compared
 * without case on the predicate, so a pair is never drawn twice and never counted twice.
 *
 * **The cap.** [cap] neighbours are drawn, chosen in the shared pane order (title without case,
 * then path) so the same vault always yields the same picture. The rest are counted in
 * [LocalNoteGraph.neighbourCount] and reported by [LocalNoteGraph.truncated].
 *
 * **[knownNotes]** is the vault's listing, when the caller has it. A neighbour that is not in it —
 * or one the payload names without a path — is marked [LocalGraphNode.unknown]: still drawn, but
 * the pane has nothing to open. An empty listing means "unknown is not knowable here", and no
 * neighbour is marked.
 *
 * **The layout** is deterministic: the focus at [NoteGraphPoint.Centre], the neighbours on an
 * ellipse of [LOCAL_GRAPH_RING_X] by [LOCAL_GRAPH_RING_Y] around it, starting at the top and going
 * clockwise. Nothing is random and nothing depends on the previous frame, so recomposing the pane
 * cannot move a node — there is no simulation to settle and nothing to damp.
 */
fun localNoteGraph(
    focus: NoteRef,
    edges: List<GraphEdge>,
    knownNotes: Collection<NoteRef> = emptyList(),
    cap: Int = LOCAL_GRAPH_NEIGHBOUR_CAP,
): LocalNoteGraph {
    val focusKey = noteGraphKey(focus)

    // One entry per distinct neighbour, keeping the spelling the payload used first.
    val neighbours = LinkedHashMap<String, NoteRef>()
    for (edge in edges) {
        val sourceKey = noteGraphKey(edge.source)
        val targetKey = noteGraphKey(edge.target)
        val neighbour = when {
            // A relationship with itself is not a neighbour; it is the loop on the focused node.
            sourceKey == focusKey -> if (targetKey == focusKey) null else edge.target
            targetKey == focusKey -> edge.source
            else -> null
        } ?: continue
        neighbours.getOrPut(noteGraphKey(neighbour)) { neighbour }
    }

    val drawn = notesInPaneOrder(neighbours.values.toList()).take(cap.coerceAtLeast(0))
    val drawnKeys = linkedSetOf(focusKey)
    drawn.forEach { drawnKeys += noteGraphKey(it) }

    // Only relationships between two drawn notes are part of the picture, and only once each.
    val relations = ArrayList<LocalGraphEdge>()
    val seen = HashSet<String>()
    for (edge in edges) {
        val sourceKey = noteGraphKey(edge.source)
        val targetKey = noteGraphKey(edge.target)
        if (sourceKey !in drawnKeys || targetKey !in drawnKeys) continue
        // The separator cannot appear in a path or a predicate, so two different triples can never
        // build the same key.
        val identity = "$sourceKey\u0000${edge.predicate.lowercase()}\u0000$targetKey"
        if (!seen.add(identity)) continue
        relations += LocalGraphEdge(edge.source, edge.predicate, edge.target)
    }

    val known = if (knownNotes.isEmpty()) null else knownNotes.mapTo(HashSet()) { noteGraphKey(it) }

    val nodes = ArrayList<LocalGraphNode>(drawn.size + 1)
    nodes += LocalGraphNode(
        note = focus,
        position = NoteGraphPoint.Centre,
        labelSide = NoteGraphLabelSide.Below,
        focused = true,
    )
    drawn.forEachIndexed { index, note ->
        // Starting at the top and going clockwise: with one neighbour it sits above the focus,
        // with two they sit above and below, and so on.
        val angle = -PI / 2 + 2 * PI * index / drawn.size
        val cosine = cos(angle)
        val sine = sin(angle)
        nodes += LocalGraphNode(
            note = note,
            position = NoteGraphPoint(
                x = (0.5 + LOCAL_GRAPH_RING_X * cosine).toFloat(),
                y = (0.5 + LOCAL_GRAPH_RING_Y * sine).toFloat(),
            ),
            labelSide = labelSideOf(cosine, sine),
            focused = false,
            unknown = note.path.isBlank() || (known != null && noteGraphKey(note) !in known),
        )
    }

    return LocalNoteGraph(
        focus = focus,
        nodes = nodes,
        edges = relations,
        neighbourCount = neighbours.size,
        cap = cap,
    )
}

/** Above or below a neighbour that is mostly over or under the focus; else to its right or left. */
private fun labelSideOf(cosine: Double, sine: Double): NoteGraphLabelSide = when {
    sine < -LABEL_VERTICAL_SHARE -> NoteGraphLabelSide.Above
    sine > LABEL_VERTICAL_SHARE -> NoteGraphLabelSide.Below
    cosine >= 0 -> NoteGraphLabelSide.Right
    else -> NoteGraphLabelSide.Left
}

/** How vertical a neighbour has to be before its label goes above or below instead of beside it. */
private const val LABEL_VERTICAL_SHARE = 0.5
