package com.dallay.onyx.graphmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The viewport: where the picture is, and what a zoom or a pan does to it.
 *
 * These are the numbers the pane used to compute inside a `DrawScope`, where nothing could reach
 * them: a wrong clamp or a wrong ratio is invisible until a user turns the wheel at the edge.
 */
class GraphViewportTest {
    @Test
    fun `a zoom out stops at the bottom of the range`() {
        var viewport = GraphViewport()
        repeat(40) { viewport = viewport.zoomed(1f / GRAPH_ZOOM_STEP) }

        // The ends are written out rather than read from the constants: they are part of the picture
        // staying readable, so a deliberate change to them has to be a deliberate test change.
        assertEquals(1f / 128f, viewport.scale)
        // Further zooms at the limit leave the view exactly where it is, so nothing drifts.
        assertEquals(viewport, viewport.zoomed(1f / GRAPH_ZOOM_STEP))
        assertEquals(
            viewport,
            viewport.zoomedAbout(GraphOffset(120f, 90f), FRAME.centre, 1f / GRAPH_ZOOM_STEP),
        )
    }

    @Test
    fun `a zoom in stops at the top of the range`() {
        var viewport = GraphViewport()
        repeat(40) { viewport = viewport.zoomed(GRAPH_ZOOM_STEP) }

        assertEquals(8f, viewport.scale)
        assertEquals(viewport, viewport.zoomed(GRAPH_ZOOM_STEP))
        assertEquals(viewport, viewport.zoomedAbout(GraphOffset(120f, 90f), FRAME.centre, GRAPH_ZOOM_STEP))
    }

    @Test
    fun `a zoom about the pointer keeps the point under it still`() {
        val point = GraphPoint(0.86f, 0.5f)
        val viewport = GraphViewport()
        val pivot = FRAME.place(point, viewport)

        val zoomed = viewport.zoomedAbout(pivot, FRAME.centre, GRAPH_ZOOM_STEP)

        assertTrue(zoomed.scale > viewport.scale)
        assertEquals(pivot.x, FRAME.place(point, zoomed).x, 0.001f)
        assertEquals(pivot.y, FRAME.place(point, zoomed).y, 0.001f)
    }

    @Test
    fun `a zoom about the middle keeps the focused node where it is`() {
        val viewport = GraphViewport().zoomed(GRAPH_ZOOM_STEP)
        val before = FRAME.place(GraphPoint.Centre, viewport)
        val after = FRAME.place(GraphPoint.Centre, viewport.zoomedAbout(FRAME.centre, FRAME.centre, GRAPH_ZOOM_STEP))

        assertEquals(FRAME.centre, before)
        assertEquals(before, after)
    }

    @Test
    fun `a pan that would leave the content off screen moves it there and reset restores the framing`() {
        val framed = GraphViewport()
        val panned = framed.pannedBy(GraphOffset(PANE.width * 2f, -PANE.height * 2f))

        assertTrue(panned.isMoved)
        val at = FRAME.place(GraphPoint.Centre, panned)
        assertTrue(at.x > PANE.width)
        assertTrue(at.y < 0f)
        // The picture is off the pane, so a click where the focused node used to be hits nothing.
        assertNull(hitTest(NODES, FRAME.place(GraphPoint.Centre, framed), FRAME, panned, METRICS))

        assertFalse(GraphViewport().isMoved)
        assertEquals(FRAME.place(GraphPoint.Centre, framed), FRAME.place(GraphPoint.Centre, GraphViewport()))
    }

    @Test
    fun `the plot keeps at most a third of the pane as a margin either side`() {
        // Narrower than the labels' room needs: both insets are capped at a third of the pane.
        val tiny = graphFrame(GraphSize(100f, 100f), METRICS)

        assertEquals(30f, tiny.plot.left, 0.001f)
        assertEquals(30f, tiny.plot.top, 0.001f)
        assertEquals(40f, tiny.plot.width, 0.001f)
        assertEquals(40f, tiny.plot.height, 0.001f)
        assertEquals(GraphOffset(50f, 50f), tiny.centre)

        // Wide enough for the inset on the vertical axis only: that axis keeps its own room.
        val narrow = graphFrame(GraphSize(240f, 180f), METRICS)

        assertEquals(240f * 0.3f, narrow.plot.left, 0.001f)
        assertEquals(44f, narrow.plot.top, 0.001f)
        assertEquals(240f - 2f * 240f * 0.3f, narrow.plot.width, 0.001f)
        assertEquals(180f - 2f * 44f, narrow.plot.height, 0.001f)
        assertEquals(GraphOffset(120f, 90f), narrow.centre)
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
        val NODES = listOf(
            GraphNode(
                id = "focus",
                label = "Focus",
                styleKey = "hub",
                position = GraphPoint.Centre,
                labelSide = GraphLabelSide.Below,
                focused = true,
            ),
        )
    }
}
