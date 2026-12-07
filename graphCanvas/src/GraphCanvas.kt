package com.dallay.onyx.graphcanvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dallay.onyx.graphmodel.CHIP_PAD_X_DP
import com.dallay.onyx.graphmodel.CHIP_PAD_Y_DP
import com.dallay.onyx.graphmodel.GRAPH_CHIP_POSITION
import com.dallay.onyx.graphmodel.GRAPH_PAN_STEP
import com.dallay.onyx.graphmodel.GRAPH_ZOOM_STEP
import com.dallay.onyx.graphmodel.GraphEdge
import com.dallay.onyx.graphmodel.GraphLabelSide
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphOffset
import com.dallay.onyx.graphmodel.GraphPredicateChip
import com.dallay.onyx.graphmodel.GraphRect
import com.dallay.onyx.graphmodel.GraphSize
import com.dallay.onyx.graphmodel.GraphViewport
import com.dallay.onyx.graphmodel.LABEL_HEIGHT_DP
import com.dallay.onyx.graphmodel.LABEL_WIDTH_DP
import com.dallay.onyx.graphmodel.graphFrame
import com.dallay.onyx.graphmodel.hitTest
import com.dallay.onyx.graphmodel.placePredicateChips
import com.dallay.onyx.graphmodel.titleRect
import kotlin.math.roundToInt

/** Where along an edge its arrowhead goes, clear of the node it points at. */
private const val ARROW_POSITION = 0.82f

/** The corner of a predicate chip: a rectangle with the corners taken off, never a pill. */
private val CHIP_CORNER = 2.dp

/** How far the hover card keeps off the pane's own corner. */
private val CARD_MARGIN = 8.dp

/** The room a hover card's text keeps inside it. */
private val CARD_PAD_X = 8.dp
private val CARD_PAD_Y = 4.dp

/** How wide a hover card grows before its title wraps. */
private val CARD_MAX_WIDTH = 320.dp

/** The room a tooltip's text keeps inside it. */
private val TOOLTIP_PAD_X = 8.dp
private val TOOLTIP_PAD_Y = 6.dp

/**
 * The view a caller drives: the pan and zoom of one [GraphCanvas], shared with whatever controls the
 * caller puts beside it.
 *
 * The state is separate from the drawing so a toolbar's zoom and reset buttons and the canvas's own
 * gestures act on the same value and cannot disagree about whether the view has moved. A caller
 * that wants the view dropped when the picture changes remembers a fresh state for the new picture.
 */
@Stable
class GraphCanvasState {
    /** Where the picture currently is. */
    var viewport: GraphViewport by mutableStateOf(GraphViewport())

    /** Whether the view has been moved from the framing the caller's layout chose. */
    val isMoved: Boolean get() = viewport.isMoved

    /** Zooms by [factor] about the middle of the picture. */
    fun zoom(factor: Float) {
        viewport = viewport.zoomed(factor)
    }

    /** Puts the view back where the caller's layout put it. */
    fun reset() {
        viewport = GraphViewport()
    }
}

/**
 * Draws [nodes] at their own positions, joined by [edges].
 *
 * This is the whole renderer: the dots, their labels, the lines, their arrowheads and their
 * predicate chips, plus pan, zoom, reset, hit testing and focus handling. It knows nothing about
 * what a node is — only the generic shape in [GraphNode] and [GraphEdge] — so the picture can change
 * meaning, or the canvas be replaced, without the two touching each other.
 *
 * Positions are inputs: they are placed from a unit square into the pane and then scaled and panned
 * by [state], and nothing here computes a layout.
 *
 * The labels are elements rather than paint: each is a focus target with its node's name, so the
 * picture is reachable from the keyboard and a screen reader, and a click on either the dot or its
 * label activates the node. The predicate chips are elements too, so the whole text of a shortened
 * predicate is on a tooltip. Hover, drag-to-pan, wheel and pinch to zoom are handled on the canvas,
 * which asks the same geometry where the nodes are.
 *
 * [description] is the canvas's own accessible name; [nodeDescription] names a node's label.
 * [onNodeActivate] fires for a click or an Enter on a node that is not a [GraphNode.placeholder],
 * and [onNodeHover] with the node under the pointer, or `null` when it leaves.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun GraphCanvas(
    nodes: List<GraphNode>,
    edges: List<GraphEdge>,
    style: GraphStyle,
    modifier: Modifier = Modifier,
    state: GraphCanvasState = remember { GraphCanvasState() },
    description: String = "Graph",
    nodeDescription: (GraphNode) -> String = { "Open ${it.label}" },
    onNodeActivate: (GraphNode) -> Unit = {},
    onNodeHover: (GraphNode?) -> Unit = {},
) {
    val density = LocalDensity.current
    val metrics = remember(density) { graphMetrics(density) }
    val measurer = rememberTextMeasurer()
    // The node in the middle is the picture's identity: a different one is a different picture, so
    // the hover and the keyboard start over with it.
    val focusId = remember(nodes) { nodes.firstOrNull { it.focused }?.id }
    val byId = remember(nodes) { nodes.associateBy { it.id } }
    // Hover comes from two places — the canvas when the pointer is on a dot, the label when it is on
    // a name — so they are kept apart and the label wins while it holds the pointer.
    var canvasHover by remember(focusId) { mutableStateOf<String?>(null) }
    var labelHover by remember(focusId) { mutableStateOf<String?>(null) }
    val hoveredId = labelHover ?: canvasHover
    var hasFocus by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(focusId) {
        // The pane is what the user just switched to, so the keyboard belongs to it: arrows pan and
        // `0` resets without a click first. Tab still leaves it for the next control.
        focusRequester.requestFocus()
    }
    LaunchedEffect(hoveredId) { onNodeHover(hoveredId?.let(byId::get)) }

    BoxWithConstraints(modifier) {
        val pane = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
        // The drawing speaks Compose's pixels and the model speaks its own, so the two meet here and
        // nowhere else: every number below is the model's, converted once.
        val modelPane = pane.toGraphSize()
        val frame = graphFrame(modelPane, metrics)
        val positions = nodes.associate { node ->
            node.id to frame.place(node.position, state.viewport).toOffset()
        }

        /** The radius a node is drawn with, so its box is the size the eye sees. */
        fun drawnRadius(node: GraphNode): Float =
            if (node.focused) metrics.focusRadius else metrics.nodeRadius

        /** Zooms by [factor] keeping [pivot] where it is on screen. */
        fun zoomAbout(pivot: Offset, factor: Float) {
            state.viewport = state.viewport.zoomedAbout(pivot.toGraphOffset(), frame.centre, factor)
        }

        // Predicates are laid out here rather than in the draw pass: a chip is an element, so its box
        // has to be decided before it is composed, and the same boxes are what the pointer hovers.
        val obstacles = nodes.flatMap { node ->
            val at = positions.getValue(node.id).toGraphOffset()
            listOf(
                GraphRect(center = at, radius = drawnRadius(node) + metrics.chipGap),
                titleRect(node, at, modelPane, metrics),
            )
        }
        val bounds = GraphRect(GraphOffset.Zero, modelPane).deflate(metrics.hairline)
        val chips = edges.mapNotNull { edge ->
            // An edge from a node to itself is a loop above it; there is no line to write on.
            if (edge.sourceId == edge.targetId) return@mapNotNull null
            val text = edge.label?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val from = positions[edge.sourceId] ?: return@mapNotNull null
            val to = positions[edge.targetId] ?: return@mapNotNull null
            val span = to - from
            val length = span.getDistance()
            if (length <= 0f) return@mapNotNull null
            val natural = measurer.measure(text = text, style = style.chipStyle, maxLines = 1)
            val textWidth = natural.size.width.coerceAtMost(metrics.chipMaxWidth)
            // A long predicate is measured again with the ellipsis it is drawn with, so the box the
            // placement reserves is the box the chip actually takes.
            val layout = if (textWidth < natural.size.width) {
                measurer.measure(
                    text = text,
                    style = style.chipStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = textWidth),
                )
            } else {
                natural
            }
            GraphPredicateChip(
                sourceId = edge.sourceId,
                targetId = edge.targetId,
                text = text,
                anchor = (from + span * GRAPH_CHIP_POSITION).toGraphOffset(),
                direction = (span / length).toGraphOffset(),
                size = GraphSize(
                    layout.size.width + metrics.chipPadX * 2f,
                    layout.size.height + metrics.chipPadY * 2f,
                ),
            )
        }
        val placements = placePredicateChips(
            chips = chips,
            obstacles = obstacles,
            bounds = bounds,
            // Half a chip apart, so a chip slides into a gap narrower than a whole chip — the usual
            // case between the centre node and a neighbour close to it — instead of being thrown a
            // full chip off its line.
            step = ((chips.maxOfOrNull { it.size.height } ?: 0f) + metrics.chipGap) / 2f,
            gap = metrics.chipGap,
        )

        // Clipped to the pane: a label dragged towards the edge is cut by the frame instead of drawn
        // over whatever the caller put beside it.
        Box(Modifier.fillMaxSize().clipToBounds()) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .semantics {
                        contentDescription = description
                        // Panning is a gesture on the canvas, so it is published as a scroll action
                        // too: an accessibility service — and any host that drives the window
                        // without a pointer — moves the view the same way a drag does.
                        scrollBy { x, y ->
                            state.viewport = state.viewport.pannedBy(GraphOffset(x, y))
                            true
                        }
                    }
                    .focusRequester(focusRequester)
                    .onFocusChanged { hasFocus = it.isFocused }
                    .focusable()
                    .onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (event.key) {
                            Key.DirectionLeft -> {
                                state.viewport = state.viewport.pannedBy(GraphOffset(-GRAPH_PAN_STEP, 0f))
                                true
                            }

                            Key.DirectionRight -> {
                                state.viewport = state.viewport.pannedBy(GraphOffset(GRAPH_PAN_STEP, 0f))
                                true
                            }

                            Key.DirectionUp -> {
                                state.viewport = state.viewport.pannedBy(GraphOffset(0f, -GRAPH_PAN_STEP))
                                true
                            }

                            Key.DirectionDown -> {
                                state.viewport = state.viewport.pannedBy(GraphOffset(0f, GRAPH_PAN_STEP))
                                true
                            }

                            Key.Equals -> {
                                zoomAbout(frame.centre.toOffset(), GRAPH_ZOOM_STEP)
                                true
                            }

                            Key.Minus -> {
                                zoomAbout(frame.centre.toOffset(), 1f / GRAPH_ZOOM_STEP)
                                true
                            }

                            Key.Zero -> {
                                state.reset()
                                true
                            }

                            else -> false
                        }
                    }
                    // The tap detector comes first: a click that never travels is a click, and the
                    // gesture detector below only claims the pointer once it has moved.
                    .pointerInput(focusId) {
                        detectTapGestures { position ->
                            hitTest(nodes, position.toGraphOffset(), frame, state.viewport, metrics)
                                ?.takeIf { node -> !node.placeholder }
                                ?.let(onNodeActivate)
                        }
                    }
                    .pointerInput(focusId) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val moved = state.viewport.pannedBy(pan.toGraphOffset())
                            state.viewport = moved.zoomedAbout(centroid.toGraphOffset(), frame.centre, zoom)
                        }
                    }
                    // Hover and the wheel are read from the pointer stream itself rather than from
                    // a desktop-only modifier, so the same canvas works on a host without one.
                    .pointerInput(focusId) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                when (event.type) {
                                    PointerEventType.Move ->
                                        canvasHover = event.changes.firstOrNull()?.position?.let { position ->
                                            hitTest(
                                                nodes = nodes,
                                                point = position.toGraphOffset(),
                                                frame = frame,
                                                viewport = state.viewport,
                                                metrics = metrics,
                                            )?.id
                                        }

                                    PointerEventType.Exit -> canvasHover = null

                                    PointerEventType.Scroll -> {
                                        val change = event.changes.firstOrNull()
                                        if (change != null) {
                                            // A wheel notch towards the user zooms out, the way
                                            // every canvas behaves.
                                            val factor = if (change.scrollDelta.y < 0f) {
                                                GRAPH_ZOOM_STEP
                                            } else {
                                                1f / GRAPH_ZOOM_STEP
                                            }
                                            zoomAbout(change.position, factor)
                                        }
                                    }

                                    else -> Unit
                                }
                            }
                        }
                    },
            ) {
                val hairline = metrics.hairline

                // Edges first, so the nodes and their labels sit on top of the lines.
                edges.forEach { edge ->
                    val from = positions[edge.sourceId] ?: return@forEach
                    val to = positions[edge.targetId] ?: return@forEach
                    val raised = hoveredId != null &&
                        (edge.sourceId == hoveredId || edge.targetId == hoveredId)
                    val colour = if (raised) style.edgeRaised else style.edge
                    val stroke = (if (raised) 2f else 1.2f) * hairline
                    if (edge.sourceId == edge.targetId) {
                        // A node's relationship with itself is a loop above its own dot.
                        val loop = metrics.focusRadius * 1.9f
                        drawArc(
                            color = colour,
                            startAngle = 200f,
                            sweepAngle = 140f,
                            useCenter = false,
                            topLeft = Offset(from.x - loop, from.y - loop),
                            size = Size(loop * 2f, loop * 2f),
                            style = Stroke(width = stroke),
                        )
                    } else {
                        drawLine(colour, from, to, strokeWidth = stroke, cap = StrokeCap.Round)
                        drawArrowhead(from, to, colour, stroke)
                    }
                }

                nodes.forEach { node ->
                    val at = positions[node.id] ?: return@forEach
                    val radius = drawnRadius(node)
                    // A rim in the background colour separates a node from the lines running into it.
                    drawCircle(style.background, radius = radius + 1.5f * hairline, center = at)
                    when {
                        node.placeholder -> drawCircle(
                            color = style.placeholderNode,
                            radius = radius,
                            center = at,
                            style = Stroke(width = 1.5f * hairline),
                        )

                        node.focused -> drawCircle(style.focusNode, radius = radius, center = at)

                        else -> drawCircle(
                            color = style.colorOf(node.styleKey),
                            radius = radius,
                            center = at,
                        )
                    }
                    // The focused node and the one under the pointer carry a ring of their own.
                    if (node.focused || node.id == hoveredId) {
                        drawCircle(
                            color = style.nodeRing,
                            radius = radius + 3f * hairline,
                            center = at,
                            style = Stroke(width = 1.5f * hairline),
                        )
                    }
                }

                if (hasFocus) {
                    drawRoundRect(
                        color = style.focusRing,
                        cornerRadius = CornerRadius(6f * hairline),
                        style = Stroke(width = hairline * 1.5f),
                        topLeft = Offset(hairline, hairline),
                        size = Size(pane.width - 2f * hairline, pane.height - 2f * hairline),
                    )
                }
            }

            // Each predicate is a flat chip placed clear of every node, every label and every other
            // chip, so it reads left to right wherever its edge happens to point.
            placements.forEach { placement ->
                PredicateChipLabel(
                    chip = placement.chip,
                    at = placement.topLeft.toOffset(),
                    style = style,
                    raised = hoveredId != null &&
                        (placement.chip.sourceId == hoveredId || placement.chip.targetId == hoveredId),
                )
            }

            nodes.forEach { node ->
                val at = positions[node.id] ?: return@forEach
                val title = titleRect(node, at.toGraphOffset(), modelPane, metrics)
                NodeLabel(
                    node = node,
                    style = style,
                    description = nodeDescription(node),
                    modifier = Modifier
                        .offset { IntOffset(title.left.roundToInt(), title.top.roundToInt()) }
                        .width(LABEL_WIDTH_DP.dp)
                        .height(LABEL_HEIGHT_DP.dp),
                    highlighted = node.id == hoveredId,
                    onHover = { hovering -> labelHover = if (hovering) node.id else null },
                    onClick = { if (!node.placeholder) onNodeActivate(node) },
                )
            }

            hoveredId?.let(byId::get)?.let { node ->
                GraphHoverCard(node, style, Modifier.align(Alignment.BottomStart).padding(CARD_MARGIN))
            }
        }
    }
}

/** A small V at [ARROW_POSITION] along the line, pointing at [to]. */
private fun DrawScope.drawArrowhead(from: Offset, to: Offset, colour: Color, stroke: Float) {
    val span = to - from
    val length = span.getDistance()
    if (length <= 0f) return
    val direction = span / length
    val tip = from + span * ARROW_POSITION
    val back = tip - direction * (stroke * 6f)
    val side = Offset(-direction.y, direction.x) * (stroke * 3.2f)
    drawLine(colour, tip, back + side, strokeWidth = stroke, cap = StrokeCap.Round)
    drawLine(colour, tip, back - side, strokeWidth = stroke, cap = StrokeCap.Round)
}

/**
 * One node's label, drawn where the geometry put it and acting as the node's keyboard handle.
 *
 * It is an element rather than paint because a label is the thing a reader aims at: a click on it
 * activates the node exactly as a click on the dot does, hovering it raises the same edges, and Tab
 * moves from label to label with Enter activating the one that has the ring.
 */
@Composable
private fun NodeLabel(
    node: GraphNode,
    style: GraphStyle,
    description: String,
    modifier: Modifier,
    highlighted: Boolean,
    onHover: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(style.labelRadius)
    val interaction = remember(node.id) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()

    LaunchedEffect(hovered) { onHover(hovered) }

    Text(
        text = node.label,
        modifier = modifier
            .clip(shape)
            .background(if (hovered || focused) style.labelHover else Color.Transparent)
            .then(if (focused) Modifier.border(1.dp, style.focusRing, shape) else Modifier)
            .semantics { contentDescription = description }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        style = style.labelStyle.copy(
            color = if (highlighted) style.labelRaised else style.label,
        ),
        textAlign = when (node.labelSide) {
            GraphLabelSide.Left -> TextAlign.End
            GraphLabelSide.Right -> TextAlign.Start
            GraphLabelSide.Above, GraphLabelSide.Below -> TextAlign.Center
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * One relationship's name, written flat on a chip of the background colour that masks the line it
 * names.
 *
 * The words are ellipsised so a long predicate cannot run across its neighbours, and the whole of it
 * is on a tooltip where the host has one, so shortening costs a hover and not the text. The chip
 * takes no click: a click beside it falls through to the canvas and activates nothing by accident.
 */
@Composable
private fun PredicateChipLabel(
    chip: GraphPredicateChip,
    at: Offset,
    style: GraphStyle,
    raised: Boolean,
) {
    val width = with(LocalDensity.current) { chip.size.width.toDp() }
    val height = with(LocalDensity.current) { chip.size.height.toDp() }
    ChipTooltip(
        modifier = Modifier.offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) },
        tip = {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(style.panelRadius))
                    .background(style.cardSurface)
                    .border(1.dp, style.cardBorder, RoundedCornerShape(style.panelRadius))
                    .padding(horizontal = TOOLTIP_PAD_X, vertical = TOOLTIP_PAD_Y),
            ) {
                Text(
                    text = chip.text,
                    style = style.cardDetailStyle,
                    color = style.cardTitle,
                )
            }
        },
    ) {
        Box(
            modifier = Modifier
                .width(width)
                .height(height)
                .clip(RoundedCornerShape(CHIP_CORNER))
                .background(style.background)
                .padding(horizontal = CHIP_PAD_X_DP.dp, vertical = CHIP_PAD_Y_DP.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = chip.text,
                style = style.chipStyle.copy(
                    color = if (raised) style.chipTextRaised else style.chipText,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The node under the pointer, in full: the name a truncated label could only hint at. */
@Composable
private fun GraphHoverCard(node: GraphNode, style: GraphStyle, modifier: Modifier) {
    Box(
        modifier = modifier
            .widthIn(max = CARD_MAX_WIDTH)
            .clip(RoundedCornerShape(style.panelRadius))
            .background(style.cardSurface)
            .border(1.dp, style.cardBorder, RoundedCornerShape(style.panelRadius))
            .padding(horizontal = CARD_PAD_X, vertical = CARD_PAD_Y),
    ) {
        Column {
            Text(
                text = node.label,
                style = style.cardTitleStyle,
                color = style.cardTitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            node.detail?.let { detail ->
                Text(
                    text = detail,
                    style = style.cardDetailStyle,
                    color = style.cardDetail,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
