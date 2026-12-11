package com.dallay.onyx.graphcanvas

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.text.drawText
import com.dallay.onyx.graphmodel.GRAPH_EDGE_RAISED_STROKE_DP
import com.dallay.onyx.graphmodel.GRAPH_EDGE_STROKE_DP
import com.dallay.onyx.graphmodel.GraphEdge
import com.dallay.onyx.graphmodel.GraphLabelSide
import com.dallay.onyx.graphmodel.GraphMetrics
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphScene
import com.dallay.onyx.graphmodel.GraphSize

/**
 * A flat list of points or of line-segment ends, filled again for every frame and never reallocated.
 *
 * The drawing is one pass over a scene that has already been placed and culled, so the only thing a
 * frame does that a value per element would not is copy floats into an array. Everything above this
 * — the lines, the arrowheads, the dots — is one draw call per kind rather than one per element:
 * fifty-eight thousand separate calls at fifteen thousand nodes measured as a sixth of a second a
 * frame, and the same segments in one call are a rounding error.
 *
 * [paint] pads the array past its own end with a repeat of the last point. A canvas draws a raw array
 * whole, so the alternative is copying the used part into a new exactly-sized array every frame —
 * which is the garbage this class exists to avoid — and a repeated point draws a zero-length segment
 * over a place that has already been drawn, which changes nothing on screen.
 */
internal class PointBuffer(capacity: Int = 64) {
    private var values = FloatArray((capacity * 2).coerceAtLeast(2))

    /** How many floats in [values] are this frame's; the rest is padding. */
    var size: Int = 0
        private set

    val isEmpty: Boolean get() = size == 0

    fun reset() {
        size = 0
    }

    fun add(x: Float, y: Float) {
        if (size + 2 > values.size) grow(size + 2)
        values[size] = x
        values[size + 1] = y
        size += 2
    }

    fun addSegment(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        add(fromX, fromY)
        add(toX, toY)
    }

    /** The array to draw: everything past [size] repeats the last point, so drawing it adds nothing. */
    fun paint(): FloatArray {
        if (size == 0) return values
        val lastX = values[size - 2]
        val lastY = values[size - 1]
        var index = size
        while (index < values.size) {
            values[index] = lastX
            values[index + 1] = lastY
            index += 2
        }
        return values
    }

    private fun grow(needed: Int) {
        var grown = values.size * 2
        while (grown < needed) grown *= 2
        values = values.copyOf(grown)
    }
}

/**
 * Every buffer one frame of the picture is drawn through.
 *
 * One buffer per kind of dot, so a picture with five kinds of note is five draw calls for fifteen
 * thousand dots rather than fifteen thousand; and one each for the edges, the raised edges, the rims
 * and the hollow dots. All of them are kept for the life of the canvas, so a frame of a pan fills
 * them and allocates nothing.
 */
internal class GraphInk {
    val edges = PointBuffer()
    val raisedEdges = PointBuffer()
    val rims = PointBuffer()
    val focusRims = PointBuffer()
    val focusDots = PointBuffer()
    val hollow = PointBuffer()

    /**
     * The one paint every batched call is drawn with: the batches differ only by their colour and
     * their width, both of which are set per call, so a frame needs no paint of its own.
     */
    val paint: Paint = Paint().apply {
        style = PaintingStyle.Stroke
        strokeCap = StrokeCap.Round
    }

    private val batches = HashMap<String, PointBuffer>()
    private val kinds = ArrayList<String>()

    fun dotsOf(styleKey: String): PointBuffer {
        batches[styleKey]?.let { return it }
        val created = PointBuffer()
        batches[styleKey] = created
        kinds += styleKey
        return created
    }

    /** A kind of node this ink has drawn, in the order it first appeared. */
    val kindCount: Int get() = kinds.size

    fun kindAt(index: Int): String = kinds[index]

    fun dotsAt(index: Int): PointBuffer = batches.getValue(kinds[index])

    /** Empties the node buffers, so a frame adds the dots it is drawing to none from the last one. */
    fun resetNodes() {
        rims.reset()
        focusRims.reset()
        focusDots.reset()
        hollow.reset()
        for (index in kinds.indices) batches.getValue(kinds[index]).reset()
    }
}

/**
 * One buffer's points, drawn as filled dots of [radius].
 *
 * The array goes to the canvas whole rather than through a list of offsets: a list would be an object
 * per point on every frame, which is the thing a flat buffer is here to avoid.
 */
internal fun DrawScope.drawDots(ink: GraphInk, buffer: PointBuffer, colour: Color, radius: Float) {
    if (buffer.isEmpty) return
    val paint = ink.paint
    paint.color = colour
    paint.strokeWidth = radius * 2f
    paint.strokeCap = StrokeCap.Round
    val points = buffer.paint()
    drawIntoCanvas { canvas -> canvas.drawRawPoints(PointMode.Points, points, paint) }
}

/** One buffer's segments, drawn as a stroke of [width]. */
internal fun DrawScope.drawSegments(ink: GraphInk, buffer: PointBuffer, colour: Color, width: Float) {
    if (buffer.isEmpty) return
    val paint = ink.paint
    paint.color = colour
    paint.strokeWidth = width
    paint.strokeCap = StrokeCap.Butt
    val points = buffer.paint()
    drawIntoCanvas { canvas -> canvas.drawRawPoints(PointMode.Lines, points, paint) }
}

/**
 * The edges of [scene]: each one's line and the two arms of its arrowhead, and a loop above the dot
 * for a relationship a node has with itself.
 *
 * Batched by kind — every quiet edge in one call, every edge touching the node under the pointer in
 * another — rather than drawn edge by edge, because a call per segment is the cost the measurement
 * found: at fifteen thousand nodes there are some fifty-eight thousand of them in a frame.
 */
internal fun DrawScope.drawEdges(
    scene: GraphScene,
    edges: List<GraphEdge>,
    style: GraphStyle,
    ink: GraphInk,
    hoveredId: String?,
    metrics: GraphMetrics,
) {
    ink.edges.reset()
    ink.raisedEdges.reset()
    val hairline = metrics.hairline
    for (slot in 0 until scene.edgeCount) {
        val edge = edges[scene.edgeIndex[slot]]
        val fromX = scene.edgeFromX[slot]
        val fromY = scene.edgeFromY[slot]
        if (edge.sourceId == edge.targetId) {
            // A node's relationship with itself is a loop above its own dot.
            val raised = hoveredId != null && edge.sourceId == hoveredId
            val loop = metrics.focusRadius * 1.9f
            drawArc(
                color = if (raised) style.edgeRaised else style.edge,
                startAngle = 200f,
                sweepAngle = 140f,
                useCenter = false,
                topLeft = Offset(fromX - loop, fromY - loop),
                size = Size(loop * 2f, loop * 2f),
                style = Stroke(width = (if (raised) GRAPH_EDGE_RAISED_STROKE_DP else GRAPH_EDGE_STROKE_DP) * hairline),
            )
            continue
        }
        val raised = hoveredId != null && (edge.sourceId == hoveredId || edge.targetId == hoveredId)
        val buffer = if (raised) ink.raisedEdges else ink.edges
        val toX = scene.edgeToX[slot]
        val toY = scene.edgeToY[slot]
        buffer.addSegment(fromX, fromY, toX, toY)
        val tipX = scene.arrowTipX[slot]
        val tipY = scene.arrowTipY[slot]
        buffer.addSegment(tipX, tipY, scene.arrowBackX[slot] + scene.arrowSideX[slot], scene.arrowBackY[slot] + scene.arrowSideY[slot])
        buffer.addSegment(tipX, tipY, scene.arrowBackX[slot] - scene.arrowSideX[slot], scene.arrowBackY[slot] - scene.arrowSideY[slot])
    }
    drawSegments(ink, ink.edges, style.edge, GRAPH_EDGE_STROKE_DP * hairline)
    drawSegments(ink, ink.raisedEdges, style.edgeRaised, GRAPH_EDGE_RAISED_STROKE_DP * hairline)
}

/**
 * The dots of [scene]: batched by kind, with a rim in the background colour under each one so a line
 * running into a node stops at it rather than through it.
 *
 * The focused node and the one under the pointer carry a ring of their own. They are the only two
 * that can, which is why the pass remembers them as it goes rather than walking the picture again to
 * find them.
 */
internal fun DrawScope.drawNodes(
    scene: GraphScene,
    nodes: List<GraphNode>,
    style: GraphStyle,
    ink: GraphInk,
    hoveredId: String?,
    metrics: GraphMetrics,
    hasIndividualDotScales: Boolean,
) {
    if (hasIndividualDotScales) {
        val hairline = metrics.hairline
        val ring = Stroke(width = 1.5f * hairline)
        for (slot in 0 until scene.nodeCount) {
            val node = nodes[scene.nodeIndex[slot]]
            val centre = Offset(scene.nodeX[slot], scene.nodeY[slot])
            val radius = scene.nodeRadius[slot]
            val hovered = node.id == hoveredId
            drawCircle(style.background, radius + 1.5f * hairline, centre)
            when {
                node.placeholder -> drawCircle(style.placeholderNode, radius, centre, style = ring)
                node.focused -> drawCircle(style.focusNode, radius, centre)
                else -> drawCircle(style.colorOf(node.styleKey), radius, centre)
            }
            if (node.focused || hovered) {
                drawCircle(style.nodeRing, radius + 3f * hairline, centre, style = ring)
            }
        }
        return
    }

    ink.resetNodes()
    val hairline = metrics.hairline
    var focusedX = Float.NaN
    var focusedY = 0f
    var hoveredX = Float.NaN
    var hoveredY = 0f
    var hoveredRadius = 0f
    for (slot in 0 until scene.nodeCount) {
        val node = nodes[scene.nodeIndex[slot]]
        val x = scene.nodeX[slot]
        val y = scene.nodeY[slot]
        val radius = scene.nodeRadius[slot]
        if (node.focused) {
            ink.focusRims.add(x, y)
            focusedX = x
            focusedY = y
        } else {
            ink.rims.add(x, y)
        }
        when {
            node.placeholder -> ink.hollow.add(x, y)
            node.focused -> ink.focusDots.add(x, y)
            else -> ink.dotsOf(node.styleKey).add(x, y)
        }
        if (hoveredId != null && node.id == hoveredId) {
            hoveredX = x
            hoveredY = y
            hoveredRadius = radius
        }
    }

    drawDots(ink, ink.rims, style.background, metrics.nodeRadius + 1.5f * hairline)
    drawDots(ink, ink.focusRims, style.background, metrics.focusRadius + 1.5f * hairline)
    for (index in 0 until ink.kindCount) {
        drawDots(ink, ink.dotsAt(index), style.colorOf(ink.kindAt(index)), metrics.nodeRadius)
    }
    drawDots(ink, ink.focusDots, style.focusNode, metrics.focusRadius)

    // A placeholder is hollow, which a batched dot cannot be: only the dots that need a stroke of
    // their own are visited again, and a picture with none pays nothing for it.
    if (!ink.hollow.isEmpty) {
        for (slot in 0 until scene.nodeCount) {
            val node = nodes[scene.nodeIndex[slot]]
            if (!node.placeholder) continue
            drawCircle(
                color = style.placeholderNode,
                radius = scene.nodeRadius[slot],
                center = Offset(scene.nodeX[slot], scene.nodeY[slot]),
                style = Stroke(width = 1.5f * hairline),
            )
        }
    }

    val ring = Stroke(width = 1.5f * hairline)
    if (!focusedX.isNaN()) {
        drawCircle(style.nodeRing, metrics.focusRadius + 3f * hairline, Offset(focusedX, focusedY), style = ring)
    }
    if (!hoveredX.isNaN()) {
        drawCircle(style.nodeRing, hoveredRadius + 3f * hairline, Offset(hoveredX, hoveredY), style = ring)
    }
}

/**
 * The names of [scene]'s nodes, painted from layouts that were measured once each.
 *
 * A label is aligned inside the box the placement reserved for it — to the left of its dot it ends at
 * the box's right edge, above or below it is centred — so a name that is shorter than its box sits
 * exactly where the box it replaces sat. The keyboard's cursor and the node under the pointer get the
 * background the label element used to draw itself.
 *
 * A name is drawn at the opacity the scene gives it (`labelAlpha`): fully opaque at the framing the
 * layout chose, fading as the view zooms out, and not in the scene at all below the threshold. The
 * hover background fades with its words, so a name never sits under an opaque box it no longer fills.
 */
internal fun DrawScope.drawLabels(
    scene: GraphScene,
    nodes: List<GraphNode>,
    style: GraphStyle,
    typography: GraphTypography,
    hoveredId: String?,
    cursorId: String?,
    metrics: GraphMetrics,
) {
    val hairline = metrics.hairline
    val corner = CornerRadius(style.labelRadius.toPx())
    val box = Size(metrics.labelWidth, metrics.labelHeight)
    for (slot in 0 until scene.nodeCount) {
        if (!scene.labelVisible[slot]) continue
        val index = scene.nodeIndex[slot]
        val node = nodes[index]
        val layout = typography.labelOf(index)
        val left = scene.labelLeft[slot]
        val top = scene.labelTop[slot]
        val raised = hoveredId != null && node.id == hoveredId
        val cursor = cursorId != null && node.id == cursorId
        val alpha = scene.labelAlpha[slot]
        if (raised || cursor) {
            drawRoundRect(
                color = style.labelHover.copy(alpha = style.labelHover.alpha * alpha),
                topLeft = Offset(left, top),
                size = box,
                cornerRadius = corner,
            )
        }
        if (cursor) {
            drawRoundRect(
                color = style.focusRing.copy(alpha = style.focusRing.alpha * alpha),
                topLeft = Offset(left, top),
                size = box,
                cornerRadius = corner,
                style = Stroke(width = 1.5f * hairline),
            )
        }
        val textWidth = layout.size.width.toFloat()
        val x = when (node.labelSide) {
            GraphLabelSide.Left -> left + metrics.labelWidth - textWidth
            GraphLabelSide.Right -> left
            GraphLabelSide.Above, GraphLabelSide.Below -> left + (metrics.labelWidth - textWidth) / 2f
        }
        val colour = if (raised) style.labelRaised else style.label
        drawText(
            textLayoutResult = layout,
            color = colour.copy(alpha = colour.alpha * alpha),
            topLeft = Offset(x, top),
        )
    }
}

/** The ring around the whole canvas while the keyboard is on it. */
internal fun DrawScope.drawFocusRing(pane: GraphSize, style: GraphStyle, metrics: GraphMetrics) {
    val hairline = metrics.hairline
    drawRoundRect(
        color = style.focusRing,
        cornerRadius = CornerRadius(6f * hairline),
        style = Stroke(width = hairline * 1.5f),
        topLeft = Offset(hairline, hairline),
        size = Size(pane.width - 2f * hairline, pane.height - 2f * hairline),
    )
}
