package com.dallay.onyx.graphmodel

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The plotted scene: what a canvas is handed for one viewport, and what it must not be handed.
 *
 * The drawing used to be a walk of the whole picture inside the `DrawScope`, so an off-screen node
 * cost a draw call and a frame allocated a position per node. These hold the scene to the three
 * promises the performance rests on: only what the pane shows is in it, the numbers are the ones the
 * separate geometry functions give, and plotting again reuses the arrays instead of allocating.
 */
class GraphSceneTest {
    @Test
    fun `the focused node and its neighbour are both plotted at the size they are drawn`() {
        val scene = GraphScene().plot(NODES, LOOKUP, emptyList(), FRAME, GraphViewport(), PANE, METRICS)

        assertEquals(listOf(0, 1), scene.nodeIndex.take(scene.nodeCount))
        assertEquals(FRAME.place(FOCUS.position, GraphViewport()).x, scene.nodeX[0])
        assertEquals(FRAME.place(NEIGHBOUR.position, GraphViewport()).y, scene.nodeY[1])
        assertEquals(METRICS.focusRadius, scene.nodeRadius[0])
        assertEquals(METRICS.nodeRadius, scene.nodeRadius[1])
    }

    @Test
    fun `node radii and label offsets match the painter at every viewport scale`() {
        val nodes = listOf(FOCUS, NEIGHBOUR.copy(position = GraphPoint(0.53f, 0.5f)))

        for (scale in listOf(GRAPH_MIN_SCALE, 0.25f, 4f, GRAPH_MAX_SCALE)) {
            val viewport = GraphViewport(scale = scale)
            val scene = GraphScene().plot(nodes, GraphNodeLookup(nodes), emptyList(), FRAME, viewport, PANE, METRICS)

            assertEquals(nodes.size, scene.nodeCount)
            nodes.forEachIndexed { index, node ->
                val at = FRAME.place(node.position, viewport)
                val expectedRadius = if (node.focused) METRICS.focusRadius else METRICS.nodeRadius
                val expectedLabel = titleRect(node, at, PANE, METRICS)

                assertEquals(at.x, scene.nodeX[index])
                assertEquals(at.y, scene.nodeY[index])
                assertEquals(expectedRadius, scene.nodeRadius[index])
                assertEquals(expectedLabel.left, scene.labelLeft[index])
                assertEquals(expectedLabel.top, scene.labelTop[index])
            }
        }
    }

    @Test
    fun `dot scale changes radii linearly`() {
        val quarterScale = METRICS.withDotScale(0.25f)
        val quadrupleScale = METRICS.withDotScale(4f)

        assertEquals(METRICS.nodeRadius * 0.25f, quarterScale.nodeRadius)
        assertEquals(METRICS.focusRadius * 0.25f, quarterScale.focusRadius)
        assertEquals(METRICS.nodeRadius * 4f, quadrupleScale.nodeRadius)
        assertEquals(METRICS.focusRadius * 4f, quadrupleScale.focusRadius)
    }

    @Test
    fun `node-specific dot scales change plotted radii`() {
        val nodes = listOf(FOCUS.copy(dotScale = 0.5f), NEIGHBOUR.copy(dotScale = 0.25f))

        val scene = GraphScene().plot(nodes, GraphNodeLookup(nodes), emptyList(), FRAME, GraphViewport(), PANE, METRICS)

        assertEquals(METRICS.focusRadius * 0.5f, scene.nodeRadius[0], 0.001f)
        assertEquals(METRICS.nodeRadius * 0.25f, scene.nodeRadius[1], 0.001f)
    }

    @Test
    fun `whole-vault dot scale compensates for zoom with its square root`() {
        assertEquals(0.225f, zoomCompensatedDotScale(0.45f, 0.25f), 0.0001f)
        assertEquals(0.45f, zoomCompensatedDotScale(0.45f, 1f), 0.0001f)
        assertEquals(0.9f, zoomCompensatedDotScale(0.45f, 4f), 0.0001f)
        assertEquals(0.45f * kotlin.math.sqrt(GRAPH_MIN_SCALE), zoomCompensatedDotScale(0.45f, GRAPH_MIN_SCALE), 0.0001f)
        assertEquals(0.45f * kotlin.math.sqrt(GRAPH_MAX_SCALE), zoomCompensatedDotScale(0.45f, GRAPH_MAX_SCALE), 0.0001f)
    }

    @Test
    fun `a label is plotted exactly where the chip placement expects it`() {
        val scene = GraphScene().plot(NODES, LOOKUP, emptyList(), FRAME, GraphViewport(), PANE, METRICS)

        NODES.forEachIndexed { index, node ->
            val at = FRAME.place(node.position, GraphViewport())
            val box = titleRect(node, at, PANE, METRICS)
            assertEquals(box.left, scene.labelLeft[index])
            assertEquals(box.top, scene.labelTop[index])
        }
    }

    @Test
    fun `a node panned clear of the pane is not plotted at all`() {
        // Two and a half times in: the far end of the plot is off the canvas on both sides.
        val zoomed = GraphViewport(scale = GRAPH_MAX_SCALE)

        val scene = GraphScene().plot(NODES, LOOKUP, emptyList(), FRAME, zoomed, PANE, METRICS)

        val centre = FRAME.place(GraphPoint.Centre, zoomed)
        assertTrue(centre.x in 0f..PANE.width, "the focused node should still be on the pane: $centre")
        assertEquals(listOf(0), scene.nodeIndex.take(scene.nodeCount))
    }

    @Test
    fun `a node just off the pane is kept while its label can still reach it`() {
        val panned = GraphViewport(offset = GraphOffset(-FRAME.place(FOCUS.position, GraphViewport()).x - 1f, 0f))

        val scene = GraphScene().plot(NODES, LOOKUP, emptyList(), FRAME, panned, PANE, METRICS)

        // Its dot is a pixel off the left edge and its label is clamped inside the pane, so the
        // picture still has words on it and the node is drawn with them.
        assertEquals(0, scene.nodeIndex[0])
    }

    @Test
    fun `an edge whose two ends are both off the pane is kept when its line crosses it`() {
        val edge = GraphEdge(sourceId = "left", targetId = "neighbour", label = "links")
        // Zoomed in far enough that both ends are outside the canvas, with the line between them
        // running across it: a frame that dropped it would draw a picture with a hole in the middle.
        val zoomed = GraphViewport(scale = GRAPH_MAX_SCALE)
        val nodes = listOf(LEFT, NEIGHBOUR)

        val scene = GraphScene().plot(nodes, GraphNodeLookup(nodes), listOf(edge), FRAME, zoomed, PANE, METRICS)

        assertEquals(listOf(0), scene.edgeIndex.take(scene.edgeCount))
        assertTrue(scene.edgeFromX[0] < 0f)
        assertTrue(scene.edgeToX[0] > PANE.width)
    }

    @Test
    fun `an edge is not plotted when its line misses the pane`() {
        val edge = GraphEdge(sourceId = "focus", targetId = "neighbour", label = "links")
        val away = GraphViewport(offset = GraphOffset(-PANE.width * 4f, -PANE.height * 4f))

        val scene = GraphScene().plot(NODES, LOOKUP, listOf(edge), FRAME, away, PANE, METRICS)

        assertEquals(0, scene.edgeCount)
        assertEquals(0, scene.nodeCount)
    }

    @Test
    fun `an edge named a node the picture does not hold is skipped rather than dropped in the middle`() {
        val missing = GraphEdge(sourceId = "focus", targetId = "gone", label = "links")

        val scene = GraphScene().plot(NODES, LOOKUP, listOf(missing), FRAME, GraphViewport(), PANE, METRICS)

        assertEquals(0, scene.edgeCount)
    }

    @Test
    fun `the arrowhead sits clear of the node it points at and its arms straddle the line`() {
        val edge = GraphEdge(sourceId = "focus", targetId = "neighbour")
        val scene = GraphScene().plot(NODES, LOOKUP, listOf(edge), FRAME, GraphViewport(), PANE, METRICS)

        val from = FRAME.place(FOCUS.position, GraphViewport())
        val to = FRAME.place(NEIGHBOUR.position, GraphViewport())
        val span = to - from
        val stroke = METRICS.hairline * GRAPH_EDGE_STROKE_DP
        assertEquals(from.x + span.x * GRAPH_ARROW_POSITION, scene.arrowTipX[0], 0.001f)
        assertEquals(from.y + span.y * GRAPH_ARROW_POSITION, scene.arrowTipY[0], 0.001f)

        // The two arms hang off one point, a stroke's own length down the line from the tip, and
        // they are the same distance either side of it: an arrowhead that is not symmetric reads as
        // a bend in the edge.
        val backX = scene.arrowBackX[0]
        val backY = scene.arrowBackY[0]
        val backToTip = GraphOffset(scene.arrowTipX[0] - backX, scene.arrowTipY[0] - backY).getDistance()
        assertEquals(stroke * GRAPH_ARROW_LENGTH_STROKES, backToTip, 0.001f)
        val direction = span / span.getDistance()
        val side = GraphOffset(scene.arrowSideX[0], scene.arrowSideY[0])
        assertEquals(0f, side.x * direction.x + side.y * direction.y, 0.001f)
        assertEquals(stroke * GRAPH_ARROW_WIDTH_STROKES, side.getDistance(), 0.001f)
        val armA = GraphOffset(backX + side.x, backY + side.y)
        val armB = GraphOffset(backX - side.x, backY - side.y)
        assertEquals(2f * side.getDistance(), (armA - armB).getDistance(), 0.001f)
    }

    @Test
    fun `edge arrow geometry keeps a constant visual stroke at every zoom`() {
        val edge = GraphEdge(sourceId = "focus", targetId = "neighbour")
        val expectedStroke = METRICS.hairline * GRAPH_EDGE_STROKE_DP

        for (scale in listOf(0.25f, 4f)) {
            val scene = GraphScene().plot(
                NODES,
                LOOKUP,
                listOf(edge),
                FRAME,
                GraphViewport(scale = scale),
                PANE,
                METRICS,
            )
            val tip = GraphOffset(scene.arrowTipX[0], scene.arrowTipY[0])
            val back = GraphOffset(scene.arrowBackX[0], scene.arrowBackY[0])
            val side = GraphOffset(scene.arrowSideX[0], scene.arrowSideY[0])

            assertEquals(expectedStroke * GRAPH_ARROW_LENGTH_STROKES, (tip - back).getDistance(), 0.001f)
            assertEquals(expectedStroke * GRAPH_ARROW_WIDTH_STROKES, side.getDistance(), 0.001f)
        }
    }

    @Test
    fun `a name that would be written over another one is not drawn`() {
        val twin = NEIGHBOUR.copy(id = "twin", position = FOCUS.position, labelSide = GraphLabelSide.Below)
        val nodes = listOf(FOCUS, twin)

        val scene = GraphScene().plot(nodes, GraphNodeLookup(nodes), emptyList(), FRAME, GraphViewport(), PANE, METRICS)

        assertEquals(listOf(true, false), scene.labelVisible.take(scene.nodeCount))
        // The node itself is still drawn: it is the name that would be a smear, not the dot.
        assertEquals(2, scene.nodeCount)
    }

    @Test
    fun `names with room around them are all drawn`() {
        val scene = GraphScene().plot(NODES, LOOKUP, emptyList(), FRAME, GraphViewport(), PANE, METRICS)

        assertEquals(listOf(true, true), scene.labelVisible.take(scene.nodeCount))
    }

    @Test
    fun `plotting the same picture again reuses its arrays`() {
        val edges = listOf(GraphEdge("focus", "neighbour"))
        val scene = GraphScene().plot(NODES, LOOKUP, edges, FRAME, GraphViewport(), PANE, METRICS)
        val nodes = scene.nodeX
        val labels = scene.labelTop
        val edgeFrom = scene.edgeFromX

        scene.plot(NODES, LOOKUP, edges, FRAME, GraphViewport(), PANE, METRICS)

        // A scene is a buffer, not a value: a frame of a pan fills it again, and it must not be the
        // frame that allocates a fresh picture.
        assertSame(nodes, scene.nodeX)
        assertSame(labels, scene.labelTop)
        assertSame(edgeFrom, scene.edgeFromX)
    }

    @Test
    fun `a node id the picture does not hold resolves to nothing`() {
        assertEquals(-1, LOOKUP.indexOf("gone"))
        assertEquals(1, LOOKUP.indexOf("neighbour"))
    }

    @Test
    fun `the bin answers exactly what a walk of every box answers`() {
        val random = Random(7_313)
        repeat(200) { round ->
            val boxes = List(1 + random.nextInt(40)) {
                val left = random.nextFloat() * 700f - 100f
                val top = random.nextFloat() * 500f - 100f
                GraphRect(left, top, left + random.nextFloat() * 120f, top + random.nextFloat() * 60f)
            }
            val bin = GraphRectIndex(cellSize = 1f + random.nextFloat() * 90f)
            boxes.forEach(bin::insert)
            repeat(40) {
                val left = random.nextFloat() * 700f - 100f
                val top = random.nextFloat() * 500f - 100f
                val query = GraphRect(left, top, left + random.nextFloat() * 120f, top + random.nextFloat() * 60f)
                assertEquals(
                    boxes.any { it.overlaps(query) },
                    bin.anyOverlaps(query),
                    "round $round disagreed about $query among ${boxes.size} boxes",
                )
            }
        }
    }

    private companion object {
        val METRICS = GraphMetrics(
            labelInsetX = 96f,
            labelInsetY = 44f,
            nodeRadius = 7f,
            focusRadius = 11f,
            labelWidth = 96f,
            labelHeight = 16f,
            labelGap = 6f,
            chipMaxWidth = 84,
            chipPadX = 3f,
            chipPadY = 1f,
            chipGap = 3f,
            hairline = 1f,
        )
        val PANE = GraphSize(800f, 600f)
        val FRAME = graphFrame(PANE, METRICS)
        val FOCUS = GraphNode(
            id = "focus",
            label = "Focus",
            styleKey = "hub",
            position = GraphPoint.Centre,
            labelSide = GraphLabelSide.Below,
            focused = true,
        )
        val LEFT = GraphNode(
            id = "left",
            label = "Left",
            styleKey = "leaf",
            position = GraphPoint(0.14f, 0.5f),
            labelSide = GraphLabelSide.Left,
        )
        val NEIGHBOUR = GraphNode(
            id = "neighbour",
            label = "Neighbour",
            styleKey = "leaf",
            position = GraphPoint(0.86f, 0.5f),
            labelSide = GraphLabelSide.Right,
        )
        val NODES = listOf(FOCUS, NEIGHBOUR)
        val LOOKUP = GraphNodeLookup(NODES)
    }
}
