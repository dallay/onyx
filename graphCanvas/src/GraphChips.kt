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
import com.dallay.onyx.graphmodel.GRAPH_CHIP_POSITION
import com.dallay.onyx.graphmodel.GraphEdge
import com.dallay.onyx.graphmodel.GraphFrame
import com.dallay.onyx.graphmodel.GraphMetrics
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphNodeLookup
import com.dallay.onyx.graphmodel.GraphOffset
import com.dallay.onyx.graphmodel.GraphPredicateChip
import com.dallay.onyx.graphmodel.GraphPredicatePlacement
import com.dallay.onyx.graphmodel.GraphRect
import com.dallay.onyx.graphmodel.GraphScene
import com.dallay.onyx.graphmodel.GraphSize
import com.dallay.onyx.graphmodel.GraphViewport
import com.dallay.onyx.graphmodel.placePredicateChips
import com.dallay.onyx.graphmodel.visiblePredicateChips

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
internal class GraphChipPlan(val viewport: GraphViewport, val chips: List<PlacedChip>)

/**
 * Places the predicate chips a [viewport] of the picture shows, and measures the words of each.
 *
 * Called when the view comes to rest, on the composition thread and off the frame path. Only the
 * chips of visible edges are built at all — an edge panned out of the pane has no line to name — and
 * at most [GRAPH_CHIP_LIMIT] of them, so what this costs does not grow with the size of the picture.
 * The obstacles are the visible nodes and their labels: a chip may not cover a dot or a name that is
 * not on screen in the first place.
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
): GraphChipPlan {
    scratch.plot(nodes, lookup, edges, frame, viewport, pane, metrics)

    val obstacles = ArrayList<GraphRect>(scratch.nodeCount * 2)
    for (slot in 0 until scratch.nodeCount) {
        val x = scratch.nodeX[slot]
        val y = scratch.nodeY[slot]
        obstacles += GraphRect(center = GraphOffset(x, y), radius = scratch.nodeRadius[slot] + metrics.chipGap)
        // A name that is not drawn is not in the way: the placement reserves the space of the labels
        // the pane actually shows, not of the ones it would have shown on an empty one.
        if (!scratch.labelVisible[slot]) continue
        obstacles += GraphRect(
            GraphOffset(scratch.labelLeft[slot], scratch.labelTop[slot]),
            GraphSize(metrics.labelWidth, metrics.labelHeight),
        )
    }
    val bounds = GraphRect(GraphOffset.Zero, pane).deflate(metrics.hairline)

    // An edge's chip starts at the same point of its line the drawing uses, and only an edge whose
    // chip would land on the pane is worth the measurement.
    val candidates = ArrayList<GraphPredicateChip>(GRAPH_CHIP_LIMIT)
    val texts = HashMap<GraphPredicateChip, TextLayoutResult>(GRAPH_CHIP_LIMIT)
    for (index in edges.indices) {
        if (candidates.size >= GRAPH_CHIP_LIMIT) break
        val edge = edges[index]
        // An edge from a node to itself is a loop above it; there is no line to write on.
        if (edge.sourceId == edge.targetId) continue
        val text = edge.label?.takeIf { it.isNotBlank() } ?: continue
        val fromIndex = lookup.indexOf(edge.sourceId)
        val toIndex = lookup.indexOf(edge.targetId)
        if (fromIndex < 0 || toIndex < 0) continue
        val from = frame.place(nodes[fromIndex].position, viewport)
        val span = frame.place(nodes[toIndex].position, viewport) - from
        val length = span.getDistance()
        if (length <= 0f) continue
        val anchor = from + span * GRAPH_CHIP_POSITION
        // The measurement is the expensive part of a chip, so an edge whose anchor is clear of the
        // pane is dropped before it, not after it.
        if (!bounds.inflate(metrics.chipMaxWidth.toFloat() + metrics.chipPadX * 2f).contains(anchor)) continue
        val words = predicateText(text, style, metrics, measurer)
        val chip = GraphPredicateChip(
            sourceId = edge.sourceId,
            targetId = edge.targetId,
            text = text,
            anchor = anchor,
            direction = span / length,
            size = words.size,
        )
        candidates += chip
        texts[chip] = words.layout
    }

    val visible = visiblePredicateChips(candidates, bounds)
    val tallest = visible.maxOfOrNull { it.size.height } ?: 0f
    val placements = placePredicateChips(
        chips = visible,
        obstacles = obstacles,
        bounds = bounds,
        // Half a chip apart, so a chip slides into a gap narrower than a whole chip — the usual
        // case between the centre node and a neighbour close to it — instead of being thrown a
        // full chip off its line.
        step = (tallest + metrics.chipGap) / 2f,
        gap = metrics.chipGap,
        limit = GRAPH_CHIP_LIMIT,
    )
    val chips = ArrayList<PlacedChip>(placements.size)
    for (index in placements.indices) {
        val placement = placements[index]
        val layout = texts[placement.chip] ?: continue
        chips += PlacedChip(placement, layout)
    }
    return GraphChipPlan(viewport, chips)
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
    plan: GraphChipPlan?,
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
internal fun chipTextAt(plan: GraphChipPlan?, viewport: GraphViewport, point: GraphOffset): String? {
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
