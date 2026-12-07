package com.dallay.onyx.graphcanvas

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/** How long the pointer rests on a chip before the whole of its predicate is shown. */
private const val TOOLTIP_DELAY_MILLIS = 450

/** Where the tooltip appears relative to the pointer. */
private val TOOLTIP_OFFSET = DpOffset(0.dp, 20.dp)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal actual fun ChipTooltip(
    modifier: Modifier,
    tip: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    TooltipArea(
        modifier = modifier,
        delayMillis = TOOLTIP_DELAY_MILLIS,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = TOOLTIP_OFFSET),
        tooltip = tip,
        content = content,
    )
}
