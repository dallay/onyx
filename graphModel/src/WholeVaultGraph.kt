package com.dallay.onyx.graphmodel

/**
 * How many notes the whole-vault picture draws at most.
 *
 * The drawing is one canvas pass over a scene that has already been culled, and the measured frame
 * cost of the whole picture at fifteen thousand nodes is the largest size this repository has a
 * number for (`docs/graph-scale-measurements.md`). Past it the dots stop being separable at the
 * zoom range the view allows, so the picture keeps the notes that carry the most relationships and
 * says how many it left out — a vault is never silently truncated.
 */
const val WHOLE_VAULT_NODE_CAP: Int = 15_000

/** How much of the frame's edge the fitted picture keeps clear, on each axis. */
const val WHOLE_VAULT_FRAME_INSET: Float = 0.03f

/**
 * One note of the whole vault, as the engine publishes it: where it sits in the node list, its path,
 * its title and its kind.
 *
 * The path is the note's identity here — a vault's paths are unique and its titles are not — so it
 * is what a node id is built from and what a click resolves back to a note.
 */
data class VaultNote(
    val index: Int,
    val path: String,
    val title: String,
    val kind: String,
)

/** One relationship of the whole vault: two node indices and the predicate that names it. */
data class VaultEdge(val source: Int, val target: Int, val predicate: String)

/**
 * The whole vault as the engine publishes it: every note once, every relationship as numbers.
 *
 * Nothing here is drawn. It is the data a picture is built from, kept apart from the positions so
 * the view can draw a fresh layout of the same vault without reading it again.
 */
data class VaultGraph(
    val nodes: List<VaultNote>,
    val edges: List<VaultEdge>,
) {
    val noteCount: Int get() = nodes.size
    val edgeCount: Int get() = edges.size
}

/**
 * How much of the picture the canvas draws, and what it had to leave out.
 *
 * [totalNodes] and [totalEdges] are the vault's own counts, never the drawn ones, so a panel can say
 * "9,214 of 13,000" instead of pretending the vault is smaller than it is.
 */
data class WholeVaultPicture(
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>,
    /** The kinds on screen, ordered, so the legend and the palette agree on one sequence. */
    val kinds: List<String>,
    val totalNodes: Int,
    val totalEdges: Int,
) {
    /** How many notes the picture draws. */
    val drawnNodes: Int get() = nodes.size

    /** How many relationships between two drawn notes it draws. */
    val drawnEdges: Int get() = edges.size

    /** How many notes the cap left out; `0` when the whole vault fits. */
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
 * to [cap] notes when the vault is larger than the canvas can show usefully.
 *
 * **Which notes stay.** The ones with the most relationships first, then by their own order in the
 * vault — a vault's hubs are what a whole-vault picture is for, and a deterministic rule means the
 * same vault always draws the same picture and a test can assert it. When nothing has to be cut, the
 * vault's own order is kept exactly.
 *
 * **Which relationships stay.** Only those between two drawn notes: an edge with a missing end would
 * be drawn to the frame's corner, which is a relationship that does not exist.
 *
 * [positions] is `x, y` per note in [VaultGraph.nodes] order and is expected to be already fitted
 * into `0..1` (see [fittedPositions]); a missing or short array places the picture's notes in the
 * middle rather than throwing.
 */
fun wholeVaultPicture(
    graph: VaultGraph,
    positions: FloatArray,
    cap: Int = WHOLE_VAULT_NODE_CAP,
): WholeVaultPicture {
    val drawable = cap.coerceAtLeast(0)
    val kept = drawnNotesOf(graph, drawable)
    val drawn = kept.toHashSet()
    val nodes = ArrayList<GraphNode>(kept.size)
    for (index in kept) {
        val note = graph.nodes[index]
        val x = if (index * 2 + 1 < positions.size) positions[index * 2] else 0.5f
        val y = if (index * 2 + 1 < positions.size) positions[index * 2 + 1] else 0.5f
        nodes += GraphNode(
            id = note.path,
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
    val edges = ArrayList<GraphEdge>(graph.edges.size)
    for (edge in graph.edges) {
        if (edge.source !in drawn || edge.target !in drawn) continue
        edges += GraphEdge(
            sourceId = graph.nodes[edge.source].path,
            targetId = graph.nodes[edge.target].path,
            label = edge.predicate,
        )
    }
    return WholeVaultPicture(
        nodes = nodes,
        edges = edges,
        kinds = nodes.map { it.styleKey }.distinct().sorted(),
        totalNodes = graph.noteCount,
        totalEdges = graph.edgeCount,
    )
}

/**
 * The indices of the notes to draw, in the vault's own order.
 *
 * Every note when the vault fits; otherwise the [cap] best connected, ordered back into the vault's
 * own sequence so a picture's node order is a subsequence of the vault's rather than a ranking a
 * reader would have to know.
 */
private fun drawnNotesOf(graph: VaultGraph, cap: Int): List<Int> {
    if (graph.nodes.size <= cap) return graph.nodes.indices.toList()
    val degree = IntArray(graph.nodes.size)
    for (edge in graph.edges) {
        if (edge.source !in degree.indices || edge.target !in degree.indices) continue
        degree[edge.source] += 1
        degree[edge.target] += 1
    }
    val best = graph.nodes.indices
        .sortedWith(compareByDescending<Int> { degree[it] }.thenBy { it })
        .take(cap)
    return best.sorted()
}
