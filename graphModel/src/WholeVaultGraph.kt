package com.dallay.onyx.graphmodel

import kotlin.math.cos
import kotlin.math.sin

/**
 * How many whole-vault graph nodes the picture draws at most.
 *
 * The drawing is one canvas pass over a scene that has already been culled, and the measured frame
 * cost of the whole picture at fifteen thousand nodes is the largest size this repository has a
 * number for (`docs/graph-scale-measurements.md`). Past it the dots stop being separable at the
 * zoom range the view allows, so the picture keeps the nodes that carry the most relationships and
 * says how many it left out — a vault is never silently truncated.
 */
const val WHOLE_VAULT_NODE_CAP: Int = 15_000

/** How much of the frame's edge the fitted picture keeps clear, on each axis. */
const val WHOLE_VAULT_FRAME_INSET: Float = 0.03f

/**
 * One node of the whole vault, as the engine publishes it: where it sits in the node list, its
 * identity, path, title, kind, tags and filterable type.
 *
 * The path remains the note's path, while [id] keeps synthetic tag, attachment and unresolved nodes
 * distinct from paths that happen to have the same spelling.
 */
data class VaultNote(
    val index: Int,
    val path: String,
    val title: String,
    val kind: String,
    val tags: List<String> = emptyList(),
    val type: VaultNodeType = VaultNodeType.Note,
    val id: String = path,
)

/** The kind of graph node, independent of the note's own frontmatter type. */
enum class VaultNodeType {
    Note,
    Attachment,
    Tag,
    Unresolved,
}

/** One relationship of the whole vault: two node indices and the predicate that names it. */
data class VaultEdge(val source: Int, val target: Int, val predicate: String)

/** Which non-note nodes and isolated nodes the whole-vault picture includes. */
data class WholeVaultFilters(
    val showAttachments: Boolean = false,
    val showTags: Boolean = false,
    val showOrphans: Boolean = true,
    val showUnresolved: Boolean = false,
    val searchQuery: String = "",
)

/**
 * The whole vault as the engine publishes it: every graph node once, every relationship as numbers.
 *
 * Nothing here is drawn. It is the data a picture is built from, kept apart from the positions so
 * the view can draw a fresh layout of the same vault without reading it again.
 */
data class VaultGraph(
    val nodes: List<VaultNote>,
    val edges: List<VaultEdge>,
) {
    val noteCount: Int get() = nodes.count { it.type == VaultNodeType.Note }
    val edgeCount: Int get() = edges.size
}

/**
 * How much of the picture the canvas draws, and what it had to leave out.
 *
 * [totalNodes] and [totalEdges] are the filtered counts, never the drawn ones, so a panel can say
 * "9,214 of 13,000" instead of pretending the filtered picture is complete.
 */
data class WholeVaultPicture(
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>,
    /** The kinds on screen, ordered, so the legend and the palette agree on one sequence. */
    val kinds: List<String>,
    val totalNodes: Int,
    val totalEdges: Int,
) {
    /** How many graph nodes the picture draws. */
    val drawnNodes: Int get() = nodes.size

    /** How many relationships between two drawn nodes it draws. */
    val drawnEdges: Int get() = edges.size

    /** How many filtered nodes the cap left out; `0` when the whole filtered picture fits. */
    val hiddenNodes: Int get() = (totalNodes - drawnNodes).coerceAtLeast(0)

    /** Whether the panel has to say that the picture is partial. */
    val truncated: Boolean get() = hiddenNodes > 0

    /** Whether there is a picture at all. */
    val isEmpty: Boolean get() = nodes.isEmpty()
}

/**
 * Brings a layout's own coordinates into the space the drawing places a picture in: `0..1` on both
 * axes, a little inside the edges so a dot and its name are never cut by the frame.
 *
 * The engine lays out in its own unit world and deliberately does not normalize, because normalizing
 * mid-run would move the picture between two answers that have to agree. The framing is the
 * client's, and it is done once at the end — which is also why it can use the *actual* extent of the
 * result instead of a guess: a vault that settled into a tall shape fills a tall pane instead of
 * being squeezed into a square.
 *
 * [points] is `x, y` interleaved. An empty or nonsensical array yields an empty result rather than a
 * division by zero, and a layout with no extent on an axis is centred on it.
 */
fun fittedPositions(
    points: FloatArray,
    inset: Float = WHOLE_VAULT_FRAME_INSET,
): FloatArray {
    if (points.isEmpty()) return FloatArray(0)
    val from = inset.coerceIn(0f, 0.5f)
    val to = 1f - from
    var minX = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    var index = 0
    while (index + 1 < points.size) {
        val x = points[index]
        val y = points[index + 1]
        if (x < minX) minX = x
        if (x > maxX) maxX = x
        if (y < minY) minY = y
        if (y > maxY) maxY = y
        index += 2
    }
    if (index == 0) return FloatArray(0)
    val spanX = maxX - minX
    val spanY = maxY - minY
    val fitted = FloatArray(index)
    var at = 0
    while (at < index) {
        val x = points[at]
        val y = points[at + 1]
        fitted[at] = if (spanX > 0f) from + (x - minX) / spanX * (to - from) else 0.5f
        fitted[at + 1] = if (spanY > 0f) from + (y - minY) / spanY * (to - from) else 0.5f
        at += 2
    }
    return fitted
}

/**
 * The picture the whole-vault pane draws: [graph] with the positions [positions] gave it, cut down
 * to [cap] nodes when the vault is larger than the canvas can show usefully.
 *
 * **Which nodes stay.** The ones with the most relationships first, then by their own order in the
 * vault — a vault's hubs are what a whole-vault picture is for, and a deterministic rule means the
 * same vault always draws the same picture and a test can assert it. When nothing has to be cut, the
 * vault's own order is kept exactly.
 *
 * **Which relationships stay.** Only those between two drawn nodes: an edge with a missing end would
 * be drawn to the frame's corner, which is a relationship that does not exist.
 *
 * [positions] is `x, y` per note in [VaultGraph.nodes] order and is expected to be already fitted
 * into `0..1` (see [fittedPositions]); synthetic nodes are positioned beside their neighbors, and a
 * missing or short array places notes in the middle rather than throwing.
 */
fun wholeVaultPicture(
    graph: VaultGraph,
    positions: FloatArray,
    cap: Int = WHOLE_VAULT_NODE_CAP,
    filters: WholeVaultFilters = WholeVaultFilters(),
): WholeVaultPicture {
    val drawable = cap.coerceAtLeast(0)
    val neighbors = Array(graph.nodes.size) { mutableListOf<Int>() }
    for (edge in graph.edges) {
        if (edge.source in neighbors.indices && edge.target in neighbors.indices) {
            neighbors[edge.source] += edge.target
            neighbors[edge.target] += edge.source
        }
    }
    val query = filters.searchQuery.trim()
    val tagQuery = query.removePrefix("#")
    val candidates = graph.nodes.indices.filter { index ->
        val note = graph.nodes[index]
        val typeVisible = when (note.type) {
            VaultNodeType.Note -> true
            VaultNodeType.Attachment -> filters.showAttachments
            VaultNodeType.Tag -> filters.showTags
            VaultNodeType.Unresolved -> filters.showUnresolved
        }
        val matchesQuery = query.isEmpty() ||
            note.path.contains(query, ignoreCase = true) ||
            note.title.contains(query, ignoreCase = true) ||
            (tagQuery.isNotEmpty() && note.tags.any { tag ->
                tag.trim().removePrefix("#").contains(tagQuery, ignoreCase = true)
            })
        typeVisible && matchesQuery
    }
    val candidateSet = candidates.toHashSet()
    val degree = IntArray(graph.nodes.size)
    for (edge in graph.edges) {
        if (edge.source in candidateSet && edge.target in candidateSet) {
            degree[edge.source] += 1
            degree[edge.target] += 1
        }
    }
    val filteredNodes = if (filters.showOrphans) candidates else candidates.filter { degree[it] > 0 }
    val filteredSet = filteredNodes.toHashSet()
    val filteredEdges = graph.edges.filter { edge -> edge.source in filteredSet && edge.target in filteredSet }
    val kept = drawnNotesOf(graph, filteredNodes, filteredEdges, drawable)
    val drawn = kept.toHashSet()
    val nodes = ArrayList<GraphNode>(kept.size)
    for (index in kept) {
        val note = graph.nodes[index]
        val point = pointFor(graph, index, neighbors, positions)
        val x = point.x
        val y = point.y
        nodes += GraphNode(
            id = note.id,
            label = note.title,
            styleKey = note.kind,
            position = GraphPoint(x, y),
            // A name is drawn away from the middle of the picture, where the pane still has room for
            // it: the canvas clamps every label inside the frame, and pointing outwards is what keeps
            // the two halves of the picture from writing over each other.
            labelSide = if (x < 0.5f) GraphLabelSide.Left else GraphLabelSide.Right,
            detail = "${note.kind} · ${note.path}",
        )
    }
    val edges = ArrayList<GraphEdge>(filteredEdges.size)
    for (edge in filteredEdges) {
        if (edge.source !in drawn || edge.target !in drawn) continue
        edges += GraphEdge(
            sourceId = graph.nodes[edge.source].id,
            targetId = graph.nodes[edge.target].id,
            label = edge.predicate,
        )
    }
    return WholeVaultPicture(
        nodes = nodes,
        edges = edges,
        kinds = nodes.map { it.styleKey }.distinct().sorted(),
        totalNodes = filteredNodes.size,
        totalEdges = filteredEdges.size,
    )
}

/** Use the engine position for notes and a stable, offset average for nodes the engine does not lay out. */
private fun pointFor(
    graph: VaultGraph,
    index: Int,
    neighbors: Array<MutableList<Int>>,
    positions: FloatArray,
): GraphPoint {
    if (index * 2 + 1 < positions.size) {
        return GraphPoint(positions[index * 2], positions[index * 2 + 1])
    }
    if (graph.nodes[index].type == VaultNodeType.Note) return GraphPoint(0.5f, 0.5f)
    val points = neighbors[index].asSequence()
        .filter { neighbor -> neighbor != index && neighbor * 2 + 1 < positions.size }
        .map { neighbor -> GraphPoint(positions[neighbor * 2], positions[neighbor * 2 + 1]) }
        .toList()
    val centerX = points.takeIf { it.isNotEmpty() }?.map { it.x }?.average()?.toFloat() ?: 0.5f
    val centerY = points.takeIf { it.isNotEmpty() }?.map { it.y }?.average()?.toFloat() ?: 0.5f
    val angle = index * 2.399963229728653
    val radius = if (points.isEmpty()) 0.35f else 0.06f
    return GraphPoint(
        x = (centerX + cos(angle).toFloat() * radius).coerceIn(0.03f, 0.97f),
        y = (centerY + sin(angle).toFloat() * radius).coerceIn(0.03f, 0.97f),
    )
}

/**
 * The indices of the notes to draw, in the vault's own order.
 *
 * Every note when the vault fits; otherwise the [cap] best connected, ordered back into the vault's
 * own sequence so a picture's node order is a subsequence of the vault's rather than a ranking a
 * reader would have to know.
 */
private fun drawnNotesOf(
    graph: VaultGraph,
    candidates: List<Int>,
    edges: List<VaultEdge>,
    cap: Int,
): List<Int> {
    if (candidates.size <= cap) return candidates
    val degree = IntArray(graph.nodes.size)
    for (edge in edges) {
        if (edge.source !in degree.indices || edge.target !in degree.indices) continue
        degree[edge.source] += 1
        degree[edge.target] += 1
    }
    val best = candidates
        .sortedWith(compareByDescending<Int> { degree[it] }.thenBy { it })
        .take(cap)
    return best.sorted()
}
