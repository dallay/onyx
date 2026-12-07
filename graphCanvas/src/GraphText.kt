package com.dallay.onyx.graphcanvas

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import com.dallay.onyx.graphmodel.GraphMetrics
import com.dallay.onyx.graphmodel.GraphNode
import com.dallay.onyx.graphmodel.GraphSize
import kotlin.math.roundToInt

/**
 * The picture's words, laid out once each.
 *
 * Text is the one thing on this canvas that is measured rather than drawn: a label is laid out from
 * its string, its type and the box it has to fit, and doing that per frame was most of what a frame
 * cost — ten microseconds a node, at every node, sixty times a second. So each name is laid out the
 * first time the picture draws it and kept until the picture, the type or the density changes, which
 * is what [GraphCanvas] remembering this for keyed on those makes sure of.
 *
 * The layouts are held by position in the caller's node list, so the drawing only reads an array.
 * The cache is a plain array rather than snapshot state: filling it changes nothing a reader can see,
 * and a state write from the draw phase is not ours to make.
 */
internal class GraphTypography(
    private val nodes: List<GraphNode>,
    private val style: GraphStyle,
    private val metrics: GraphMetrics,
    private val measurer: TextMeasurer,
) {
    private val labels = arrayOfNulls<TextLayoutResult>(nodes.size)

    /** The name of the node at [index] in the picture, laid out to the label's own box. */
    fun labelOf(index: Int): TextLayoutResult {
        labels[index]?.let { return it }
        val laid = measurer.measure(
            text = nodes[index].label,
            style = style.labelStyle,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            // The label is drawn in a box of this width whatever it says: a long name is ellipsised
            // inside the space the placement reserved for it, exactly as the box it replaces did.
            constraints = Constraints(maxWidth = metrics.labelWidth.roundToInt().coerceAtLeast(1)),
        )
        labels[index] = laid
        return laid
    }
}

/** A predicate's words, laid out, and the chip box they need around them. */
internal class PredicateText(val layout: TextLayoutResult, val size: GraphSize)

/**
 * Measures a predicate into its chip, the way the chip is drawn: a long one is measured again with
 * the ellipsis it is drawn with, so the box the placement reserves is the box the chip takes.
 */
internal fun predicateText(text: String, style: GraphStyle, metrics: GraphMetrics, measurer: TextMeasurer): PredicateText {
    val natural = measurer.measure(text = text, style = style.chipStyle, maxLines = 1)
    val textWidth = natural.size.width.coerceAtMost(metrics.chipMaxWidth)
    val layout = if (textWidth < natural.size.width) {
        measurer.measure(
            text = text,
            style = style.chipStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = textWidth),
        )
    } else {
        natural
    }
    return PredicateText(
        layout = layout,
        size = GraphSize(
            layout.size.width + metrics.chipPadX * 2f,
            layout.size.height + metrics.chipPadY * 2f,
        ),
    )
}
