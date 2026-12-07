package com.dallay.onyx.graphcanvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dallay.onyx.graphmodel.CHIP_MAX_WIDTH_DP
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphOffset
import com.dallay.onyx.graphmodel.GraphPoint
import com.dallay.onyx.graphmodel.GraphSize
import com.dallay.onyx.graphmodel.GraphViewport
import com.dallay.onyx.graphmodel.HAIRLINE_DP
import com.dallay.onyx.graphmodel.LABEL_INSET_X_DP
import com.dallay.onyx.graphmodel.NODE_RADIUS_DP
import com.dallay.onyx.graphmodel.graphFrame
import com.dallay.onyx.graphmodel.graphMetrics
import com.dallay.onyx.graphmodel.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The seam between Compose's pixels and the model's own values, which is the only place a number
 * could be read wrong.
 *
 * The model's maths is tested in `graphModel`, without a screen. This is the other half: that the
 * renderer hands it the same numbers Compose itself would have used, so a dot is drawn where a click
 * is hit. A density read from the wrong field, or a conversion that dropped a field, would put the
 * drawing against its own hit testing — and a screenshot would not show it.
 */
class ComposeGeometryTest {
    @Test
    fun `a canvas position crosses to the model and back unchanged`() {
        val at = Offset(123.5f, -7.25f)

        assertEquals(GraphOffset(123.5f, -7.25f), at.toGraphOffset())
        assertEquals(at, at.toGraphOffset().toOffset())
        // A size keeps both of its fields, in the order the drawing uses them.
        assertEquals(GraphSize(300f, 200f), Size(300f, 200f).toGraphSize())
    }

    @Test
    fun `the drawing's sizes are the model's dp put through the screen's density`() {
        val density = Density(2f)

        val metrics = graphMetrics(density)

        assertEquals(LABEL_INSET_X_DP * 2f, metrics.labelInsetX)
        assertEquals(HAIRLINE_DP * 2f, metrics.hairline)
        // The same numbers Compose itself computes for the same density, so the two cannot drift.
        with(density) { assertEquals(LABEL_INSET_X_DP.dp.toPx(), metrics.labelInsetX) }
        with(density) { assertEquals(NODE_RADIUS_DP.dp.toPx(), metrics.nodeRadius) }
    }

    @Test
    fun `a fractional density truncates the chip's width limit and never reaches zero`() {
        // 84 dp at 1.5 px per dp: still a box a chip can take, and never less than one pixel.
        assertEquals((CHIP_MAX_WIDTH_DP * 1.5f).toInt(), graphMetrics(Density(1.5f)).chipMaxWidth)
        assertEquals(1, graphMetrics(Density(0.001f)).chipMaxWidth)
    }

    @Test
    fun `a click in Compose pixels lands on the node the model places there`() {
        val density = Density(1f)
        val metrics = graphMetrics(density)
        val frame = graphFrame(Size(800f, 600f).toGraphSize(), metrics)
        val node = GraphNode(
            id = "focus",
            label = "Focus",
            styleKey = "hub",
            position = GraphPoint.Centre,
            focused = true,
        )
        // A press in the middle of the pane, as Compose reports it: the node laid out there is hit.
        val press = frame.place(node.position, GraphViewport()).toOffset()

        assertEquals("focus", hitTest(listOf(node), press.toGraphOffset(), frame, GraphViewport(), metrics)?.id)
    }
}
