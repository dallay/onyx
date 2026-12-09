package com.dallay.onyx

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The one registry every window chord is declared in, before it is wired to real key events.
 *
 * A chord is declared once: the app shortcuts — tabs, the quick switcher, the command palette,
 * creating, trashing, renaming — and the editor format chords all come from [ShortcutChord]s in
 * one place, so two commands claiming one chord is a programming error the registry refuses, not
 * a race one dispatch order happens to win.
 *
 * `Mod` is Command on macOS and Control everywhere else, and the two spellings are exclusive,
 * exactly as the old hand-written dispatch answered them.
 */
class ShortcutRegistryJvmTest {
    // -- Uniqueness ---------------------------------------------------------------------------

    @Test
    fun `the registry declares no chord twice on the command platform`() {
        assertNoDuplicateChords(shortcutsUseCommand = true)
    }

    @Test
    fun `the registry declares no chord twice on the control platform`() {
        assertNoDuplicateChords(shortcutsUseCommand = false)
    }

    @Test
    fun `a chord two actions both claim is refused, not silently last-wins`() {
        val colliding = listOf(ShortcutChord(Key.B), ShortcutChord(Key.B))
        val failure = assertFailsWith<IllegalArgumentException> { requireDistinctChords(colliding) }
        assertTrue(
            failure.message!!.contains("twice"),
            "the refusal should name the collision: ${failure.message}",
        )
    }

    @Test
    fun `no palette command claims the chord of another command`() {
        // Commands reference the registry by action, so two commands naming one action would put
        // one chord on two rows.
        val actions = commandPaletteSpecs().mapNotNull { it.shortcut }
        assertEquals(actions.distinct().size, actions.size, "two commands share one shortcut")
    }

    // -- The app chords -----------------------------------------------------------------------

    @Test
    fun `mod plus p opens the command palette on both platforms`() {
        assertEquals(
            AppShortcutAction.CommandPalette,
            appShortcutFor(Key.P, meta = true, shortcutsUseCommand = true),
        )
        assertEquals(
            AppShortcutAction.CommandPalette,
            appShortcutFor(Key.P, ctrl = true, shortcutsUseCommand = false),
        )
    }

    @Test
    fun `mod plus o keeps the quick switcher`() {
        assertEquals(
            AppShortcutAction.QuickSwitcher,
            appShortcutFor(Key.O, meta = true, shortcutsUseCommand = true),
        )
        assertEquals(
            AppShortcutAction.QuickSwitcher,
            appShortcutFor(Key.O, ctrl = true, shortcutsUseCommand = false),
        )
    }

    @Test
    fun `the tab chords keep their per platform spellings`() {
        assertEquals(
            AppShortcutAction.PreviousTab,
            appShortcutFor(Key.LeftBracket, meta = true, shift = true, shortcutsUseCommand = true),
        )
        assertEquals(
            AppShortcutAction.NextTab,
            appShortcutFor(Key.RightBracket, meta = true, shift = true, shortcutsUseCommand = true),
        )
        assertEquals(
            AppShortcutAction.PreviousTab,
            appShortcutFor(Key.Tab, ctrl = true, shift = true, shortcutsUseCommand = false),
        )
        assertEquals(
            AppShortcutAction.NextTab,
            appShortcutFor(Key.Tab, ctrl = true, shortcutsUseCommand = false),
        )
    }

    @Test
    fun `f2 renames on both platforms and carries no modifier`() {
        assertEquals(AppShortcutAction.RenameSelected, appShortcutFor(Key.F2, shortcutsUseCommand = true))
        assertEquals(AppShortcutAction.RenameSelected, appShortcutFor(Key.F2, shortcutsUseCommand = false))
        assertNull(appShortcutFor(Key.F2, meta = true, shortcutsUseCommand = true))
    }

    @Test
    fun `f2 with a modifier held is not a rename`() {
        // The registry matches chords exactly, so `Shift+F2` and `Alt+F2` are chords of their own,
        // not loose spellings of the rename chord.
        assertNull(appShortcutFor(Key.F2, shift = true, shortcutsUseCommand = true))
        assertNull(appShortcutFor(Key.F2, alt = true, shortcutsUseCommand = true))
        assertNull(appShortcutFor(Key.F2, shift = true, shortcutsUseCommand = false))
    }

    @Test
    fun `the remaining app chords keep their keys`() {
        assertEquals(AppShortcutAction.CloseTab, appShortcutFor(Key.W, meta = true, shortcutsUseCommand = true))
        assertEquals(AppShortcutAction.NewNote, appShortcutFor(Key.N, meta = true, shortcutsUseCommand = true))
        assertEquals(
            AppShortcutAction.TrashSelected,
            appShortcutFor(Key.Backspace, meta = true, shortcutsUseCommand = true),
        )
    }

    @Test
    fun `the modifier of the wrong platform matches nothing`() {
        assertNull(appShortcutFor(Key.W, ctrl = true, shortcutsUseCommand = true))
        assertNull(appShortcutFor(Key.W, meta = true, shortcutsUseCommand = false))
    }

    @Test
    fun `a chord the registry does not name matches nothing`() {
        assertNull(appShortcutFor(Key.U, meta = true, shortcutsUseCommand = true))
        assertNull(appShortcutFor(Key.P, meta = true, shift = true, shortcutsUseCommand = true))
    }
}

/** Asserts every chord of the whole registry — app and editor — is declared once. */
private fun assertNoDuplicateChords(shortcutsUseCommand: Boolean) {
    val chords = registryChords(shortcutsUseCommand)
    assertEquals(chords.distinct().size, chords.size, "a chord is declared twice: $chords")
}
