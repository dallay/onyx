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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import com.dallay.onyx.engine.NoteRef

/** The width of the palette: a search field and its results, floating over the panes. */
private val QUICK_SWITCHER_WIDTH = 560.dp

/** How far below the top of the window the palette hangs, clear of the vault bar and title bar. */
private val QUICK_SWITCHER_TOP = 88.dp

/** The tallest the result list grows before it scrolls, so the panes stay visible behind it. */
private val QUICK_SWITCHER_RESULTS_HEIGHT = 320.dp

/**
 * The quick switcher: `Cmd+O` on macOS, `Ctrl+O` elsewhere.
 *
 * A palette rather than a pane: it floats over the window, takes the keyboard, and leaves when the
 * note it opened is on screen. Typing asks [OnyxDesktopState] for matches — the engine's own
 * `search`, debounced — and the state, not this composable, decides what may be published, so a
 * slow answer for a query the user already left never reaches the list.
 *
 * Arrow keys move the highlight, Enter opens it in a tab, and Escape closes the palette; the window
 * hands the keyboard back to the note list afterwards (see `VaultScreen`). None of that waits on a
 * result: with no match the palette says so and stays open for the next keystroke.
 */
@Composable
internal fun QuickSwitcher(state: OnyxDesktopState, modifier: Modifier = Modifier) {
    val colors = Onyx.colors
    val fieldFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val scrim = remember { MutableInteractionSource() }

    LaunchedEffect(Unit) { fieldFocus.requestFocus() }
    // The highlight can move past the visible rows, so it is scrolled into view as it moves.
    LaunchedEffect(state.quickSwitcherSelection) {
        if (state.quickSwitcherSelection in state.quickSwitcherResults.indices) {
            listState.scrollToItem(state.quickSwitcherSelection)
        }
    }

    fun handle(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.Escape -> {
                state.closeQuickSwitcher()
                true
            }

            Key.DirectionDown -> {
                state.moveQuickSwitcherSelection(1)
                true
            }

            Key.DirectionUp -> {
                state.moveQuickSwitcherSelection(-1)
                true
            }

            Key.Enter, Key.NumPadEnter -> {
                state.openQuickSwitcherSelection()
                true
            }

            else -> false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            // A click outside the palette is another way out, like every modal on this desktop.
            .clickable(interactionSource = scrim, indication = null) { state.closeQuickSwitcher() },
        contentAlignment = Alignment.TopCenter,
    ) {
        Surface(
            modifier = Modifier
                .padding(top = QUICK_SWITCHER_TOP)
                // A palette is a share of the window, capped: it is 560 dp on a window and 94% of a
                // phone, so a narrow host never pushes it off both edges.
                .widthIn(max = QUICK_SWITCHER_WIDTH)
                .fillMaxWidth(0.94f)
                // Clicks inside the palette are the palette's, not the scrim's.
                .pointerInput(Unit) { detectTapGestures { } }
                .onPreviewKeyEvent(::handle),
            shape = RoundedCornerShape(Onyx.radius.panel),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.borderStrong),
        ) {
            Column(Modifier.padding(vertical = Onyx.space.sm)) {
                OutlinedTextField(
                    value = state.quickSwitcherQuery,
                    onValueChange = state::updateQuickSwitcherQuery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Onyx.space.lg)
                        .focusRequester(fieldFocus),
                    singleLine = true,
                    placeholder = { Text("Jump to a note…", style = Onyx.type.body) },
                    label = { Text("Search every note", style = Onyx.type.caption) },
                )
                PaletteBody(state, listState)
            }
        }
    }
}

/** What the palette shows under its field: the results, or the one sentence that explains them. */
@Composable
private fun PaletteBody(state: OnyxDesktopState, listState: LazyListState) {
    val results = state.quickSwitcherResults
    when {
        state.quickSwitcherError != null -> PaletteMessage(state.quickSwitcherError.orEmpty())
        state.quickSwitcherQuery.isBlank() -> PaletteMessage("Type to search the notes of this vault.")
        results.isEmpty() && state.quickSwitcherBusy -> PaletteMessage("Searching…")
        results.isEmpty() -> PaletteMessage("No notes match \"${state.quickSwitcherQuery.trim()}\".")
        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().heightIn(max = QUICK_SWITCHER_RESULTS_HEIGHT),
        ) {
            itemsIndexed(results, key = { _, note -> note.path }) { index, note ->
                QuickSwitcherRow(
                    note = note,
                    highlighted = index == state.quickSwitcherSelection,
                    onClick = {
                        // Opening by pointer is the same outcome as Enter on the highlighted row.
                        state.select(note)
                        state.closeQuickSwitcher()
                    },
                )
            }
        }
    }
}

/**
 * One result: the title first and `kind · path` under it, which is how the notes tree and the note
 * itself already read.
 */
@Composable
private fun QuickSwitcherRow(note: NoteRef, highlighted: Boolean, onClick: () -> Unit) {
    val colors = Onyx.colors
    val interaction = remember(note.path) { MutableInteractionSource() }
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
            text = note.title,
            style = Onyx.type.title,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${note.kind} · ${note.path}",
            style = Onyx.type.caption,
            color = colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One quiet sentence inside the palette: no results, still searching, or an error. */
@Composable
private fun PaletteMessage(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = Onyx.space.lg, vertical = Onyx.space.lg),
        style = Onyx.type.body,
        color = Onyx.colors.textSecondary,
    )
}
