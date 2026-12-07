package com.dallay.onyx.graphmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The chip half of the predicate plan: which edges get a chip at all, where on their line it starts,
 * and what the plan hands back to the drawing.
 *
 * This is the half a platform cannot do itself — the words are measured by a `TextMeasurer` on
 * Compose and a `UIFont` on iOS, so the plan asks for the box and does nothing else with the type.
 * That is exactly why it is tested with a box in place of a font: the rule under test is the one the
 * two hosts share, and a chip that starts somewhere else would be a picture that differs between
 * them.
 */
class PredicateChipPlanTest {
    @Test
    fun `a relationship with itself and an edge with no words get no chip`() {
        val nodes = listOf(focus, next)
        val plan = plan(
            nodes = nodes,
            edges = listOf(
                GraphEdge("focus", "focus", "SELF"),
                GraphEdge("focus", "next", null),
                GraphEdge("focus", "next", "   "),
                GraphEdge("focus", "next", "LINKS"),
            ),
        )

        assertEquals(listOf("LINKS"), plan.chips.map { it.chip.text })
    }

    @Test
    fun `a chip starts at its own point of the line and keeps the edge order`() {
        val viewport = GraphViewport(scale = 1f, offset = GraphOffset(0f, 0f))
        val plan = plan(
            nodes = listOf(focus, next),
            edges = listOf(
                GraphEdge("focus", "next", "LINKS"),
                GraphEdge("next", "focus", "CITES"),
            ),
            viewport = viewport,
        )

        assertEquals(viewport, plan.viewport, "the plan carries the viewport it was made for")
        assertEquals(listOf("LINKS", "CITES"), plan.chips.map { it.chip.text })

        val from = FRAME.place(focus.position, viewport)
        val to = FRAME.place(next.position, viewport)
        val span = to - from
        val anchor = from + span * GRAPH_CHIP_POSITION
        val first = plan.chips[0].chip
        assertEquals(anchor, first.anchor, "the chip starts where the drawing puts the edge's label")
        assertEquals(span / span.getDistance(), first.direction)
        assertEquals(WORDS, first.size, "the box is the one the platform measured")
        assertEquals("focus", first.sourceId)
        assertEquals("next", first.targetId)
    }

    @Test
    fun `a chip whose line is out of the pane is not measured at all`() {
        var measured = 0
        val plan = planPredicateChips(
            nodes = listOf(focus, next),
            lookup = GraphNodeLookup(listOf(focus, next)),
            edges = listOf(GraphEdge("focus", "next", "LINKS")),
            frame = FRAME,
            // A pane's width of pan separates the line from the pane the plan is made for.
            viewport = GraphViewport(scale = 1f, offset = GraphOffset(PANE.width * 4f, 0f)),
            pane = PANE,
            metrics = METRICS,
            scratch = GraphScene(),
            measure = { text ->
                measured += 1
                WORDS
            },
        )

        assertEquals(emptyList(), plan.chips)
        assertEquals(0, measured, "the measurement is the expensive part, so it comes last")
    }

    @Test
    fun `every chip is placed inside the pane and clear of the nodes`() {
        val nodes = listOf(focus, next, third)
        val plan = plan(
            nodes = nodes,
            edges = listOf(
                GraphEdge("focus", "next", "LINKS"),
                GraphEdge("third", "focus", "MENTIONS"),
            ),
        )

        val bounds = GraphRect(GraphOffset(0f, 0f), PANE).deflate(METRICS.hairline)
        assertEquals(2, plan.chips.size)
        for (placement in plan.chips) {
            val box = GraphRect(placement.topLeft, placement.chip.size)
            assertTrue(bounds.contains(placement.topLeft), "chip ${placement.chip.text} is cut by the pane")
            assertTrue(bounds.contains(GraphOffset(box.right, box.bottom)), "chip ${placement.chip.text} overflows")
            for (node in nodes) {
                val dot = GraphRect(FRAME.place(node.position, VIEWPORT), METRICS.nodeRadius)
                assertTrue(
                    !box.overlaps(dot.inflate(METRICS.chipGap)),
                    "chip ${placement.chip.text} covers the node ${node.id}: $box over $dot",
                )
            }
        }
    }

    private fun plan(
        nodes: List<GraphNode>,
        edges: List<GraphEdge>,
        viewport: GraphViewport = VIEWPORT,
    ): GraphChipPlan = planPredicateChips(
        nodes = nodes,
        lookup = GraphNodeLookup(nodes),
        edges = edges,
        frame = FRAME,
        viewport = viewport,
        pane = PANE,
        metrics = METRICS,
        scratch = GraphScene(),
        measure = { WORDS },
    )

    private companion object {
        val PANE = GraphSize(width = 800f, height = 600f)
        val METRICS = graphMetrics(1f)
        val FRAME = graphFrame(PANE, METRICS)
        val VIEWPORT = GraphViewport(scale = 1f, offset = GraphOffset(0f, 0f))

        /** What a platform's measurement would answer: a box, and nothing about the type. */
        val WORDS = GraphSize(width = 42f, height = 14f)

        val focus = GraphNode(
            id = "focus",
            label = "Focus",
            styleKey = "Note",
            position = GraphPoint(0.5f, 0.5f),
            focused = true,
        )
        val next = GraphNode(
            id = "next",
            label = "Next",
            styleKey = "Note",
            position = GraphPoint(0.5f, 0.15f),
        )
        val third = GraphNode(
            id = "third",
            label = "Third",
            styleKey = "Project",
            position = GraphPoint(0.85f, 0.5f),
        )
    }
}
