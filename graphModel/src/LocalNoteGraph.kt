package com.dallay.onyx.graphmodel

import com.dallay.onyx.engine.GraphEdge as EngineGraphEdge
import com.dallay.onyx.engine.LocalGraphNodeResult
import com.dallay.onyx.engine.LocalGraphResult
import com.dallay.onyx.engine.NoteRef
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

/** How vertical a neighbour has to be before its label goes above or below instead of beside it. */
private const val LABEL_VERTICAL_SHARE = 0.5

/** Smallest dot-size multiplier used for the most distant nodes of a local graph. */
const val LOCAL_GRAPH_MIN_DOT_SCALE: Float = 0.65f

/** Maps the engine's `0..30` depth weight to a visible dot-size multiplier. */
fun localGraphWeightScale(weight: Float): Float {
    val normalized = if (weight.isFinite()) (weight / 30f).coerceIn(0f, 1f) else 0f
    return LOCAL_GRAPH_MIN_DOT_SCALE + normalized * (1f - LOCAL_GRAPH_MIN_DOT_SCALE)
}

/**
 * One note or synthetic node the local graph draws, with where and how the pane draws it.
 *
 * The position is a [GraphPoint] of the graph's own space — `0..1` on both axes — so the layout is
 * computed once and the pane only multiplies by the size it has, and the side is a [GraphLabelSide]
 * because that is what the renderer draws a label by.
 */
data class LocalGraphNode(
    /** A note reference only for nodes the vault can open; synthetic graph nodes have no note. */
    val note: NoteRef?,
    /** Where the note sits in the graph's own space; see [GraphPoint]. */
    val position: GraphPoint,
    /** The side of the node its title is drawn on. */
    val labelSide: GraphLabelSide,
    /** Whether this is the note the graph is centred on. */
    val focused: Boolean,
    /** The breadth-first distance from the focused note. */
    val hop: Int = 0,
    /** The depth-derived visual weight published by the engine. */
    val weight: Float = 30f,
    /**
     * Whether the vault does not hold this note, so the pane cannot open it.
     *
     * The engine resolves a relation to a note of the vault, so this is the odd case: a payload that
     * names a note by title alone, or one the current listing no longer holds. It is drawn hollow
     * rather than dropped, because a relationship that points nowhere is worth seeing.
     */
    val unknown: Boolean = false,
    /** Stable wire identity; note nodes use the same path key as [noteGraphKey]. */
    val id: String = note?.let(::noteGraphKey).orEmpty(),
    val title: String = note?.title.orEmpty(),
    val kind: String = note?.kind ?: VaultNodeType.Note.name,
    val path: String = note?.path.orEmpty(),
    val tags: List<String> = note?.tags.orEmpty(),
    val type: VaultNodeType = VaultNodeType.Note,
    val colorGroup: WholeVaultColorGroup? = null,
) {
    /** Identity across views: the note path or the synthetic node's stable identifier. */
    val key: String get() = id

    /** Only a real vault note can be opened from the graph. */
    val openable: Boolean get() = type == VaultNodeType.Note && note != null && !unknown

    /** Palette key used by both native canvases. */
    val styleKey: String get() = colorGroup?.let { "group:${it.color}" }
        ?: if (type == VaultNodeType.Note) kind else type.name

    /** Compact detail shown beside the title in accessibility and node inspectors. */
    val detail: String get() = if (unknown) "$kind · not in this vault" else "$kind · $path"
}

/**
 * One relationship of the local graph, kept directed: [sourceKey] points at [targetKey] with
 * [predicate]. [sourceNote] and [targetNote] are present only when the endpoint is a note.
 *
 * Direction is not flattened into a label because it is the thing the pane draws — an arrowhead on
 * the target end — and an incoming and an outgoing edge between the same two notes are two
 * different facts, drawn as two lines.
 */
data class LocalGraphEdge(
    val sourceKey: String,
    val predicate: String,
    val targetKey: String,
    val sourceNote: NoteRef? = null,
    val targetNote: NoteRef? = null,
) {
    constructor(source: NoteRef, predicate: String, target: NoteRef) : this(
        sourceKey = noteGraphKey(source),
        predicate = predicate,
        targetKey = noteGraphKey(target),
        sourceNote = source,
        targetNote = target,
    )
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

    /** The styles on screen, ordered, so the legend and the palette agree on one sequence. */
    val kinds: List<String> get() = nodes.map { it.styleKey }.distinct().sorted()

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
 * Assembles and lays out the local graph around [focus]. The edge-list overload projects one-hop
 * relationships; the [LocalGraphResult] overload preserves the engine's BFS membership and depth.
 * A relationship a note has with itself never becomes a second node — it is
 * [LocalNoteGraph.hasSelfLink], one loop.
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
 * **The layout** is deterministic: the focus at [GraphPoint.Centre], the neighbours on an ellipse of
 * [LOCAL_GRAPH_RING_X] by [LOCAL_GRAPH_RING_Y] around it, starting at the top and going clockwise.
 * Nothing is random and nothing depends on the previous frame, so recomposing the pane cannot move a
 * node — there is no simulation to settle and nothing to damp.
 *
 * **One implementation.** This lives in `graphModel`, which is Compose-free and linked by every
 * host, so the desktop pane and the iOS canvas both call it: a layout rule is an edit here, never a
 * transcription to be kept in step.
 */
fun localNoteGraph(
    focus: NoteRef,
    edges: List<EngineGraphEdge>,
    knownNotes: List<NoteRef> = emptyList(),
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

    val knownKeys = knownNotes.takeIf { it.isNotEmpty() }?.mapTo(HashSet(), ::noteGraphKey)
    val neighboursToDraw = neighbours.values.map { neighbour ->
        neighbour.toLocalGraphMember(
            hop = 1,
            weight = 0f,
            unknown = neighbour.path.isBlank() ||
                (knownKeys != null && noteGraphKey(neighbour) !in knownKeys),
        )
    }
    return assembleLocalNoteGraph(
        focus = focus,
        focusMember = focus.toLocalGraphMember(hop = 0, weight = 30f),
        edges = edges.map { edge -> LocalGraphEdge(edge.source, edge.predicate, edge.target) },
        neighbours = neighboursToDraw,
        cap = cap,
        filters = WholeVaultFilters(),
        queryMatches = emptyList(),
    )
}

/** Projects the engine's BFS result, preserving hop metadata while applying local graph filters. */
fun localNoteGraph(
    focus: NoteRef,
    result: LocalGraphResult,
    knownNotes: List<NoteRef> = emptyList(),
    cap: Int = LOCAL_GRAPH_NEIGHBOUR_CAP,
): LocalNoteGraph = localNoteGraphPicture(
    focus = focus,
    result = result,
    knownNotes = knownNotes,
    filters = WholeVaultFilters(),
    queryMatches = emptyList(),
    cap = cap,
)

/** Applies local filters to one BFS result before layout and the neighbour cap. */
fun localNoteGraphPicture(
    focus: NoteRef,
    result: LocalGraphResult,
    knownNotes: List<NoteRef> = emptyList(),
    filters: WholeVaultFilters = WholeVaultFilters(),
    queryMatches: List<WholeVaultQueryMatches> = emptyList(),
    cap: Int = LOCAL_GRAPH_NEIGHBOUR_CAP,
): LocalNoteGraph {
    val focusKey = noteGraphKey(focus)
    val knownNotesByKey = knownNotes.takeIf { it.isNotEmpty() }?.associateBy(::noteGraphKey)
    val knownNoteKeys = knownNotesByKey?.keys
    val members = LinkedHashMap<String, LocalGraphMember>()
    val membersByIndex = LinkedHashMap<Int, LocalGraphMember>()
    result.nodes.forEach { member ->
        val localMember = member.toLocalGraphMember(knownNotesByKey, knownNoteKeys)
        val stored = members.getOrPut(localMember.id) { localMember }
        membersByIndex.getOrPut(member.index) { stored }
    }
    val focusMember = members[focusKey] ?: focus.toLocalGraphMember(hop = 0, weight = 30f)
    val neighbours = members.filterKeys { it != focusKey }.values.toList()
    val edges = result.edges.mapNotNull { edge ->
        val source = membersByIndex[edge.source] ?: return@mapNotNull null
        val target = membersByIndex[edge.target] ?: return@mapNotNull null
        LocalGraphEdge(
            sourceKey = source.id,
            predicate = edge.predicate,
            targetKey = target.id,
            sourceNote = source.note,
            targetNote = target.note,
        )
    }

    return assembleLocalNoteGraph(
        focus = focus,
        focusMember = focusMember,
        edges = edges,
        neighbours = neighbours,
        cap = cap,
        filters = filters,
        queryMatches = queryMatches,
    )
}

private data class LocalGraphMember(
    val id: String,
    val title: String,
    val kind: String,
    val path: String,
    val tags: List<String>,
    val type: VaultNodeType,
    val note: NoteRef?,
    val hop: Int,
    val weight: Float,
    val unknown: Boolean,
    val colorGroup: WholeVaultColorGroup? = null,
)

private fun NoteRef.toLocalGraphMember(hop: Int, weight: Float, unknown: Boolean = false) =
    LocalGraphMember(
        id = noteGraphKey(this),
        title = title,
        kind = kind,
        path = path,
        tags = tags,
        type = VaultNodeType.Note,
        note = this,
        hop = hop,
        weight = weight,
        unknown = unknown,
    )

private fun LocalGraphNodeResult.toLocalGraphMember(
    knownNotesByKey: Map<String, NoteRef>?,
    knownNoteKeys: Set<String>?,
): LocalGraphMember {
    val type = when (nodeType) {
        "note" -> VaultNodeType.Note
        "attachment" -> VaultNodeType.Attachment
        "tag" -> VaultNodeType.Tag
        else -> VaultNodeType.Unresolved
    }
    val note = if (type == VaultNodeType.Note) {
        knownNotesByKey?.get(id) ?: NoteRef(noteId, title, kind, path, tags)
    } else {
        null
    }
    val noteKey = note?.let(::noteGraphKey)
    val unknown = type == VaultNodeType.Note &&
        (path.isBlank() || (knownNoteKeys != null && (noteKey == null || noteKey !in knownNoteKeys)))
    return LocalGraphMember(
        id = id,
        title = title,
        kind = kind,
        path = path,
        tags = tags,
        type = type,
        note = note,
        hop = hop,
        weight = weight,
        unknown = unknown,
    )
}

private fun assembleLocalNoteGraph(
    focus: NoteRef,
    focusMember: LocalGraphMember,
    edges: List<LocalGraphEdge>,
    neighbours: List<LocalGraphMember>,
    cap: Int,
    filters: WholeVaultFilters,
    queryMatches: List<WholeVaultQueryMatches>,
): LocalNoteGraph {
    val focusKey = focusMember.id
    val matchesByQuery = buildMap {
        for (matches in queryMatches) {
            val query = matches.query.trim()
            if (query !in this) put(query, matches.paths)
        }
    }
    val mainQuery = filters.searchQuery.trim()
    val mainQueryPaths = matchesByQuery[mainQuery]

    fun matchingColorGroup(member: LocalGraphMember): WholeVaultColorGroup? {
        if (member.type != VaultNodeType.Note) return null
        return filters.colorGroups.firstNotNullOfOrNull { group ->
            val query = group.query.trim()
            val paths = matchesByQuery[query] ?: return@firstNotNullOfOrNull null
            group.takeIf { member.path in paths }
        }
    }

    fun matchesMainQuery(member: LocalGraphMember): Boolean {
        if (mainQuery.isEmpty()) return true
        if (member.type == VaultNodeType.Note && mainQueryPaths != null) {
            return member.path in mainQueryPaths
        }
        return graphNodeMatchesQueryMetadata(member.path, member.title, member.tags, mainQuery)
    }

    fun typeIsVisible(member: LocalGraphMember): Boolean = when (member.type) {
        VaultNodeType.Note -> true
        VaultNodeType.Attachment -> filters.showAttachments
        VaultNodeType.Tag -> filters.showTags
        VaultNodeType.Unresolved -> filters.showUnresolved
    }

    val candidates = (listOf(focusMember) + neighbours)
        .distinctBy { it.id }
        .map { member -> member.copy(colorGroup = matchingColorGroup(member)) }
        .filter { member ->
            member.id == focusKey || (
                typeIsVisible(member) &&
                    matchesMainQuery(member) &&
                    member.colorGroup?.visible != false
                )
        }
    val candidateKeys = candidates.mapTo(HashSet()) { it.id }
    val candidateEdges = edges.filter { edge ->
        edge.sourceKey in candidateKeys && edge.targetKey in candidateKeys
    }.distinctBy { edge ->
        "${edge.sourceKey}\u0000${edge.predicate.lowercase()}\u0000${edge.targetKey}"
    }
    val degree = HashMap<String, Int>()
    for (edge in candidateEdges) {
        degree[edge.sourceKey] = (degree[edge.sourceKey] ?: 0) + 1
        degree[edge.targetKey] = (degree[edge.targetKey] ?: 0) + 1
    }
    val filteredMembers = if (filters.showOrphans) {
        candidates
    } else {
        candidates.filter { member -> member.id == focusKey || degree[member.id] != null }
    }
    val filteredKeys = filteredMembers.mapTo(HashSet()) { it.id }
    val filteredEdges = candidateEdges.filter { edge ->
        edge.sourceKey in filteredKeys && edge.targetKey in filteredKeys
    }

    val drawn = filteredMembers.asSequence()
        .filter { it.id != focusKey }
        .distinctBy { it.id }
        .sortedWith(compareBy<LocalGraphMember> { it.title.lowercase() }.thenBy { it.path }.thenBy { it.id })
        .take(cap.coerceAtLeast(0))
        .toList()
    val drawnKeys = linkedSetOf(focusKey)
    drawn.forEach { drawnKeys += it.id }

    // Only relationships between two drawn nodes are part of the picture, and only once each.
    val relations = filteredEdges.filter { edge -> edge.sourceKey in drawnKeys && edge.targetKey in drawnKeys }
    val drawnFocus = filteredMembers.first { it.id == focusKey }

    val nodes = ArrayList<LocalGraphNode>(drawn.size + 1)
    nodes += drawnFocus.toLocalGraphNode(
        position = GraphPoint.Centre,
        labelSide = GraphLabelSide.Below,
        focused = true,
    )
    drawn.forEachIndexed { index, member ->
        // Starting at the top and going clockwise: with one neighbour it sits above the focus,
        // with two they sit above and below, and so on.
        val angle = -PI / 2 + 2 * PI * index / drawn.size
        val cosine = cos(angle)
        val sine = sin(angle)
        nodes += member.toLocalGraphNode(
            position = GraphPoint(
                x = (0.5 + LOCAL_GRAPH_RING_X * cosine).toFloat(),
                y = (0.5 + LOCAL_GRAPH_RING_Y * sine).toFloat(),
            ),
            labelSide = labelSideOf(cosine, sine),
            focused = false,
        )
    }

    return LocalNoteGraph(
        focus = focus,
        nodes = nodes,
        edges = relations,
        neighbourCount = filteredMembers.count { it.id != focusKey },
        cap = cap,
    )
}

private fun LocalGraphMember.toLocalGraphNode(
    position: GraphPoint,
    labelSide: GraphLabelSide,
    focused: Boolean,
) = LocalGraphNode(
    note = note,
    position = position,
    labelSide = labelSide,
    focused = focused,
    hop = hop,
    weight = weight,
    unknown = unknown,
    id = id,
    title = title,
    kind = kind,
    path = path,
    tags = tags,
    type = type,
    colorGroup = colorGroup,
)

/** Above or below a neighbour that is mostly over or under the focus; else to its right or left. */
private fun labelSideOf(cosine: Double, sine: Double): GraphLabelSide = when {
    sine < -LABEL_VERTICAL_SHARE -> GraphLabelSide.Above
    sine > LABEL_VERTICAL_SHARE -> GraphLabelSide.Below
    cosine >= 0 -> GraphLabelSide.Right
    else -> GraphLabelSide.Left
}
