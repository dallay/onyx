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
 * **Editor format chords, while a draft is open.** Bold, italic and insert link are Obsidian's
 * own defaults; the rest of Obsidian ships no default for its editor commands, so those keys are
 * documented defaults this app pins (listed in `odd/tasks/obsidian-parity.md`):
 *
 * | Command | macOS | Windows, Linux and Android | Source |
 * | --- | --- | --- | --- |
 * | toggle bold | `Cmd+B` | `Ctrl+B` | Obsidian default |
 * | toggle italic | `Cmd+I` | `Ctrl+I` | Obsidian default |
 * | insert markdown link | `Cmd+K` | `Ctrl+K` | Obsidian default |
 * | toggle strikethrough | `Cmd+Shift+X` | `Ctrl+Shift+X` | pinned here |
 * | toggle highlight | `Cmd+Shift+H` | `Ctrl+Shift+H` | pinned here |
 * | toggle inline code | `Cmd+Shift+C` | `Ctrl+Shift+C` | pinned here |
 * | toggle blockquote | `Cmd+Shift+Q` | `Ctrl+Shift+Q` | pinned here |
 * | toggle bullet list | `Cmd+Shift+8` | `Ctrl+Shift+8` | pinned here |
 * | toggle numbered list | `Cmd+Shift+7` | `Ctrl+Shift+7` | pinned here |
 * | toggle task checkbox | `Cmd+Shift+9` | `Ctrl+Shift+9` | pinned here |
 * | heading 1–6 | `Cmd+Alt+1..6` | `Ctrl+Alt+1..6` | pinned here |
 * | remove heading | `Cmd+Alt+0` | `Ctrl+Alt+0` | pinned here |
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
    // While the body editor holds a draft, the format chords belong to it: the toggles run on the
    // draft and the event is consumed, exactly as Obsidian's editor eats its own chords.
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
 * The editor format command one chord maps to, or `null` when the chord belongs to nobody.
 *
 * This is the map itself, decidable without a key event: the wiring in [handleAppShortcut] reads
 * the event's key and modifiers and asks here, so a JVM test can pin every chord — and every
 * near-miss that must stay free — without composing a window.
 *
 * `Mod` is the platform's shortcut modifier ([shortcutsUseCommand] decides which), and the two
 * spellings are exclusive: a window never answers both, exactly as its other shortcuts do. The
 * map names no `Mod+U` on purpose: Obsidian has no underline and ships no such command.
 */
internal fun editorFormatShortcut(
    key: Key,
    meta: Boolean = false,
    ctrl: Boolean = false,
    alt: Boolean = false,
    shift: Boolean = false,
    shortcutsUseCommand: Boolean,
): EditorFormat? {
    val platformModifier = if (shortcutsUseCommand) meta && !ctrl else ctrl && !meta
    if (!platformModifier) return null
    return when {
        !alt -> when {
            key == Key.B && !shift -> ::toggleBold
            key == Key.I && !shift -> ::toggleItalic
            key == Key.K && !shift -> ::toggleMarkdownLink
            key == Key.X && shift -> ::toggleStrikethrough
            key == Key.H && shift -> ::toggleHighlight
            key == Key.C && shift -> ::toggleInlineCode
            key == Key.Q && shift -> ::toggleBlockquote
            key == Key.Seven && shift -> ::toggleNumberedList
            key == Key.Eight && shift -> ::toggleBulletList
            key == Key.Nine && shift -> ::toggleTaskCheckbox
            else -> null
        }
        !shift -> when (key) {
            Key.Zero -> ::removeHeading
            Key.One -> ::heading1
            Key.Two -> ::heading2
            Key.Three -> ::heading3
            Key.Four -> ::heading4
            Key.Five -> ::heading5
            Key.Six -> ::heading6
            else -> null
        }
        else -> null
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
