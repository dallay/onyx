package com.dallay.onyx

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The width of a palette: a search field and its results, floating over the panes. */
internal val PALETTE_WIDTH = 560.dp

/** How far below the top of the window a palette hangs, clear of the vault bar and title bar. */
internal val PALETTE_TOP = 88.dp

/** The tallest a result list grows before it scrolls, so the panes stay visible behind it. */
internal val PALETTE_RESULTS_HEIGHT = 320.dp

/**
 * What the two palettes share: the scaffold of a floating field over a dimmed window, the keyboard
 * it answers, and the row one result is drawn as.
 *
 * The quick switcher and the command palette are two palettes of the same kind — they take the
 * keyboard, filter what they list, and answer arrows, Enter and Escape the same way — so the parts
 * every palette is made of live here and each palette is only its field, its list and its action.
 * They differ in what they search and what running a result does; nothing else.
 */

/**
 * One palette over the panes: the scrim, the field, and the body the caller draws under it.
 *
 * The palette floats over the window rather than replacing it, so what is behind it is still the
 * vault the user was reading. The field takes the keyboard when the palette appears; a click
 * outside the palette, like Escape, closes it.
 */
@Composable
internal fun PaletteSurface(
    query: String,
    onQuery: (String) -> Unit,
    placeholder: String,
    label: String,
    onClose: () -> Unit,
    keys: (KeyEvent) -> Boolean,
    content: @Composable () -> Unit,
) {
    val colors = Onyx.colors
    val fieldFocus = remember { FocusRequester() }
    val scrim = remember { MutableInteractionSource() }
    LaunchedEffect(Unit) { fieldFocus.requestFocus() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            // A click outside the palette is another way out, like every modal on this desktop.
            .clickable(interactionSource = scrim, indication = null, onClick = onClose),
        contentAlignment = Alignment.TopCenter,
    ) {
        Surface(
            modifier = Modifier
                .padding(top = PALETTE_TOP)
                // A palette is a share of the window, capped: it is 560 dp on a window and 94% of a
                // phone, so a narrow host never pushes it off both edges.
                .widthIn(max = PALETTE_WIDTH)
                .fillMaxWidth(0.94f)
                // Clicks inside the palette are the palette's, not the scrim's.
                .pointerInput(Unit) { detectTapGestures { } }
                .onPreviewKeyEvent(keys),
            shape = RoundedCornerShape(Onyx.radius.panel),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.borderStrong),
        ) {
            Column(Modifier.padding(vertical = Onyx.space.sm)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQuery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Onyx.space.lg)
                        .focusRequester(fieldFocus),
                    singleLine = true,
                    placeholder = { Text(placeholder, style = Onyx.type.body) },
                    label = { Text(label, style = Onyx.type.caption) },
                )
                content()
            }
        }
    }
}

/**
 * The keyboard every palette answers, whatever it lists.
 *
 * Escape closes, the arrows move the highlight and Enter runs the highlighted row — the same three
 * answers the quick switcher and the command palette both owe. Keys that are none of these are
 * left alone: the field keeps them, as typing should.
 */
internal fun paletteKeyHandler(
    onClose: () -> Unit,
    onMove: (delta: Int) -> Unit,
    onRun: () -> Unit,
): (KeyEvent) -> Boolean = { event ->
    if (event.type != KeyEventType.KeyDown) {
        false
    } else {
        when (event.key) {
            Key.Escape -> {
                onClose()
                true
            }

            Key.DirectionDown -> {
                onMove(1)
                true
            }

            Key.DirectionUp -> {
                onMove(-1)
                true
            }

            Key.Enter, Key.NumPadEnter -> {
                onRun()
                true
            }

            else -> false
        }
    }
}

/**
 * One result row, shared by both palettes: the title first and the one caption under it.
 *
 * The quick switcher captions a note with `kind · path`; the command palette captions a command
 * with its chord when it has one. Highlight and hover are the palette's own colours, and the whole
 * row is the click target, so the two palettes read as one family.
 */
@Composable
internal fun PaletteRow(
    title: String,
    subtitle: String?,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val colors = Onyx.colors
    val interaction = remember(title) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                when {
                    highlighted -> colors.selected
                    hovered -> colors.hover
                    else -> Color.Transparent
                },
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = Onyx.space.lg, vertical = Onyx.space.sm),
    ) {
        Text(
            text = title,
            style = Onyx.type.title,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = Onyx.type.caption,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** One quiet sentence inside a palette: no results, still searching, or an error. */
@Composable
internal fun PaletteMessage(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = Onyx.space.lg, vertical = Onyx.space.lg),
        style = Onyx.type.body,
        color = Onyx.colors.textSecondary,
    )
}
