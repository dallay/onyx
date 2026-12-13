package com.dallay.onyx.graphmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Hit testing: which node a click lands on, if any.
 *
 * The reach is the size the eye sees: the focused node's drawn radius plus one label gap. A click
 * between two nodes opens neither and a click on a dot opens it. A graph that opened the wrong node,
 * or one on a click that hit nothing, would be a bug no screenshot shows.
 */
class GraphHitTestTest {
    @Test
    fun `a point on a node hits that node`() {
        val hit = hitTest(NODES, FRAME.place(GraphPoint.Centre, VIEW), FRAME, VIEW, METRICS)

        assertEquals("focus", hit?.id)
    }

    @Test
    fun `a point just inside the reach of a node still hits it`() {
        for (scale in listOf(GRAPH_MIN_SCALE, 0.25f, 4f, GRAPH_MAX_SCALE)) {
            val viewport = GraphViewport(scale = scale)
            val at = FRAME.place(GraphPoint.Centre, viewport)
            val reach = METRICS.focusRadius + METRICS.labelGap

            assertEquals("focus", hitTest(NODES, at + GraphOffset(reach - 0.5f, 0f), FRAME, viewport, METRICS)?.id)
            assertNull(hitTest(NODES, at + GraphOffset(reach + 0.5f, 0f), FRAME, viewport, METRICS))
        }
    }

    @Test
    fun `a neighbour hit area follows its own radius`() {
        val at = FRAME.place(NEIGHBOUR.position, VIEW)
        val reach = METRICS.nodeRadius + METRICS.labelGap

        assertEquals("neighbour", hitTest(listOf(NEIGHBOUR), at + GraphOffset(reach - 0.5f, 0f), FRAME, VIEW, METRICS)?.id)
        assertNull(hitTest(listOf(NEIGHBOUR), at + GraphOffset(reach + 0.5f, 0f), FRAME, VIEW, METRICS))
    }

    @Test
    fun `a scaled node hit area follows its drawn radius`() {
        val scaled = NEIGHBOUR.copy(dotScale = 0.25f)
        val at = FRAME.place(scaled.position, VIEW)
        val reach = METRICS.nodeRadius * scaled.dotScale + METRICS.labelGap

        assertEquals("neighbour", hitTest(listOf(scaled), at + GraphOffset(reach - 0.5f, 0f), FRAME, VIEW, METRICS)?.id)
        assertNull(hitTest(listOf(scaled), at + GraphOffset(reach + 0.5f, 0f), FRAME, VIEW, METRICS))
    }

    @Test
    fun `a point outside every node hits nothing`() {
        assertNull(hitTest(NODES, GraphOffset(4f, 4f), FRAME, VIEW, METRICS))
        assertNull(hitTest(NODES, GraphOffset(PANE.width - 4f, PANE.height - 4f), FRAME, VIEW, METRICS))
    }

    @Test
    fun `a click between two nodes opens neither`() {
        val focusAt = FRAME.place(GraphPoint.Centre, VIEW)
        val neighbourAt = FRAME.place(NEIGHBOUR.position, VIEW)
        val between = GraphOffset((focusAt.x + neighbourAt.x) / 2f, focusAt.y)

        assertNull(hitTest(NODES, between, FRAME, VIEW, METRICS))
        // Each dot is still its own target, so the gap is between them and not on top of one.
        assertEquals("neighbour", hitTest(NODES, neighbourAt, FRAME, VIEW, METRICS)?.id)
    }

    @Test
    fun `the nearer node wins when two are within reach`() {
        val close = NEIGHBOUR.copy(id = "close", position = GraphPoint(0.58f, 0.5f))
        val nodes = listOf(close, NEIGHBOUR.copy(id = "far", position = GraphPoint(0.6f, 0.5f)))
        val point = FRAME.place(GraphPoint(0.59f, 0.5f), VIEW)

        assertEquals("close", hitTest(nodes, point, FRAME, VIEW, METRICS)?.id)
    }

    @Test
    fun `a point on a node's label belongs to that node`() {
        // The neighbour's label is drawn to its right, so the box is where the words are and not
        // where the dot is: a click on the name opens the note, exactly as a click on the dot does.
        val at = FRAME.place(NEIGHBOUR.position, VIEW)
        val box = titleRect(NEIGHBOUR, at, PANE, METRICS)
        val onLabel = GraphOffset(box.left + 8f, box.top + 4f)

        assertEquals("neighbour", labelHitTest(NODES, onLabel, FRAME, VIEW, PANE, METRICS)?.id)
    }

    @Test
    fun `a label hit area follows its painter offset at every viewport scale`() {
        for (scale in listOf(0.25f, 4f)) {
            val viewport = GraphViewport(scale = scale)
            val at = FRAME.place(NEIGHBOUR.position, viewport)
            val box = titleRect(NEIGHBOUR, at, PANE, METRICS)
            val onLabel = GraphOffset(box.left + 1f, box.top + 4f)

            assertEquals("neighbour", labelHitTest(NODES, onLabel, FRAME, viewport, PANE, METRICS)?.id)
            if (scale < 1f) {
                assertNull(
                    labelHitTest(
                        NODES,
                        GraphOffset(box.left - 1f, box.top + 4f),
                        FRAME,
                        viewport,
                        PANE,
                        METRICS,
                    ),
                )
            }
        }
    }

    @Test
    fun `a point between a label's words and its own dot belongs to neither`() {
        val at = FRAME.place(NEIGHBOUR.position, VIEW)
        val box = titleRect(NEIGHBOUR, at, PANE, METRICS)

        // Left of the box and right of the dot: empty canvas, so nothing opens.
        assertNull(labelHitTest(NODES, GraphOffset(box.left - 1f, box.top + 4f), FRAME, VIEW, PANE, METRICS))
    }

    @Test
    fun `a point on no label belongs to no node`() {
        assertNull(labelHitTest(NODES, GraphOffset(4f, 4f), FRAME, VIEW, PANE, METRICS))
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
        val VIEW = GraphViewport()
        val NEIGHBOUR = GraphNode(
            id = "neighbour",
            label = "Neighbour",
            styleKey = "leaf",
            position = GraphPoint(0.86f, 0.5f),
            labelSide = GraphLabelSide.Right,
        )
        val NODES = listOf(
            GraphNode(
                id = "focus",
                label = "Focus",
                styleKey = "hub",
                position = GraphPoint.Centre,
                labelSide = GraphLabelSide.Below,
                focused = true,
            ),
            NEIGHBOUR,
        )
    }
}
