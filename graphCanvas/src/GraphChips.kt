package com.dallay.onyx.graphcanvas

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import com.dallay.onyx.graphmodel.GRAPH_CHIP_LIMIT
import com.dallay.onyx.graphmodel.GraphEdge
import com.dallay.onyx.graphmodel.GraphFrame
import com.dallay.onyx.graphmodel.GraphMetrics
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphNodeLookup
import com.dallay.onyx.graphmodel.GraphOffset
import com.dallay.onyx.graphmodel.GraphPredicatePlacement
import com.dallay.onyx.graphmodel.GraphScene
import com.dallay.onyx.graphmodel.GraphSize
import com.dallay.onyx.graphmodel.GraphViewport
import com.dallay.onyx.graphmodel.planPredicateChips as sharedChipPlan

/** The corner of a predicate chip: a rectangle with the corners taken off, never a pill. */
private val CHIP_CORNER = 2.dp

/** A chip that was placed, with the words it draws measured once for it. */
internal class PlacedChip(val placement: GraphPredicatePlacement, val layout: TextLayoutResult)

/**
 * The predicate chips of one rest position, and the viewport they were placed for.
 *
 * Two things make this a plan rather than a per-frame computation. A chip is expensive — measured,
 * pushed clear of every node, every label and every other chip — so it is placed only when the view
 * comes to rest, never on the frame path; and the placement is only valid for the viewport it was
 * made for, so the plan carries that viewport and the drawing decides whether it may use it. A pan
 * moves the whole picture, so a plan made a moment ago still holds if the view only slid; a zoom does
 * not, and the chips wait out the zoom instead of being drawn in the wrong places.
 */
internal class ChipPlan(val viewport: GraphViewport, val chips: List<PlacedChip>)

/**
 * Places the predicate chips a [viewport] of the picture shows, and measures the words of each.
 *
 * The placement is the shared model's (`planPredicateChips`): which edges are candidates, where a
 * chip starts on its line, what it may not cover and the corner it is given are all
 * `graphModel`'s, so a SwiftUI host runs the same code. What is left here is the one thing Compose
 * has and Kotlin cannot: a `TextMeasurer` that turns a predicate into laid-out words and the box
 * they need. Each predicate is measured once per plan, and the layouts are kept for the drawing.
 *
 * [scratch] is the scene this fills to find what is visible; it is the caller's, so a plan does not
 * allocate a picture, and it must not be the scene the drawing is reading.
 */
internal fun planPredicateChips(
    nodes: List<GraphNode>,
    lookup: GraphNodeLookup,
    edges: List<GraphEdge>,
    frame: GraphFrame,
    viewport: GraphViewport,
    pane: GraphSize,
    metrics: GraphMetrics,
    style: GraphStyle,
    measurer: TextMeasurer,
    scratch: GraphScene,
): ChipPlan {
    val texts = HashMap<String, PredicateText>(GRAPH_CHIP_LIMIT)
    val plan = sharedChipPlan(
        nodes = nodes,
        lookup = lookup,
        edges = edges,
        frame = frame,
        viewport = viewport,
        pane = pane,
        metrics = metrics,
        scratch = scratch,
        // The measurement is what a chip costs, so it is taken once per predicate and kept: the
        // chip is drawn from these words, not from a second measurement.
        measure = { text -> texts.getOrPut(text) { predicateText(text, style, metrics, measurer) }.size },
    )
    val chips = ArrayList<PlacedChip>(plan.chips.size)
    for (index in plan.chips.indices) {
        val placement = plan.chips[index]
        val words = texts[placement.chip.text] ?: continue
        chips += PlacedChip(placement, words.layout)
    }
    return ChipPlan(plan.viewport, chips)
}

/**
 * Draws [plan] under [viewport]: every chip where it was placed, slid by however far the view has
 * moved since.
 *
 * A plan made at another viewport is still right when the view only slid — the whole picture moved,
 * so the chips moved with it — and wrong when the view zoomed, so a zoom shows no chips until it
 * comes to rest. That is the one honest compromise culling cannot make: a chip's box, and the words
 * in it, are laid out at one size.
 */
internal fun DrawScope.drawChips(
    plan: ChipPlan?,
    viewport: GraphViewport,
    pane: GraphSize,
    style: GraphStyle,
    hoveredId: String?,
    metrics: GraphMetrics,
) {
    if (plan == null || plan.chips.isEmpty()) return
    if (plan.viewport.scale != viewport.scale) return
    val shiftX = viewport.offset.x - plan.viewport.offset.x
    val shiftY = viewport.offset.y - plan.viewport.offset.y
    val corner = CornerRadius(CHIP_CORNER.toPx())
    for (index in plan.chips.indices) {
        val chip = plan.chips[index]
        val left = chip.placement.topLeft.x + shiftX
        val top = chip.placement.topLeft.y + shiftY
        val width = chip.placement.chip.size.width
        val height = chip.placement.chip.size.height
        if (left > pane.width || top > pane.height || left + width < 0f || top + height < 0f) continue
        drawRoundRect(
            color = style.background,
            topLeft = Offset(left, top),
            size = Size(width, height),
            cornerRadius = corner,
        )
        val raised = hoveredId != null &&
            (chip.placement.chip.sourceId == hoveredId || chip.placement.chip.targetId == hoveredId)
        drawText(
            textLayoutResult = chip.layout,
            color = if (raised) style.chipTextRaised else style.chipText,
            topLeft = Offset(left + metrics.chipPadX, top + (height - chip.layout.size.height) / 2f),
        )
    }
}

/**
 * The whole predicate under [point], if a chip is there: what a resting pointer is offered when a
 * chip has been shortened by the pane's own width.
 */
internal fun chipTextAt(plan: ChipPlan?, viewport: GraphViewport, point: GraphOffset): String? {
    if (plan == null || plan.chips.isEmpty()) return null
    if (plan.viewport.scale != viewport.scale) return null
    val shiftX = viewport.offset.x - plan.viewport.offset.x
    val shiftY = viewport.offset.y - plan.viewport.offset.y
    for (index in plan.chips.indices) {
        val chip = plan.chips[index]
        val left = chip.placement.topLeft.x + shiftX
        val top = chip.placement.topLeft.y + shiftY
        if (point.x < left || point.x >= left + chip.placement.chip.size.width) continue
        if (point.y < top || point.y >= top + chip.placement.chip.size.height) continue
        return chip.placement.chip.text
    }
    return null
}
