package com.dallay.onyx

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The keyboard map of the editor format commands, before it is wired to real key events.
 *
 * The map is the contract between the shortcut plumbing and the pure toggles: which chord runs
 * which command on each desktop, and which chords belong to nobody. `Mod` is Command on macOS and
 * Control everywhere else, and the two spellings are exclusive, exactly as the window's other
 * shortcuts are.
 */
class EditorShortcutMappingTest {
    // -- macOS spelling ----------------------------------------------------------------------

    @Test
    fun `command plus b is bold on the command platform`() {
        assertMaps(::toggleBold, editorFormatShortcut(Key.B, meta = true, shortcutsUseCommand = true))
    }

    @Test
    fun `command plus i is italic on the command platform`() {
        assertMaps(::toggleItalic, editorFormatShortcut(Key.I, meta = true, shortcutsUseCommand = true))
    }

    @Test
    fun `command plus k inserts a markdown link on the command platform`() {
        assertMaps(::toggleMarkdownLink, editorFormatShortcut(Key.K, meta = true, shortcutsUseCommand = true))
    }

    @Test
    fun `command shift and the letter keys run the other inline toggles`() {
        assertMaps(::toggleStrikethrough, editorFormatShortcut(Key.X, meta = true, shift = true, shortcutsUseCommand = true))
        assertMaps(::toggleHighlight, editorFormatShortcut(Key.H, meta = true, shift = true, shortcutsUseCommand = true))
        assertMaps(::toggleInlineCode, editorFormatShortcut(Key.C, meta = true, shift = true, shortcutsUseCommand = true))
        assertMaps(::toggleBlockquote, editorFormatShortcut(Key.Q, meta = true, shift = true, shortcutsUseCommand = true))
    }

    @Test
    fun `command shift plus the digit keys run the list toggles`() {
        assertMaps(::toggleBulletList, editorFormatShortcut(Key.Eight, meta = true, shift = true, shortcutsUseCommand = true))
        assertMaps(::toggleNumberedList, editorFormatShortcut(Key.Seven, meta = true, shift = true, shortcutsUseCommand = true))
        assertMaps(::toggleTaskCheckbox, editorFormatShortcut(Key.Nine, meta = true, shift = true, shortcutsUseCommand = true))
    }

    @Test
    fun `command alt plus a digit applies that heading level`() {
        assertMaps(::heading1, editorFormatShortcut(Key.One, meta = true, alt = true, shortcutsUseCommand = true))
        assertMaps(::heading2, editorFormatShortcut(Key.Two, meta = true, alt = true, shortcutsUseCommand = true))
        assertMaps(::heading3, editorFormatShortcut(Key.Three, meta = true, alt = true, shortcutsUseCommand = true))
        assertMaps(::heading4, editorFormatShortcut(Key.Four, meta = true, alt = true, shortcutsUseCommand = true))
        assertMaps(::heading5, editorFormatShortcut(Key.Five, meta = true, alt = true, shortcutsUseCommand = true))
        assertMaps(::heading6, editorFormatShortcut(Key.Six, meta = true, alt = true, shortcutsUseCommand = true))
    }

    @Test
    fun `command alt plus zero removes the heading`() {
        assertMaps(::removeHeading, editorFormatShortcut(Key.Zero, meta = true, alt = true, shortcutsUseCommand = true))
    }

    // -- Windows and Linux spelling ----------------------------------------------------------

    @Test
    fun `control plus b is bold on the control platform`() {
        assertMaps(::toggleBold, editorFormatShortcut(Key.B, ctrl = true, shortcutsUseCommand = false))
    }

    @Test
    fun `control plus i is italic on the control platform`() {
        assertMaps(::toggleItalic, editorFormatShortcut(Key.I, ctrl = true, shortcutsUseCommand = false))
    }

    @Test
    fun `the whole map answers control on the control platform`() {
        assertMaps(::toggleMarkdownLink, editorFormatShortcut(Key.K, ctrl = true, shortcutsUseCommand = false))
        assertMaps(::toggleStrikethrough, editorFormatShortcut(Key.X, ctrl = true, shift = true, shortcutsUseCommand = false))
        assertMaps(::toggleBlockquote, editorFormatShortcut(Key.Q, ctrl = true, shift = true, shortcutsUseCommand = false))
        assertMaps(::toggleTaskCheckbox, editorFormatShortcut(Key.Nine, ctrl = true, shift = true, shortcutsUseCommand = false))
        assertMaps(::removeHeading, editorFormatShortcut(Key.Zero, ctrl = true, alt = true, shortcutsUseCommand = false))
    }

    // -- Chords that belong to nobody --------------------------------------------------------

    @Test
    fun `the modifier of the wrong platform runs nothing`() {
        assertNull(editorFormatShortcut(Key.B, ctrl = true, shortcutsUseCommand = true))
        assertNull(editorFormatShortcut(Key.B, meta = true, shortcutsUseCommand = false))
    }

    @Test
    fun `plain keys without the modifier run nothing`() {
        assertNull(editorFormatShortcut(Key.B, shortcutsUseCommand = true))
        assertNull(editorFormatShortcut(Key.B, shortcutsUseCommand = false))
    }

    @Test
    fun `chords the map does not name run nothing`() {
        assertNull(editorFormatShortcut(Key.W, meta = true, shortcutsUseCommand = true))
        assertNull(editorFormatShortcut(Key.N, meta = true, shortcutsUseCommand = true))
        assertNull(editorFormatShortcut(Key.U, meta = true, shortcutsUseCommand = true))
        assertNull(editorFormatShortcut(Key.X, meta = true, shortcutsUseCommand = true))
        assertNull(editorFormatShortcut(Key.H, meta = true, shortcutsUseCommand = true))
        assertNull(editorFormatShortcut(Key.B, meta = true, shift = true, shortcutsUseCommand = true))
    }
}

/** Two probes every command edits differently, so a mapped command is identified by its behaviour. */
private val PROBES = listOf("text" to (0..3), "# text" to (0..5))

/** Asserts [actual] is the same command as [expected] by applying both to the probes. */
private fun assertMaps(expected: EditorFormat, actual: EditorFormat?) {
    for ((text, selection) in PROBES) {
        assertEquals(
            expected(text, selection),
            actual?.invoke(text, selection),
            "the mapped command edits \"$text\" differently from the expected one",
        )
    }
}
