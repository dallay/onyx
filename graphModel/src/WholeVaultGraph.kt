package com.dallay.onyx.graphmodel

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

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
    val createdAt: Long? = null,
    val modifiedAt: Long? = null,
)

/** The kind of graph node, independent of the note's own frontmatter type. */
enum class VaultNodeType {
    Note,
    Attachment,
    Tag,
    Unresolved,
}

/** Paths returned by the engine for one query. */
data class WholeVaultQueryMatches(
    val query: String,
    val paths: Set<String>,
)

/** An ordered, query-backed color and visibility rule for note paths. */
data class WholeVaultColorGroup(
    val id: String,
    val query: String,
    val color: String,
    val visible: Boolean = true,
)

/** One relationship of the whole vault: two node indices and the predicate that names it. */
data class VaultEdge(val source: Int, val target: Int, val predicate: String)

/** Which non-note nodes and isolated nodes the whole-vault picture includes. */
data class WholeVaultFilters(
    val showAttachments: Boolean = false,
    val showTags: Boolean = false,
    val showOrphans: Boolean = true,
    val showUnresolved: Boolean = false,
    val searchQuery: String = "",
    val colorGroups: List<WholeVaultColorGroup> = emptyList(),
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
    /** The style keys on screen, ordered, so the legend and the palette agree on one sequence. */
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

/** Note indices ordered for a timelapse, with undated notes after dated notes. */
fun wholeVaultTimelapseNoteIndices(graph: VaultGraph): List<Int> = graph.nodes.indices
    .filter { index -> graph.nodes[index].type == VaultNodeType.Note }
    .sortedWith(
        compareBy<Int> { index -> graph.nodes[index].timelapseTimestamp() == null }
            .thenBy { index -> graph.nodes[index].timelapseTimestamp() ?: 0L }
            .thenBy { index -> graph.nodes[index].path }
            .thenBy { index -> index },
    )

/** Notes revealed per second for a graph with [numLinks] relationships. */
fun wholeVaultTimelapseNotesPerSecond(numLinks: Int): Double =
    (0.5 * sqrt(numLinks.coerceAtLeast(0).toDouble())).coerceIn(5.0, 100.0)

/** How many notes to reveal at [elapsedMillis], bounded to the note count of [graph]. */
fun wholeVaultTimelapseRevealCount(graph: VaultGraph, elapsedMillis: Long): Int {
    val noteCount = graph.noteCount
    if (elapsedMillis <= 0L || noteCount == 0) return 0

    val revealCount = wholeVaultTimelapseNotesPerSecond(graph.edgeCount) * (elapsedMillis.toDouble() / 1_000.0)
    return if (revealCount >= noteCount) noteCount else revealCount.toInt().coerceAtLeast(0)
}

/** The graph-list indices of the first [revealCount] notes in timelapse order. */
fun wholeVaultTimelapseVisibleNoteIndices(graph: VaultGraph, revealCount: Int): Set<Int> =
    wholeVaultTimelapseNoteIndices(graph)
        .take(revealCount.coerceAtLeast(0))
        .toSet()

private fun VaultNote.timelapseTimestamp(): Long? = when {
    createdAt == null -> modifiedAt
    modifiedAt == null -> createdAt
    else -> minOf(createdAt, modifiedAt)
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
 *
 * [queryMatches] supplies engine results for search and color-group queries; absent search results
 * use the literal path, title and tag filter. [visibleNoteIndices], when provided, limits notes to
 * those graph-list indices and synthetic nodes to those connected to a visible note.
 */
fun wholeVaultPicture(
    graph: VaultGraph,
    positions: FloatArray,
    cap: Int = WHOLE_VAULT_NODE_CAP,
    filters: WholeVaultFilters = WholeVaultFilters(),
    queryMatches: List<WholeVaultQueryMatches> = emptyList(),
    visibleNoteIndices: Set<Int>? = null,
): WholeVaultPicture {
    val drawable = cap.coerceAtLeast(0)
    val neighbors = Array(graph.nodes.size) { mutableListOf<Int>() }
    for (edge in graph.edges) {
        if (edge.source in neighbors.indices && edge.target in neighbors.indices) {
            neighbors[edge.source] += edge.target
            neighbors[edge.target] += edge.source
        }
    }
    val matchesByQuery = buildMap {
        for (matches in queryMatches) {
            val query = matches.query.trim()
            if (query !in this) put(query, matches.paths)
        }
    }
    val query = filters.searchQuery.trim()
    val tagQuery = query.removePrefix("#")
    val searchPaths = matchesByQuery[query]
    val groupForNode = arrayOfNulls<WholeVaultColorGroup>(graph.nodes.size)
    val visibleNoteCandidates = mutableSetOf<Int>()
    for (index in graph.nodes.indices) {
        val note = graph.nodes[index]
        if (note.type != VaultNodeType.Note) continue

        val matchesSearch = when {
            query.isEmpty() -> true
            searchPaths != null -> note.path in searchPaths
            else -> note.path.contains(query, ignoreCase = true) ||
                note.title.contains(query, ignoreCase = true) ||
                (tagQuery.isNotEmpty() && note.tags.any { tag ->
                    tag.trim().removePrefix("#").contains(tagQuery, ignoreCase = true)
                })
        }
        val matchingGroup = filters.colorGroups.firstNotNullOfOrNull { group ->
            val groupPaths = matchesByQuery[group.query.trim()] ?: return@firstNotNullOfOrNull null
            group.takeIf { note.path in groupPaths }
        }
        groupForNode[index] = matchingGroup
        if (
            matchesSearch &&
            matchingGroup?.visible != false &&
            (visibleNoteIndices == null || index in visibleNoteIndices)
        ) {
            visibleNoteCandidates += index
        }
    }

    val syntheticConnectedToVisibleNote = mutableSetOf<Int>()
    if (visibleNoteIndices != null) {
        for (edge in graph.edges) {
            if (
                edge.source in visibleNoteCandidates &&
                edge.target in graph.nodes.indices &&
                graph.nodes[edge.target].type != VaultNodeType.Note
            ) {
                syntheticConnectedToVisibleNote += edge.target
            }
            if (
                edge.target in visibleNoteCandidates &&
                edge.source in graph.nodes.indices &&
                graph.nodes[edge.source].type != VaultNodeType.Note
            ) {
                syntheticConnectedToVisibleNote += edge.source
            }
        }
    }
    val candidates = graph.nodes.indices.filter { index ->
        val note = graph.nodes[index]
        val typeVisible = when (note.type) {
            VaultNodeType.Note -> true
            VaultNodeType.Attachment -> filters.showAttachments
            VaultNodeType.Tag -> filters.showTags
            VaultNodeType.Unresolved -> filters.showUnresolved
        }
        val queryVisible = if (note.type == VaultNodeType.Note) {
            index in visibleNoteCandidates
        } else {
            note.matchesQueryMetadata(query)
        }
        val timelineVisible = visibleNoteIndices == null || if (note.type == VaultNodeType.Note) {
            index in visibleNoteCandidates
        } else {
            index in syntheticConnectedToVisibleNote
        }
        typeVisible && queryVisible && timelineVisible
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
            styleKey = groupForNode[index]?.let { group -> "group:${group.color}" } ?: note.kind,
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

private fun VaultNote.matchesQueryMetadata(query: String): Boolean =
    graphNodeMatchesQueryMetadata(path, title, tags, query)

/** Metadata-only query fallback shared by local and whole-vault graph projections. */
internal fun graphNodeMatchesQueryMetadata(
    path: String,
    title: String,
    tags: List<String>,
    query: String,
): Boolean {
    if (query.isEmpty()) return true
    val pattern = when {
        query.startsWith("line:") -> return false
        query.startsWith("path:") -> query.removePrefix("path:").trim()
        query.startsWith("tag:") -> query.removePrefix("tag:").trim().removePrefix("#")
        query.startsWith("/") && query.endsWith("/") && query.length >= 2 -> {
            val regex = try {
                Regex(query.substring(1, query.lastIndex))
            } catch (_: IllegalArgumentException) {
                return false
            }
            return regex.containsMatchIn(path) || regex.containsMatchIn(title) ||
                tags.any { tag -> regex.containsMatchIn(tag) }
        }
        else -> query.removePrefix("#")
    }
    if (pattern.isEmpty()) return false
    return path.contains(pattern, ignoreCase = true) ||
        title.contains(pattern, ignoreCase = true) ||
        tags.any { tag -> tag.trim().removePrefix("#").contains(pattern, ignoreCase = true) }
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
