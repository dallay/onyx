package com.dallay.onyx.graphmodel

import kotlin.math.sqrt

/** Room kept on either side of the drawing for a node's label, so no label runs off the pane. */
const val LABEL_INSET_X_DP: Float = 96f

/** Room kept above and below it, for the same reason. */
const val LABEL_INSET_Y_DP: Float = 44f

/** The radius of a neighbour's dot. */
const val NODE_RADIUS_DP: Float = 7f

/** The radius of the focused node's dot: bigger, so the middle of the picture is obvious. */
const val FOCUS_RADIUS_DP: Float = 11f

/** The box a node's label occupies, whatever it says. */
const val LABEL_WIDTH_DP: Float = 96f
const val LABEL_HEIGHT_DP: Float = 16f

/** How far from a node its label starts. */
const val LABEL_GAP_DP: Float = 6f

/** How wide a predicate's text may grow before the rest of it becomes an ellipsis. */
const val CHIP_MAX_WIDTH_DP: Float = 84f

/** The room the words keep inside their chip, so the chip masks a little of the line all round. */
const val CHIP_PAD_X_DP: Float = 3f
const val CHIP_PAD_Y_DP: Float = 1f

/** The space the chip placement keeps between a chip and anything it may not touch. */
const val CHIP_GAP_DP: Float = 3f

/** One device independent pixel: every drawn width is a multiple of it. */
const val HAIRLINE_DP: Float = 1f

/**
 * The drawing's own sizes, in pixels: the one value the maths and the drawing pass share.
 *
 * It is a value rather than a set of reads of the screen's density so the pure functions in this
 * module — placement, hit testing, chip layout — can be tested without a screen at all.
 */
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

/**
 * The same sizes with every dot drawn [scale] times as big.
 *
 * A whole-vault picture is thousands of notes inside one pane, so the dots of the neighbourhood —
 * seven pixels of radius, right for a dozen nodes — cover the lines that carry the structure at
 * thirteen thousand. Shrinking only the dots keeps every other rule of the drawing exactly as it is:
 * the labels are still placed beside the dot, the zoom gate fades them by the same rule, and the
 * predicate chips are still kept clear of both.
 */
fun GraphMetrics.withDotScale(scale: Float): GraphMetrics =
    if (scale == 1f) this else {
        copy(nodeRadius = nodeRadius * scale, focusRadius = focusRadius * scale)
    }

/** The dot size for a picture whose radii compensate for zoom by the square root of [zoomScale]. */
fun zoomCompensatedDotScale(baseDotScale: Float, zoomScale: Float): Float =
    baseDotScale * sqrt(zoomScale)

/**
 * The drawing's sizes for a screen of [densityScale] — the number of pixels in a device
 * independent pixel, which is what a Compose host reads from its `Density` and what a SwiftUI host
 * reads from the screen's scale.
 */
fun graphMetrics(densityScale: Float): GraphMetrics = GraphMetrics(
    labelInsetX = LABEL_INSET_X_DP * densityScale,
    labelInsetY = LABEL_INSET_Y_DP * densityScale,
    nodeRadius = NODE_RADIUS_DP * densityScale,
    focusRadius = FOCUS_RADIUS_DP * densityScale,
    labelWidth = LABEL_WIDTH_DP * densityScale,
    labelHeight = LABEL_HEIGHT_DP * densityScale,
    labelGap = LABEL_GAP_DP * densityScale,
    chipMaxWidth = (CHIP_MAX_WIDTH_DP * densityScale).toInt().coerceAtLeast(1),
    chipPadX = CHIP_PAD_X_DP * densityScale,
    chipPadY = CHIP_PAD_Y_DP * densityScale,
    chipGap = CHIP_GAP_DP * densityScale,
    hairline = HAIRLINE_DP * densityScale,
)
