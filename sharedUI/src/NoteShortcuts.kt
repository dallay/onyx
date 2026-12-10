package com.dallay.onyx

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * The window's shortcuts, read from the one chord registry (see `Shortcuts.kt`).
 *
 * The modifier comes from the host: Command where the platform spells shortcuts that way, Control
 * everywhere else and on a touch screen, where an attached keyboard follows its own rule. The map
 * itself is in `Shortcuts.kt`; the tables there name every chord, its two spellings and its source.
 *
 * `Cmd` is never accepted on Windows or Linux and `Ctrl` is never the modifier on macOS, so a
 * window cannot answer two different chords for one action. The state decides what a shortcut
 * actually does: an unsaved draft refuses the close, the switcher, the palette and the create form
 * with a message and leaves the editor alone, and cycling does nothing while the pane is pinned to
 * the note being edited.
 *
 * Deleting and renaming are the two chords the editor itself may want: `Backspace` is how text is
 * edited, so while a body is being edited both chords are left to the field and the pane's own
 * controls explain why they are refused. A dialog or a palette that already owns the keyboard keeps
 * it, too. The command palette is the one exception: it opens while a draft is open on purpose,
 * because saving, cancelling and the format toggles are exactly its commands.
 *
 * [shortcutsUseCommand] is the host's answer, passed in rather than read from the composition: a
 * key handler is not a composable, and the window already holds the host it was given.
 *
 * Returns whether the event was consumed, which is what tells the window not to hand it on.
 */
fun OnyxDesktopState.handleAppShortcut(
    event: KeyEvent,
    shortcutsUseCommand: Boolean,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    // While the body editor holds a draft, the format chords belong to it: the toggles run on the
    // draft and the event is consumed, exactly as Obsidian's editor eats its own chords. The map is
    // the registry's, and a chord two entries both claim is refused at the registry, so this lookup
    // and the app lookup below can never both answer one event.
    if (editing) {
        editorFormatShortcut(
            key = event.key,
            meta = event.isMetaPressed,
            ctrl = event.isCtrlPressed,
            alt = event.isAltPressed,
            shift = event.isShiftPressed,
            shortcutsUseCommand = shortcutsUseCommand,
        )?.let { format ->
            applyEditorFormat(format)
            return true
        }
    }
    val action = appShortcutFor(
        key = event.key,
        meta = event.isMetaPressed,
        ctrl = event.isCtrlPressed,
        alt = event.isAltPressed,
        shift = event.isShiftPressed,
        shortcutsUseCommand = shortcutsUseCommand,
    ) ?: return false
    return action.runOn(this)
}

/** What one registry action asks of the state; each branch is the function the palette calls too. */
private fun AppShortcutAction.runOn(state: OnyxDesktopState): Boolean = when (this) {
    AppShortcutAction.CloseTab -> {
        state.closeActiveTab()
        true
    }

    AppShortcutAction.NextTab -> {
        state.nextTab()
        true
    }

    AppShortcutAction.PreviousTab -> {
        state.previousTab()
        true
    }

    AppShortcutAction.QuickSwitcher -> {
        state.openQuickSwitcher()
        true
    }

    AppShortcutAction.CommandPalette -> {
        state.openCommandPalette()
        true
    }

    AppShortcutAction.NewNote -> {
        state.beginCreate()
        true
    }

    AppShortcutAction.TrashSelected -> if (state.canEditNotesFromKeyboard()) {
        state.deleteSelected()
        true
    } else {
        false
    }

    AppShortcutAction.RenameSelected -> if (state.canEditNotesFromKeyboard()) {
        state.beginRename()
        true
    } else {
        false
    }
}

/**
 * Whether a chord that rewrites the note list may act now.
 *
 * The body editor holds `Backspace` while it is open, so the two chords that move or rename a note
 * stand aside for it rather than eating a keystroke meant for the text. A form or a palette that is
 * already on screen owns the keyboard for the same reason.
 */
private fun OnyxDesktopState.canEditNotesFromKeyboard(): Boolean =
    !editing && !renaming && !creating && !quickSwitcherOpen && !commandPaletteOpen
