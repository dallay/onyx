package com.dallay.onyx.graphmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The zoom gate in front of the label occupancy grid: below a threshold the names are not drawn at
 * all, and between the threshold and a full zoom they fade instead of popping.
 *
 * Obsidian decides label visibility by zoom alone (`alpha = clamp(log2(scale) + 1 - threshold, 0, 1)`)
 * and does no overlap work at all; we already resolve overlaps, so this is the one half of their rule
 * worth having *in addition* to the grid — the grid then only ever sees names that could be read.
 *
 * The threshold is a `graphModel` constant so the Compose canvas and the SwiftUI one fade the same
 * picture at the same zoom, and the case that matters is the one this test pins first: at
 * [GRAPH_MIN_SCALE] the whole picture is labels-free, whatever would have fitted.
 */
class GraphLabelZoomTest {
    @Test
    fun `names are not drawn at the smallest zoom the view allows`() {
        val scene = GraphScene()
            .plot(NODES, LOOKUP, emptyList(), FRAME, GraphViewport(scale = GRAPH_MIN_SCALE), PANE, METRICS)

        // Both nodes are well inside the pane and would both fit: what stops their names is the
        // zoom, and nothing else.
        assertEquals(listOf(0, 1), scene.nodeIndex.take(scene.nodeCount))
        assertEquals(listOf(false, false), scene.labelVisible.take(scene.nodeCount))
        assertTrue(scene.labelAlpha.take(scene.nodeCount).all { it == 0f })
    }

    @Test
    fun `names are fully drawn at the zoom the layout chose`() {
        val scene = GraphScene()
            .plot(NODES, LOOKUP, emptyList(), FRAME, GraphViewport(), PANE, METRICS)

        assertEquals(listOf(true, true), scene.labelVisible.take(scene.nodeCount))
        assertEquals(listOf(1f, 1f), scene.labelAlpha.take(scene.nodeCount))
    }

    @Test
    fun `a name between the threshold and a full zoom is drawn at a partial alpha`() {
        val scale = (GRAPH_MIN_SCALE + 1f) / 2f

        val scene = GraphScene()
            .plot(NODES, LOOKUP, emptyList(), FRAME, GraphViewport(scale = scale), PANE, METRICS)

        assertEquals(listOf(true, true), scene.labelVisible.take(scene.nodeCount))
        val alpha = scene.labelAlpha[0]
        assertTrue(alpha > 0f && alpha < 1f, "expected a fade at $scale, got $alpha")
        assertEquals(labelZoomAlpha(scale), alpha)
    }

    @Test
    fun `a faded name still keeps its box from being taken twice`() {
        // The gate thins the candidates, it does not replace the grid: two nodes at one place still
        // produce one name, faded or not.
        val twin = NEIGHBOUR.copy(id = "twin", position = FOCUS.position, labelSide = GraphLabelSide.Below)
        val nodes = listOf(FOCUS, twin)

        val scene = GraphScene().plot(
            nodes,
            GraphNodeLookup(nodes),
            emptyList(),
            FRAME,
            GraphViewport(scale = (GRAPH_MIN_SCALE + 1f) / 2f),
            PANE,
            METRICS,
        )

        assertEquals(listOf(true, false), scene.labelVisible.take(scene.nodeCount))
    }

    @Test
    fun `the fade rises with the zoom and stays within the picture's range`() {
        var previous = -1f
        var scale = GRAPH_MIN_SCALE
        while (scale <= GRAPH_MAX_SCALE + 0.001f) {
            val alpha = labelZoomAlpha(scale)
            assertTrue(alpha in 0f..1f, "alpha $alpha is outside 0..1 at scale $scale")
            assertTrue(alpha >= previous, "alpha fell from $previous to $alpha at scale $scale")
            previous = alpha
            scale += 0.05f
        }
        assertEquals(0f, labelZoomAlpha(GRAPH_MIN_SCALE))
        assertEquals(1f, labelZoomAlpha(1f))
        assertEquals(1f, labelZoomAlpha(GRAPH_MAX_SCALE))
    }

    @Test
    fun `a zoom that is not a positive number hides the names rather than drawing nonsense`() {
        assertEquals(0f, labelZoomAlpha(0f))
        assertEquals(0f, labelZoomAlpha(-1f))
        assertEquals(0f, labelZoomAlpha(Float.NaN))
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
