package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondary
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.NoteProperty
import com.dallay.onyx.engine.NotePropertyValue
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.ShowResult
import kotlinx.coroutines.launch
import java.awt.Frame

private val NOTES_PANE_WIDTH = 340.dp
private val BACKLINKS_PANE_WIDTH = 300.dp
private val PROGRESS_HEIGHT = 4.dp

/** How far one tree level indents its rows. */
private val TREE_INDENT = 14.dp

/** How wide a tab can grow before its title is cut: a strip of many notes stays navigable. */
private val TAB_MAX_WIDTH = 190.dp

/** How thick the active tab's indicator is; drawn inside the tab, so it changes no layout. */
private val TAB_INDICATOR_HEIGHT = 2.dp

/** The share of a Properties row the key takes, so a long value wraps instead of widening it. */
private const val PROPERTY_KEY_WEIGHT = 0.36f

/**
 * The whole window, in one of its two states.
 *
 * With no vault open it is the launcher: the recent vaults and the two ways in. With a vault open
 * it is the three regions of the MVP — note list, note, backlinks — behind a vault bar that leads
 * back to the launcher. It reads and writes [OnyxDesktopState] only; no engine call happens here.
 *
 * The palette is put in place by whoever owns the window, so dialogs drawn outside this composable
 * speak the same colours; here only the surface is picked up from it.
 *
 * [owner] is the window a native dialog (the folder chooser) is parented to; no other state
 * depends on it.
 *
 * [engineNotice] is the one thing the window has to say about its own engine binary — a build that
 * is older than the sources it should come from. It is a strip along the bottom rather than a
 * dialog: the app keeps running the binary it found, so the notice is information, not a barrier.
 */
@Composable
fun OnyxDesktopScreen(
    state: OnyxDesktopState,
    owner: Frame? = null,
    engineNotice: String? = null,
) {
    val chrome = rememberOnyxChrome()
    var noticeDismissed by remember(engineNotice) { mutableStateOf(false) }
    Surface(modifier = Modifier.fillMaxSize(), color = Onyx.colors.window) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                if (state.isOpen) VaultScreen(state, chrome) else StartScreen(state, owner, chrome)
            }
            if (engineNotice != null && !noticeDismissed) {
                EngineNotice(engineNotice) { noticeDismissed = true }
            }
        }
    }
}

/**
 * The engine's freshness notice, as a strip along the bottom of the window.
 *
 * The bottom is the one edge no screen competes for: the launcher's sidebar and the vault bar own
 * the top, and the traffic lights are drawn over it. It is dismissed by its own control and by
 * nothing else — it appears once per launch, because the binary is resolved once.
 */
@Composable
private fun EngineNotice(message: String, onDismiss: () -> Unit) {
    val colors = Onyx.colors
    OnyxDivider()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceMuted)
            .padding(
                start = Onyx.space.xxl,
                end = Onyx.space.md,
                top = Onyx.space.sm,
                bottom = Onyx.space.sm,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
    ) {
        Text(
            text = message,
            modifier = Modifier.weight(1f),
            style = Onyx.type.caption,
            color = colors.textSecondary,
        )
        OnyxGlyphButton(description = "Dismiss the engine notice", onClick = onDismiss) { tint ->
            CloseGlyph(size = 8.dp, color = tint)
        }
    }
}

/** The open-vault state: vault bar, error banner, and the three panes. */
@Composable
private fun VaultScreen(state: OnyxDesktopState, chrome: OnyxChrome) {
    // The palette closes on Escape and takes its text field with it, so the list has to be told
    // when to take the keyboard back; that is the one piece of window state kept here.
    var focusSignal by remember { mutableStateOf(0) }
    var paletteWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.quickSwitcherOpen) {
        if (!state.quickSwitcherOpen && paletteWasOpen) focusSignal += 1
        paletteWasOpen = state.quickSwitcherOpen
    }

    // The same top inset as the launcher: the vault bar is drawn under the window's title bar too,
    // so without it the traffic lights would sit on top of the vault's name.
    Column(Modifier.fillMaxSize().padding(top = chrome.contentTopInset)) {
        VaultBar(state, chrome)
        Box(Modifier.fillMaxWidth().height(PROGRESS_HEIGHT)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxSize())
        }
        state.error?.let { ErrorBanner(it) }
        // A rename never rewrites the notes that link to the renamed one, so when it leaves links
        // behind the count is a strip that can be dismissed, not a dialog over the note.
        state.renameNotice?.let { notice ->
            RenameNotice(notice, state::dismissRenameNotice)
        }
        HorizontalDivider()
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                NotesPane(state, Modifier.width(NOTES_PANE_WIDTH).fillMaxHeight(), focusSignal)
                VerticalDivider()
                NotePane(state, Modifier.weight(1f).fillMaxHeight())
                VerticalDivider()
                BacklinksPane(state, Modifier.width(BACKLINKS_PANE_WIDTH).fillMaxHeight())
            }
            // The palette floats over the panes rather than replacing one: what is behind it is
            // still the vault the user was reading.
            if (state.quickSwitcherOpen) QuickSwitcher(state)
        }
    }
    if (state.creating) CreateNoteDialog(state)
    if (state.renaming) RenameNoteDialog(state)
}

/**
 * The quiet strip a rename leaves behind when it stopped some links from resolving.
 *
 * It is a notice and not a dialog on purpose: the rename already happened, the notes that link to
 * the old title were deliberately left untouched, and the reader is the one who decides what to do
 * about them. Its own control dismisses it, and the next rename or delete replaces it.
 */
@Composable
private fun RenameNotice(message: String, onDismiss: () -> Unit) {
    val colors = Onyx.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceMuted)
            .padding(
                start = Onyx.space.xxl,
                end = Onyx.space.md,
                top = Onyx.space.sm,
                bottom = Onyx.space.sm,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
    ) {
        Text(
            text = message,
            modifier = Modifier.weight(1f),
            style = Onyx.type.caption,
            color = colors.textSecondary,
        )
        OnyxGlyphButton(description = "Dismiss the rename notice", onClick = onDismiss) { tint ->
            CloseGlyph(size = 8.dp, color = tint)
        }
    }
}

/** The one error surface: the vault screen's banner and the start screen's inline message. */
@Composable
internal fun ErrorBanner(message: String) {
    Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.errorContainer) {
        Text(
            text = message,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
private fun NotesPane(state: OnyxDesktopState, modifier: Modifier, focusSignal: Int) {
    Column(modifier) {
        // Creating and refreshing sit together: both change what the list holds, and both are the
        // pane's own actions rather than the window's.
        PaneHeader("Notes") {
            if (state.isOpen) {
                TextButton(
                    onClick = state::beginCreate,
                    enabled = !state.busy && !state.editing,
                ) {
                    Text("New note")
                }
                TextButton(onClick = state::refresh, enabled = !state.busy) {
                    Text("Refresh")
                }
            }
        }
        when {
            !state.isOpen -> PaneMessage("Open a vault to list its notes.")
            state.notes.isEmpty() -> PaneMessage("This vault has no notes.")
            else -> NoteTree(state, focusSignal)
        }
    }
}

/**
 * The notes of the open vault as a tree of folders built from their paths.
 *
 * A note's path is vault-relative, so its segments are the folders it sits under: a vault whose
 * paths hold no separator has no folders and draws the flat list it always drew. Only folders are
 * recorded as open here — the root level is always visible — and the folders that hold the selected
 * note start open, so a nested vault still opens compactly.
 *
 * Every row is a real focus target, so arrow keys move through the rows on screen, Left and Right
 * close and open a folder, and Enter opens the focused note (a focused folder opens and closes). The
 * ring follows the keyboard only: a pointer click clears the flag, exactly like the vault sidebar.
 *
 * A right click on a note row opens the row's own menu: renaming and trashing belong to the note
 * the pointer is on, so the menu never acts on a row the user did not point at. The secondary
 * button is read through the desktop pointer API, which is why this composable opts in to it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun NoteTree(state: OnyxDesktopState, focusSignal: Int) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var expanded by remember(state.openedVault) {
        mutableStateOf(folderAncestorsOf(state.selected?.path))
    }
    val rows = remember(state.notes, expanded) { noteTreeRows(state.notes, expanded) }
    // A note chosen outside the tree — a wikilink, a backlink — opens the folders that hold it, so
    // the selection is never hidden. Keyed on the path, a plain re-selection changes nothing.
    LaunchedEffect(state.selected?.path) {
        state.selected?.path?.let { path -> expanded = expanded + folderAncestorsOf(path) }
    }

    var focusedKey by remember { mutableStateOf<String?>(null) }
    var keyboardDriven by remember { mutableStateOf(false) }
    // The row that should take the focus once it is composed: a row out of view is scrolled into
    // the list first, and asks for the focus itself when it composes.
    var pendingFocusKey by remember { mutableStateOf<String?>(null) }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    fun requesterFor(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }

    fun focus(key: String) {
        val index = rows.indexOfFirst { it.key == key }
        if (index < 0) return
        focusedKey = key
        pendingFocusKey = key
        scope.launch { listState.scrollToItem(index) }
    }

    fun toggle(folder: NoteTreeRow.Folder) {
        expanded = if (folder.expanded) expanded - folder.path else expanded + folder.path
    }

    fun move(from: String, delta: Int) {
        val index = rows.indexOfFirst { it.key == from }.takeIf { it >= 0 } ?: 0
        rows.getOrNull((index + delta).coerceIn(0, rows.lastIndex))?.let { focus(it.key) }
    }

    fun collapse(folder: NoteTreeRow.Folder) {
        // Left closes an open folder; on a closed one it steps out to the folder above, which is
        // where that row came from.
        if (folder.expanded) {
            expanded = expanded - folder.path
            return
        }
        val parent = rows.takeWhile { it.key != folder.key }.lastOrNull {
            it is NoteTreeRow.Folder && it.depth == folder.depth - 1
        }
        if (parent != null) focus(parent.key)
    }

    fun expand(folder: NoteTreeRow.Folder) {
        // Right opens a closed folder; on an open one it steps into it, to the first row inside.
        if (!folder.expanded) {
            expanded = expanded + folder.path
            return
        }
        val index = rows.indexOfFirst { it.key == folder.key }
        rows.getOrNull(index + 1)?.takeIf { it.depth > folder.depth }?.let { focus(it.key) }
    }

    fun activate(row: NoteTreeRow) {
        when (row) {
            is NoteTreeRow.Folder -> toggle(row)
            is NoteTreeRow.Note -> state.select(row.note)
        }
    }

    LaunchedEffect(Unit) {
        // The tree starts focused, so the first key press is navigation rather than a no-op in a
        // window with no focus owner. A pointer click takes the focus as well.
        rows.firstOrNull()?.let { focus(it.key) }
    }

    // The quick switcher took the keyboard while it was open, so once it is gone the row the user
    // was on — or the first one when nothing is selected — takes it back: Escape returns them to
    // the list, not to a window with no focus owner.
    LaunchedEffect(focusSignal) {
        if (focusSignal == 0) return@LaunchedEffect
        val key = state.selected?.path?.let { path ->
            rows.firstOrNull { it is NoteTreeRow.Note && it.note.path == path }?.key
        } ?: rows.firstOrNull()?.key
        key?.let { focus(it) }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) keyboardDriven = true
                false
            },
    ) {
        items(rows, key = { it.key }) { row ->
            // A note row carries the two actions that rewrite the vault, on the row they act on, so
            // a right click never has to guess which note is meant. A folder has no such actions.
            var menuOpen by remember(row.key) { mutableStateOf(false) }
            val menuModifier = if (row is NoteTreeRow.Note) {
                Modifier.pointerInput(row.key) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Press && event.button?.isSecondary == true) {
                                menuOpen = true
                            }
                        }
                    }
                }
            } else {
                Modifier
            }
            Box(Modifier.fillMaxWidth().then(menuModifier)) {
                NoteTreeRowView(
                    row = row,
                    selected = row is NoteTreeRow.Note && row.note.path == state.selected?.path,
                    showFocusRing = keyboardDriven,
                    selectionEnabled = !state.editing,
                    focusRequester = requesterFor(row.key),
                    pendingFocus = pendingFocusKey == row.key,
                    onFocused = {
                        focusedKey = row.key
                        if (pendingFocusKey == row.key) pendingFocusKey = null
                    },
                    onPointerInteraction = { keyboardDriven = false },
                    onClick = {
                        keyboardDriven = false
                        focus(row.key)
                        activate(row)
                    },
                    onToggle = { if (row is NoteTreeRow.Folder) toggle(row) },
                    onMove = { delta -> move(row.key, delta) },
                    onActivate = { activate(row) },
                    onCollapse = {
                        if (row is NoteTreeRow.Folder) {
                            collapse(row)
                            true
                        } else {
                            false
                        }
                    },
                    onExpand = {
                        if (row is NoteTreeRow.Folder) {
                            expand(row)
                            true
                        } else {
                            false
                        }
                    },
                )
                if (row is NoteTreeRow.Note) {
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Rename…") },
                            onClick = {
                                menuOpen = false
                                state.beginRename(row.note)
                            },
                            enabled = !state.editing,
                        )
                        DropdownMenuItem(
                            text = { Text("Move to trash") },
                            onClick = {
                                menuOpen = false
                                state.delete(row.note)
                            },
                            enabled = !state.editing,
                        )
                    }
                }
            }
        }
    }
}

/**
 * One row of the tree: a folder with its disclosure control and count, or a note in the row
 * presentation the flat list always used.
 *
 * The row is the focus target (not the chevron inside it), so the keyboard moves one row at a time
 * and the ring is drawn inside the row. Selection and hover are unchanged for notes; a folder uses
 * the same hover and ring and is never a selection of its own.
 */
@Composable
private fun NoteTreeRowView(
    row: NoteTreeRow,
    selected: Boolean,
    showFocusRing: Boolean,
    selectionEnabled: Boolean,
    focusRequester: FocusRequester,
    pendingFocus: Boolean,
    onFocused: () -> Unit,
    onPointerInteraction: () -> Unit,
    onClick: () -> Unit,
    onToggle: () -> Unit,
    onMove: (delta: Int) -> Unit,
    onActivate: () -> Unit,
    onCollapse: () -> Boolean,
    onExpand: () -> Boolean,
) {
    val colors = Onyx.colors
    val shape = RoundedCornerShape(Onyx.radius.control)
    val interaction = remember(row.key) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var hasFocus by remember(row.key) { mutableStateOf(false) }
    // A folder can always be opened and closed; a note row is the selection the editor pins, so it
    // is the one that is disabled while a draft is open.
    val enabled = row !is NoteTreeRow.Note || selectionEnabled

    LaunchedEffect(pendingFocus) {
        if (pendingFocus) {
            focusRequester.requestFocus()
            onFocused()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                when {
                    selected -> MaterialTheme.colorScheme.secondaryContainer
                    hovered -> colors.hover
                    else -> Color.Transparent
                },
            )
            .then(
                if (hasFocus && showFocusRing) Modifier.border(1.dp, colors.focusRing, shape) else Modifier,
            )
            .clickable(
                interactionSource = interaction,
                enabled = enabled,
                onClick = {
                    onPointerInteraction()
                    onClick()
                },
            )
            // The requester comes before the focus target it drives: the row is the focusable node,
            // not the chevron inside it, so arrow keys land on the row.
            .focusRequester(focusRequester)
            .onFocusChanged { focusState ->
                hasFocus = focusState.isFocused
                if (focusState.isFocused) onFocused()
            }
            .focusable(interactionSource = interaction)
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> {
                        onMove(1)
                        true
                    }

                    Key.DirectionUp -> {
                        onMove(-1)
                        true
                    }

                    Key.DirectionLeft -> onCollapse()

                    Key.DirectionRight -> onExpand()

                    Key.Enter, Key.NumPadEnter -> {
                        onActivate()
                        true
                    }

                    else -> false
                }
            }
            .padding(
                start = (if (row is NoteTreeRow.Folder) 12.dp else 20.dp) + TREE_INDENT * row.depth,
                end = 20.dp,
                top = if (row is NoteTreeRow.Folder) Onyx.space.sm else 10.dp,
                bottom = if (row is NoteTreeRow.Folder) Onyx.space.sm else 10.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
    ) {
        when (row) {
            is NoteTreeRow.Folder -> {
                DisclosureControl(expanded = row.expanded, label = row.name, onClick = onToggle)
                VaultGlyph(size = 15.dp, color = colors.textSecondary)
                Text(
                    text = row.name,
                    style = Onyx.type.title,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = row.noteCount.toString(),
                    style = Onyx.type.badge,
                    color = colors.textTertiary,
                )
            }

            is NoteTreeRow.Note -> Column(Modifier.weight(1f)) {
                Text(
                    text = row.note.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${row.note.kind} · ${row.note.path}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A folder's disclosure: the chevron that opens and closes it, with its own click target. */
@Composable
private fun DisclosureControl(expanded: Boolean, label: String, onClick: () -> Unit) {
    val colors = Onyx.colors
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(16.dp)
            .semantics {
                contentDescription = if (expanded) "Collapse $label" else "Expand $label"
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        DisclosureGlyph(size = 10.dp, expanded = expanded, color = colors.textSecondary)
    }
}

@Composable
private fun NotePane(state: OnyxDesktopState, modifier: Modifier) {
    val shown = state.note
    val target = state.selected
    val graphMode = state.notePaneMode == NotePaneMode.Graph
    Column(modifier) {
        PaneHeader("Note") {
            // The editor owns the pane while a draft is open, exactly as it owns the note list: a
            // switch to the graph here would hide Save and Cancel along with the text they act on.
            if (target != null && !state.editing) {
                OnyxSegmentedControl(
                    options = listOf("Note", "Graph"),
                    selectedIndex = if (graphMode) 1 else 0,
                    onSelect = { index -> if (index == 1) state.showGraph() else state.showDocument() },
                    descriptions = listOf("Show the note", "Show the notes around the note"),
                )
                Spacer(Modifier.width(Onyx.space.sm))
            }
            // The editor writes the note body, which the graph does not show, so it belongs to the
            // document: the graph keeps tabs and the header, and nothing else of the document.
            if (!graphMode && shown != null && target != null) {
                if (state.editing) {
                    TextButton(onClick = state::cancelEdit, enabled = !state.busy) {
                        Text("Cancel")
                    }
                    Button(onClick = state::save, enabled = !state.busy) {
                        Text("Save")
                    }
                } else {
                    TextButton(onClick = state::startEdit) {
                        Text("Edit body")
                    }
                }
            }
            // Renaming and trashing belong to the note on screen, whichever view of it the pane is
            // showing, so they are not part of the document-only block above.
            if (target != null && !state.editing) {
                TextButton(
                    onClick = { state.beginRename(target) },
                    enabled = !state.busy,
                ) {
                    Text("Rename")
                }
                TextButton(
                    onClick = { state.delete(target) },
                    enabled = !state.busy,
                ) {
                    Text("Delete")
                }
            }
        }
        // The strip only exists while something is open: an empty pane keeps its one message.
        if (state.tabs.isNotEmpty()) NoteTabStrip(state)
        when {
            graphMode -> NoteGraphPane(state, Modifier.weight(1f))
            shown == null || target == null -> PaneMessage(
                when {
                    target == null -> "Select a note to read it."
                    state.busy -> "Loading ${target.title}…"
                    else -> "Could not show ${target.title}. The message above explains why."
                },
            )

            state.editing -> NoteEditor(shown, state, Modifier.weight(1f))

            // Remounting per note resets the scroll offset, so a new note always starts at the top.
            else -> key(shown.path) {
                NoteContent(shown, state, Modifier.weight(1f))
            }
        }
    }
}

/**
 * The notes the pane has open, left to right, with the active one marked.
 *
 * A click focuses the tab (opening the note if it is somehow not the active one), the cross closes
 * it, and the underline says which tab the pane is showing. The strip scrolls sideways rather than
 * squeezing titles, so a long session never pushes the pane's own width around.
 */
@Composable
private fun NoteTabStrip(state: OnyxDesktopState) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        state.tabs.forEach { tab ->
            NoteTabView(
                tab = tab,
                active = state.selected?.path == tab.path,
                onClick = { state.select(tab) },
                onClose = { state.closeTab(tab) },
            )
        }
    }
    HorizontalDivider()
}

@Composable
private fun NoteTabView(tab: NoteRef, active: Boolean, onClick: () -> Unit, onClose: () -> Unit) {
    val colors = Onyx.colors
    val interaction = remember(tab.path) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Column(
        modifier = Modifier
            .background(
                when {
                    active -> colors.selected
                    hovered -> colors.hover
                    else -> Color.Transparent
                },
            )
            // Drawn rather than laid out: the strip scrolls sideways, so a width-filling child
            // would be measured against an unbounded width and draw nothing.
            .drawBehind {
                if (!active) return@drawBehind
                val thickness = TAB_INDICATOR_HEIGHT.toPx()
                drawRect(
                    color = colors.accent,
                    topLeft = Offset(0f, size.height - thickness),
                    size = Size(size.width, thickness),
                )
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(
                start = Onyx.space.lg,
                end = Onyx.space.xs,
                top = Onyx.space.sm,
                bottom = Onyx.space.xs,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.xs),
        ) {
            Text(
                text = tab.title,
                modifier = Modifier.widthIn(max = TAB_MAX_WIDTH),
                style = Onyx.type.title,
                color = if (active) colors.textPrimary else colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            OnyxGlyphButton(description = "Close ${tab.title}", onClick = onClose, size = 16.dp) {
                CloseGlyph(size = 8.dp, color = it)
            }
        }
    }
}

/**
 * The raw body of the note, in a multiline field bound to [OnyxDesktopState.draft].
 *
 * The draft never contains the frontmatter, so this pane cannot show, edit or duplicate it: the
 * engine keeps that block byte for byte and only replaces what follows it.
 */
@Composable
private fun NoteEditor(shown: ShowResult, state: OnyxDesktopState, modifier: Modifier) {
    Column(modifier.padding(horizontal = 32.dp, vertical = 24.dp)) {
        Text(text = shown.title, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Editing the body of ${shown.path}. The frontmatter stays as it is and is not " +
                "editable here; Save or Cancel to leave the editor.",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = state.draft,
            onValueChange = { state.draft = it },
            modifier = Modifier.fillMaxWidth().weight(1f),
            label = { Text("Body") },
            placeholder = { Text("Write the note body as Markdown.") },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        )
    }
}

@Composable
private fun NoteContent(shown: ShowResult, state: OnyxDesktopState, modifier: Modifier) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        SelectionContainer {
            Text(text = shown.title, style = MaterialTheme.typography.headlineMedium)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = listOf(shown.kind, shown.path).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (shown.tags.isNotEmpty()) {
            Text(
                text = shown.tags.joinToString(" ") { "#$it" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Nothing is drawn for a note without frontmatter: an empty Properties box would say only
        // that the note has no metadata, which the note itself already says.
        if (shown.properties.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            PropertiesSection(properties = shown.properties, path = shown.path, state = state)
        }
        Spacer(Modifier.height(20.dp))
        HorizontalDivider()
        Spacer(Modifier.height(20.dp))
        val body = noteBody(shown.source).trim()
        if (body.isEmpty()) {
            SelectionContainer {
                Text(
                    text = "This note has no body.",
                    style = MaterialTheme.typography.bodyLarge,
                    lineHeight = 26.sp,
                )
            }
        } else {
            // The body is Markdown, and parsing it is the one part of opening a note that is not
            // free: a long note parsed in `remember(body)` is a stall in the frame that shows it,
            // which is why Obsidian hands anything over 32 KB to a worker. The parse happens on a
            // background dispatcher here and the blocks are published to the composition, so this
            // frame draws the previous document — or the placeholder below — and the next one draws
            // the note. Only the selection container waits, and it keeps every span selectable,
            // links included.
            val scope = rememberCoroutineScope()
            val loader = remember { NoteBodyLoader(scope) }
            LaunchedEffect(body) { loader.load(body) }
            val document = loader.document
            if (document == null) {
                QuietPlaceholder("Formatting the note…")
            } else {
                SelectionContainer {
                    MarkdownBody(
                        document = document,
                        exists = { target -> state.resolve(target) != null },
                        onWikilink = { target -> state.resolve(target)?.let { state.select(it) } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        SectionLabel("Links")
        if (shown.links.isEmpty()) {
            Hint("This note links nowhere.")
        } else {
            shown.links.forEach { link -> LinkRow(link = link, state = state) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * The note's frontmatter as a collapsible table: one row per key, the key quiet on the left and the
 * value on the right.
 *
 * The header is the whole control, so a click anywhere on it folds the section away; whether it
 * starts folded is the state's decision (see [PROPERTIES_EXPANDED_MAX_KEYS]) and the user's choice
 * is remembered for the session. The rows keep the order the engine published and are laid out with
 * weights, so a long value wraps inside the pane instead of widening it.
 */
@Composable
private fun PropertiesSection(
    properties: List<NoteProperty>,
    path: String,
    state: OnyxDesktopState,
) {
    val colors = Onyx.colors
    val expanded = state.propertiesExpanded(path, properties.size)
    val interaction = remember(path) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (hovered) colors.hover else Color.Transparent)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = { state.toggleProperties(path, properties.size) },
                )
                .semantics {
                    contentDescription = if (expanded) "Collapse properties" else "Expand properties"
                }
                .padding(vertical = Onyx.space.sm, horizontal = Onyx.space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
        ) {
            DisclosureGlyph(size = 10.dp, expanded = expanded, color = colors.textSecondary)
            Text(text = "Properties", style = Onyx.type.title, color = colors.textSecondary)
            Text(text = properties.size.toString(), style = Onyx.type.badge, color = colors.textTertiary)
        }
        if (expanded) {
            properties.forEach { property -> PropertyRow(property) }
        }
    }
}

/** One frontmatter key and its value: the key in secondary text, the value on the right. */
@Composable
private fun PropertyRow(property: NoteProperty) {
    val colors = Onyx.colors
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = Onyx.space.xs, horizontal = Onyx.space.xs),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
    ) {
        Text(
            text = property.key,
            modifier = Modifier.weight(PROPERTY_KEY_WEIGHT),
            style = Onyx.type.caption,
            color = colors.textSecondary,
        )
        Box(Modifier.weight(1f - PROPERTY_KEY_WEIGHT)) {
            PropertyValueView(property.value)
        }
    }
}

/**
 * A frontmatter value drawn by the shape it has, not as its text.
 *
 * A string is prose, a number and a boolean are shown as YAML wrote them, a list reads as chips that
 * wrap, and a nested mapping reads as one compact line. An `http`/`https` string — alone or as a
 * list item — opens in the system browser, which is the only thing a property can do.
 */
@Composable
private fun PropertyValueView(value: NotePropertyValue) {
    val colors = Onyx.colors
    when (value) {
        is NotePropertyValue.Text -> if (value.isWebAddress) {
            WebAddress(value.text)
        } else {
            Text(
                text = value.text,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary,
            )
        }

        is NotePropertyValue.Number -> Text(
            text = value.literal,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textPrimary,
        )

        is NotePropertyValue.Bool -> Text(
            text = value.value.toString(),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textPrimary,
        )

        is NotePropertyValue.Items -> PropertyChips(value.items)

        is NotePropertyValue.Fields -> Text(
            text = value.compact,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textPrimary,
        )

        NotePropertyValue.Empty -> Text(
            text = value.compact,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textTertiary,
        )
    }
}

/** A list value as chips that wrap onto as many lines as they need, never off the pane. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PropertyChips(items: List<NotePropertyValue>) {
    val uriHandler = LocalUriHandler.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.xs),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
    ) {
        items.forEach { item ->
            val address = (item as? NotePropertyValue.Text)?.takeIf { it.isWebAddress }
            OnyxBadge(
                text = item.compact,
                onClick = address?.let { web -> { uriHandler.openUri(web.text) } },
            )
        }
    }
}

/** An `http`/`https` value: an underlined accent that hands the address to the system browser. */
@Composable
private fun WebAddress(address: String) {
    val colors = Onyx.colors
    val uriHandler = LocalUriHandler.current
    Text(
        text = address,
        modifier = Modifier.clickable(role = Role.Button) { uriHandler.openUri(address) },
        style = MaterialTheme.typography.bodyMedium,
        color = colors.accent,
        textDecoration = TextDecoration.Underline,
    )
}

@Composable
private fun LinkRow(link: String, state: OnyxDesktopState) {
    val target = state.resolve(link)
    if (target == null) {
        Text(
            text = "→ $link (no such note)",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    TextButton(onClick = { state.select(target) }) {
        Text(link)
    }
}

@Composable
private fun BacklinksPane(state: OnyxDesktopState, modifier: Modifier) {
    val selected = state.selected
    Column(modifier) {
        PaneHeader("Backlinks")
        selected?.let {
            Text(
                text = it.title,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val failure = state.backlinksError
        when {
            selected == null -> PaneMessage("Select a note to see what links to it.")
            failure != null -> PaneMessage("Backlinks are unavailable: $failure")
            state.busy -> PaneMessage("Looking for notes that link here…")
            state.backlinks.isEmpty() -> PaneMessage("No notes link to this one.")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(state.backlinks) { backlink ->
                    BacklinkRow(backlink = backlink, onClick = { state.select(backlink.source) })
                }
            }
        }
    }
}

@Composable
private fun BacklinkRow(backlink: Backlink, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(
            text = backlink.source.title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${backlink.source.kind} · ${backlink.predicate}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The header of one pane, with an optional action on the right. */
@Composable
private fun PaneHeader(title: String, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(vertical = 14.dp),
            style = MaterialTheme.typography.titleMedium,
        )
        action?.invoke()
    }
    HorizontalDivider()
}

/** One quiet sentence in a pane's body: the pane is empty, and this is why. */
@Composable
internal fun PaneMessage(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The body's placeholder while its blocks are being parsed.
 *
 * It reserves a line of the note's own height rather than animating or saying nothing, so the pane
 * does not jump when the text replaces it — a shimmering skeleton would be another frame source on
 * a pane whose whole point here is that the parse is not on the frame.
 */
@Composable
private fun QuietPlaceholder(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        lineHeight = 26.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SectionLabel(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun Hint(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
