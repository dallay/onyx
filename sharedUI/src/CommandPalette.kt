package com.dallay.onyx

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/**
 * The command palette: Obsidian's `Cmd+P` — `Ctrl+P` elsewhere — over the commands this window
 * already has.
 *
 * It is the quick switcher's sibling on the same shared palette machinery ([PaletteSurface],
 * [PaletteRow], `paletteKeyHandler`): a field over the panes, the keyboard taken, Escape to leave.
 * What it lists is the command registry below — one list per window, built from the state functions
 * that already exist — and running a row calls that command exactly as its button or chord would.
 * The list is **flat**, filtered by the query, in registry order; no grouping, so the order of the
 * registry is the order the user learns.
 *
 * **Matching** is the switcher's own rule: the engine's `search` normalisation — trim, lowercase,
 * substring — stated in Kotlin for the command titles, which live on this side. An empty query
 * lists every command, like Obsidian's palette does.
 *
 * **Availability** is context, not a permission: editor commands only while a draft is open, file
 * commands only with a vault open, and a command the state would refuse (creating a note over an
 * unsaved draft, opening the quick switcher while editing) is not listed at all. The user is never
 * shown a command that only answers with an error.
 */
internal fun matchesPaletteQuery(query: String, title: String): Boolean {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return true
    return title.trim().lowercase().contains(needle)
}

/**
 * What a command needs to know about the window, decided before it runs.
 *
 * The registry is decided from this and from nothing else, so the palette's list is a pure function
 * of the window's context — testable on the JVM without a composition — and the run wiring maps an
 * id onto the state function the command stands for.
 */
internal data class PaletteContext(
    /** Whether a vault is open: what every file command needs. */
    val vaultOpen: Boolean,
    /** Whether the open vault's Markdown listing contains any notes. */
    val hasNotes: Boolean,
    /** Whether the body editor holds a draft: what the editor commands need. */
    val editing: Boolean,
    /** Whether a note is selected: what the selection commands need. */
    val hasSelection: Boolean,
    /** Whether a note payload is on screen: what starting an edit needs. */
    val hasNote: Boolean,
    /** Whether the pane shows anything but the document: what going back needs. */
    val showingGraph: Boolean,
    /** Whether any tab is open: what closing one needs. */
    val hasTabs: Boolean,
)

/** One command of the palette: its id, the title the user reads, and when it is available. */
internal data class PaletteCommandSpec(
    /** The stable id the run wiring maps onto a state function. */
    val id: String,
    /** The title the palette lists and the query matches against. */
    val title: String,
    /** The shortcut the command shares with the keyboard, or `null` when it has none. */
    val shortcut: AppShortcutAction? = null,
    /** Whether this command is available in [context]. */
    val available: (PaletteContext) -> Boolean,
)

/**
 * The command registry, in the order the palette lists it.
 *
 * Every command here goes through a state function that already exists — creating, choosing a
 * random note, renaming, trashing, the editor formats, template insertion, the pane modes — so the
 * palette adds no way to change the vault that the window did not already have. `Open command
 * palette` lists itself, which is how the chord it shares (`Mod+P`) is discoverable from the palette
 * itself.
 */
internal fun commandPaletteSpecs(): List<PaletteCommandSpec> = listOf(
    PaletteCommandSpec("note.new", "New note", AppShortcutAction.NewNote) {
        it.vaultOpen && !it.editing
    },
    PaletteCommandSpec("note.random", "Open random note") {
        it.vaultOpen && it.hasNotes && !it.editing
    },
    PaletteCommandSpec("note.daily", "Open today's note") {
        it.vaultOpen && !it.editing
    },
    PaletteCommandSpec("folder.new", "New folder") { it.vaultOpen && !it.editing },
    PaletteCommandSpec("note.trash", "Move to trash", AppShortcutAction.TrashSelected) {
        it.hasSelection && !it.editing
    },
    PaletteCommandSpec("note.rename", "Rename note", AppShortcutAction.RenameSelected) {
        it.hasSelection && !it.editing
    },
    PaletteCommandSpec("edit.toggle", "Toggle edit mode") { it.hasNote },
    PaletteCommandSpec("draft.save", "Save draft") { it.editing },
    PaletteCommandSpec("draft.cancel", "Cancel draft") { it.editing },
    PaletteCommandSpec("editor.bold", "Toggle bold") { it.editing },
    PaletteCommandSpec("editor.italic", "Toggle italic") { it.editing },
    PaletteCommandSpec("editor.strikethrough", "Toggle strikethrough") { it.editing },
    PaletteCommandSpec("editor.highlight", "Toggle highlight") { it.editing },
    PaletteCommandSpec("editor.inline-code", "Toggle inline code") { it.editing },
    PaletteCommandSpec("editor.heading-1", "Heading 1") { it.editing },
    PaletteCommandSpec("editor.heading-2", "Heading 2") { it.editing },
    PaletteCommandSpec("editor.heading-3", "Heading 3") { it.editing },
    PaletteCommandSpec("editor.heading-4", "Heading 4") { it.editing },
    PaletteCommandSpec("editor.heading-5", "Heading 5") { it.editing },
    PaletteCommandSpec("editor.heading-6", "Heading 6") { it.editing },
    PaletteCommandSpec("editor.remove-heading", "Remove heading") { it.editing },
    PaletteCommandSpec("editor.blockquote", "Toggle blockquote") { it.editing },
    PaletteCommandSpec("editor.bullet-list", "Toggle bullet list") { it.editing },
    PaletteCommandSpec("editor.numbered-list", "Toggle numbered list") { it.editing },
    PaletteCommandSpec("editor.task-checkbox", "Toggle task checkbox") { it.editing },
    PaletteCommandSpec("editor.markdown-link", "Insert markdown link") { it.editing },
    PaletteCommandSpec("editor.wikilink", "Insert wikilink") { it.editing },
    PaletteCommandSpec("editor.insert-template", "Insert template") { it.editing },
    PaletteCommandSpec("view.graph", "Open graph view") { it.hasSelection },
    PaletteCommandSpec("view.vault", "Open whole-vault view") { it.vaultOpen },
    PaletteCommandSpec("view.document", "Back to document view") { it.showingGraph },
    PaletteCommandSpec("vault.refresh", "Refresh vault") { it.vaultOpen },
    // Obsidian ships no default chord for its vault switcher, and none is invented here: the
    // command is menu-and-palette only, and opening it is the same menu the vault bar's glyph
    // opens, so the two routes cannot disagree.
    PaletteCommandSpec("vault.switch", "Switch vault") { it.vaultOpen && !it.editing },
    PaletteCommandSpec("switcher.open", "Open quick switcher", AppShortcutAction.QuickSwitcher) {
        it.vaultOpen && !it.editing
    },
    PaletteCommandSpec("palette.open", "Open command palette", AppShortcutAction.CommandPalette) {
        it.vaultOpen
    },
    PaletteCommandSpec("tab.close", "Close tab", AppShortcutAction.CloseTab) { it.hasTabs },
)

/**
 * Runs the command [id] names, through the same state function its button and chord call.
 *
 * The registry lists; this is the only place an id becomes an action, so a command the registry
 * drops (one without an existing state function) is a command the palette cannot run at all.
 */
internal fun OnyxDesktopState.runPaletteCommand(id: String) {
    when (id) {
        "note.new" -> beginCreate()
        "note.random" -> openRandomNote()
        "note.daily" -> openDailyNote()
        "folder.new" -> beginCreateFolderIn("")
        "note.trash" -> deleteSelected()
        "note.rename" -> beginRename()
        "edit.toggle" -> if (editing) cancelEdit() else startEdit()
        "draft.save" -> save()
        "draft.cancel" -> cancelEdit()
        "editor.bold" -> applyEditorFormat(::toggleBold)
        "editor.italic" -> applyEditorFormat(::toggleItalic)
        "editor.strikethrough" -> applyEditorFormat(::toggleStrikethrough)
        "editor.highlight" -> applyEditorFormat(::toggleHighlight)
        "editor.inline-code" -> applyEditorFormat(::toggleInlineCode)
        "editor.heading-1" -> applyEditorFormat(::heading1)
        "editor.heading-2" -> applyEditorFormat(::heading2)
        "editor.heading-3" -> applyEditorFormat(::heading3)
        "editor.heading-4" -> applyEditorFormat(::heading4)
        "editor.heading-5" -> applyEditorFormat(::heading5)
        "editor.heading-6" -> applyEditorFormat(::heading6)
        "editor.remove-heading" -> applyEditorFormat(::removeHeading)
        "editor.blockquote" -> applyEditorFormat(::toggleBlockquote)
        "editor.bullet-list" -> applyEditorFormat(::toggleBulletList)
        "editor.numbered-list" -> applyEditorFormat(::toggleNumberedList)
        "editor.task-checkbox" -> applyEditorFormat(::toggleTaskCheckbox)
        "editor.markdown-link" -> applyEditorFormat(::toggleMarkdownLink)
        "editor.wikilink" -> applyEditorFormat(::toggleWikiLink)
        "editor.insert-template" -> openTemplateSelector()
        "view.graph" -> showGraph()
        "view.vault" -> showWholeVault()
        "view.document" -> showDocument()
        "vault.refresh" -> refresh()
        "vault.switch" -> openVaultMenu()
        "switcher.open" -> openQuickSwitcher()
        "palette.open" -> openCommandPalette()
        "tab.close" -> closeActiveTab()
    }
}

/**
 * One row the palette shows: the spec above it and the action running it takes.
 */
internal data class PaletteCommand(
    /** The command the row stands for. */
    val spec: PaletteCommandSpec,
    /** Running the row: the state function the command stands for, ready to call. */
    val run: () -> Unit,
)

/** The palette's list right now: the registry filtered to what this window may run. */
internal fun OnyxDesktopState.commandPaletteCommands(): List<PaletteCommand> {
    val context = paletteContext()
    return commandPaletteSpecs()
        .filter { it.available(context) }
        .map { spec -> PaletteCommand(spec) { runPaletteCommand(spec.id) } }
}

/** The window's context as the registry reads it. */
private fun OnyxDesktopState.paletteContext(): PaletteContext = PaletteContext(
    vaultOpen = isOpen,
    hasNotes = notes.isNotEmpty(),
    editing = editing,
    hasSelection = selected != null,
    hasNote = note != null,
    showingGraph = notePaneMode != NotePaneMode.Document,
    hasTabs = tabs.isNotEmpty(),
)

/** The chord a row captions itself with, in the spelling the host's keyboard uses. */
internal fun PaletteCommandSpec.shortcutHint(shortcutsUseCommand: Boolean): String? {
    val action = shortcut ?: return null
    val chord = appShortcutEntries(shortcutsUseCommand)
        .firstOrNull { it.action == action }
        ?.chord ?: return null
    if (!chord.mod) return keyLabel(chord.key)
    return buildString {
        append("Mod")
        if (chord.shift) append("+Shift")
        if (chord.alt) append("+Alt")
        append('+')
        append(keyLabel(chord.key))
    }
}

/** How a key of the app shortcuts reads in a palette row; the registry's keys are these few. */
private fun keyLabel(key: androidx.compose.ui.input.key.Key): String = when (key) {
    androidx.compose.ui.input.key.Key.W -> "W"
    androidx.compose.ui.input.key.Key.N -> "N"
    androidx.compose.ui.input.key.Key.O -> "O"
    androidx.compose.ui.input.key.Key.P -> "P"
    androidx.compose.ui.input.key.Key.Backspace -> "Backspace"
    androidx.compose.ui.input.key.Key.F2 -> "F2"
    androidx.compose.ui.input.key.Key.Tab -> "Tab"
    androidx.compose.ui.input.key.Key.LeftBracket -> "["
    androidx.compose.ui.input.key.Key.RightBracket -> "]"
    else -> key.keyCode.toString()
}

/**
 * The palette's visible list: the commands available now, filtered by the query on screen.
 *
 * Both filters are live: the availability is the window's context as it is right now, so a draft
 * saved or a note selected changes the list without the palette being reopened, and the query is
 * the text the user has typed.
 */
internal fun OnyxDesktopState.commandPaletteResults(): List<PaletteCommand> =
    commandPaletteCommands().filter { matchesPaletteQuery(commandPaletteQuery, it.spec.title) }

/**
 * The command palette over the panes, sharing the quick switcher's scaffold and rows.
 *
 * The list is the registry filtered by the query and the window's context, recomputed as the
 * window changes, so a draft saved or a note selected changes what the palette lists without it
 * being closed. Arrow keys move the highlight, Enter runs the highlighted command — which closes
 * the palette first, exactly as a click does — and Escape closes it.
 */
@Composable
internal fun CommandPalette(state: OnyxDesktopState, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    val results = state.commandPaletteResults()
    // The highlight can move past the visible rows, so it is scrolled into view as it moves.
    LaunchedEffect(state.commandPaletteSelection) {
        if (state.commandPaletteSelection in results.indices) {
            listState.scrollToItem(state.commandPaletteSelection)
        }
    }
    PaletteSurface(
        query = state.commandPaletteQuery,
        onQuery = state::updateCommandPaletteQuery,
        placeholder = "Type a command…",
        label = "Run a command of this vault",
        onClose = state::closeCommandPalette,
        keys = paletteKeyHandler(
            onClose = state::closeCommandPalette,
            onMove = state::moveCommandPaletteSelection,
            onRun = state::runCommandPaletteSelection,
        ),
        content = {
            if (results.isEmpty()) {
                PaletteMessage("No command matches \"${state.commandPaletteQuery.trim()}\".")
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = PALETTE_RESULTS_HEIGHT),
                ) {
                    itemsIndexed(results, key = { _, command -> command.spec.id }) { index, command ->
                        PaletteRow(
                            title = command.spec.title,
                            subtitle = command.spec.shortcutHint(host.shortcutsUseCommand),
                            highlighted = index == state.commandPaletteSelection,
                            onClick = state::runCommandPaletteSelection,
                        )
                    }
                }
            }
        },
    )
}
