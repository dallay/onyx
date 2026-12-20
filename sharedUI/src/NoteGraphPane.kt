package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.graphcanvas.GraphCanvas
import com.dallay.onyx.graphcanvas.GraphCanvasState
import com.dallay.onyx.graphcanvas.GraphStyle
import com.dallay.onyx.graphmodel.GRAPH_ZOOM_STEP
import com.dallay.onyx.graphmodel.GraphEdge
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphPoint
import com.dallay.onyx.graphmodel.LocalGraphNode
import com.dallay.onyx.graphmodel.LocalNoteGraph
import com.dallay.onyx.graphmodel.WholeVaultFilters
import com.dallay.onyx.graphmodel.localGraphWeightScale

/**
 * The note pane's graph: the selected note in the middle, the notes it links to and the notes that
 * link to it around it, and the typed relationships between them.
 *
 * Only the neighbourhood of one note is drawn — the engine is asked for it by note and in both
 * directions — so the picture stays a handful of nodes and the panel can promise it is *this*
 * note's view. The whole vault is a different picture with different requirements, and is not
 * attempted here.
 *
 * This file is the adapter, and nothing else. The model is [LocalNoteGraph] in `graphModel`, which
 * decides what is in the picture and where each node sits; the renderer is the `graphCanvas` module
 * over the same `graphModel`, which knows only a node with an id, a label, a style key and a
 * position. Between them sit the two translations below — [LocalGraphNode.toGraphNode] and
 * [graphStyle] — plus the toolbar, whose legend and the palette behind it are Onyx's own vocabulary.
 * The renderer can therefore be replaced without touching the app, and the layout changed without
 * touching the renderer — and the iOS canvas, which links the same module, gets the same layout for
 * free.
 */
@Composable
internal fun NoteGraphPane(state: OnyxDesktopState, modifier: Modifier) {
    val graph = state.graph
    val target = state.selected
    Column(modifier) {
        val failure = state.graphError
        when {
            target == null -> PaneMessage("Select a note to see the notes around it.")

            failure != null -> Column {
                PaneMessage("The notes around ${target.title} could not be read: $failure")
                Box(Modifier.padding(horizontal = Onyx.space.xxl)) {
                    OnyxSecondaryButton(label = "Try again", onClick = state::showGraph)
                }
            }

            graph == null -> PaneMessage(
                if (state.graphBusy) "Looking for the notes around ${target.title}…"
                else "There is no graph to draw for ${target.title}.",
            )

            else -> GraphBody(graph = graph, state = state)
        }
    }
}

/** Everything the graph view needs: its toolbar, what it has to say, and the drawing itself. */
@Composable
private fun GraphBody(graph: LocalNoteGraph, state: OnyxDesktopState) {
    // A re-centre is a new note in the middle, so the view the old picture was panned to is not the
    // view of the new one: keying on the focus puts both back to the framing the layout chose.
    val view = remember(graph.focusKey) { GraphCanvasState() }
    var filtersExpanded by remember(graph.focusKey) { mutableStateOf(false) }
    val style = graphStyle(graph)
    val nodes = remember(graph) { graph.nodes.map { node -> node.toGraphNode() } }
    val nodesByKey = remember(graph) { graph.nodes.associateBy { node -> node.key } }
    val edges = remember(graph) {
        graph.edges.map { edge -> GraphEdge(edge.sourceKey, edge.targetKey, edge.predicate) }
    }
    Column(Modifier.fillMaxSize()) {
        GraphToolbar(
            graph = graph,
            state = state,
            view = view,
            filtersExpanded = filtersExpanded,
            onFiltersExpandedChange = { filtersExpanded = it },
        )
        if (filtersExpanded) {
            GraphFilterControls(
                filters = state.localGraphFilters,
                queryErrors = state.localGraphQueryErrors,
                queryBusy = state.localGraphQueryBusy || state.graphBusy,
                scopeKey = state.openedVault,
                searchDescription = "Search local graph",
                groupDescription = "Local graph color group query",
                onFiltersChanged = state::updateLocalGraphFilters,
            )
        }
        if (!graph.hasNeighbours) {
            // Keep the query controls available so the reader can change direction or depth even
            // when the current options produce no neighbours.
            GraphEmptyState(graph, state.localGraphFilters)
        }
        if (graph.truncated) CapNotice(graph)
        GraphCanvas(
            nodes = nodes,
            edges = edges,
            style = style,
            modifier = Modifier.fillMaxWidth().weight(1f),
            state = view,
            description = "Graph of ${graph.focus.title} and the notes around it",
            // A note the vault does not hold cannot be opened, and says so instead of offering it.
            nodeDescription = { node ->
                if (node.placeholder) "${node.label}, not in this vault" else "Open ${node.label}"
            },
            onNodeActivate = { node ->
                nodesByKey[node.id]?.takeIf { it.openable }?.note?.let(state::select)
            },
        )
    }
}

/**
 * The legend, the zoom controls and the one control the view has for its position.
 *
 * The legend names every kind on screen with the colour its nodes are drawn in, so the palette is
 * readable rather than a set of colours the user has to guess at. Zoom has buttons as well as a
 * wheel: a mouse wheel is not a control everyone has, and every one of these is a real focus target
 * built from the window's own glyph button. The reset control is disabled while the view is already
 * where the layout put it — which the renderer's state is asked, so the two cannot disagree.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GraphToolbar(
    graph: LocalNoteGraph,
    state: OnyxDesktopState,
    view: GraphCanvasState,
    filtersExpanded: Boolean,
    onFiltersExpandedChange: (Boolean) -> Unit,
) {
    val colors = Onyx.colors
    val palette = remember(colors) { graphKindColors(colors) }
    val options = state.localGraphOptions
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Onyx.space.xxl, vertical = Onyx.space.md),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
                verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
            ) {
                graph.kinds.forEach { kind ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Onyx.space.xs),
                    ) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(graphKindColor(kind, graph.kinds, palette)),
                        )
                        Text(
                            text = kind,
                            style = Onyx.type.badge,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
            OnyxGlyphButton(description = "Zoom out of the graph", onClick = { view.zoom(1f / GRAPH_ZOOM_STEP) }) { tint ->
                Text(text = "−", style = Onyx.type.button, color = tint)
            }
            OnyxGlyphButton(description = "Zoom into the graph", onClick = { view.zoom(GRAPH_ZOOM_STEP) }) { tint ->
                Text(text = "+", style = Onyx.type.button, color = tint)
            }
            OnyxSecondaryButton(label = "Reset view", onClick = view::reset, enabled = view.isMoved)
            OnyxSecondaryButton(
                label = if (filtersExpanded) "Hide filters" else "Show filters",
                onClick = { onFiltersExpandedChange(!filtersExpanded) },
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
            verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
        ) {
            OnyxGlyphButton(
                description = "Decrease local graph depth",
                onClick = { state.updateLocalGraphOptions(options.copy(depth = options.depth - 1)) },
                enabled = options.depth > 1,
            ) { tint -> Text(text = "−", style = Onyx.type.button, color = tint) }
            Text(
                text = "Depth ${options.depth}",
                modifier = Modifier.semantics { contentDescription = "Local graph depth ${options.depth} of 5" },
                style = Onyx.type.caption,
                color = colors.textSecondary,
            )
            OnyxGlyphButton(
                description = "Increase local graph depth",
                onClick = { state.updateLocalGraphOptions(options.copy(depth = options.depth + 1)) },
                enabled = options.depth < 5,
            ) { tint -> Text(text = "+", style = Onyx.type.button, color = tint) }
            LocalGraphOptionToggle("Outgoing", "Follow links from this note", options.outgoing) { checked ->
                state.updateLocalGraphOptions(options.copy(outgoing = checked))
            }
            LocalGraphOptionToggle("Backlinks", "Follow links to this note", options.backlinks) { checked ->
                state.updateLocalGraphOptions(options.copy(backlinks = checked))
            }
            LocalGraphOptionToggle("Internal links", "Show links between reached notes", options.internalLinks) { checked ->
                state.updateLocalGraphOptions(options.copy(internalLinks = checked))
            }
        }
    }
}

@Composable
private fun LocalGraphOptionToggle(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = description },
        )
        Text(text = label, style = Onyx.type.caption, color = Onyx.colors.textSecondary)
    }
}

/**
 * The one sentence a capped graph needs: the picture is partial and the panel says so.
 *
 * A silently truncated graph is a lie about the note's neighbourhood, so the count of what was left
 * out is drawn above the canvas rather than hidden behind a tooltip.
 */
@Composable
private fun CapNotice(graph: LocalNoteGraph) {
    val hidden = graph.hiddenNeighbours
    Text(
        text = "Showing ${graph.drawnNeighbours} of ${graph.neighbourCount} notes around " +
            "${graph.focus.title}; $hidden more ${if (hidden == 1) "is" else "are"} not drawn.",
        modifier = Modifier.padding(horizontal = Onyx.space.xxl, vertical = Onyx.space.xs),
        style = Onyx.type.caption,
        color = Onyx.colors.textSecondary,
    )
}

/** What a note with nothing around it says: no ring, no empty frame, one clear sentence. */
@Composable
private fun GraphEmptyState(graph: LocalNoteGraph, filters: WholeVaultFilters) {
    val message = when {
        filters != WholeVaultFilters() -> "No neighbours match these filters. The selected note remains in the centre."
        graph.hasSelfLink -> "${graph.focus.title} only links to itself, so there is no neighbourhood to draw."
        else -> "${graph.focus.title} links nowhere, and no note links to it."
    }
    PaneMessage(message)
}

/**
 * One note of the local graph as the renderer's own model.
 *
 * The note disappears here: the renderer is given an id, the title to draw, the kind only as a style
 * key it hands back for a colour, and a second line for the hover card. Which note that is, whether
 * it can be opened and where it sits are not the renderer's business, so nothing of [NoteRef] or of
 * the engine crosses the boundary.
 */
private fun LocalGraphNode.toGraphNode(): GraphNode = GraphNode(
    id = key,
    label = title,
    styleKey = styleKey,
    position = GraphPoint(position.x, position.y),
    labelSide = labelSide,
    focused = focused,
    placeholder = unknown,
    dotScale = localGraphWeightScale(weight),
    detail = detail,
)

/**
 * The renderer's look, taken from the window's own tokens.
 *
 * Every colour and type style comes from [Onyx], so the graph follows the window between its dark and
 * light modes like everything else. The palette behind [GraphStyle.colorOf] is decided here too: a
 * kind's colour is Onyx's vocabulary, and the renderer only asks by style key.
 */
@Composable
private fun graphStyle(graph: LocalNoteGraph): GraphStyle {
    val colors = Onyx.colors
    val type = Onyx.type
    val kinds = graph.kinds
    val palette = remember(colors) { graphKindColors(colors) }
    return remember(colors, type, kinds) {
        GraphStyle(
            background = colors.window,
            colorOf = { kind -> graphKindColor(kind, kinds, palette) },
            edge = colors.borderStrong,
            edgeRaised = colors.accent,
            focusNode = colors.accent,
            placeholderNode = colors.textTertiary,
            nodeRing = colors.textPrimary,
            focusRing = colors.focusRing,
            label = colors.textSecondary,
            labelRaised = colors.textPrimary,
            labelHover = colors.hover,
            chipText = colors.textTertiary,
            chipTextRaised = colors.textPrimary,
            cardSurface = colors.surface,
            cardBorder = colors.border,
            cardTitle = colors.textPrimary,
            cardDetail = colors.textTertiary,
            labelStyle = type.caption,
            chipStyle = type.badge,
            cardTitleStyle = type.title,
            cardDetailStyle = type.caption,
            labelRadius = Onyx.radius.chip,
            panelRadius = Onyx.radius.control,
        )
    }
}

/**
 * The palette a note's `kind` is drawn in, derived from the theme's own tokens rather than invented:
 * the accent leads, and the rest are the accent taken towards the theme's text, hairline and danger
 * tokens. A palette built this way follows the window between its dark and light modes by itself.
 */
internal fun graphKindColors(colors: OnyxColors): List<Color> = listOf(
    colors.accent,
    lerp(colors.accent, colors.textPrimary, 0.55f),
    colors.textSecondary,
    lerp(colors.accent, colors.dangerText, 0.55f),
    lerp(colors.textSecondary, colors.textPrimary, 0.45f),
    lerp(colors.accent, colors.borderStrong, 0.6f),
)

/**
 * The colour of [kind], spread over [palette] by the place the kind takes in [kinds].
 *
 * The palette is sampled across the whole list rather than stepped one at a time, so a graph that
 * happens to show seven kinds still gets seven colours out of a six-colour palette instead of
 * repeating one: what matters is telling the kinds *on screen* apart, not the absolute slot each one
 * would have in a longer list.
 */
internal fun graphKindColor(kind: String, kinds: List<String>, palette: List<Color>): Color {
    val index = kinds.indexOf(kind)
    if (palette.isEmpty()) return Color.Unspecified
    if (index < 0 || kinds.isEmpty()) return palette.first()
    val slot = (index.toLong() * palette.size / kinds.size).toInt()
    return palette[slot.coerceIn(0, palette.lastIndex)]
}
