package com.dallay.onyx.graphcanvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Hit testing: which node a click lands on, if any.
 *
 * The reach is the size the eye sees — the focused node's radius at the current zoom plus one label
 * gap — so a click between two nodes opens neither and a click on a dot opens it. A graph that
 * opened the wrong node, or one on a click that hit nothing, would be a bug no screenshot shows.
 */
class GraphHitTestTest {
    @Test
    fun `a point on a node hits that node`() {
        val hit = hitTest(NODES, FRAME.place(GraphPoint.Centre, VIEW), FRAME, VIEW, METRICS)

        assertEquals("focus", hit?.id)
    }

    @Test
    fun `a point just inside the reach of a node still hits it`() {
        val at = FRAME.place(GraphPoint.Centre, VIEW)
        val reach = METRICS.focusRadius * VIEW.scale + METRICS.labelGap

        assertEquals("focus", hitTest(NODES, at + Offset(reach - 0.5f, 0f), FRAME, VIEW, METRICS)?.id)
        assertNull(hitTest(NODES, at + Offset(reach + 0.5f, 0f), FRAME, VIEW, METRICS))
    }

    @Test
    fun `a point outside every node hits nothing`() {
        assertNull(hitTest(NODES, Offset(4f, 4f), FRAME, VIEW, METRICS))
        assertNull(hitTest(NODES, Offset(PANE.width - 4f, PANE.height - 4f), FRAME, VIEW, METRICS))
    }

    @Test
    fun `a click between two nodes opens neither`() {
        val focusAt = FRAME.place(GraphPoint.Centre, VIEW)
        val neighbourAt = FRAME.place(NEIGHBOUR.position, VIEW)
        val between = Offset((focusAt.x + neighbourAt.x) / 2f, focusAt.y)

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
        val PANE = Size(800f, 600f)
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
