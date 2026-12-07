package com.dallay.onyx.graphmodel

import kotlin.math.floor
import kotlin.math.max

/** Where along an edge its chip starts, so the chip clears the node the edge leaves. */
const val GRAPH_CHIP_POSITION: Float = 0.60f

/** How many steps a chip may be nudged off its own line before it is clamped into the pane. */
const val GRAPH_CHIP_STEPS: Int = 12

/**
 * How many predicate chips one picture may carry.
 *
 * A chip is the one part of the drawing that costs more than a draw call: each one is measured,
 * placed clear of every node, every label and every other chip, and drawn with a box of its own. Past
 * a few dozen on one pane they also stop being readable — the layout starts sliding them far from the
 * lines they name, and the words win the pane instead of the picture. So the count is capped, the set
 * is chosen in edge order (the same picture always keeps the same chips), and the rest of the
 * predicates are simply not drawn: a name that cannot be read on its line was never the point.
 */
const val GRAPH_CHIP_LIMIT: Int = 36

/** One predicate waiting for a place on the pane: its words, its line and the box its text needs. */
data class GraphPredicateChip(
    /** The ids of the edge it names, so the drawing can raise it with its node. */
    val sourceId: String,
    val targetId: String,
    val text: String,
    /** The point on the edge the chip starts at, before it is nudged clear of anything. */
    val anchor: GraphOffset,
    /** The direction the edge runs, as a unit vector. */
    val direction: GraphOffset,
    val size: GraphSize,
)

/** A chip with the corner it was given: flat, clear of everything, and inside the pane. */
data class GraphPredicatePlacement(val chip: GraphPredicateChip, val topLeft: GraphOffset)

/**
 * Every corner a chip tries, in the order it tries them: its own anchor first, then the rings around
 * it nearest first.
 *
 * Within one ring the chip slides **along its own line** before it moves across it — a label that
 * stays on the line it names still reads as that line's, while a nudge across is what separates two
 * edges that leave the centre close in angle — and only then does it combine the two. This order is
 * the whole subtlety of the layout, so it is a function of its own rather than a loop buried in the
 * placement.
 */
fun predicateChipCandidates(
    chip: GraphPredicateChip,
    step: Float,
    steps: Int = GRAPH_CHIP_STEPS,
): List<GraphOffset> {
    val across = GraphOffset(-chip.direction.y, chip.direction.x)
    val corners = ArrayList<GraphOffset>(1 + steps * 8)
    corners += cornerOf(chip, chip.anchor)
    for (ring in 1..steps) {
        val reach = ring * step
        val ways = listOf(
            chip.anchor + chip.direction * reach,
            chip.anchor - chip.direction * reach,
            chip.anchor + across * reach,
            chip.anchor - across * reach,
            chip.anchor + across * reach + chip.direction * reach,
            chip.anchor + across * reach - chip.direction * reach,
            chip.anchor - across * reach + chip.direction * reach,
            chip.anchor - across * reach - chip.direction * reach,
        )
        ways.forEach { centre -> corners += cornerOf(chip, centre) }
    }
    return corners
}

/**
 * The chips a pane of [bounds] may draw: those whose own line is on screen, in edge order, at most
 * [limit] of them.
 *
 * The order is the caller's edge order, so the same picture keeps the same chips and the crumb of
 * predicates that is left undrawn changes only when the view does — never between two frames of the
 * same view. A chip whose anchor is a whole chip clear of the pane names a line nobody can see; it
 * is dropped here rather than placed and clamped, so the cap is spent on predicates that are visible.
 */
fun visiblePredicateChips(
    chips: List<GraphPredicateChip>,
    bounds: GraphRect,
    limit: Int = GRAPH_CHIP_LIMIT,
): List<GraphPredicateChip> {
    if (limit <= 0) return emptyList()
    val kept = ArrayList<GraphPredicateChip>(minOf(limit, chips.size))
    for (index in chips.indices) {
        if (kept.size >= limit) break
        val chip = chips[index]
        if (!bounds.inflate(max(chip.size.width, chip.size.height)).contains(chip.anchor)) continue
        kept += chip
    }
    return kept
}

/**
 * The boxes of one pane binned into a grid, so a chip asks only about the pieces of the pane its own
 * box lands on.
 *
 * This is what makes the placement affordable: the layout compares every candidate corner of every
 * chip against every node, every label and every chip already placed, which at fifteen thousand nodes
 * is a quarter of a billion comparisons for one pane. Binned by [cellSize], a candidate reads the two
 * or three cells it covers and their few boxes, and the whole placement is linear in the boxes and in
 * the chips. The bin is a plain index, not a heuristic: [anyOverlaps] answers exactly what a walk of
 * every box answers, so the placement is the same one the slow version produced.
 *
 * Only the panes of one picture are indexed at a time — a bin is filled, asked about, and dropped —
 * so it holds no state a caller has to keep in step.
 */
class GraphRectIndex(private val cellSize: Float) {
    private val cells = HashMap<Long, MutableList<GraphRect>>(64)

    init {
        require(cellSize > 0f) { "a bin cell must have a size, not $cellSize" }
    }

    /** Empties the bin. The cell lists are dropped with it: a bin lives for one placement. */
    fun clear() {
        cells.clear()
    }

    /** Records that [box] is taken. */
    fun insert(box: GraphRect) {
        val firstX = cellOf(box.left)
        val lastX = cellOf(box.right)
        val firstY = cellOf(box.top)
        val lastY = cellOf(box.bottom)
        for (cellX in firstX..lastX) {
            for (cellY in firstY..lastY) {
                val key = keyOf(cellX, cellY)
                val bucket = cells[key]
                if (bucket == null) cells[key] = arrayListOf(box) else bucket.add(box)
            }
        }
    }

    /** Whether any box recorded in this bin overlaps [box]; a touching edge does not count, as ever. */
    fun anyOverlaps(box: GraphRect): Boolean = anyOverlaps(box.left, box.top, box.right, box.bottom)

    /**
     * [anyOverlaps] over four edges rather than a box, so the placement's hottest question does not
     * allocate an object per candidate corner it asks about.
     */
    fun anyOverlaps(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        val firstX = cellOf(left)
        val lastX = cellOf(right)
        val firstY = cellOf(top)
        val lastY = cellOf(bottom)
        for (cellX in firstX..lastX) {
            for (cellY in firstY..lastY) {
                val bucket = cells[keyOf(cellX, cellY)] ?: continue
                for (index in bucket.indices) {
                    val other = bucket[index]
                    if (right <= other.left || other.right <= left) continue
                    if (bottom <= other.top || other.bottom <= top) continue
                    return true
                }
            }
        }
        return false
    }

    private fun cellOf(coordinate: Float): Int = floor(coordinate / cellSize).toInt()

    private fun keyOf(cellX: Int, cellY: Int): Long =
        (cellX.toLong() shl 32) or (cellY.toLong() and 0xffff_ffffL)
}

/**
 * Places every predicate chip flat — never rotated — so each one reads left to right.
 *
 * A chip starts on the point of its own edge and is nudged in whole steps when that point is taken;
 * see [predicateChipCandidates] for the order of the steps. Chips are placed in edge order, so the
 * same graph always places them the same way, and never overlap each other, an [obstacles] box
 * (every node and every label) or the edge of [bounds]. A chip that finds no free step is clamped
 * into the pane instead of being cut by it, and an anchor panned a whole chip clear of the pane is
 * not labelled at all: there is no line on screen to name. [gap] is the clearance kept everywhere,
 * and [step] the distance of one nudge.
 *
 * [limit] stops the placement after that many chips. A caller that draws on a canvas passes
 * [GRAPH_CHIP_LIMIT] — the pane keeps the first chips of its own edge order and no more — while a
 * caller that wants the whole picture placed, as the scale benchmark does, leaves it unbounded.
 *
 * The obstacles are binned rather than walked. Every candidate corner of every chip used to be
 * compared against every box, which is quadratic in the picture and was the single most expensive
 * thing the renderer did — twenty seconds of a frame at fifteen thousand nodes. [GraphRectIndex]
 * answers the same question out of a few cells, so the answer is identical and the cost is not.
 */
fun placePredicateChips(
    chips: List<GraphPredicateChip>,
    obstacles: List<GraphRect>,
    bounds: GraphRect,
    step: Float,
    gap: Float,
    limit: Int = Int.MAX_VALUE,
): List<GraphPredicatePlacement> {
    if (chips.isEmpty() || limit <= 0) return emptyList()
    // One cell at least as wide as the widest chip keeps every chip in at most four cells, so a
    // candidate reads at most four. The cell is capped at a sixth of the pane so one outsized box —
    // a caller may put anything among the obstacles — cannot collapse the bin into a single cell.
    var widest = step * 2f
    for (index in chips.indices) {
        val size = chips[index].size
        widest = maxOf(widest, size.width, size.height)
    }
    val cell = minOf(widest, maxOf(bounds.width, bounds.height) / 6f).coerceAtLeast(step)
    val bin = GraphRectIndex(cell)
    for (index in obstacles.indices) bin.insert(obstacles[index])
    val placements = ArrayList<GraphPredicatePlacement>(minOf(chips.size, limit))
    for (index in chips.indices) {
        if (placements.size >= limit) break
        val chip = chips[index]
        // A chip whose anchor is a whole chip clear of the pane has no line on screen to name; one
        // that is only just outside still hugs its edge, nudged in rather than cut off.
        if (!bounds.inflate(maxOf(chip.size.width, chip.size.height)).contains(chip.anchor)) continue
        val width = chip.size.width
        val height = chip.size.height
        val topLeft = predicateChipCandidates(chip, step).firstOrNull { corner ->
            corner.x >= bounds.left && corner.y >= bounds.top &&
                corner.x + width <= bounds.right && corner.y + height <= bounds.bottom &&
                !bin.anyOverlaps(
                    left = corner.x - gap,
                    top = corner.y - gap,
                    right = corner.x + width + gap,
                    bottom = corner.y + height + gap,
                )
        } ?: clampIntoPane(chip, bounds)
        bin.insert(GraphRect(topLeft, chip.size))
        placements += GraphPredicatePlacement(chip, topLeft)
    }
    return placements
}

/** The corner a chip of [chip]'s size takes when its middle is at [centre]. */
private fun cornerOf(chip: GraphPredicateChip, centre: GraphOffset): GraphOffset =
    GraphOffset(centre.x - chip.size.width / 2f, centre.y - chip.size.height / 2f)

/** [chip] moved the least it can be and still lie inside [bounds]. */
private fun clampIntoPane(chip: GraphPredicateChip, bounds: GraphRect): GraphOffset {
    val base = cornerOf(chip, chip.anchor)
    return GraphOffset(
        base.x.coerceIn(bounds.left, (bounds.right - chip.size.width).coerceAtLeast(bounds.left)),
        base.y.coerceIn(bounds.top, (bounds.bottom - chip.size.height).coerceAtLeast(bounds.top)),
    )
}
