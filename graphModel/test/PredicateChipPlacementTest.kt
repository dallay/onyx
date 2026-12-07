package com.dallay.onyx.graphmodel

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Predicate chip placement: where a relationship's name ends up, and what it may not cover.
 *
 * This is the part of the drawing that broke silently when it was a loop inside a `DrawScope`: a chip
 * that slides one step too far reads as another edge's label, and one that lands on a node hides it.
 * The crowded case is the one that matters — many edges to targets close to the centre — so the
 * fixture below is the real ellipse with eleven predicates.
 */
class PredicateChipPlacementTest {
    @Test
    fun `a chip sits on its own anchor when nothing is in the way`() {
        val chip = chip("focus", "a", "links", anchor = GraphOffset(300f, 200f), direction = GraphOffset(1f, 0f))

        val placements = placePredicateChips(listOf(chip), emptyList(), BOUNDS, step = 20f, gap = 3f)

        assertEquals(listOf(cornerOf(chip)), placements.map { it.topLeft })
    }

    @Test
    fun `a chip nudged off a taken anchor slides along its own line before across it`() {
        val direction = GraphOffset(1f, 0f)
        val first = chip("focus", "a", "links", anchor = GraphOffset(300f, 200f), direction = direction)
        val second = chip("focus", "b", "cites", anchor = GraphOffset(300f, 200f), direction = direction)

        val placements = placePredicateChips(listOf(first, second), emptyList(), BOUNDS, step = 70f, gap = 3f)

        assertEquals(cornerOf(first), placements[0].topLeft)
        val moved = placements[1].topLeft
        assertNotEquals(placements[0].topLeft, moved)
        // Along its own line: the same height as the anchor and one whole step further out — never
        // the single step across that would make the chip name a line it is not on.
        assertEquals(cornerOf(first) + GraphOffset(70f, 0f), moved)
    }

    @Test
    fun `the ladder tries the anchor then along the line then across it`() {
        val chip = chip("focus", "a", "links", anchor = GraphOffset(300f, 200f), direction = GraphOffset(1f, 0f))

        val candidates = predicateChipCandidates(chip, step = 20f)

        assertEquals(cornerOf(chip), candidates[0])
        assertEquals(cornerOf(chip) + GraphOffset(20f, 0f), candidates[1])
        assertEquals(cornerOf(chip) - GraphOffset(20f, 0f), candidates[2])
        // The first step across comes only after both steps along the line.
        assertEquals(cornerOf(chip) + GraphOffset(0f, 20f), candidates[3])
    }

    @Test
    fun `the crowded pane places every predicate inside it clear of the nodes the labels and each other`() {
        val placements = placePredicateChips(CROWDED_CHIPS, CROWDED_OBSTACLES, BOUNDS, step = STEP, gap = GAP)

        assertEquals(CROWDED_CHIPS.size, placements.size)
        placements.forEach { placement ->
            val box = GraphRect(placement.topLeft, placement.chip.size)
            assertTrue(inside(BOUNDS, box), "chip ${placement.chip.text} is cut by the pane: $box")
            CROWDED_OBSTACLES.forEach { obstacle ->
                assertFalse(
                    box.overlaps(obstacle.inflate(GAP)),
                    "chip ${placement.chip.text} covers a node or a label: $box over $obstacle",
                )
            }
        }
        placements.forEachIndexed { index, placement ->
            val box = GraphRect(placement.topLeft, placement.chip.size)
            placements.take(index).forEach { earlier ->
                val other = GraphRect(earlier.topLeft, earlier.chip.size)
                assertFalse(
                    box.overlaps(other.inflate(GAP)),
                    "chips ${placement.chip.text} and ${earlier.chip.text} overlap: $box over $other",
                )
            }
        }
    }

    @Test
    fun `placing stops at the limit the pane can draw and keeps the first chips in edge order`() {
        val limited = placePredicateChips(CROWDED_CHIPS, CROWDED_OBSTACLES, BOUNDS, step = STEP, gap = GAP, limit = 4)

        assertEquals(4, limited.size)
        assertEquals(CROWDED_CHIPS.take(4).map { it.text }, limited.map { it.chip.text })
        // The ones it does place are placed where the unbounded pass puts them: a cap changes how
        // many chips a pane carries, never where one of them sits.
        val all = placePredicateChips(CROWDED_CHIPS, CROWDED_OBSTACLES, BOUNDS, step = STEP, gap = GAP)
        assertEquals(all.take(4).map { it.topLeft }, limited.map { it.topLeft })
    }

    @Test
    fun `only the chips whose own line is on the pane are offered to the placement`() {
        val onPane = chip("focus", "a", "links", anchor = GraphOffset(300f, 200f), direction = GraphOffset(1f, 0f))
        val offPane = chip("focus", "b", "cites", anchor = GraphOffset(4_000f, 200f), direction = GraphOffset(1f, 0f))

        val visible = visiblePredicateChips(listOf(onPane, offPane), BOUNDS)

        assertEquals(listOf(onPane), visible)
    }

    @Test
    fun `the offered chips stop at the pane's own limit this time as well`() {
        val chips = List(GRAPH_CHIP_LIMIT + 10) { index ->
            chip("focus", "n$index", "links", anchor = GraphOffset(300f, 200f), direction = GraphOffset(1f, 0f))
        }

        assertEquals(GRAPH_CHIP_LIMIT, visiblePredicateChips(chips, BOUNDS).size)
        assertEquals(3, visiblePredicateChips(chips, BOUNDS, limit = 3).size)
        assertEquals(emptyList(), visiblePredicateChips(chips, BOUNDS, limit = 0))
    }

    @Test
    fun `the same graph places its chips the same way every time`() {
        val once = placePredicateChips(CROWDED_CHIPS, CROWDED_OBSTACLES, BOUNDS, step = STEP, gap = GAP)
        val twice = placePredicateChips(CROWDED_CHIPS, CROWDED_OBSTACLES, BOUNDS, step = STEP, gap = GAP)

        assertEquals(once.map { it.topLeft }, twice.map { it.topLeft })
    }

    @Test
    fun `a chip whose line was panned clear of the pane is not placed`() {
        val far = chip("focus", "a", "links", anchor = GraphOffset(5_000f, 5_000f), direction = GraphOffset(1f, 0f))

        assertTrue(placePredicateChips(listOf(far), emptyList(), BOUNDS, step = 20f, gap = 3f).isEmpty())
    }

    @Test
    fun `a chip with no free step is clamped into the pane instead of being cut by it`() {
        val chip = chip("focus", "a", "links", anchor = GraphOffset(5f, 5f), direction = GraphOffset(1f, 0f))

        val placements =
            placePredicateChips(listOf(chip), listOf(GraphRect(GraphOffset.Zero, PANE)), BOUNDS, step = 20f, gap = 3f)

        assertEquals(listOf(GraphOffset(BOUNDS.left, BOUNDS.top)), placements.map { it.topLeft })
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
        val BOUNDS = GraphRect(GraphOffset.Zero, PANE).deflate(METRICS.hairline)
        val GAP = METRICS.chipGap
        const val STEP = 8.5f


        /** The ellipse the pane's own layout uses, so the fixture is the picture the pane draws. */
        const val RING_X = 0.36f
        const val RING_Y = 0.30f
        const val NEIGHBOURS = 10

        val FOCUS = GraphNode(
            id = "focus",
            label = "Focus",
            styleKey = "hub",
            position = GraphPoint.Centre,
            labelSide = GraphLabelSide.Below,
            focused = true,
        )

        /** Ten neighbours all round the middle, each labelled on the side that faces away from it. */
        val NEIGHBOUR_NODES = List(NEIGHBOURS) { index ->
            val angle = -PI / 2 + 2 * PI * index / NEIGHBOURS
            val cosine = cos(angle)
            val sine = sin(angle)
            GraphNode(
                id = "n$index",
                label = "Neighbour $index",
                styleKey = "leaf",
                position = GraphPoint((0.5 + RING_X * cosine).toFloat(), (0.5 + RING_Y * sine).toFloat()),
                labelSide = when {
                    sine < -0.5 -> GraphLabelSide.Above
                    sine > 0.5 -> GraphLabelSide.Below
                    cosine >= 0 -> GraphLabelSide.Right
                    else -> GraphLabelSide.Left
                },
            )
        }
        val CROWDED_NODES = listOf(FOCUS) + NEIGHBOUR_NODES

        val CROWDED_OBSTACLES = CROWDED_NODES.flatMap { node ->
            val at = FRAME.place(node.position, GraphViewport())
            listOf(
                GraphRect(center = at, radius = (if (node.focused) 11f else 7f) + GAP),
                titleRect(node, at, PANE, METRICS),
            )
        }

        /** Eleven predicates: one per neighbour, plus one between two neighbours close in angle. */
        val CROWDED_CHIPS = buildList<GraphPredicateChip> {
            NEIGHBOUR_NODES.forEachIndexed { index, node ->
                add(edgeChip("focus", node.id, "predicate number $index", node, width = 70f - index * 3f))
            }
            add(edgeChip("n0", "n1", "a predicate between two of them", NEIGHBOUR_NODES[1], width = 84f))
        }

        /** A chip on the 60% point of the line from the focus to [target], as the pane places it. */
        fun edgeChip(
            source: String,
            target: String,
            text: String,
            targetNode: GraphNode,
            width: Float,
        ): GraphPredicateChip {
            val from = FRAME.place(GraphPoint.Centre, GraphViewport())
            val to = FRAME.place(targetNode.position, GraphViewport())
            val span = to - from
            return GraphPredicateChip(
                sourceId = source,
                targetId = target,
                text = text,
                anchor = from + span * GRAPH_CHIP_POSITION,
                direction = span / span.getDistance(),
                size = GraphSize(width, 15f),
            )
        }

        fun chip(
            source: String,
            target: String,
            text: String,
            anchor: GraphOffset,
            direction: GraphOffset,
        ): GraphPredicateChip = GraphPredicateChip(
            sourceId = source,
            targetId = target,
            text = text,
            anchor = anchor,
            direction = direction,
            size = GraphSize(60f, 14f),
        )

        fun cornerOf(chip: GraphPredicateChip): GraphOffset =
            GraphOffset(chip.anchor.x - chip.size.width / 2f, chip.anchor.y - chip.size.height / 2f)

        fun inside(bounds: GraphRect, box: GraphRect): Boolean =
            box.left >= bounds.left && box.top >= bounds.top &&
                box.right <= bounds.right && box.bottom <= bounds.bottom
    }
}
