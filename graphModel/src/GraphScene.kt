package com.dallay.onyx.graphmodel

import kotlin.math.log2
import kotlin.math.max
import kotlin.math.sqrt

/** How far along its edge an arrowhead sits, as a fraction of the line: clear of the node it points at. */
const val GRAPH_ARROW_POSITION: Float = 0.82f

/**
 * The width of an edge in device independent pixels, and of an edge touching the node under the
 * pointer.
 *
 * The arrowhead is sized from the quiet width in both cases: a picture whose arrowheads changed size
 * as the pointer crossed it would twitch, and the two widths differ by less than a pixel of arm.
 */
const val GRAPH_EDGE_STROKE_DP: Float = 1.2f
const val GRAPH_EDGE_RAISED_STROKE_DP: Float = 2f

/** An arrowhead's length and half width, as multiples of the stroke it is drawn with. */
const val GRAPH_ARROW_LENGTH_STROKES: Float = 6f
const val GRAPH_ARROW_WIDTH_STROKES: Float = 3.2f

/**
 * How big the cell of the grid that keeps two names from being written over each other is, in device
 * independent pixels.
 *
 * It is the resolution of the overlap test rather than a size in the picture: two names closer than
 * one cell are treated as one on top of the other, which at eight pixels is the distance at which a
 * reader cannot separate them anyway. It is in device independent pixels so a retina screen loses
 * nothing to it.
 */
private const val LABEL_CELL_DP: Float = 8f

/** The most cells the label grid may take, so an outsized pane cannot ask for a huge array. */
private const val LABEL_GRID_CELLS: Int = 1_000_000

/**
 * The zoom at which the label gate opens: below [GRAPH_LABEL_FADE_THRESHOLD] a name is not drawn at
 * all, above it the name is fully opaque.
 *
 * It follows Obsidian's own rule, read out of its renderer: `alpha = clamp(log2(scale) + 1 −
 * threshold, 0, 1)`, with the threshold at `0`. Because the view's zoom range is
 * [GRAPH_MIN_SCALE]..[GRAPH_MAX_SCALE] — `0.5..2.5` — the effect is exactly theirs over exactly our
 * range: names are fully opaque from the framing the layout chose (scale `1`) upwards, they fade
 * linearly in log-zoom between `1` and `0.5`, and at the smallest zoom the picture is a set of dots
 * and lines with no names on it at all.
 *
 * It lives here rather than in a renderer so the Compose canvas and the SwiftUI one fade the same
 * picture at the same zoom, and it is a *gate in front of* the occupancy grid rather than a
 * replacement for it: an invisible name never claims a cell, and a faded one still does.
 */
const val GRAPH_LABEL_FADE_THRESHOLD: Float = 0f

/**
 * How opaque a name is at [scale]: `0` when it is not drawn, `1` when it is fully drawn.
 *
 * The one function the three platforms share for this, so a name cannot be at one opacity on the
 * desktop and another on iOS. A zoom that is not a positive number is no names rather than a
 * nonsense alpha.
 */
fun labelZoomAlpha(scale: Float): Float =
    if (!(scale > 0f)) 0f else (log2(scale) + 1f - GRAPH_LABEL_FADE_THRESHOLD).coerceIn(0f, 1f)

/**
 * One picture's node ids resolved to their place in its node list, once.
 *
 * An edge names its two ends by id, and resolving an id by searching the list would make every frame
 * quadratic in the picture. The lookup is built when the picture changes rather than when a frame is
 * drawn, so the frame only reads.
 *
 * The last node of an id wins, as `associateBy` does: two nodes with one id are one id, and the later
 * of them is the one an edge and a click both resolve to.
 */
class GraphNodeLookup(nodes: List<GraphNode>) {
    private val slots = HashMap<String, Int>(max(16, nodes.size * 2))

    init {
        for (index in nodes.indices) slots[nodes[index].id] = index
    }

    /** The place of [id] in the node list this was built from, or `-1` when the picture has no such node. */
    fun indexOf(id: String): Int = slots[id] ?: -1
}

/**
 * The picture as a canvas draws it for one viewport: every node, edge and label it can see, already
 * placed in pixels, arrowheads included.
 *
 * This is the whole point of keeping the drawing in `graphModel`: the work of projecting, culling and
 * laying a picture out is done once here, and a Compose canvas on Android, a Skia canvas on the JVM
 * and a SwiftUI canvas on iOS each draw exactly these numbers. Nothing in it is a Compose type, and
 * nothing in it is a list of objects.
 *
 * The values are flat arrays that are filled again for every viewport change and never reallocated
 * while the picture is the same size, so a frame of a pan allocates nothing: at fifteen thousand
 * nodes a list of value objects per frame is a megabyte of garbage every sixtieth of a second, and
 * the collector pays for it in dropped frames. The arrays are indexed by the position in this scene
 * (`0 until nodeCount`), and each carries the index of the node or edge in the caller's own list, so
 * the drawing can ask the caller's model what colour a node is and what an edge's two ids are.
 *
 * A scene is not a snapshot of the picture's data, only of one viewport of it: [plot] it again when
 * the view, the pane or the picture changes, then draw it.
 */
class GraphScene {
    /** The pane this scene was plotted for, so a canvas drawing a stale scene can notice. */
    var pane: GraphSize = GraphSize.Zero
        private set

    /** How many nodes the viewport shows. */
    var nodeCount: Int = 0
        private set

    /** The caller's node list position, and where that node's dot is on the canvas. */
    var nodeIndex: IntArray = IntArray(0)
        private set
    var nodeX: FloatArray = FloatArray(0)
        private set
    var nodeY: FloatArray = FloatArray(0)
        private set
    var nodeRadius: FloatArray = FloatArray(0)
        private set

    /** Where each visible node's label goes: the corner of the box the label is drawn in. */
    var labelLeft: FloatArray = FloatArray(0)
        private set
    var labelTop: FloatArray = FloatArray(0)
        private set

    /**
     * Whether the label in this slot is drawn at all: a name is paint, and two names written over
     * each other are neither.
     *
     * The test is occupancy at [LABEL_CELL_DP] resolution, taken in node order — so the focused node
     * keeps its name first and a dense picture keeps the names it can show rather than thinning
     * every one of them. It is one pass with no allocation, and at fifteen thousand nodes it is the
     * difference between drawing eight hundred readable names and fifteen thousand unreadable ones.
     */
    var labelVisible: BooleanArray = BooleanArray(0)
        private set

    /**
     * How opaque each visible name is drawn: `1` at the framing the layout chose, fading to `0` as
     * the view zooms out, and `0` for a name the gate or the grid left out.
     *
     * It is a number per slot rather than a flag because the fade is worth having: a name that
     * vanished in one frame reads as a glitch, and multiplying a colour's alpha costs nothing.
     */
    var labelAlpha: FloatArray = FloatArray(0)
        private set

    /** The cells of the pane already taken by a name, and its shape. */
    private var labelGrid = BooleanArray(0)
    private var gridCell = 0f
    private var gridColumns = 0
    private var gridRows = 0

    /** How many edges the viewport shows. */
    var edgeCount: Int = 0
        private set

    /** The caller's edge list position, where the edge runs, and the three corners of its arrowhead. */
    var edgeIndex: IntArray = IntArray(0)
        private set
    var edgeFromX: FloatArray = FloatArray(0)
        private set
    var edgeFromY: FloatArray = FloatArray(0)
        private set
    var edgeToX: FloatArray = FloatArray(0)
        private set
    var edgeToY: FloatArray = FloatArray(0)
        private set
    var arrowTipX: FloatArray = FloatArray(0)
        private set
    var arrowTipY: FloatArray = FloatArray(0)
        private set
    var arrowBackX: FloatArray = FloatArray(0)
        private set
    var arrowBackY: FloatArray = FloatArray(0)
        private set
    var arrowSideX: FloatArray = FloatArray(0)
        private set
    var arrowSideY: FloatArray = FloatArray(0)
        private set

    /**
     * Fills this scene with the part of [nodes] and [edges] that [viewport] shows on a [pane] of the
     * frame [frame] describes, and returns it.
     *
     * A node is kept when its dot, its label's room included, touches the pane — a label is clamped
     * inside the pane, so a node just past the edge still has words on screen. An edge is kept when
     * the box its line spans touches the pane, which also keeps a long edge crossing the view whose
     * two ends are both off it. A label is placed with its node and then kept only where it does not
     * land on one already placed, which [labelVisible] reports.
     *
     * [nodes] and [edges] are the caller's own model, never copied: the scene only records where
     * each of them lands, so a caller that changes a node's colour or an edge's words does not have
     * to plot again.
     */
    fun plot(
        nodes: List<GraphNode>,
        lookup: GraphNodeLookup,
        edges: List<GraphEdge>,
        frame: GraphFrame,
        viewport: GraphViewport,
        pane: GraphSize,
        metrics: GraphMetrics,
        labelCellScale: Float = 1f,
    ): GraphScene {
        ensureNodes(nodes.size)
        ensureEdges(edges.size)
        this.pane = pane
        nodeCount = 0
        edgeCount = 0
        prepareLabelGrid(pane, metrics, labelCellScale)

        // How far a node's label can reach beyond its dot: the room that makes a node just off the
        // pane still worth drawing.
        val outwards = metrics.labelGap + max(metrics.labelWidth, metrics.labelHeight)
        val left = frame.plot.left
        val top = frame.plot.top
        val width = frame.plot.width
        val height = frame.plot.height
        val centreX = frame.centre.x
        val centreY = frame.centre.y
        val scale = viewport.scale
        val shiftX = viewport.offset.x
        val shiftY = viewport.offset.y
        val labelGate = labelZoomAlpha(scale)

        for (index in nodes.indices) {
            val node = nodes[index]
            // The frame's own placement, written out: this is the hottest loop of a frame, and a call
            // per node for two multiplications is a call per node.
            val baseX = left + node.position.x * width
            val baseY = top + node.position.y * height
            val x = centreX + (baseX - centreX) * scale + shiftX
            val y = centreY + (baseY - centreY) * scale + shiftY
            val radius = if (node.focused) metrics.focusRadius else metrics.nodeRadius
            val reach = radius + outwards
            if (x + reach < 0f || x - reach > pane.width || y + reach < 0f || y - reach > pane.height) continue

            val slot = nodeCount
            nodeIndex[slot] = index
            nodeX[slot] = x
            nodeY[slot] = y
            nodeRadius[slot] = radius
            labelLeft[slot] = titleLeft(node, x, pane, metrics)
            labelTop[slot] = titleTop(node, y, pane, metrics)
            labelAlpha[slot] = labelGate
            // The gate comes first: a name too small to read never claims a cell, so the grid below
            // only ever sees the candidates that could be legible. A faded name still claims one —
            // it is on screen, and the grid is what keeps it off another name.
            labelVisible[slot] = labelGate > 0f &&
                claimLabel(labelLeft[slot], labelTop[slot], metrics)
            nodeCount = slot + 1
        }

        val stroke = metrics.hairline * GRAPH_EDGE_STROKE_DP
        for (index in edges.indices) {
            val edge = edges[index]
            val fromIndex = lookup.indexOf(edge.sourceId)
            val toIndex = lookup.indexOf(edge.targetId)
            if (fromIndex < 0 || toIndex < 0) continue
            // Both ends placed by hand, as above: an offset per end per edge is an object per end per
            // edge, and a scene is plotted on every frame of a pan.
            val fromNode = nodes[fromIndex]
            val toNode = nodes[toIndex]
            val fromX = centreX + (left + fromNode.position.x * width - centreX) * scale + shiftX
            val fromY = centreY + (top + fromNode.position.y * height - centreY) * scale + shiftY
            val toX = centreX + (left + toNode.position.x * width - centreX) * scale + shiftX
            val toY = centreY + (top + toNode.position.y * height - centreY) * scale + shiftY
            val minX = if (fromX < toX) fromX else toX
            val maxX = if (fromX < toX) toX else fromX
            val minY = if (fromY < toY) fromY else toY
            val maxY = if (fromY < toY) toY else fromY
            if (maxX < 0f || minX > pane.width || maxY < 0f || minY > pane.height) continue

            val slot = edgeCount
            edgeIndex[slot] = index
            edgeFromX[slot] = fromX
            edgeFromY[slot] = fromY
            edgeToX[slot] = toX
            edgeToY[slot] = toY
            val spanX = toX - fromX
            val spanY = toY - fromY
            val length = sqrt(spanX * spanX + spanY * spanY)
            if (length <= 0f) {
                // A node's relationship with itself has no line to put an arrow on: the canvas draws
                // it as a loop above the dot instead.
                arrowTipX[slot] = fromX
                arrowTipY[slot] = fromY
                arrowBackX[slot] = fromX
                arrowBackY[slot] = fromY
                arrowSideX[slot] = 0f
                arrowSideY[slot] = 0f
            } else {
                val directionX = spanX / length
                val directionY = spanY / length
                val tipX = fromX + spanX * GRAPH_ARROW_POSITION
                val tipY = fromY + spanY * GRAPH_ARROW_POSITION
                val backX = tipX - directionX * (stroke * GRAPH_ARROW_LENGTH_STROKES)
                val backY = tipY - directionY * (stroke * GRAPH_ARROW_LENGTH_STROKES)
                arrowTipX[slot] = tipX
                arrowTipY[slot] = tipY
                arrowBackX[slot] = backX
                arrowBackY[slot] = backY
                arrowSideX[slot] = -directionY * (stroke * GRAPH_ARROW_WIDTH_STROKES)
                arrowSideY[slot] = directionX * (stroke * GRAPH_ARROW_WIDTH_STROKES)
            }
            edgeCount = slot + 1
        }
        return this
    }

    /**
     * Resets the grid a plot marks its names in, growing it for a pane it has not seen.
     *
     * [scale] coarsens the grid, which is the one knob that decides *how many* names a picture shows:
     * every cell is a place two names cannot share, so a cell [scale] times as wide is a picture that
     * keeps roughly `1/scale` as many of them. A whole vault asks for it — thousands of dots each with
     * a name is not a readable picture and text is the drawing's most expensive element — while the
     * neighbourhood keeps the pixel resolution it was designed for.
     */
    private fun prepareLabelGrid(pane: GraphSize, metrics: GraphMetrics, scale: Float) {
        var cell = (metrics.hairline * LABEL_CELL_DP * scale.coerceAtLeast(1f)).coerceAtLeast(1f)
        var columns = (pane.width / cell).toInt() + 1
        var rows = (pane.height / cell).toInt() + 1
        // A pane drawn at an absurd size asks for a coarser grid rather than for more memory: what a
        // reader can separate is a fraction of the pane, not a number of pixels.
        while (columns.toLong() * rows.toLong() > LABEL_GRID_CELLS) {
            cell *= 2f
            columns = (pane.width / cell).toInt() + 1
            rows = (pane.height / cell).toInt() + 1
        }
        if (columns != gridColumns || rows != gridRows || cell != gridCell) {
            gridCell = cell
            gridColumns = columns
            gridRows = rows
            labelGrid = BooleanArray(columns * rows)
        } else {
            labelGrid.fill(false)
        }
    }

    /**
     * Whether a label at ([left], [top]) can be drawn: no part of its box is already taken. The cells
     * it covers are marked when it can, so the next name that lands on them is not drawn.
     */
    private fun claimLabel(left: Float, top: Float, metrics: GraphMetrics): Boolean {
        val firstColumn = (left / gridCell).toInt()
        val lastColumn = ((left + metrics.labelWidth) / gridCell).toInt()
        val firstRow = (top / gridCell).toInt()
        val lastRow = ((top + metrics.labelHeight) / gridCell).toInt()
        for (row in firstRow..lastRow) {
            val base = row * gridColumns
            for (column in firstColumn..lastColumn) {
                if (labelGrid[base + column]) return false
            }
        }
        for (row in firstRow..lastRow) {
            val base = row * gridColumns
            for (column in firstColumn..lastColumn) {
                labelGrid[base + column] = true
            }
        }
        return true
    }

    private fun ensureNodes(capacity: Int) {
        if (nodeIndex.size >= capacity) return
        val grown = max(16, capacity)
        nodeIndex = IntArray(grown)
        nodeX = FloatArray(grown)
        nodeY = FloatArray(grown)
        nodeRadius = FloatArray(grown)
        labelLeft = FloatArray(grown)
        labelTop = FloatArray(grown)
        labelVisible = BooleanArray(grown)
        labelAlpha = FloatArray(grown)
    }

    private fun ensureEdges(capacity: Int) {
        if (edgeIndex.size >= capacity) return
        val grown = max(16, capacity)
        edgeIndex = IntArray(grown)
        edgeFromX = FloatArray(grown)
        edgeFromY = FloatArray(grown)
        edgeToX = FloatArray(grown)
        edgeToY = FloatArray(grown)
        arrowTipX = FloatArray(grown)
        arrowTipY = FloatArray(grown)
        arrowBackX = FloatArray(grown)
        arrowBackY = FloatArray(grown)
        arrowSideX = FloatArray(grown)
        arrowSideY = FloatArray(grown)
    }
}
