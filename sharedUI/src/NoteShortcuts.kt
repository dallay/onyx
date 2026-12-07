package com.dallay.onyx

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * The window's shortcuts, in the spelling of the desktop the window is running on.
 *
 * The modifier comes from the host: Command where the platform spells shortcuts that way, Control
 * everywhere else and on a touch screen, where an attached keyboard follows its own rule.
 *
 * | Keys | macOS | Windows, Linux and Android |
 * | --- | --- | --- |
 * | close the active tab | `Cmd+W` | `Ctrl+W` |
 * | next tab | `Cmd+Shift+]` | `Ctrl+Tab` |
 * | previous tab | `Cmd+Shift+[` | `Ctrl+Shift+Tab` |
 * | quick switcher | `Cmd+O` | `Ctrl+O` |
 * | new note | `Cmd+N` | `Ctrl+N` |
 * | move the note to the trash | `Cmd+Backspace` | `Ctrl+Backspace` |
 * | rename the note | `F2` | `F2` |
 *
 * `Cmd` is never accepted on Windows or Linux and `Ctrl` is never the modifier on macOS, so a
 * window cannot answer two different chords for one action. The state decides what a shortcut
 * actually does: an unsaved draft refuses the close, the switcher and the create form with a
 * message and leaves the editor alone, and cycling does nothing while the pane is pinned to the
 * note being edited.
 *
 * Deleting and renaming are the two chords the editor itself may want: `Backspace` is how text is
 * edited, so while a body is being edited both chords are left to the field and the pane's own
 * controls explain why they are refused. A dialog that already owns the keyboard keeps it, too.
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
    // F2 is one chord on every desktop and carries no modifier at all, so it is read before the
    // platform gate that decides which modifier the other shortcuts use.
    if (event.key == Key.F2 && !event.isMetaPressed && !event.isCtrlPressed) {
        if (!canEditNotesFromKeyboard()) return false
        beginRename()
        return true
    }
    return if (shortcutsUseCommand) {
        macShortcut(event)
    } else {
        desktopShortcut(event)
    }
}

private fun OnyxDesktopState.macShortcut(event: KeyEvent): Boolean {
    if (!event.isMetaPressed || event.isCtrlPressed) return false
    return when {
        event.key == Key.W && !event.isShiftPressed -> {
            closeActiveTab()
            true
        }

        event.key == Key.LeftBracket && event.isShiftPressed -> {
            previousTab()
            true
        }

        event.key == Key.RightBracket && event.isShiftPressed -> {
            nextTab()
            true
        }

        event.key == Key.O && !event.isShiftPressed -> {
            openQuickSwitcher()
            true
        }

        event.key == Key.N && !event.isShiftPressed -> {
            beginCreate()
            true
        }

        event.key == Key.Backspace && !event.isShiftPressed -> {
            if (!canEditNotesFromKeyboard()) return false
            deleteSelected()
            true
        }

        else -> false
    }
}

private fun OnyxDesktopState.desktopShortcut(event: KeyEvent): Boolean {
    if (!event.isCtrlPressed || event.isMetaPressed) return false
    return when {
        event.key == Key.W && !event.isShiftPressed -> {
            closeActiveTab()
            true
        }

        event.key == Key.Tab && event.isShiftPressed -> {
            previousTab()
            true
        }

        event.key == Key.Tab -> {
            nextTab()
            true
        }

        event.key == Key.O && !event.isShiftPressed -> {
            openQuickSwitcher()
            true
        }

        event.key == Key.N && !event.isShiftPressed -> {
            beginCreate()
            true
        }

        event.key == Key.Backspace && !event.isShiftPressed -> {
            if (!canEditNotesFromKeyboard()) return false
            deleteSelected()
            true
        }

        else -> false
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
    !editing && !renaming && !creating && !quickSwitcherOpen
