package com.dallay.onyx.graphcanvas

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The chip alone: an Android screen has no pointer to rest on it, and Compose has no tooltip there.
 *
 * The words are still ellipsised to the same width and the same box, so a chip is placed identically
 * on both platforms. Only the whole-of-the-predicate tip is missing, and it is the one affordance a
 * touch host has to do differently.
 */
@Composable
internal actual fun ChipTooltip(
    modifier: Modifier,
    tip: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(modifier) { content() }
}
