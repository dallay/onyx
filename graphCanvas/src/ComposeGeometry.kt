package com.dallay.onyx.graphcanvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import com.dallay.onyx.graphmodel.GraphMetrics
import com.dallay.onyx.graphmodel.GraphOffset
import com.dallay.onyx.graphmodel.GraphSize
import com.dallay.onyx.graphmodel.graphMetrics as modelGraphMetrics

/**
 * The one place the renderer's pixels meet the model's: Compose's geometry types on this side,
 * plain values on the other, because the model has to be linkable from hosts that do not have
 * Compose at all.
 *
 * Nothing here computes anything. A conversion that changed a number would put the drawing and the
 * maths in disagreement — a node drawn beside the dot a click hits — so these are field copies and
 * the tests hold them to that.
 */

/** The model's vector as Compose's. */
internal fun GraphOffset.toOffset(): Offset = Offset(x, y)

/** Compose's vector as the model's. */
internal fun Offset.toGraphOffset(): GraphOffset = GraphOffset(x, y)

/** Compose's extent as the model's. */
internal fun Size.toGraphSize(): GraphSize = GraphSize(width, height)

/** The drawing's sizes in pixels for [density]. */
internal fun graphMetrics(density: Density): GraphMetrics = modelGraphMetrics(density.density)
