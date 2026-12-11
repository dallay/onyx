package com.dallay.onyx.graphmodel

/** The smallest and largest zoom the view allows; a picture stays readable at both ends. */
const val GRAPH_MIN_SCALE: Float = 1f / 128f
const val GRAPH_MAX_SCALE: Float = 8f

/** How much one click, one wheel notch, or one `=` or `-` press zooms. */
const val GRAPH_ZOOM_STEP: Float = 1.15f

/** How far one arrow key moves the view. */
const val GRAPH_PAN_STEP: Float = 48f

/**
 * Where the picture is: a scale and a translation, and nothing else.
 *
 * It is a plain value so every transition is a function of the previous one — the same input always
 * gives the same view — which is what makes pan and zoom testable without a window.
 */
data class GraphViewport(val scale: Float = 1f, val offset: GraphOffset = GraphOffset.Zero) {
    /** Whether the view has been moved from the framing the caller's layout chose. */
    val isMoved: Boolean get() = scale != 1f || offset != GraphOffset.Zero

    /** Moves the picture by [delta], with no limit: the view is the user's to move. */
    fun pannedBy(delta: GraphOffset): GraphViewport = copy(offset = offset + delta)

    /**
     * Zooms by [factor] about the middle of the picture.
     *
     * The drawing places every node from that middle outwards, so changing only the scale keeps the
     * focused node where it is — what a zoom button should do, with no pointer to anchor on.
     */
    fun zoomed(factor: Float): GraphViewport =
        copy(scale = (scale * factor).coerceIn(GRAPH_MIN_SCALE, GRAPH_MAX_SCALE))

    /**
     * Zooms by [factor] about [pivot], keeping the point under the pointer where it is.
     *
     * The pivot is a point on the canvas; [centre] is the middle of the plot, which is where the
     * picture's own origin sits. A factor that would pass either end of the zoom range is clamped
     * and changes nothing, so a wheel turned at the limit does not drift.
     */
    fun zoomedAbout(pivot: GraphOffset, centre: GraphOffset, factor: Float): GraphViewport {
        val next = (scale * factor).coerceIn(GRAPH_MIN_SCALE, GRAPH_MAX_SCALE)
        if (next == scale) return this
        val ratio = next / scale
        return GraphViewport(scale = next, offset = pivot - centre - (pivot - centre - offset) * ratio)
    }
}

/**
 * The rectangle the caller's `0..1` positions are placed into, and the point zoom works about.
 *
 * The insets never eat more than a third of the pane: a narrow pane keeps a readable ring instead of
 * squeezing it to a dot.
 */
data class GraphFrame(val plot: GraphRect) {
    val centre: GraphOffset get() = plot.center

    /** Where [point] lands on the canvas, for [viewport] pan and zoom applied. */
    fun place(point: GraphPoint, viewport: GraphViewport): GraphOffset {
        val base = GraphOffset(plot.left + point.x * plot.width, plot.top + point.y * plot.height)
        return centre + (base - centre) * viewport.scale + viewport.offset
    }
}

/** The plot [size] leaves once the labels' room is kept, inset by at most a third a side. */
fun graphFrame(size: GraphSize, metrics: GraphMetrics): GraphFrame {
    val marginX = metrics.labelInsetX.coerceAtMost(size.width * 0.3f)
    val marginY = metrics.labelInsetY.coerceAtMost(size.height * 0.3f)
    val plotWidth = (size.width - 2f * marginX).coerceAtLeast(1f)
    val plotHeight = (size.height - 2f * marginY).coerceAtLeast(1f)
    return GraphFrame(GraphRect(GraphOffset(marginX, marginY), GraphSize(plotWidth, plotHeight)))
}

/**
 * The node under [point] on the canvas, or `null` when the click lands on none of them.
 *
 * A node is reachable within its drawn radius plus one label gap. When two nodes are both within reach
 * the nearer one wins; the first in the list wins a tie, so the answer is stable. A click between two
 * nodes — outside both reaches — opens nothing.
 *
 * The walk is one pass over the list with no intermediate list of candidates: this runs on every
 * pointer move, and at fifteen thousand nodes the two lists the obvious version builds are the
 * difference between a sub-frame answer and a visible one.
 */
fun hitTest(
    nodes: List<GraphNode>,
    point: GraphOffset,
    frame: GraphFrame,
    viewport: GraphViewport,
    metrics: GraphMetrics,
): GraphNode? {
    var found: GraphNode? = null
    var nearest = Float.MAX_VALUE
    for (index in nodes.indices) {
        val node = nodes[index]
        val at = frame.place(node.position, viewport)
        val baseRadius = if (node.focused) metrics.focusRadius else metrics.nodeRadius
        val radius = baseRadius * node.dotScale
        val reach = radius + metrics.labelGap
        val reachSquared = reach * reach
        val dx = at.x - point.x
        val dy = at.y - point.y
        val distance = dx * dx + dy * dy
        if (distance > reachSquared || distance >= nearest) continue
        found = node
        nearest = distance
    }
    return found
}

/**
 * The node whose label is under [point], or `null` when the pointer is on none of them.
 *
 * A label is a target in its own right: clicking a node's name opens it and hovering its name raises
 * its edges, exactly as the dot does. The nearer dot wins when two labels overlap, so the answer is
 * the node the words most obviously belong to.
 */
fun labelHitTest(
    nodes: List<GraphNode>,
    point: GraphOffset,
    frame: GraphFrame,
    viewport: GraphViewport,
    pane: GraphSize,
    metrics: GraphMetrics,
): GraphNode? {
    var found: GraphNode? = null
    var nearest = Float.MAX_VALUE
    for (index in nodes.indices) {
        val node = nodes[index]
        val at = frame.place(node.position, viewport)
        val left = titleLeft(node, at.x, pane, metrics)
        val top = titleTop(node, at.y, pane, metrics)
        if (point.x < left || point.x >= left + metrics.labelWidth) continue
        if (point.y < top || point.y >= top + metrics.labelHeight) continue
        val dx = at.x - point.x
        val dy = at.y - point.y
        val distance = dx * dx + dy * dy
        if (distance >= nearest) continue
        found = node
        nearest = distance
    }
    return found
}

/**
 * The box a node's label occupies, placed exactly as the label is drawn.
 *
 * The predicate chips treat these boxes as things they may not cover, so this has to agree with the
 * label's own offset to the pixel. A label is pulled inside the pane rather than drawn over its
 * edge, which is why the box is clamped on both axes.
 */
fun titleRect(
    node: GraphNode,
    at: GraphOffset,
    pane: GraphSize,
    metrics: GraphMetrics,
): GraphRect {
    return GraphRect(
        GraphOffset(
            titleLeft(node, at.x, pane, metrics),
            titleTop(node, at.y, pane, metrics),
        ),
        GraphSize(metrics.labelWidth, metrics.labelHeight),
    )
}

/** Where a label's box starts horizontally, for a node drawn with its middle at [x]. */
internal fun titleLeft(
    node: GraphNode,
    x: Float,
    pane: GraphSize,
    metrics: GraphMetrics,
): Float {
    val baseRadius = if (node.focused) metrics.focusRadius else metrics.nodeRadius
    val radius = baseRadius * node.dotScale
    return when (node.labelSide) {
        GraphLabelSide.Right -> x + radius + metrics.labelGap
        GraphLabelSide.Left -> x - radius - metrics.labelGap - metrics.labelWidth
        GraphLabelSide.Above, GraphLabelSide.Below -> x - metrics.labelWidth / 2f
    }.coerceIn(0f, (pane.width - metrics.labelWidth).coerceAtLeast(0f))
}

/** Where a label's box starts vertically, for a node drawn with its middle at [y]. */
internal fun titleTop(
    node: GraphNode,
    y: Float,
    pane: GraphSize,
    metrics: GraphMetrics,
): Float {
    val baseRadius = if (node.focused) metrics.focusRadius else metrics.nodeRadius
    val radius = baseRadius * node.dotScale
    return when (node.labelSide) {
        GraphLabelSide.Above -> y - radius - metrics.labelGap - metrics.labelHeight
        GraphLabelSide.Below -> y + radius + metrics.labelGap
        GraphLabelSide.Left, GraphLabelSide.Right -> y - metrics.labelHeight / 2f
    }.coerceIn(0f, (pane.height - metrics.labelHeight).coerceAtLeast(0f))
}
