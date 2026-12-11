package com.dallay.onyx.graphcanvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dallay.onyx.graphmodel.GRAPH_PAN_STEP
import com.dallay.onyx.graphmodel.GRAPH_ZOOM_STEP
import com.dallay.onyx.graphmodel.GraphEdge
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphNodeLookup
import com.dallay.onyx.graphmodel.GraphOffset
import com.dallay.onyx.graphmodel.GraphScene
import com.dallay.onyx.graphmodel.GraphViewport
import com.dallay.onyx.graphmodel.graphFrame
import com.dallay.onyx.graphmodel.hitTest
import com.dallay.onyx.graphmodel.labelHitTest
import com.dallay.onyx.graphmodel.withDotScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** How long the view stands still before the predicate chips are placed for where it came to rest. */
private const val CHIP_SETTLE_MILLIS = 90L

/** How many laid-out names the text measurer keeps for itself, over and above the ones we keep. */
private const val TEXT_CACHE = 32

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

    /**
     * How many times this canvas has drawn since it was created.
     *
     * It answers the one question the rest of the renderer only promises: *a picture whose viewport
     * and data have stopped changing draws no further frames*. Nothing here schedules a timer or a
     * repeating animation — the canvas is invalidated by a change of the viewport, of the pointer,
     * of the keyboard's cursor or of the picture, and by nothing else — so a settled graph costs
     * nothing until the next input; this is the number that proves it rather than asserts it.
     *
     * A plain `Long` and not snapshot state, deliberately: it is written from the draw phase, and a
     * state write there would invalidate the very thing it is counting. Reading it never recomposes
     * anything either, so a host can watch it without waking the picture up.
     */
    var framesDrawn: Long = 0L
        private set

    /** Counts one draw of the canvas. Called by the canvas itself, once per frame it paints. */
    internal fun countFrame() {
        framesDrawn += 1
    }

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
 * What the pointer and the keyboard are on, kept apart from the picture.
 *
 * The drawing reads these and nothing else composes on them: a hover changes a colour in the draw
 * pass rather than recomposing a label, which is what a picture of fifteen thousand nodes needs.
 */
@Stable
private class GraphPointers {
    /** The node under the pointer, if any. */
    var hovered: String? by mutableStateOf(null)

    /** The node the keyboard's cursor is on: what `Tab` moves and `Enter` opens. */
    var cursor: String? by mutableStateOf(null)

    /** The whole predicate under the pointer, for the tip a shortened chip cannot show itself. */
    var tip: String? by mutableStateOf(null)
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
 * **Everything on the pane is paint.** One `Canvas` draws the edges, the arrowheads, the dots, the
 * chips and the names in a single pass, from a [GraphScene] that `graphModel` has already projected
 * and culled — there is no composable and no text element per node. The element per node is what
 * made this renderer cost ten microseconds a node whatever the viewport showed, and it is what the
 * scale measurement found first.
 *
 * What that changes for a reader:
 *
 * - The drawing is invalidated by a pan and by a hover, and nothing is recomposed by them: a frame
 *   of a drag fills the same buffers the previous one did.
 * - The names are laid out once each, by the text measurer, and kept until the picture does.
 * - The predicate chips are placed only when the view comes to rest, for the nodes and edges it
 *   shows and at most [com.dallay.onyx.graphmodel.GRAPH_CHIP_LIMIT] of them; a zoom shows none until
 *   it settles, a pan drags the ones it has along with the picture.
 * - A name is still a target: a click on a name opens its node and hovering a name raises its edges,
 *   because the canvas asks the model which label box the pointer is in. Each node is also a named
 *   accessibility action on the canvas, and `Tab` walks the nodes with `Enter` opening the one the
 *   cursor is on, so the keyboard still reaches every note on the pane.
 *
 * [description] is the canvas's own accessible name; [nodeDescription] names a node. [onNodeActivate]
 * fires for a click or an Enter on a node that is not a [GraphNode.placeholder], and [onNodeHover]
 * with the node under the pointer, or `null` when it leaves.
 *
 * [dotScale] changes only how big a dot is drawn. It exists for the one picture whose density is not
 * a neighbourhood's — a whole vault — where seven-pixel dots at one per few square pixels cover the
 * lines that carry the structure. Everything else the drawing decides is unchanged by it.
 *
 * [labelCellScale] coarsens the grid that keeps two names off each other, which is how many names a
 * picture shows: a whole vault asks for a coarser one, because a name per dot is neither readable nor
 * cheap, while a neighbourhood wants the pixel resolution the placement was designed for.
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
    dotScale: Float = 1f,
    labelCellScale: Float = 1f,
) {
    val density = LocalDensity.current
    val metrics = remember(density, dotScale) { graphMetrics(density).withDotScale(dotScale) }
    val measurer = rememberTextMeasurer(cacheSize = TEXT_CACHE)
    // The node in the middle is the picture's identity: a different one is a different picture, so
    // the hover, the keyboard's cursor and the placed chips start over with it.
    val focusId = remember(nodes) { nodes.firstOrNull { it.focused }?.id }
    val byId = remember(nodes) { nodes.associateBy { it.id } }
    val hasIndividualDotScales = remember(nodes) { nodes.any { node -> node.dotScale != 1f } }
    val lookup = remember(nodes) { GraphNodeLookup(nodes) }
    val pointers = remember(focusId) { GraphPointers() }
    val typography = remember(nodes, style, metrics, measurer) { GraphTypography(nodes, style, metrics, measurer) }
    val ink = remember { GraphInk() }
    val scene = remember { GraphScene() }
    val chipPlan = remember(focusId) { mutableStateOf<ChipPlan?>(null) }
    var hasFocus by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    val activate by rememberUpdatedState(onNodeActivate)
    val describe by rememberUpdatedState(nodeDescription)
    // Every node is a named action on the canvas rather than an element of its own: a screen reader
    // can still reach each note on the pane, and there is nothing per node to compose.
    val actions = remember(nodes) {
        nodes.filterNot { it.placeholder }.map { node ->
            CustomAccessibilityAction(label = describe(node)) {
                activate(node)
                true
            }
        }
    }

    LaunchedEffect(focusId) {
        // The pane is what the user just switched to, so the keyboard belongs to it: arrows pan and
        // `0` resets without a click first. Tab still leaves it for the next control.
        focusRequester.requestFocus()
    }
    LaunchedEffect(pointers, byId) {
        snapshotFlow { pointers.hovered }.collect { id -> onNodeHover(id?.let(byId::get)) }
    }

    BoxWithConstraints(modifier) {
        val pane = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
        // The drawing speaks Compose's pixels and the model speaks its own, so the two meet here and
        // nowhere else: every number below is the model's, converted once.
        val modelPane = pane.toGraphSize()
        val frame = graphFrame(modelPane, metrics)

        // Chips are placed when the view comes to rest, never on the frame path: a placement is the
        // one part of this drawing that costs more than a draw call, and a drag changes the viewport
        // on every frame. Every change of viewport restarts the wait, so a pan in progress places
        // nothing and a still view places once.
        LaunchedEffect(state, nodes, edges, style, metrics, measurer, frame) {
            // A scene of its own, so planning never rewrites the one the drawing is reading.
            val scratch = GraphScene()
            var first = true
            snapshotFlow { state.viewport }.collectLatest { viewport ->
                if (!first) delay(CHIP_SETTLE_MILLIS)
                first = false
                chipPlan.value = planPredicateChips(
                    nodes = nodes,
                    lookup = lookup,
                    edges = edges,
                    frame = frame,
                    viewport = viewport,
                    pane = modelPane,
                    metrics = metrics,
                    style = style,
                    measurer = measurer,
                    scratch = scratch,
                )
            }
        }

        /** Zooms by [factor] keeping [pivot] where it is on screen. */
        fun zoomAbout(pivot: GraphOffset, factor: Float) {
            state.viewport = state.viewport.zoomedAbout(pivot, frame.centre, factor)
        }

        /** Moves the keyboard's cursor [direction] nodes along, skipping the ones that cannot open. */
        fun stepCursor(direction: Int): Boolean {
            if (nodes.isEmpty()) return false
            val current = nodes.indexOfFirst { it.id == pointers.cursor }
            var next = when {
                current < 0 -> if (direction > 0) 0 else nodes.lastIndex
                else -> current + direction
            }
            while (next in nodes.indices && nodes[next].placeholder) next += direction
            // Off either end the cursor stays put and the key is not ours: Tab leaves the canvas
            // for the next control instead of being swallowed by a picture with nothing left to walk.
            if (next !in nodes.indices) return false
            pointers.cursor = nodes[next].id
            return true
        }

        // Clipped to the pane: nothing is drawn over whatever the caller put beside it.
        Box(Modifier.fillMaxSize().clipToBounds()) {
            ChipTooltip(
                modifier = Modifier.fillMaxSize(),
                tip = { ChipTip(pointers, style) },
            ) {
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .semantics {
                            contentDescription = description
                            customActions = actions
                            // Panning is a gesture on the canvas, so it is published as a scroll
                            // action too: an accessibility service — and any host that drives the
                            // window without a pointer — moves the view the same way a drag does.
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
                                    zoomAbout(frame.centre, GRAPH_ZOOM_STEP)
                                    true
                                }

                                Key.Minus -> {
                                    zoomAbout(frame.centre, 1f / GRAPH_ZOOM_STEP)
                                    true
                                }

                                Key.Zero -> {
                                    state.reset()
                                    true
                                }

                                // Tab walks the nodes where it used to walk the label elements, so
                                // the keyboard still reaches every note on the pane.
                                Key.Tab -> stepCursor(if (event.isShiftPressed) -1 else 1)

                                Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
                                    val node = pointers.cursor?.let(byId::get)
                                    when {
                                        node == null -> false
                                        node.placeholder -> true
                                        else -> {
                                            onNodeActivate(node)
                                            true
                                        }
                                    }
                                }

                                Key.Escape -> {
                                    if (pointers.cursor == null) false else {
                                        pointers.cursor = null
                                        true
                                    }
                                }

                                else -> false
                            }
                        }
                        // The tap detector comes first: a click that never travels is a click, and
                        // the gesture detector below only claims the pointer once it has moved.
                        .pointerInput(focusId, frame, modelPane) {
                            detectTapGestures { position ->
                                val point = position.toGraphOffset()
                                val node = hitTest(nodes, point, frame, state.viewport, metrics)
                                    ?: labelHitTest(nodes, point, frame, state.viewport, modelPane, metrics)
                                node?.takeIf { !it.placeholder }?.let(onNodeActivate)
                            }
                        }
                        .pointerInput(focusId, frame, modelPane) {
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                val moved = state.viewport.pannedBy(pan.toGraphOffset())
                                state.viewport = moved.zoomedAbout(centroid.toGraphOffset(), frame.centre, zoom)
                            }
                        }
                        // Hover and the wheel are read from the pointer stream itself rather than
                        // from a desktop-only modifier, so the same canvas works on a host without
                        // one.
                        .pointerInput(focusId, frame, modelPane) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    when (event.type) {
                                        PointerEventType.Move -> {
                                            val position = event.changes.firstOrNull()?.position
                                            if (position != null) {
                                                val point = position.toGraphOffset()
                                                val node = hitTest(nodes, point, frame, state.viewport, metrics)
                                                    ?: labelHitTest(nodes, point, frame, state.viewport, modelPane, metrics)
                                                pointers.hovered = node?.id
                                                pointers.tip = if (node == null) {
                                                    chipTextAt(chipPlan.value, state.viewport, point)
                                                } else {
                                                    null
                                                }
                                            }
                                        }

                                        PointerEventType.Exit -> {
                                            pointers.hovered = null
                                            pointers.tip = null
                                        }

                                        PointerEventType.Scroll -> {
                                            val change = event.changes.firstOrNull()
                                            if (change != null) {
                                                // A wheel notch towards the user zooms out, the
                                                // way every canvas behaves.
                                                val factor = if (change.scrollDelta.y < 0f) {
                                                    GRAPH_ZOOM_STEP
                                                } else {
                                                    1f / GRAPH_ZOOM_STEP
                                                }
                                                zoomAbout(change.position.toGraphOffset(), factor)
                                            }
                                        }

                                        else -> Unit
                                    }
                                }
                            }
                        },
                ) {
                    // The viewport is read here, in the draw phase, and nowhere in composition: a
                    // pan invalidates the drawing and nothing else, so a frame of a drag recomposes
                    // no part of this pane. The scene is filled again for that viewport into arrays
                    // it already has, so the frame allocates nothing either.
                    state.countFrame()
                    val viewport = state.viewport
                    scene.plot(nodes, lookup, edges, frame, viewport, modelPane, metrics, labelCellScale)
                    val hovered = pointers.hovered
                    drawEdges(scene, edges, style, ink, hovered, metrics)
                    drawNodes(scene, nodes, style, ink, hovered, metrics, hasIndividualDotScales)
                    drawChips(chipPlan.value, viewport, modelPane, style, hovered, metrics)
                    drawLabels(scene, nodes, style, typography, hovered, pointers.cursor, metrics)
                    if (hasFocus) drawFocusRing(modelPane, style, metrics)
                }
            }

            HoverCard(pointers, byId, style, Modifier.align(Alignment.BottomStart).padding(CARD_MARGIN))
        }
    }
}

/**
 * The node under the pointer, in full: the name a truncated label could only hint at.
 *
 * A composable of its own so that only it recomposes when the pointer moves: the picture's other
 * fifteen thousand elements are paint.
 */
@Composable
private fun HoverCard(pointers: GraphPointers, byId: Map<String, GraphNode>, style: GraphStyle, modifier: Modifier) {
    val node = pointers.hovered?.let(byId::get) ?: return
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

/**
 * The whole of the predicate under the pointer, where a chip has been shortened by the pane's width.
 *
 * It is the tip of the canvas rather than of each chip, because a chip is paint: the canvas knows
 * which chip the pointer is on, and the tip is shown for that one. A chip that fits shows nothing new
 * over itself — its own words are already the whole predicate.
 */
@Composable
private fun ChipTip(pointers: GraphPointers, style: GraphStyle) {
    val text = pointers.tip
    if (text == null) {
        Box(Modifier)
        return
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(style.panelRadius))
            .background(style.cardSurface)
            .border(1.dp, style.cardBorder, RoundedCornerShape(style.panelRadius))
            .padding(horizontal = TOOLTIP_PAD_X, vertical = TOOLTIP_PAD_Y),
    ) {
        Text(text = text, style = style.cardDetailStyle, color = style.cardTitle)
    }
}
