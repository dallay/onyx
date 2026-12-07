package com.dallay.onyx.graphmodel

import kotlin.math.sqrt

/**
 * The flat geometry the graph's maths is written in: pixels, with no drawing behind them.
 *
 * These are values rather than Compose's own `Offset`, `Size` and `Rect` because the model has to be
 * usable from a SwiftUI host as well as a Compose one, and Compose's types cannot cross to
 * Kotlin/Native users who do not link Compose. The drawing layer converts at its own boundary; the
 * maths stays the same on every platform.
 */

/** A point or a vector on the canvas, in pixels. */
data class GraphOffset(val x: Float, val y: Float) {
    operator fun plus(other: GraphOffset): GraphOffset = GraphOffset(x + other.x, y + other.y)

    operator fun minus(other: GraphOffset): GraphOffset = GraphOffset(x - other.x, y - other.y)

    operator fun times(scale: Float): GraphOffset = GraphOffset(x * scale, y * scale)

    operator fun div(scale: Float): GraphOffset = GraphOffset(x / scale, y / scale)

    /** The straight-line length of this vector. */
    fun getDistance(): Float = sqrt(x * x + y * y)

    companion object {
        /** The origin: no translation, no movement. */
        val Zero = GraphOffset(0f, 0f)
    }
}

/** A width and a height, in pixels. */
data class GraphSize(val width: Float, val height: Float) {
    companion object {
        val Zero = GraphSize(0f, 0f)
    }
}

/** An axis-aligned box, in pixels: what a chip may not cover, and the pane it must stay inside. */
data class GraphRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    /** The box a [size] takes when its top-left corner is [offset]. */
    constructor(offset: GraphOffset, size: GraphSize) : this(
        left = offset.x,
        top = offset.y,
        right = offset.x + size.width,
        bottom = offset.y + size.height,
    )

    /** The box [radius] around [center], as a node's own dot is a box. */
    constructor(center: GraphOffset, radius: Float) : this(
        left = center.x - radius,
        top = center.y - radius,
        right = center.x + radius,
        bottom = center.y + radius,
    )

    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val center: GraphOffset get() = GraphOffset((left + right) * 0.5f, (top + bottom) * 0.5f)

    /** This box grown by [delta] on every side. */
    fun inflate(delta: Float): GraphRect =
        GraphRect(left - delta, top - delta, right + delta, bottom + delta)

    /** This box shrunk by [delta] on every side. */
    fun deflate(delta: Float): GraphRect = inflate(-delta)

    /** Whether this box and [other] share any area: a touching edge does not count as overlap. */
    fun overlaps(other: GraphRect): Boolean {
        if (right <= other.left || other.right <= left) return false
        if (bottom <= other.top || other.bottom <= top) return false
        return true
    }

    /** Whether [point] lies inside this box; the right and bottom edges are outside it. */
    fun contains(point: GraphOffset): Boolean =
        point.x >= left && point.x < right && point.y >= top && point.y < bottom
}
