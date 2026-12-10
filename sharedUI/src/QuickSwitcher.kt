package com.dallay.onyx

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import com.dallay.onyx.engine.NoteRef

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
 *
 * The scaffold, the keyboard answers and the result rows are the shared palette machinery
 * (`PaletteWidgets.kt`) — the command palette is the same surface over a different list — so the
 * two palettes cannot drift apart in how they open, close or read.
 */
@Composable
internal fun QuickSwitcher(state: OnyxDesktopState, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    // The highlight can move past the visible rows, so it is scrolled into view as it moves.
    LaunchedEffect(state.quickSwitcherSelection) {
        if (state.quickSwitcherSelection in state.quickSwitcherResults.indices) {
            listState.scrollToItem(state.quickSwitcherSelection)
        }
    }
    PaletteSurface(
        query = state.quickSwitcherQuery,
        onQuery = state::updateQuickSwitcherQuery,
        placeholder = "Jump to a note…",
        label = "Search every note",
        onClose = state::closeQuickSwitcher,
        keys = paletteKeyHandler(
            onClose = state::closeQuickSwitcher,
            onMove = state::moveQuickSwitcherSelection,
            onRun = state::openQuickSwitcherSelection,
        ),
        content = { PaletteBody(state, listState) },
    )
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
            modifier = Modifier.fillMaxWidth().heightIn(max = PALETTE_RESULTS_HEIGHT),
        ) {
            itemsIndexed(results, key = { _, note -> note.path }) { index, note ->
                PaletteRow(
                    title = note.title,
                    subtitle = "${note.kind} · ${note.path}",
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
