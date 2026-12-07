package com.dallay.onyx.graphcanvas

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/** The smallest and largest zoom the view allows; a picture stays readable at both ends. */
const val GRAPH_MIN_SCALE: Float = 0.5f
const val GRAPH_MAX_SCALE: Float = 2.5f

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
@Immutable
data class GraphViewport(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    /** Whether the view has been moved from the framing the caller's layout chose. */
    val isMoved: Boolean get() = scale != 1f || offset != Offset.Zero

    /** Moves the picture by [delta], with no limit: the view is the user's to move. */
    fun pannedBy(delta: Offset): GraphViewport = copy(offset = offset + delta)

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
    fun zoomedAbout(pivot: Offset, centre: Offset, factor: Float): GraphViewport {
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
@Immutable
data class GraphFrame(val plot: Rect) {
    val centre: Offset get() = plot.center

    /** Where [point] lands on the canvas, for [viewport] pan and zoom applied. */
    fun place(point: GraphPoint, viewport: GraphViewport): Offset {
        val base = Offset(plot.left + point.x * plot.width, plot.top + point.y * plot.height)
        return centre + (base - centre) * viewport.scale + viewport.offset
    }
}

/** The plot [size] leaves once the labels' room is kept, inset by at most a third a side. */
fun graphFrame(size: Size, metrics: GraphMetrics): GraphFrame {
    val marginX = metrics.labelInsetX.coerceAtMost(size.width * 0.3f)
    val marginY = metrics.labelInsetY.coerceAtMost(size.height * 0.3f)
    val plotWidth = (size.width - 2f * marginX).coerceAtLeast(1f)
    val plotHeight = (size.height - 2f * marginY).coerceAtLeast(1f)
    return GraphFrame(Rect(Offset(marginX, marginY), Size(plotWidth, plotHeight)))
}

/**
 * The node under [point] on the canvas, or `null` when the click lands on none of them.
 *
 * A node is reachable within [GraphMetrics.focusRadius] of its middle at the current zoom, plus one
 * label gap, so the target is the size the eye sees rather than the size of a hairline. When two
 * nodes are both within reach the nearer one wins; the first in the list wins a tie, so the answer
 * is stable. A click between two nodes — outside both reaches — opens nothing.
 */
fun hitTest(
    nodes: List<GraphNode>,
    point: Offset,
    frame: GraphFrame,
    viewport: GraphViewport,
    metrics: GraphMetrics,
): GraphNode? {
    val reach = metrics.focusRadius * viewport.scale + metrics.labelGap
    return nodes
        .map { node -> node to (frame.place(node.position, viewport) - point).getDistance() }
        .filter { (_, distance) -> distance <= reach }
        .minByOrNull { (_, distance) -> distance }
        ?.first
}

/**
 * The box a node's label occupies, placed exactly as the label is composed.
 *
 * The predicate chips treat these boxes as things they may not cover, so this has to agree with the
 * label's own offset to the pixel. A label is pulled inside the pane rather than drawn over its
 * edge, which is why the box is clamped on both axes.
 */
fun titleRect(node: GraphNode, at: Offset, pane: Size, metrics: GraphMetrics): Rect {
    val radius = if (node.focused) metrics.focusRadius else metrics.nodeRadius
    val left = when (node.labelSide) {
        GraphLabelSide.Right -> at.x + radius + metrics.labelGap
        GraphLabelSide.Left -> at.x - radius - metrics.labelGap - metrics.labelWidth
        GraphLabelSide.Above, GraphLabelSide.Below -> at.x - metrics.labelWidth / 2f
    }.coerceIn(0f, (pane.width - metrics.labelWidth).coerceAtLeast(0f))
    val top = when (node.labelSide) {
        GraphLabelSide.Above -> at.y - radius - metrics.labelGap - metrics.labelHeight
        GraphLabelSide.Below -> at.y + radius + metrics.labelGap
        GraphLabelSide.Left, GraphLabelSide.Right -> at.y - metrics.labelHeight / 2f
    }.coerceIn(0f, (pane.height - metrics.labelHeight).coerceAtLeast(0f))
    return Rect(Offset(left, top), Size(metrics.labelWidth, metrics.labelHeight))
}
