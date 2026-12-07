package com.dallay.onyx.graphcanvas

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * [content], with [tip] shown beside the pointer while the pointer rests on it.
 *
 * The tip is the one part of the drawing that is not portable: a hover tooltip is a desktop idea —
 * there is no pointer to rest on an Android screen — and the Compose API for it only exists there.
 * So it is the only piece of the renderer that is written twice, and a host without a pointer gets
 * the chip and not the tip rather than a chip that cannot be drawn.
 */
@Composable
internal expect fun ChipTooltip(
    modifier: Modifier,
    tip: @Composable () -> Unit,
    content: @Composable () -> Unit,
)
