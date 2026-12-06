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
 * Whether this desktop spells its application shortcuts with Command, as macOS does.
 *
 * Read once: the platform cannot change while the window is open, and a shortcut that resolved
 * differently on two key presses of the same session would be a bug nobody could reproduce.
 */
private val IS_MAC: Boolean =
    System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)

/**
 * The tab shortcuts, in the spelling of the desktop the window is running on.
 *
 * | Keys | macOS | Windows and Linux |
 * | --- | --- | --- |
 * | close the active tab | `Cmd+W` | `Ctrl+W` |
 * | next tab | `Cmd+Shift+]` | `Ctrl+Tab` |
 * | previous tab | `Cmd+Shift+[` | `Ctrl+Shift+Tab` |
 *
 * `Cmd` is never accepted on Windows or Linux and `Ctrl` is never the modifier on macOS, so a
 * window cannot answer two different chords for one action. The state decides what a shortcut
 * actually does: an unsaved draft refuses the close with a message and leaves the editor alone,
 * and cycling does nothing while the pane is pinned to the note being edited.
 *
 * Returns whether the event was consumed, which is what tells the window not to hand it on.
 */
internal fun OnyxDesktopState.handleTabShortcut(event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    return if (IS_MAC) {
        macTabShortcut(event)
    } else {
        desktopTabShortcut(event)
    }
}

private fun OnyxDesktopState.macTabShortcut(event: KeyEvent): Boolean {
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

        else -> false
    }
}

private fun OnyxDesktopState.desktopTabShortcut(event: KeyEvent): Boolean {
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

        else -> false
    }
}
