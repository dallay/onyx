package com.dallay.onyx.graphcanvas

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/** Where along an edge its chip starts, so the chip clears the node the edge leaves. */
const val GRAPH_CHIP_POSITION: Float = 0.60f

/** How many steps a chip may be nudged off its own line before it is clamped into the pane. */
const val GRAPH_CHIP_STEPS: Int = 12

/** One predicate waiting for a place on the pane: its words, its line and the box its text needs. */
@Immutable
data class GraphPredicateChip(
    /** The ids of the edge it names, so the drawing can raise it with its node. */
    val sourceId: String,
    val targetId: String,
    val text: String,
    /** The point on the edge the chip starts at, before it is nudged clear of anything. */
    val anchor: Offset,
    /** The direction the edge runs, as a unit vector. */
    val direction: Offset,
    val size: Size,
)

/** A chip with the corner it was given: flat, clear of everything, and inside the pane. */
@Immutable
data class GraphPredicatePlacement(val chip: GraphPredicateChip, val topLeft: Offset)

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
): List<Offset> {
    val across = Offset(-chip.direction.y, chip.direction.x)
    val corners = ArrayList<Offset>(1 + steps * 8)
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
 * Places every predicate chip flat — never rotated — so each one reads left to right.
 *
 * A chip starts on the point of its own edge and is nudged in whole steps when that point is taken;
 * see [predicateChipCandidates] for the order of the steps. Chips are placed in edge order, so the
 * same graph always places them the same way, and never overlap each other, an [obstacles] box
 * (every node and every label) or the edge of [bounds]. A chip that finds no free step is clamped
 * into the pane instead of being cut by it, and an anchor panned a whole chip clear of the pane is
 * not labelled at all: there is no line on screen to name. [gap] is the clearance kept everywhere,
 * and [step] the distance of one nudge.
 */
fun placePredicateChips(
    chips: List<GraphPredicateChip>,
    obstacles: List<Rect>,
    bounds: Rect,
    step: Float,
    gap: Float,
): List<GraphPredicatePlacement> {
    if (chips.isEmpty()) return emptyList()
    val taken = ArrayList<Rect>(obstacles.size + chips.size).apply { addAll(obstacles) }
    val placements = ArrayList<GraphPredicatePlacement>(chips.size)
    chips.forEach { chip ->
        // A chip whose anchor is a whole chip clear of the pane has no line on screen to name; one
        // that is only just outside still hugs its edge, nudged in rather than cut off.
        if (!bounds.inflate(maxOf(chip.size.width, chip.size.height)).contains(chip.anchor)) {
            return@forEach
        }
        val topLeft = predicateChipCandidates(chip, step).firstOrNull { corner ->
            val box = Rect(corner, chip.size)
            inside(bounds, box) && taken.none { other -> other.overlaps(box.inflate(gap)) }
        } ?: clampIntoPane(chip, bounds)
        taken += Rect(topLeft, chip.size)
        placements += GraphPredicatePlacement(chip, topLeft)
    }
    return placements
}

/** The corner a chip of [chip]'s size takes when its middle is at [centre]. */
private fun cornerOf(chip: GraphPredicateChip, centre: Offset): Offset =
    Offset(centre.x - chip.size.width / 2f, centre.y - chip.size.height / 2f)

/** Whether [box] lies wholly inside [bounds] — the pane, which a chip may not be cut by. */
private fun inside(bounds: Rect, box: Rect): Boolean =
    box.left >= bounds.left && box.top >= bounds.top &&
        box.right <= bounds.right && box.bottom <= bounds.bottom

/** [chip] moved the least it can be and still lie inside [bounds]. */
private fun clampIntoPane(chip: GraphPredicateChip, bounds: Rect): Offset {
    val base = cornerOf(chip, chip.anchor)
    return Offset(
        base.x.coerceIn(bounds.left, (bounds.right - chip.size.width).coerceAtLeast(bounds.left)),
        base.y.coerceIn(bounds.top, (bounds.bottom - chip.size.height).coerceAtLeast(bounds.top)),
    )
}
