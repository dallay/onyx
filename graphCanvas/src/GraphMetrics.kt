package com.dallay.onyx.graphcanvas

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** Room kept on either side of the drawing for a node's label, so no label runs off the pane. */
internal val LABEL_INSET_X_DP = 96.dp

/** Room kept above and below it, for the same reason. */
internal val LABEL_INSET_Y_DP = 44.dp

/** The radius of a neighbour's dot. */
internal val NODE_RADIUS_DP = 7.dp

/** The radius of the focused node's dot: bigger, so the middle of the picture is obvious. */
internal val FOCUS_RADIUS_DP = 11.dp

/** The box a node's label occupies, whatever it says. */
internal val LABEL_WIDTH_DP = 96.dp
internal val LABEL_HEIGHT_DP = 16.dp

/** How far from a node its label starts. */
internal val LABEL_GAP_DP = 6.dp

/** How wide a predicate's text may grow before the rest of it becomes an ellipsis. */
internal val CHIP_MAX_WIDTH_DP = 84.dp

/** The room the words keep inside their chip, so the chip masks a little of the line all round. */
internal val CHIP_PAD_X_DP = 3.dp
internal val CHIP_PAD_Y_DP = 1.dp

/** The space the chip placement keeps between a chip and anything it may not touch. */
internal val CHIP_GAP_DP = 3.dp

/** One device independent pixel: every drawn width is a multiple of it. */
internal val HAIRLINE_DP = 1.dp

/**
 * The drawing's own sizes, in pixels: the one value the maths and the drawing pass share.
 *
 * It is a value rather than a set of reads of [Density] so the pure functions in this module —
 * placement, hit testing, chip layout — can be tested without one.
 */
@Immutable
data class GraphMetrics(
    /** Room kept on either side of the plot for a node's label. */
    val labelInsetX: Float,
    /** Room kept above and below it. */
    val labelInsetY: Float,
    /** The radius of a neighbour's dot. */
    val nodeRadius: Float,
    /** The radius of the focused node's dot. */
    val focusRadius: Float,
    /** The box a label occupies, whatever it says. */
    val labelWidth: Float,
    val labelHeight: Float,
    /** How far from a node its label starts. */
    val labelGap: Float,
    /** How wide a predicate's text may grow before it is ellipsised. */
    val chipMaxWidth: Int,
    /** The room the words keep inside their chip. */
    val chipPadX: Float,
    val chipPadY: Float,
    /** The space chip placement keeps between a chip and anything it may not touch. */
    val chipGap: Float,
    /** One device independent pixel. */
    val hairline: Float,
)

/** The drawing's sizes for the current screen. */
fun graphMetrics(density: Density): GraphMetrics = with(density) {
    GraphMetrics(
        labelInsetX = LABEL_INSET_X_DP.toPx(),
        labelInsetY = LABEL_INSET_Y_DP.toPx(),
        nodeRadius = NODE_RADIUS_DP.toPx(),
        focusRadius = FOCUS_RADIUS_DP.toPx(),
        labelWidth = LABEL_WIDTH_DP.toPx(),
        labelHeight = LABEL_HEIGHT_DP.toPx(),
        labelGap = LABEL_GAP_DP.toPx(),
        chipMaxWidth = CHIP_MAX_WIDTH_DP.toPx().toInt().coerceAtLeast(1),
        chipPadX = CHIP_PAD_X_DP.toPx(),
        chipPadY = CHIP_PAD_Y_DP.toPx(),
        chipGap = CHIP_GAP_DP.toPx(),
        hairline = HAIRLINE_DP.toPx(),
    )
}
