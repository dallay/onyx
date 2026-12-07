package com.dallay.onyx.graphcanvas

import androidx.compose.runtime.Immutable

/**
 * A point of the caller's own space: `0..1` on both axes, so a layout is computed once and the
 * canvas only multiplies by the size it has.
 *
 * Positions are inputs to this module, never something it computes: where a node belongs is the
 * caller's business, and this decides only how it is drawn, panned and hit-tested.
 */
@Immutable
data class GraphPoint(val x: Float, val y: Float) {
    companion object {
        /** The middle of the drawing area: what the viewport's zoom is anchored on. */
        val Centre = GraphPoint(0.5f, 0.5f)
    }
}

/**
 * The side of its node a label is drawn on.
 *
 * Labels fan outwards from the middle, so two neighbouring nodes never push their labels into each
 * other — which is what keeps a small picture readable without a collision pass.
 */
enum class GraphLabelSide { Left, Right, Above, Below }

/**
 * One thing the canvas draws, described by what it looks like rather than by what it means.
 *
 * [styleKey] is handed to [GraphStyle.colorOf] for the node's colour and means nothing here; the
 * domain that decides the keys and the palette stays outside. [placeholder] is drawn hollow, is not
 * hit as a target and cannot be activated: a node the caller knows about but has nothing to open.
 */
@Immutable
data class GraphNode(
    val id: String,
    val label: String,
    val styleKey: String,
    val position: GraphPoint,
    val labelSide: GraphLabelSide = GraphLabelSide.Right,
    /** Whether this is the node the picture is centred on: drawn larger, in the focus colour. */
    val focused: Boolean = false,
    /** Whether the node is empty: drawn hollow and not activatable. */
    val placeholder: Boolean = false,
    /** A second line for the hover card — whatever the caller wants to say about the node. */
    val detail: String? = null,
)

/**
 * One directed relationship: [sourceId] points at [targetId], optionally named by [label].
 *
 * Direction is kept because it is drawn — an arrowhead at the target end — and an edge whose two
 * ends are the same node is drawn as a loop above that node.
 */
@Immutable
data class GraphEdge(
    val sourceId: String,
    val targetId: String,
    val label: String? = null,
)
