package com.dallay.onyx

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.NoteProperty
import com.dallay.onyx.engine.NotePropertyValue
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.ShowResult
import com.dallay.onyx.engine.UnlinkedMention
import com.dallay.onyx.engine.editableText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** How wide the window must be before it draws the three panes side by side. */
internal val THREE_PANE_MIN_WIDTH: Dp = 720.dp

/**
 * The two arrangements the vault screen has: the three panes at once, or one pane at a time.
 *
 * The three panes are what a desktop window is for — the list, the note and the backlinks under one
 * glance — and they need a window wide enough to hold two fixed columns and a note between them. A
 * phone has no such width: 340 dp of tree beside a note would leave the note nothing, so the same
 * screen draws one pane at a time there, chosen by the strip above it, and switching to a note on
 * touch switches the pane. Nothing else about the screen changes, which is the point of the shared
 * implementation.
 */
internal enum class VaultLayout {
    /** Notes, note and backlinks side by side: a window. */
    Panes,

    /** One pane at a time, chosen by the strip above it: a phone. */
    Single,
}

/** Which arrangement a screen [width] dp wide draws. */
internal fun vaultLayoutFor(width: Dp): VaultLayout =
    if (width < THREE_PANE_MIN_WIDTH) VaultLayout.Single else VaultLayout.Panes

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
 * The whole window, in one of its two states, drawn the same way on every host.
 *
 * With no vault open it is the launcher: the recent vaults and the ways in. With a vault open it is
 * the note list, the note and the backlinks — three panes on a window, one at a time on a phone —
 * behind a vault bar that leads back to the launcher. It reads and writes [OnyxDesktopState] only;
 * no engine call happens here.
 *
 * The palette is put in place by whoever owns the host, so dialogs drawn outside this composable
 * speak the same colours; here only the surface is picked up from it.
 *
 * [host] is everything this screen needs that the platform owns — the folder chooser, the file
 * manager, the browser, the window insets, the shortcut modifier and the engine's notice. It is put
 * in the composition once, so a pane deep in the tree reads the same host rather than being handed
 * it through every signature.
 */
@Composable
fun OnyxScreen(state: OnyxDesktopState, host: HostServices) {
    val engineNotice = host.engineNotice
    var noticeDismissed by remember(engineNotice) { mutableStateOf(false) }
    // A host that starts with a vault opens it once, as the screen appears: Android seeds one on
    // first run and has no folder chooser to offer instead.
    LaunchedEffect(Unit) {
        val opening = host.autoOpenVault ?: return@LaunchedEffect
        if (!state.isOpen) state.openVaultAt(opening)
    }
    CompositionLocalProvider(LocalHostServices provides host) {
        Surface(modifier = Modifier.fillMaxSize(), color = Onyx.colors.window) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    if (state.isOpen) VaultScreen(state) else StartScreen(state)
                }
                if (engineNotice != null && !noticeDismissed) {
                    EngineNotice(engineNotice) { noticeDismissed = true }
                }
            }
            state.slidePresentation?.let { SlidePresentationDialog(state, it) }
        }
    }
}

/** Full-window, read-only presentation of the selected note's Markdown sections. */
@Composable
private fun SlidePresentationDialog(state: OnyxDesktopState, presentation: SlidePresentation) {
    val slide = presentation.slides.getOrNull(presentation.index) ?: return
    val document = remember(presentation.path, presentation.index, slide) { parseMarkdown(slide) }
    Dialog(
        onDismissRequest = state::closePresentation,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            shape = RoundedCornerShape(Onyx.radius.panel),
            color = Onyx.colors.surface,
        ) {
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(presentation.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${presentation.index + 1} / ${presentation.slides.size}",
                        color = Onyx.colors.textSecondary,
                    )
                    TextButton(onClick = { state.movePresentation(-1) }, enabled = presentation.index > 0) {
                        Text("Previous")
                    }
                    TextButton(
                        onClick = { state.movePresentation(1) },
                        enabled = presentation.index < presentation.slides.lastIndex,
                    ) { Text("Next") }
                    TextButton(onClick = state::closePresentation) { Text("Close") }
                }
                HorizontalDivider()
                SelectionContainer {
                    MarkdownBody(
                        document = document,
                        exists = { target -> state.resolve(target) != null },
                        onWikilink = { target -> state.resolve(target)?.let(state::select) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(32.dp)
                            .focusable()
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) {
                                    false
                                } else {
                                    when (event.key) {
                                        Key.DirectionLeft, Key.DirectionUp -> {
                                            state.movePresentation(-1)
                                            true
                                        }

                                        Key.DirectionRight, Key.DirectionDown, Key.Spacebar -> {
                                            state.movePresentation(1)
                                            true
                                        }

                                        Key.Escape -> {
                                            state.closePresentation()
                                            true
                                        }

                                        else -> false
                                    }
                                }
                            },
                    )
                }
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

/** The open-vault state: vault bar, error banner, and the panes the window has room for. */
@Composable
private fun VaultScreen(state: OnyxDesktopState) {
    val chrome = host.chrome
    // The palettes close on Escape and take their text field with it, so the list has to be told
    // when to take the keyboard back; that is the one piece of window state kept here.
    var focusSignal by remember { mutableStateOf(0) }
    var paletteWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.quickSwitcherOpen, state.commandPaletteOpen) {
        val paletteOpen = state.quickSwitcherOpen || state.commandPaletteOpen
        if (!paletteOpen && paletteWasOpen) focusSignal += 1
        paletteWasOpen = paletteOpen
    }
    // The page preview is the window's, not the note pane's: Escape and a click anywhere dismiss
    // it wherever the keyboard focus sits, and the popover is drawn inside the body's own text
    // blocks where the hover happened. Its timing is the pure machine the tests pin.
    val preview = remember {
        LinkPreview(PagePreviewMachine()) { targetName, position ->
            PagePreviewPopover(state, targetName, position)
        }
    }
    // The machine's clock is the wall clock, so its transitions are driven from here: a loop that
    // sleeps until the next transition is due, applies it and lets the composition read the state.
    LaunchedEffect(Unit) {
        while (true) {
            val due = preview.machine.nextDueAt()
            if (due == null) {
                delay(200)
            } else {
                val wait = due - System.currentTimeMillis()
                if (wait > 0) delay(wait)
                preview.machine.advance()
            }
        }
    }

    // The same top inset as the launcher: the vault bar is drawn under the window's title bar too,
    // so without it the traffic lights would sit on top of the vault's name.
    Column(Modifier.fillMaxSize().padding(top = chrome.contentTopInset)) {
        VaultBar(state)
        Box(Modifier.fillMaxWidth().height(PROGRESS_HEIGHT)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxSize())
        }
        state.error?.let { ErrorBanner(it) }
        // A rename moved the file and rewrote the notes that linked to it, so the strip says the new
        // name and the count, quietly, over a note the user is already reading.
        state.renameNotice?.let { notice ->
            QuietNotice(notice, "Dismiss the rename notice", state::dismissRenameNotice)
        }
        // A move rewrote the links that pointed at what moved: the same quiet strip says how many,
        // and only when there is something to tell.
        state.moveNotice?.let { notice ->
            QuietNotice(notice, "Dismiss the move notice", state::dismissMoveNotice)
        }
        HorizontalDivider()
        // What the window has room for decides the arrangement, once, from its own width: a phone
        // draws one pane at a time and a window draws all three.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val paneWidth = maxWidth
            Column(
                Modifier
                    .fillMaxSize()
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape &&
                            preview.machine.previewTarget != null
                        ) {
                            preview.machine.dismissNow()
                            true
                        } else {
                            false
                        }
                    }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == PointerEventType.Press) {
                                    // A click anywhere dismisses the preview at once, with no
                                    // grace; presses inside the popover never reach here, because
                                    // the popover is a window of its own.
                                    preview.machine.dismissNow()
                                }
                            }
                        }
                    },
            ) {
                when (vaultLayoutFor(paneWidth)) {
                    VaultLayout.Panes -> PaneRow(state, preview, focusSignal)
                    VaultLayout.Single -> SinglePane(state, preview, focusSignal)
                }
                // The palettes float over the panes rather than replacing one: what is behind
                // them is still the vault the user was reading.
                if (state.quickSwitcherOpen) QuickSwitcher(state)
                if (state.commandPaletteOpen) CommandPalette(state)
            }
        }
    }
    if (state.creating) CreateNoteDialog(state)
    if (state.renaming) RenameNoteDialog(state)
    if (state.creatingNoteFolder != null) CreateNoteInDialog(state)
    if (state.creatingFolderParent != null) CreateFolderInDialog(state)
    if (state.moving) TreeMoveDialog(state)
    if (state.trashTarget != null) TrashConfirmDialog(state)
    if (state.snapshotsOpen) SnapshotsDialog(state)
    if (state.restoreTarget != null) RestoreConfirmDialog(state)
    if (state.managingVaults) ManageVaultsDialog(state)
}

/** The window's arrangement: the list, the note and the links pane, side by side. */
@Composable
private fun PaneRow(state: OnyxDesktopState, preview: LinkPreview, focusSignal: Int) {
    Row(Modifier.fillMaxSize()) {
        if (state.globalSearchOpen) {
            GlobalSearchPane(state, Modifier.width(NOTES_PANE_WIDTH).fillMaxHeight())
        } else {
            NotesPane(state, Modifier.width(NOTES_PANE_WIDTH).fillMaxHeight(), focusSignal)
        }
        VerticalDivider()
        NotePane(state, preview, Modifier.weight(1f).fillMaxHeight())
        VerticalDivider()
        BacklinksPane(state, Modifier.width(BACKLINKS_PANE_WIDTH).fillMaxHeight())
    }
}

/** The three panes a phone can show: one at a time, chosen by the strip above them. */
private enum class CompactPane { Notes, Note, Backlinks, Search }

/**
 * The phone's arrangement of the same screen: one pane at a time, and a strip that names all three.
 *
 * The strip is a control rather than a gesture on purpose — a swipe nobody can see is not how a
 * reader finds the backlinks — and opening a note moves to the note pane by itself, so tapping a
 * row in the tree does what tapping a row does on a desktop: it shows the note.
 */
@Composable
private fun SinglePane(state: OnyxDesktopState, preview: LinkPreview, focusSignal: Int) {
    var pane by remember { mutableStateOf(CompactPane.Notes) }
    // A selection made anywhere — the tree, a tab, a wikilink, a node in the graph — is a request to
    // read that note, so the pane follows it. Going back to the tree keeps the note open in its tab.
    LaunchedEffect(state.selected?.path) {
        if (state.selected != null) pane = CompactPane.Note
    }
    LaunchedEffect(state.globalSearchOpen) {
        if (state.globalSearchOpen) pane = CompactPane.Search
    }
    val panes = CompactPane.entries
    Column(Modifier.fillMaxSize()) {
        OnyxSegmentedControl(
            options = listOf("Notes", "Note", "Backlinks", "Search"),
            selectedIndex = panes.indexOf(pane),
            onSelect = { index ->
                pane = panes[index]
                if (pane == CompactPane.Search) state.openGlobalSearch() else state.closeGlobalSearch()
            },
            modifier = Modifier.padding(horizontal = Onyx.space.md, vertical = Onyx.space.xs),
            descriptions = listOf(
                "Show the notes of this vault",
                "Show the open note",
                "Show links and unlinked mentions for this note",
                "Search this vault",
            ),
        )
        HorizontalDivider()
        when (pane) {
            CompactPane.Notes -> NotesPane(state, Modifier.fillMaxSize(), focusSignal)
            CompactPane.Note -> NotePane(state, preview, Modifier.fillMaxSize())
            CompactPane.Backlinks -> BacklinksPane(state, Modifier.fillMaxSize())
            CompactPane.Search -> GlobalSearchPane(state, Modifier.fillMaxSize())
        }
    }
}

/**
 * The quiet strip a mutation leaves behind: what changed, and how much followed it.
 *
 * It is a notice and not a dialog on purpose: the mutation already happened, so the reader only
 * needs to be told what changed while they are looking at the note. Its own control dismisses it,
 * and the next mutation of its kind replaces it.
 */
@Composable
private fun QuietNotice(message: String, dismissLabel: String, onDismiss: () -> Unit) {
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
        OnyxGlyphButton(description = dismissLabel, onClick = onDismiss) { tint ->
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
    val services = host
    val scope = rememberCoroutineScope()
    var importDialogOpen by remember { mutableStateOf(false) }
    var importDestination by remember { mutableStateOf("Imported") }
    var zkMenuOpen by remember { mutableStateOf(false) }
    var zkTemplateMenuOpen by remember { mutableStateOf(false) }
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
                if (services.canChooseFolders) {
                    TextButton(
                        onClick = { importDialogOpen = true },
                        enabled = !state.busy && !state.editing,
                    ) {
                        Text("Import")
                    }
                }
                Box {
                    TextButton(
                        onClick = { zkMenuOpen = true },
                        enabled = !state.busy && !state.editing && !state.workspaceBusy,
                    ) {
                        Text("Tools")
                    }
                    DropdownMenu(expanded = zkMenuOpen, onDismissRequest = { zkMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("New Zettel") },
                            onClick = {
                                zkMenuOpen = false
                                state.createZettel()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("ZK Prefixer settings…") },
                            onClick = {
                                zkMenuOpen = false
                                state.openZkPrefixerSettings()
                            },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Save workspace") },
                            enabled = !state.workspaceBusy && !state.editing,
                            onClick = {
                                zkMenuOpen = false
                                state.saveWorkspace()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Restore workspace") },
                            enabled = !state.workspaceBusy && !state.editing,
                            onClick = {
                                zkMenuOpen = false
                                state.restoreWorkspace()
                            },
                        )
                    }
                }
                TextButton(
                    onClick = state::toggleStarredFilter,
                    enabled = !state.busy,
                    modifier = Modifier.semantics {
                        contentDescription = when {
                            !state.starredFilterEnabled -> "Show starred notes"
                            state.selectedTag != null -> "Clear starred filter"
                            else -> "Show all notes"
                        }
                    },
                ) {
                    Text("Starred")
                }
            }
        }
        state.importNotice?.let { notice ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Onyx.colors.surfaceMuted)
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(notice, modifier = Modifier.weight(1f), style = Onyx.type.caption, color = Onyx.colors.textSecondary)
                TextButton(onClick = state::dismissImportNotice) { Text("Dismiss") }
            }
        }
        state.workspaceError?.let { message -> ErrorBanner(message) }
        state.workspaceNotice?.let { message ->
            QuietNotice(
                message = message,
                dismissLabel = "Dismiss",
                onDismiss = state::dismissWorkspaceMessage,
            )
        }
        when {
            !state.isOpen -> PaneMessage("Open a vault to list its notes.")
            state.notes.isEmpty() && state.vaultEntries.isEmpty() -> PaneMessage("This vault has no notes.")
            else -> {
                state.selectedTag?.let { tag -> TagFilterStrip(tag, state) }
                if (state.starredFilterEnabled) StarredFilterStrip(state)
                // The tree takes the room the pane has above the Tags section, which folds away
                // under it: the explorer is the pane's reason to exist, and the tags ride along.
                if ((state.starredFilterEnabled || state.selectedTag != null) && state.visibleNotes.isEmpty()) {
                    PaneMessage(
                        if (state.starredFilterEnabled) "This vault has no starred notes."
                        else "No notes match this tag.",
                    )
                } else {
                    NoteTree(state, Modifier.weight(1f), focusSignal)
                }
                TagsSection(state)
            }
        }
    }
    if (importDialogOpen) {
        AlertDialog(
            onDismissRequest = { importDialogOpen = false },
            title = { Text("Import Markdown") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose a folder containing Markdown files or ZIP archives. Existing vault files are never replaced.")
                    OutlinedTextField(
                        value = importDestination,
                        onValueChange = { importDestination = it },
                        label = { Text("Destination folder") },
                        singleLine = true,
                    )
                    Text("Limits: 20,000 files, 32 MiB per file, 256 MiB total.", style = Onyx.type.caption)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !state.busy && importDestination.isNotBlank(),
                    onClick = {
                        scope.launch {
                            val source = services.chooseFolder("Choose Markdown import source", services.defaultVaultParent())
                            if (source != null) {
                                state.importMarkdown(source, importDestination)
                                importDialogOpen = false
                            }
                        }
                    },
                ) {
                    Text("Choose source")
                }
            },
            dismissButton = {
                TextButton(onClick = { importDialogOpen = false }) { Text("Cancel") }
            },
        )
    }
    if (state.zkPrefixerSettingsOpen) {
        AlertDialog(
            onDismissRequest = {
                if (!state.zkPrefixerSettingsBusy) state.closeZkPrefixerSettings()
            },
            title = { Text("ZK Prefixer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.zkPrefixerFormat,
                        onValueChange = state::updateZkPrefixerFormat,
                        label = { Text("ID date format") },
                        singleLine = true,
                        enabled = !state.zkPrefixerSettingsBusy,
                    )
                    Box {
                        TextButton(
                            onClick = { zkTemplateMenuOpen = true },
                            enabled = !state.zkPrefixerSettingsBusy,
                        ) {
                            Text("Template: ${state.zkPrefixerTemplate ?: "None"}")
                        }
                        DropdownMenu(
                            expanded = zkTemplateMenuOpen,
                            onDismissRequest = { zkTemplateMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("None") },
                                onClick = {
                                    state.updateZkPrefixerTemplate(null)
                                    zkTemplateMenuOpen = false
                                },
                            )
                            state.zkPrefixerTemplates.forEach { path ->
                                DropdownMenuItem(
                                    text = { Text(path) },
                                    onClick = {
                                        state.updateZkPrefixerTemplate(path)
                                        zkTemplateMenuOpen = false
                                    },
                                )
                            }
                        }
                    }
                    state.zkPrefixerSettingsError?.let { message -> ErrorBanner(message) }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = state::saveZkPrefixerSettings,
                    enabled = !state.zkPrefixerSettingsBusy,
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = state::closeZkPrefixerSettings,
                    enabled = !state.zkPrefixerSettingsBusy,
                ) {
                    Text("Cancel")
                }
            },
        )
    }
}

/**
 * The strip the tag filter leaves above the tree: what is filtered, and the way out.
 *
 * A filter that could only be undone by finding its row again would be a trap; the strip is the
 * one place that both names the view and dismisses it.
 */
@Composable
private fun TagFilterStrip(tag: String, state: OnyxDesktopState) {
    val colors = Onyx.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceMuted)
            .padding(horizontal = 20.dp, vertical = Onyx.space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
    ) {
        Text(
            text = "Notes tagged #$tag",
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "Filtering notes by tag $tag" },
            style = Onyx.type.caption,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(
            onClick = state::clearTagFilter,
            modifier = Modifier.semantics {
                contentDescription = if (state.starredFilterEnabled) "Clear tag filter" else "Show all notes"
            },
        ) {
            Text(
                if (state.starredFilterEnabled) "Clear tag" else "Show all",
                style = Onyx.type.button,
                color = colors.textSecondary,
            )
        }
    }
}

/** Names the active Starred filter and provides a direct way to clear it. */
@Composable
private fun StarredFilterStrip(state: OnyxDesktopState) {
    val colors = Onyx.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceMuted)
            .padding(horizontal = 20.dp, vertical = Onyx.space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
    ) {
        Text(
            text = "Starred notes",
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "Filtering starred notes" },
            style = Onyx.type.caption,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(
            onClick = state::toggleStarredFilter,
            modifier = Modifier.semantics {
                contentDescription = if (state.selectedTag == null) "Show all notes" else "Clear starred filter"
            },
        ) {
            Text(
                if (state.selectedTag == null) "Show all" else "Clear starred",
                style = Onyx.type.button,
                color = colors.textSecondary,
            )
        }
    }
}

/**
 * The vault's tags with their note counts, folded away under the explorer.
 *
 * The rows aggregate the listing the pane already holds — one row per distinct tag, the tag's own
 * spelling first — and clicking a row filters the tree to the notes that carry it, in the same
 * order the list was read in. Clicking the active row again is the way the filter comes off.
 */
@Composable
private fun TagsSection(state: OnyxDesktopState) {
    val colors = Onyx.colors
    val expanded = state.tagsExpanded
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = state::toggleTagsPane,
                )
                .semantics {
                    contentDescription = if (expanded) "Collapse tags" else "Expand tags"
                }
                .padding(horizontal = 20.dp, vertical = Onyx.space.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
        ) {
            DisclosureGlyph(size = 10.dp, expanded = expanded, color = colors.textSecondary)
            Text(
                text = "Tags",
                modifier = Modifier.weight(1f),
                style = Onyx.type.title,
                color = colors.textSecondary,
            )
            Text(
                text = aggregateTags(state.notes).size.toString(),
                style = Onyx.type.badge,
                color = colors.textTertiary,
            )
        }
        if (expanded) {
            val summaries = remember(state.notes) { aggregateTags(state.notes) }
            if (summaries.isEmpty()) {
                Hint("No tags in this vault.")
            } else {
                Column(Modifier.fillMaxWidth().padding(bottom = Onyx.space.sm)) {
                    summaries.forEach { summary ->
                        val active = state.selectedTag.equals(summary.tag, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (active) colors.selected else Color.Transparent)
                                .clickable(
                                    interactionSource = remember(summary.tag) { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Button,
                                    onClick = { state.toggleTagFilter(summary.tag) },
                                )
                                .semantics {
                                    contentDescription =
                                        "Tag ${summary.tag}, ${summary.count} notes"
                                }
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
                        ) {
                            Text(
                                text = "#${summary.tag}",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (active) colors.textPrimary else colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = summary.count.toString(),
                                style = Onyx.type.badge,
                                color = colors.textTertiary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The vault's structure as an Obsidian-style explorer: folders from the `tree` answer — empty ones
 * included, because an empty folder is a place to create a note — and the notes as leaf rows, every
 * level sorted folders first and then files, in natural order.
 *
 * Only folders are recorded as open here — the root level is always visible — and the folders that
 * hold the selected note start open, so a nested vault still opens compactly.
 *
 * Every row is a real focus target, so arrow keys move through the rows on screen, Left and Right
 * close and open a folder, and Enter opens the focused note (a focused folder opens and closes). The
 * ring follows the keyboard only: a pointer click clears the flag, exactly like the vault sidebar.
 *
 * A right click — or a hold, where the pointer has one button — on any row opens that row's own
 * menu, and a right click on the space below the rows opens the vault root's: creating, renaming,
 * moving and trashing belong to the row the pointer is on, so a menu never acts on a row the user
 * did not point at. The secondary button is read through the desktop pointer API, which is why this
 * composable opts in to it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun NoteTree(state: OnyxDesktopState, modifier: Modifier, focusSignal: Int) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var expanded by remember(state.openedVault) {
        mutableStateOf(folderAncestorsOf(state.selected?.path))
    }
    // A tag or Starred filter is a view of the listing, not of the structure: the filtered tree is
    // built from the matching notes alone, so folders and attachments that the filter does not
    // reach leave the tree with them.
    val rows = remember(
        state.vaultEntries,
        state.visibleNotes,
        state.selectedTag,
        state.starredFilterEnabled,
        expanded,
    ) {
        if (state.selectedTag == null && !state.starredFilterEnabled) {
            vaultTreeRows(state.vaultEntries, state.notes, expanded)
        } else {
            noteTreeRows(state.visibleNotes, expanded)
        }
    }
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
            // A file is not a note: activating it loads nothing into the pane. Its actions are the
            // context menu's — opening it with the system handler, moving it, trashing it.
            is NoteTreeRow.File -> Unit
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

    // The root of the vault is a context of its own: a right click on the space the rows do not
    // fill is a click on the vault itself, and that is where the first folder and the first note
    // of an empty one come from.
    var rootMenuOpen by remember { mutableStateOf(false) }
    // The modifier the pane hands in — the weight that leaves the Tags section its room — belongs
    // to the tree's own Box, the direct child of the pane's column; a weight deeper inside would
    // be silently ignored by the Box above it.
    Box(modifier.fillMaxSize().pointerInput(state.openedVault) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    rootMenuOpen = true
                }
            }
        }
    }) {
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
            // Every row carries its own actions on the row they act on, so a right click never has
            // to guess which note or folder is meant.
            var menuOpen by remember(row.key) { mutableStateOf(false) }
            // Two ways in, one per pointer: a secondary click where the platform has buttons, and a
            // press held down where it has a finger. Neither assumes the other exists.
            val menuModifier = Modifier.pointerInput(row.key) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            menuOpen = true
                        }
                    }
                }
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
                    onLongPress = { menuOpen = true },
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
                ExplorerRowMenu(
                    row = row,
                    expanded = menuOpen,
                    onDismiss = { menuOpen = false },
                    state = state,
                )
            }
        }
        }
        ExplorerRootMenu(
            expanded = rootMenuOpen,
            onDismiss = { rootMenuOpen = false },
            state = state,
        )
    }
}

/**
 * One row's context menu, wired to the explorer's own commands: the folder's five actions, or the
 * note's three.
 *
 * A folder is a place as well as a thing: its menu offers the two creations — a note inside it, a
 * folder inside it — beside its own rename, move and trash. A note is a leaf, so its menu holds
 * only its own three. Everything goes through the state, so the window cannot mutate the vault in
 * a way the tests do not cover.
 */
@Composable
private fun ExplorerRowMenu(
    row: NoteTreeRow,
    expanded: Boolean,
    onDismiss: () -> Unit,
    state: OnyxDesktopState,
) {
    val services = host
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        when (row) {
            is NoteTreeRow.Folder -> {
                DropdownMenuItem(
                    text = { Text("New note…") },
                    onClick = {
                        onDismiss()
                        state.beginCreateNoteIn(row.path)
                    },
                    enabled = !state.editing,
                )
                DropdownMenuItem(
                    text = { Text("New folder…") },
                    onClick = {
                        onDismiss()
                        state.beginCreateFolderIn(row.path)
                    },
                    enabled = !state.editing,
                )
            }

            is NoteTreeRow.Note -> Unit

            is NoteTreeRow.File -> {
                DropdownMenuItem(
                    text = { Text("Open externally") },
                    onClick = {
                        onDismiss()
                        openExternally(services, state, row.path)
                    },
                    enabled = !state.editing,
                )
            }
        }
        DropdownMenuItem(
            text = { Text("Rename…") },
            onClick = {
                onDismiss()
                when (row) {
                    is NoteTreeRow.Folder -> state.beginTreeRename(row.path)
                    is NoteTreeRow.Note -> state.beginTreeRename(row.note.path)
                    is NoteTreeRow.File -> state.beginTreeRename(row.path)
                }
            },
            enabled = !state.editing,
        )
        DropdownMenuItem(
            text = { Text("Move…") },
            onClick = {
                onDismiss()
                when (row) {
                    is NoteTreeRow.Folder -> state.beginTreeMove(row.path)
                    is NoteTreeRow.Note -> state.beginTreeMove(row.note.path)
                    is NoteTreeRow.File -> state.beginTreeMove(row.path)
                }
            },
            enabled = !state.editing,
        )
        DropdownMenuItem(
            text = { Text("Move to trash") },
            onClick = {
                onDismiss()
                when (row) {
                    is NoteTreeRow.Folder -> state.beginTrash(row.path)
                    is NoteTreeRow.Note -> state.beginTrash(row.note.path)
                    is NoteTreeRow.File -> state.beginTrash(row.path)
                }
            },
            enabled = !state.editing,
        )
    }
}

/**
 * Opens the vault file [path] names with the system handler, through [services].
 *
 * A host that cannot open files answers with the sentence the user reads, and the vault screen's
 * banner is where that sentence goes — the one surface the window already has for it.
 */
private fun openExternally(services: HostServices, state: OnyxDesktopState, path: String) {
    val root = state.openedVault ?: return
    state.report(services.openExternally(root.resolve(path)) ?: return)
}

/** The vault root's context menu: the two creations, on the vault itself. */
@Composable
private fun ExplorerRootMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    state: OnyxDesktopState,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text("New note…") },
            onClick = {
                onDismiss()
                state.beginCreateNoteIn("")
            },
            enabled = !state.editing,
        )
        DropdownMenuItem(
            text = { Text("New folder…") },
            onClick = {
                onDismiss()
                state.beginCreateFolderIn("")
            },
            enabled = !state.editing,
        )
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
    onLongPress: () -> Unit,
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
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = {
                    onPointerInteraction()
                    onClick()
                },
                // A touch screen has no second button, so the row's menu also opens on a hold:
                // the same actions, reachable with a finger, on a note or on a folder.
                onLongClick = {
                    onPointerInteraction()
                    onLongPress()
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

            is NoteTreeRow.File -> Row(Modifier.weight(1f)) {
                DocumentGlyph(size = 15.dp, color = colors.textSecondary)
                Spacer(Modifier.width(Onyx.space.sm))
                Column {
                    Text(
                        text = row.name,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = row.path,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
private fun NotePane(state: OnyxDesktopState, preview: LinkPreview, modifier: Modifier) {
    val shown = state.note
    val target = state.selected
    val mode = state.notePaneMode
    val graphMode = mode == NotePaneMode.Graph
    val vaultMode = mode == NotePaneMode.WholeVault
    Column(modifier) {
        PaneHeader("Note") {
            // The editor owns the pane while a draft is open, exactly as it owns the note list: a
            // switch to the graph here would hide Save and Cancel along with the text they act on.
            // The whole-vault view is not about the open note, so it stays reachable with no note
            // selected — otherwise the one picture of the entire vault would need a note open first.
            if ((target != null || vaultMode) && !state.editing) {
                OnyxSegmentedControl(
                    options = listOf("Note", "Graph", "Vault"),
                    selectedIndex = when (mode) {
                        NotePaneMode.Document -> 0
                        NotePaneMode.Graph -> 1
                        NotePaneMode.WholeVault -> 2
                    },
                    onSelect = { index ->
                        when (index) {
                            0 -> state.showDocument()
                            1 -> state.showGraph()
                            else -> state.showWholeVault()
                        }
                    },
                    descriptions = listOf(
                        "Show the note",
                        "Show the notes around the note",
                        "Show the whole vault",
                    ),
                )
                Spacer(Modifier.width(Onyx.space.sm))
            }
            // The editor writes the note body, which the graph does not show, so it belongs to the
            // document: the graph keeps tabs and the header, and nothing else of the document.
            if (!graphMode && !vaultMode && shown != null && target != null) {
                if (state.editing) {
                    TextButton(onClick = state::cancelEdit, enabled = !state.busy) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = state::save,
                        enabled = !state.busy && !state.audioRecording && !state.audioRecordingBusy,
                    ) {
                        Text("Save")
                    }
                } else {
                    TextButton(onClick = state::startEdit) {
                        Text("Edit body")
                    }
                    if (state.slideCount > 0) {
                        TextButton(onClick = state::startPresentation, enabled = !state.busy) {
                            Text("Present")
                        }
                    }
                }
            }
            // Renaming, snapshots and trashing belong to the note on screen, whichever view of it
            // the pane is showing, so they are not part of the document-only block above. The
            // whole vault is not about any one note, so it offers none of them.
            if (target != null && !vaultMode && !state.editing) {
                val isStarred = shown?.note?.starred == true
                TextButton(
                    onClick = state::toggleStarred,
                    enabled = shown != null && !state.busy,
                    modifier = Modifier.semantics {
                        contentDescription = if (isStarred) "Unstar note" else "Star note"
                    },
                ) {
                    Text(if (state.busy && shown != null) "Saving…" else if (isStarred) "Unstar" else "Star")
                }
                TextButton(
                    onClick = state::beginSnapshots,
                    enabled = !state.busy,
                ) {
                    Text("Snapshots")
                }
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
        state.starredError?.let { message ->
            ErrorBanner("Could not change starred status: $message")
        }
        // The strip only exists while something is open: an empty pane keeps its one message.
        if (state.tabs.isNotEmpty()) NoteTabStrip(state)
        when {
            vaultMode -> WholeVaultGraphPane(state, Modifier.weight(1f))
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
                NoteContent(shown, state, Modifier.weight(1f), preview = preview)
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
 * The raw body of the note, in a multiline field bound to [OnyxDesktopState.draft] and the
 * selection it reports, with one row of format commands above it.
 *
 * The draft never contains the frontmatter, so this pane cannot show, edit or duplicate it: the
 * engine keeps that block byte for byte and only replaces what follows it. The selection travels
 * with the text because the format commands need where the user is standing; the field reports it
 * on every change and the state answers the new text and caret together.
 */
@Composable
private fun NoteEditor(shown: ShowResult, state: OnyxDesktopState, modifier: Modifier) {
    val services = host
    var livePreview by remember(shown.path) { mutableStateOf(true) }
    Column(modifier.padding(horizontal = 32.dp, vertical = 24.dp)) {
        Text(text = shown.title, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Editing the body of ${shown.path}. The frontmatter stays as it is and is not " +
                "editable here; Save or Cancel to leave the editor.",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        val focusRequester = remember { FocusRequester() }
        var templateDialogWasOpen by remember { mutableStateOf(false) }
        LaunchedEffect(state.templateDialogOpen) {
            if (templateDialogWasOpen && !state.templateDialogOpen) focusRequester.requestFocus()
            templateDialogWasOpen = state.templateDialogOpen
        }
        FormatToolbar(state, focusRequester, services)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = livePreview,
                onClick = { livePreview = true },
                label = { Text("Live Preview") },
            )
            FilterChip(
                selected = !livePreview,
                onClick = { livePreview = false },
                label = { Text("Source") },
            )
        }
        state.audioRecordingError?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (state.slashCommandContext != null) {
            Spacer(Modifier.height(8.dp))
            SlashCommandMenu(state, focusRequester)
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(8.dp))
        val editorSelection = if (state.draftSelection.first == state.draftSelection.last) {
            // A caret: a collapsed range, which may sit after the last character.
            TextRange(state.draftSelection.first)
        } else {
            TextRange(state.draftSelection.first, state.draftSelection.last + 1)
        }
        val presentation = remember(state.draft, editorSelection, livePreview) {
            markdownEditorPresentation(
                source = state.draft,
                selectionStart = editorSelection.start,
                selectionEndExclusive = editorSelection.end,
                livePreview = livePreview,
            )
        }
        OutlinedTextField(
            value = TextFieldValue(
                text = state.draft,
                selection = editorSelection,
            ),
            onValueChange = { value ->
                state.updateDraft(value.text, composeSelectionToEdit(value.text, value.selection))
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (state.slashCommandContext == null || event.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        when (event.key) {
                            Key.DirectionDown -> {
                                state.moveSlashCommandSelection(1)
                                true
                            }

                            Key.DirectionUp -> {
                                state.moveSlashCommandSelection(-1)
                                true
                            }

                            Key.Enter, Key.NumPadEnter -> {
                                state.slashCommandOptions
                                    .getOrNull(state.slashCommandSelection)
                                    ?.let { state.runSlashCommand(it.spec.id) }
                                true
                            }

                            Key.Escape -> {
                                state.dismissSlashCommand()
                                true
                            }

                            else -> false
                        }
                    }
                },
            label = { Text("Body") },
            placeholder = { Text("Write the note body as Markdown.") },
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = if (livePreview) FontFamily.Default else FontFamily.Monospace,
            ),
            visualTransformation = MarkdownEditorVisualTransformation(
                presentation = presentation,
                linkColor = MaterialTheme.colorScheme.primary,
                codeBackground = MaterialTheme.colorScheme.surfaceVariant,
            ),
        )
        val wordCount = countWords(state.draft)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = editorPositionLabel(state.draft, editorSelection),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "$wordCount ${if (wordCount == 1) "word" else "words"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.templateDialogOpen) TemplatesDialog(state)
    }
}

/** Fuzzy command suggestions for the active slash token in [NoteEditor]. */
@Composable
private fun SlashCommandMenu(state: OnyxDesktopState, focusRequester: FocusRequester) {
    val options = state.slashCommandOptions
    val listState = rememberLazyListState()
    LaunchedEffect(state.slashCommandSelection, options.size) {
        if (options.isNotEmpty()) {
            listState.animateScrollToItem(state.slashCommandSelection.coerceIn(options.indices))
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Onyx.radius.panel),
        color = Onyx.colors.surface,
        border = BorderStroke(1.dp, Onyx.colors.borderStrong),
    ) {
        if (options.isEmpty()) {
            PaletteMessage("No matching commands.")
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = PALETTE_RESULTS_HEIGHT),
            ) {
                itemsIndexed(options, key = { _, command -> command.spec.id }) { index, command ->
                    PaletteRow(
                        title = command.spec.title,
                        subtitle = null,
                        highlighted = index == state.slashCommandSelection,
                        onClick = {
                            state.runSlashCommand(command.spec.id)
                            if (state.editing) focusRequester.requestFocus()
                        },
                    )
                }
            }
        }
    }
}

internal fun editorPositionLabel(text: String, selection: TextRange): String {
    val offset = selection.end.coerceIn(0, text.length)
    var line = 1
    var column = 1
    for (index in 0 until offset) {
        if (text[index] == '\n') {
            line++
            column = 1
        } else {
            column++
        }
    }
    return "Ln $line, Col $column"
}

/**
 * One row of format commands above the editor, for the commands the keyboard hides.
 *
 * The buttons call the same pure toggles the chords call, so the two ways in cannot disagree. A
 * click takes the focus from the field, so every button hands it back: the caret is already in
 * the state, and the next keystroke belongs to the text, not to the toolbar.
 */
@Composable
private fun FormatToolbar(state: OnyxDesktopState, focusRequester: FocusRequester, services: HostServices) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.xs),
    ) {
        if (services.supportsAudioRecording) {
            TextButton(
                onClick = {
                    if (state.audioRecording) state.stopAudioRecording()
                    else state.startAudioRecording(services)
                    focusRequester.requestFocus()
                },
                enabled = !state.audioRecordingBusy,
                modifier = Modifier.semantics {
                    contentDescription = if (state.audioRecording) "Stop audio recording" else "Record audio"
                },
            ) {
                Text(if (state.audioRecordingBusy) "Saving audio…" else if (state.audioRecording) "Stop" else "Record")
            }
        }
        FormatButton("Toggle bold", "B", focusRequester, state, ::toggleBold)
        FormatButton("Toggle italic", "I", focusRequester, state, ::toggleItalic)
        FormatButton("Toggle strikethrough", "S", focusRequester, state, ::toggleStrikethrough)
        FormatButton("Toggle highlight", "==", focusRequester, state, ::toggleHighlight)
        FormatButton("Toggle inline code", "<>", focusRequester, state, ::toggleInlineCode)
        FormatButton("Heading 1", "H1", focusRequester, state, ::heading1)
        FormatButton("Heading 2", "H2", focusRequester, state, ::heading2)
        FormatButton("Heading 3", "H3", focusRequester, state, ::heading3)
        FormatButton("Remove heading", "Hx", focusRequester, state, ::removeHeading)
        FormatButton("Toggle blockquote", ">", focusRequester, state, ::toggleBlockquote)
        FormatButton("Toggle bullet list", "•", focusRequester, state, ::toggleBulletList)
        FormatButton("Toggle numbered list", "1.", focusRequester, state, ::toggleNumberedList)
        FormatButton("Toggle task checkbox", "☑", focusRequester, state, ::toggleTaskCheckbox)
        FormatButton("Toggle wikilink", "[[ ]]", focusRequester, state, ::toggleWikiLink)
        FormatButton("Insert markdown link", "Link", focusRequester, state, ::toggleMarkdownLink)
        TextButton(
            onClick = state::openTemplateSelector,
            modifier = Modifier.semantics { contentDescription = "Insert template" },
        ) {
            Text("Insert template", style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** One format command as a small labelled button that returns the focus to the text field. */
@Composable
private fun FormatButton(
    description: String,
    label: String,
    focusRequester: FocusRequester,
    state: OnyxDesktopState,
    format: EditorFormat,
) {
    TextButton(
        onClick = {
            state.applyEditorFormat(format)
            focusRequester.requestFocus()
        },
        modifier = Modifier.semantics { contentDescription = description },
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * The text field's selection as the editor's `first..last` character range, caret included.
 *
 * A Compose selection is a half-open `TextRange`, possibly reversed; the editor's convention is
 * the characters `first..last` inclusive, with `first == last` for the caret between characters —
 * which may sit after the last character, so a collapsed range never gains a character. Every
 * offset is clamped into the text it belongs to, so a value arriving with the text it was measured
 * against already replaced cannot put the caret outside it.
 */
private fun composeSelectionToEdit(text: String, selection: TextRange): IntRange {
    val lower = minOf(selection.start, selection.end)
    val upper = maxOf(selection.start, selection.end)
    if (lower == upper) return lower.coerceIn(0, text.length).let { it..it }
    val last = (upper - 1).coerceIn(0, text.length)
    return lower.coerceIn(0, last)..last
}

@Composable
private fun NoteContent(
    shown: ShowResult,
    state: OnyxDesktopState,
    modifier: Modifier,
    preview: LinkPreview? = null,
) {
    val services = host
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
        // The section is drawn even for a note without frontmatter: the way to add the first key
        // is part of the panel, and a panel that could only show keys would not be one. The rows
        // are the preview — the frontmatter with the panel's staged rows over it — so a staged edit
        // is on screen before it is applied.
        Spacer(Modifier.height(16.dp))
        PropertiesSection(properties = state.displayedProperties, path = shown.path, state = state)
        Spacer(Modifier.height(20.dp))
        HorizontalDivider()
        Spacer(Modifier.height(20.dp))
        // The body is parsed exactly as the engine read it — not trimmed — because a task item
        // records the line it was written on, and the checkbox toggle edits that line of this same
        // text; a trimmed copy could shift the numbering and turn a click into a refusal.
        val body = noteBody(shown.source)
        if (body.isBlank()) {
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
                LaunchedEffect(shown.path, body, document) {
                    state.publishOutline(shown.path, body, document)
                }
                SelectionContainer {
                    MarkdownBody(
                        document = document,
                        exists = { target -> state.resolve(target) != null },
                        onWikilink = { target -> state.resolve(target)?.let { state.select(it) } },
                        // This page is the root of every embed chain it draws, so the chain starts
                        // with the note itself: a note embedding itself stops at once.
                        embeds = noteEmbedViews(services, state),
                        chain = listOf(shown.path),
                        // The note the user has open is the one body a checkbox may write into:
                        // the click goes through the state's toggle, which refuses while a draft
                        // holds the note. A transcluded body renders without this path.
                        onTaskToggle = { line -> state.toggleTaskCheckbox(line) },
                        preview = preview,
                        headingJump = state.outlineJumpRequest?.takeIf { it.path == shown.path },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        HorizontalDivider()
        // The note's own Links section left the body when the outgoing links became a pane of
        // their own: the third pane lists them, under the backlinks, and the body does not repeat
        // what the pane beside it already says.
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * The note's frontmatter as a collapsible table of editable rows.
 *
 * The header is the whole control, so a click anywhere on it folds the section away; whether it
 * starts folded is the state's decision (see [PROPERTIES_EXPANDED_MAX_KEYS]) and the user's choice
 * is remembered for the session. The rows keep the order the engine published and are laid out with
 * weights, so a long value wraps inside the pane instead of widening it.
 *
 * A row is read until it is edited: the value itself opens the inline editor, and the row's own
 * menu holds the same Edit and the Remove that a key cannot be edited out of. A value the panel
 * cannot carry faithfully ([com.dallay.onyx.engine.editableText] answers `null`) is shown without an
 * editor, and the last row is always the way to add a key the note does not have.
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
    val editor = state.propertyEditor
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
            if (state.propertyDrafts.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Onyx.space.xs, vertical = Onyx.space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
                ) {
                    Box(modifier = Modifier.semantics { contentDescription = "Apply property changes" }) {
                        OnyxPrimaryButton(
                            label = "Apply ${state.propertyDrafts.size}",
                            onClick = state::applyProperties,
                            enabled = !state.propertyBusy,
                        )
                    }
                    Box(modifier = Modifier.semantics { contentDescription = "Discard property changes" }) {
                        OnyxSecondaryButton(
                            label = "Discard",
                            onClick = state::discardPropertyDrafts,
                            enabled = !state.propertyBusy,
                        )
                    }
                }
            }
            properties.forEach { property ->
                if (editor != null && !editor.adding && !editor.renaming && editor.key == property.key) {
                    PropertyEditorRow(editor = editor, state = state)
                } else {
                    PropertyRow(property = property, state = state)
                }
            }
            when {
                editor != null && (editor.adding || editor.renaming) ->
                    PropertyEditorRow(editor = editor, state = state)

                state.propertyBusy -> Hint("Saving the properties…")
                else -> AddPropertyRow(state)
            }
            state.propertyError?.let { message ->
                Text(
                    text = message,
                    modifier = Modifier.padding(horizontal = Onyx.space.xs, vertical = Onyx.space.xs),
                    style = Onyx.type.caption,
                    color = colors.dangerText,
                )
            }
        }
    }
}

/**
 * One frontmatter key and its value: the key (click to rename it), its type, the value on the right
 * and the row's menu.
 *
 * The value's control is the one its type asks for: a checkbox row toggles directly, every other
 * editable row opens the inline editor on click, and a nested mapping is shown without an editor.
 * A row the panel has staged but not applied yet carries a marker, so the draft is never mistaken
 * for the file.
 */
@Composable
private fun PropertyRow(property: NoteProperty, state: OnyxDesktopState) {
    val colors = Onyx.colors
    val type = propertyTypeOf(property.value)
    val editable = propertyDraftText(property.value)
    val staged = state.propertyDrafts.any { it.key == property.key || it.originalKey == property.key }
    var menuOpen by remember(property.key) { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = Onyx.space.xs, horizontal = Onyx.space.xs),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
    ) {
        Column(modifier = Modifier.weight(PROPERTY_KEY_WEIGHT)) {
            Text(
                text = property.key,
                modifier = Modifier
                    .clip(RoundedCornerShape(Onyx.radius.chip))
                    .clickable(role = Role.Button) { state.beginPropertyRename(property.key) }
                    .semantics { contentDescription = "Rename ${property.key}" },
                style = Onyx.type.caption,
                color = colors.textSecondary,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Onyx.space.xs),
            ) {
                Text(text = type.label, style = Onyx.type.badge, color = colors.textTertiary)
                if (staged) {
                    Text(
                        text = "staged",
                        modifier = Modifier.semantics {
                            contentDescription = "${property.key} has staged changes"
                        },
                        style = Onyx.type.badge,
                        color = colors.accent,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .weight(1f - PROPERTY_KEY_WEIGHT)
                .then(
                    if (editable == null || type == PropertyType.Checkbox) {
                        Modifier
                    } else {
                        Modifier
                            .clip(RoundedCornerShape(Onyx.radius.chip))
                            .clickable(role = Role.Button) { state.beginPropertyEdit(property) }
                            .semantics { contentDescription = "Edit ${property.key}" }
                    },
                ),
        ) {
            if (type == PropertyType.Checkbox) {
                PropertyCheckboxRow(property = property, state = state)
            } else {
                Column {
                    PropertyValueView(property.value)
                    if (editable == null) {
                        Text(
                            text = "Not editable here",
                            style = Onyx.type.badge,
                            color = colors.textTertiary,
                        )
                    }
                }
            }
        }
        Box {
            OnyxGlyphButton(
                description = "Actions for ${property.key}",
                onClick = { menuOpen = true },
                size = 18.dp,
            ) { color -> MoreGlyph(size = 12.dp, color = color) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Edit…") },
                    onClick = {
                        menuOpen = false
                        state.beginPropertyEdit(property)
                    },
                    enabled = editable != null && type != PropertyType.Checkbox && !state.propertyBusy,
                )
                DropdownMenuItem(
                    text = { Text("Rename…") },
                    onClick = {
                        menuOpen = false
                        state.beginPropertyRename(property.key)
                    },
                    enabled = !state.propertyBusy,
                )
                PropertyType.entries.forEach { target ->
                    DropdownMenuItem(
                        text = { Text("Change type to ${target.label}") },
                        onClick = {
                            menuOpen = false
                            state.changePropertyType(property.key, target)
                        },
                        enabled = target != type && !state.propertyBusy,
                    )
                }
                DropdownMenuItem(
                    text = { Text("Remove") },
                    onClick = {
                        menuOpen = false
                        state.removeProperty(property.key)
                    },
                    enabled = !state.propertyBusy,
                )
            }
        }
    }
}

/** A boolean row's control: the checkbox itself, whose click stages the flipped boolean. */
@Composable
private fun PropertyCheckboxRow(property: NoteProperty, state: OnyxDesktopState) {
    val bool = property.value as NotePropertyValue.Bool
    Checkbox(
        checked = bool.value,
        onCheckedChange = { state.togglePropertyCheckbox(property.key) },
        enabled = !state.propertyBusy,
        modifier = Modifier.semantics { contentDescription = "Toggle ${property.key}" },
    )
}

/** The way to add a key the note does not have: one row that opens the editor on an empty one. */
@Composable
private fun AddPropertyRow(state: OnyxDesktopState) {
    val colors = Onyx.colors
    TextButton(
        onClick = state::beginPropertyAdd,
        enabled = !state.propertyBusy,
    ) {
        Text(text = "+ Add property", style = Onyx.type.caption, color = colors.textSecondary)
    }
}

/**
 * The Properties panel's inline editor: the key it belongs to, a field for the value, and Stage and
 * Cancel.
 *
 * The text is the only thing this holds. What a draft becomes, which refusals happen before a row
 * is staged and what the panel shows afterwards are all [OnyxDesktopState.stageProperty]'s, so the
 * two ways to finish an edit — the buttons and the keyboard — cannot disagree. Enter stages and
 * Escape cancels. A renaming editor only holds the key field; an adding one holds the key field and
 * the type to add the row as.
 */
@Composable
private fun PropertyEditorRow(editor: PropertyEditor, state: OnyxDesktopState) {
    val colors = Onyx.colors
    val valueFocus = remember(editor.key, editor.adding, editor.renaming) { FocusRequester() }
    val keyFocus = remember(editor.key, editor.adding, editor.renaming) { FocusRequester() }
    val editorType = if (editor.adding) editor.addType else propertyTypeOf(editor.value ?: NotePropertyValue.Text(""))
    LaunchedEffect(editor.key, editor.adding, editor.renaming) {
        if (editor.adding || editor.renaming) keyFocus.requestFocus() else valueFocus.requestFocus()
    }

    fun stage() {
        if (editor.renaming) state.stagePropertyRename() else state.stageProperty()
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.Enter, Key.NumPadEnter -> {
                stage()
                true
            }

            Key.Escape -> {
                state.cancelPropertyEdit()
                true
            }

            else -> false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onPreviewKeyEvent(::handleKey)
            .padding(vertical = Onyx.space.xs, horizontal = Onyx.space.xs),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.sm),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
        ) {
            if (editor.adding || editor.renaming) {
                PropertyField(
                    value = editor.keyDraft,
                    onValueChange = state::updatePropertyKeyDraft,
                    hint = if (editor.adding) "Key" else "New name",
                    modifier = Modifier.weight(PROPERTY_KEY_WEIGHT).focusRequester(keyFocus),
                )
            } else {
                Text(
                    text = editor.key,
                    modifier = Modifier.weight(PROPERTY_KEY_WEIGHT),
                    style = Onyx.type.caption,
                    color = colors.textSecondary,
                )
            }
            if (!editor.renaming && (!editor.adding || editorType == PropertyType.Date)) {
                Row(
                    modifier = Modifier.weight(1f - PROPERTY_KEY_WEIGHT),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Onyx.space.xs),
                ) {
                    PropertyField(
                        value = editor.draft,
                        onValueChange = state::updatePropertyDraft,
                        hint = when (editorType) {
                            PropertyType.List -> "One item per line"
                            PropertyType.Number -> "Number"
                            PropertyType.Date -> "YYYY-MM-DD"
                            else -> "Value"
                        },
                        singleLine = editorType != PropertyType.List,
                        modifier = Modifier
                            .weight(1f)
                            .then(if (editor.adding || editor.renaming) Modifier else Modifier.focusRequester(valueFocus)),
                    )
                    if (editorType == PropertyType.Date) {
                        DatePropertyPicker(
                            value = editor.draft,
                            propertyKey = editor.keyDraft.ifBlank { editor.key },
                            onDateSelected = state::updatePropertyDraft,
                        )
                    }
                }
            }
        }
        if (editor.adding) {
            OnyxSegmentedControl(
                options = PropertyType.entries.map { it.label },
                selectedIndex = PropertyType.entries.indexOf(editor.addType),
                onSelect = { index -> state.updatePropertyAddType(PropertyType.entries[index]) },
                descriptions = PropertyType.entries.map { "Add as ${it.label}" },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm)) {
            OnyxPrimaryButton(
                label = if (state.propertyBusy) "Saving…" else "Stage",
                onClick = ::stage,
                enabled = !state.propertyBusy,
            )
            OnyxSecondaryButton(
                label = "Cancel",
                onClick = state::cancelPropertyEdit,
                enabled = !state.propertyBusy,
            )
        }
    }
}

/** A calendar picker that writes the same date-only ISO string as the text field. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatePropertyPicker(
    value: String,
    propertyKey: String,
    onDateSelected: (String) -> Unit,
) {
    var pickerOpen by remember(propertyKey) { mutableStateOf(false) }
    TextButton(
        onClick = { pickerOpen = true },
        modifier = Modifier.semantics { contentDescription = "Choose date for $propertyKey" },
    ) {
        Text("Choose date", style = Onyx.type.caption)
    }
    if (pickerOpen) {
        val initialDate = propertyDateToUtcMillis(value)?.takeIf { millis ->
            propertyDateFromUtcMillis(millis).take(4).toIntOrNull() in DatePickerDefaults.YearRange
        }
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = initialDate)
        DatePickerDialog(
            onDismissRequest = { pickerOpen = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { selected ->
                            onDateSelected(propertyDateFromUtcMillis(selected))
                        }
                        pickerOpen = false
                    },
                    enabled = pickerState.selectedDateMillis != null,
                ) {
                    Text("Select")
                }
            },
            dismissButton = {
                TextButton(onClick = { pickerOpen = false }) { Text("Cancel") }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

/**
 * A one-line field of the Properties editor, as compact as the row it sits in.
 *
 * Material's outlined field reserves the height of a form; a table cell is not a form, so this is
 * the bare text field with the panel's own hairline around it and the hint drawn where a value would
 * be. [hint] is also the field's accessible name.
 */
@Composable
private fun PropertyField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
) {
    val colors = Onyx.colors
    val shape = RoundedCornerShape(Onyx.radius.chip)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .border(1.dp, colors.borderStrong, shape)
            .clip(shape)
            .padding(horizontal = Onyx.space.sm, vertical = Onyx.space.xs)
            .semantics { contentDescription = hint },
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.textPrimary),
        cursorBrush = SolidColor(colors.accent),
        singleLine = singleLine,
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textTertiary,
                    )
                }
                inner()
            }
        },
    )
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
    val services = host
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.xs),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
    ) {
        items.forEach { item ->
            val address = (item as? NotePropertyValue.Text)?.takeIf { it.isWebAddress }
            OnyxBadge(
                text = item.compact,
                onClick = address?.let { web -> { services.openUrl(web.text) } },
            )
        }
    }
}

/**
 * An `http`/`https` value: an underlined accent that hands the address to the system browser.
 *
 * The opening is the host's, not the screen's: a macOS window asks the workspace to open the
 * address and an Android activity starts an intent, and neither is a thing this file can spell.
 */
@Composable
private fun WebAddress(address: String) {
    val colors = Onyx.colors
    val services = host
    Text(
        text = address,
        modifier = Modifier.clickable(role = Role.Button) { services.openUrl(address) },
        style = MaterialTheme.typography.bodyMedium,
        color = colors.accent,
        textDecoration = TextDecoration.Underline,
    )
}

/**
 * The third pane: backlinks, notes that mention the open one, and its outgoing links.
 *
 * Each section keeps a weight of its own, so a long list in one never pushes the others off the
 * pane.
 */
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
        OutlineSection(state, Modifier.weight(0.22f).fillMaxWidth())
        HorizontalDivider()
        Column(Modifier.weight(0.26f).fillMaxWidth()) {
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
        HorizontalDivider()
        UnlinkedMentionsSection(state, Modifier.weight(0.26f).fillMaxWidth())
        HorizontalDivider()
        OutgoingLinksSection(state, Modifier.weight(0.26f).fillMaxWidth())
    }
}

/** Heading navigation and section reordering for the selected note. */
@Composable
private fun OutlineSection(state: OnyxDesktopState, modifier: Modifier) {
    val selected = state.selected
    val headings = state.outlineHeadings
    val listState = rememberLazyListState()
    var draggingLine by remember(selected?.path) { mutableStateOf<Int?>(null) }
    var dropLine by remember(selected?.path) { mutableStateOf<Int?>(null) }
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Outline", modifier = Modifier.weight(1f).padding(vertical = 10.dp), style = MaterialTheme.typography.titleSmall)
            Text(headings.size.toString(), style = Onyx.type.badge, color = Onyx.colors.textTertiary)
        }
        when {
            selected == null -> PaneMessage("Select a note to see its outline.")
            state.editing -> PaneMessage("Close the editor to use the outline.")
            state.busy -> PaneMessage("Updating the outline…")
            headings.isEmpty() -> PaneMessage("No headings in this note.")
            else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(headings, key = { _, heading -> heading.line }) { index, heading ->
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(28.dp)
                                .height(40.dp)
                                .pointerInput(selected.path, heading.line, headings) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            draggingLine = heading.line
                                            dropLine = heading.line
                                        },
                                        onDragEnd = {
                                            val from = draggingLine
                                            val to = dropLine
                                            if (from != null && to != null && from != to) {
                                                state.moveOutlineHeading(selected.path, from, to)
                                            }
                                            draggingLine = null
                                            dropLine = null
                                        },
                                        onDragCancel = {
                                            draggingLine = null
                                            dropLine = null
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            val source = listState.layoutInfo.visibleItemsInfo
                                                .firstOrNull { it.key == heading.line }
                                                ?: return@detectDragGesturesAfterLongPress
                                            val y = source.offset + change.position.y.toInt()
                                            val target = listState.layoutInfo.visibleItemsInfo
                                                .firstOrNull { y in it.offset..(it.offset + it.size) }
                                            target?.let { dropLine = headings.getOrNull(it.index)?.line }
                                        },
                                    )
                                }
                                .semantics { contentDescription = "Drag ${heading.title} to reorder" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("⠿", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(
                            onClick = { state.jumpToHeading(selected.path, heading.line) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = heading.title,
                                modifier = Modifier.fillMaxWidth().padding(
                                    start = 8.dp * (heading.level - 1).coerceAtMost(5).toFloat(),
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = {
                                headings.getOrNull(index - 1)?.let {
                                    state.moveOutlineHeading(selected.path, heading.line, it.line)
                                }
                            },
                            enabled = index > 0 && !state.busy,
                            modifier = Modifier.semantics { contentDescription = "Move ${heading.title} up" },
                        ) { Text("↑") }
                        TextButton(
                            onClick = {
                                headings.getOrNull(index + 1)?.let {
                                    state.moveOutlineHeading(selected.path, heading.line, it.line)
                                }
                            },
                            enabled = index < headings.lastIndex && !state.busy,
                            modifier = Modifier.semantics { contentDescription = "Move ${heading.title} down" },
                        ) { Text("↓") }
                    }
                }
            }
        }
    }
}

/** Notes whose prose mentions this note without linking to it. */
@Composable
private fun UnlinkedMentionsSection(state: OnyxDesktopState, modifier: Modifier) {
    Column(modifier) {
        Text(
            text = "Unlinked mentions",
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 8.dp),
            style = MaterialTheme.typography.titleSmall,
        )
        when {
            state.selected == null -> PaneMessage("Select a note to see unlinked mentions.")
            state.unlinkedMentionsError != null ->
                PaneMessage("Unlinked mentions are unavailable: ${state.unlinkedMentionsError}")
            state.unlinkedMentionsBusy -> PaneMessage("Looking for notes that mention this one…")
            state.unlinkedMentions.isEmpty() -> PaneMessage("No unlinked mentions found.")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(state.unlinkedMentions, key = { it.source.path }) { mention ->
                    UnlinkedMentionRow(mention) { state.select(mention.source) }
                }
            }
        }
    }
}

/**
 * The notes the open note links to, one row per distinct destination in the note's own order.
 *
 * A row for a destination the vault can name navigates to it, exactly as a wikilink in the body
 * does; a destination nothing answers to stays on the pane, in the same dulled shape the note body
 * gives a dangling wikilink, so the two lists speak about broken links the same way.
 */
@Composable
private fun OutgoingLinksSection(state: OnyxDesktopState, modifier: Modifier) {
    val colors = Onyx.colors
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Outgoing links",
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = state.note?.links?.size?.toString() ?: "0",
                style = Onyx.type.badge,
                color = colors.textTertiary,
            )
        }
        val shown = state.note
        when {
            shown == null -> Unit
            shown.links.isEmpty() -> Hint("This note links nowhere.")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(distinctLinks(shown.links), key = { it }) { link ->
                    OutgoingLinkRow(link = link, state = state)
                }
            }
        }
    }
}

/** One destination of the open note: a way in when the vault names it, dulled when it does not. */
@Composable
private fun OutgoingLinkRow(link: String, state: OnyxDesktopState) {
    val colors = Onyx.colors
    val target = state.resolve(link)
    if (target == null) {
        // The same two tokens the note body gives a wikilink that resolves to nothing: the ink
        // dulled and the inline-code surface behind it, so a broken link reads as one everywhere.
        Text(
            text = link,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .semantics { contentDescription = "Unresolved link: $link" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    Text(
        text = link,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = { state.select(target) })
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .semantics { contentDescription = "Outgoing link: $link" },
        style = MaterialTheme.typography.bodyMedium,
        color = colors.accent,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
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

@Composable
private fun UnlinkedMentionRow(mention: UnlinkedMention, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .semantics {
                contentDescription = "Unlinked mention: ${mention.source.title}, ${mention.term}"
            },
    ) {
        Text(
            text = mention.source.title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${mention.source.kind} · mentions “${mention.term}”",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The embed context every rendering of a note body in this window shares: the open note pane, a
 * transclusion inside it, and the page preview popover.
 *
 * One construction rather than three: a host that cannot decode images, or cannot open files,
 * answers the same everywhere, and the vault resolution rules are stated once.
 */
internal fun noteEmbedViews(services: HostServices, state: OnyxDesktopState): EmbedViews = EmbedViews(
    resolve = { target -> state.resolveEmbed(target) },
    noteBody = { path -> state.embedNoteBody(path) },
    loadImage = { path, targetWidthPx ->
        val root = state.openedVault ?: return@EmbedViews null
        withContext(Dispatchers.IO) {
            runCatching { services.decodeImage(root.resolve(path), targetWidthPx) }
                .getOrNull()
        }
    },
    loadRemoteImage = { address, targetWidthPx ->
        services.loadRemoteImage(address, targetWidthPx)
    },
    resolveMedia = { path ->
        val root = state.openedVault ?: return@EmbedViews null
        withContext(Dispatchers.IO) { resolveVaultMediaPath(root, path) }
    },
    open = { path ->
        val root = state.openedVault
            ?: return@EmbedViews "The vault is not open, so there is no file to open."
        services.openExternally(root.resolve(path))
    },
)

/**
 * The page preview's popover: the target note's own rendered body, in a small card where the
 * pointer entered the link.
 *
 * It renders exactly what the note pane renders — the same Markdown renderer, the same embeds —
 * but read-only: no checkbox writes through it (a transcluded body never carries that path), and
 * it never hosts a preview of its own, so hovering a link inside a preview does not stack another
 * popover. Its wikilinks still navigate, which is how a reader follows a chain without opening
 * every note of it.
 */
@Composable
private fun PagePreviewPopover(state: OnyxDesktopState, target: String, position: Offset) {
    val resolved = state.resolve(target) ?: return
    val colors = Onyx.colors
    Popup(
        alignment = Alignment.TopStart,
        // The card opens at the pointer itself, a line below it, inside the text block that
        // reported the hover; Compose keeps the popup window inside the screen's bounds.
        offset = IntOffset(position.x.roundToInt() + 12, position.y.roundToInt() + 24),
        properties = PopupProperties(focusable = false),
    ) {
        Surface(
            shape = RoundedCornerShape(Onyx.radius.control),
            color = colors.window,
            border = BorderStroke(1.dp, colors.borderStrong),
            shadowElevation = 8.dp,
        ) {
            Column(
                Modifier
                    .width(PREVIEW_WIDTH)
                    .heightIn(max = PREVIEW_MAX_HEIGHT)
                    .semantics { contentDescription = "Preview of ${resolved.title}" },
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(
                        text = resolved.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = resolved.path,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider()
                PagePreviewBody(state, resolved)
            }
        }
    }
}

/** How wide a preview popover is, and how tall it may grow before it stops at. */
private val PREVIEW_WIDTH = 340.dp
private val PREVIEW_MAX_HEIGHT = 420.dp

/** The rendered body of a preview popover, read off the frame and parsed off the frame like the pane's. */
@Composable
private fun PagePreviewBody(state: OnyxDesktopState, note: NoteRef) {
    val services = host
    val scope = rememberCoroutineScope()
    val loader = remember(note.path) { NoteBodyLoader(scope) }
    val body by produceState<String?>(initialValue = null, key1 = note.path) {
        value = state.embedNoteBody(note.path)
    }
    LaunchedEffect(body) { body?.let { loader.load(it) } }
    val document = loader.document
    when {
        body == null -> PreviewNotice("Loading ${note.title}…")
        document == null -> PreviewNotice("Formatting ${note.title}…")
        bodyBlocks(document).isEmpty() -> PreviewNotice("This note has no body.")
        else -> Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            MarkdownBody(
                document = document,
                exists = { target -> state.resolve(target) != null },
                onWikilink = { target -> state.resolve(target)?.let { state.select(it) } },
                embeds = noteEmbedViews(services, state),
                // The preview is the root of its own embed chain: a note that embeds itself
                // through a preview stops at once, exactly as it does on the page.
                chain = listOf(note.path),
            )
        }
    }
}

/** One quiet sentence inside a preview popover while it loads or has nothing to show. */
@Composable
private fun PreviewNotice(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The header of one pane: its title, and its actions on the right.
 *
 * The actions wrap rather than overflow: a phone's note pane offers five of them and one line of
 * them does not fit, so a second line is what keeps every one of them reachable. On a window they
 * stay on the one line they always used, because they fit there.
 */
@OptIn(ExperimentalLayoutApi::class)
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
        if (action != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Onyx.space.xxs),
                verticalArrangement = Arrangement.spacedBy(Onyx.space.xxs),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                action()
            }
        }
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
private fun Hint(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
