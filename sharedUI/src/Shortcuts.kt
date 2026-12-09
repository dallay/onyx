package com.dallay.onyx

import androidx.compose.ui.input.key.Key

/**
 * The one registry every window chord is declared in.
 *
 * A chord is declared once, beside the command it runs: the app shortcuts below, the editor format
 * chords beside their toggles, and the palette commands that reference the app shortcuts by action.
 * Two commands claiming one chord is a programming error — [requireDistinctChords] refuses the
 * registry instead of letting dispatch order pick a winner — so adding a command whose chord is
 * already taken fails loudly at the registry, not quietly at the keyboard.
 *
 * `Mod` is the platform's shortcut modifier: Command where the host spells shortcuts that way
 * ([HostServices.shortcutsUseCommand]), Control everywhere else. A chord is declared in that
 * abstract spelling and resolved when an event is read, so the same declaration answers `Cmd` on
 * macOS and `Ctrl` on Windows, Linux and Android. The two spellings are exclusive: a window never
 * answers both, exactly as its other shortcuts do.
 *
 * | Command | macOS | Windows, Linux and Android | Source |
 * | --- | --- | --- | --- |
 * | close the active tab | `Cmd+W` | `Ctrl+W` | existing app default |
 * | next tab | `Cmd+Shift+]` | `Ctrl+Tab` | existing app default |
 * | previous tab | `Cmd+Shift+[` | `Ctrl+Shift+Tab` | existing app default |
 * | quick switcher | `Cmd+O` | `Ctrl+O` | Obsidian default, kept |
 * | command palette | `Cmd+P` | `Ctrl+P` | Obsidian default, new |
 * | new note | `Cmd+N` | `Ctrl+N` | existing app default |
 * | move the note to the trash | `Cmd+Backspace` | `Ctrl+Backspace` | existing app default |
 * | rename the note | `F2` | `F2` | existing app default, no modifier |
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
 */

/**
 * One chord, in the registry's own spelling: [key] plus the modifiers it carries, `mod` being the
 * platform's shortcut modifier.
 *
 * `mod = false` is a chord that carries no shortcut modifier at all — the rename `F2` — and it
 * matches only when neither platform modifier is held, so a `Ctrl+F2` on a Control platform is not
 * a rename. Every other modifier must match exactly: `Shift+F2` is as much a chord of its own as
 * `Cmd+Shift+X` is.
 */
internal data class ShortcutChord(
    val key: Key,
    val mod: Boolean = true,
    val shift: Boolean = false,
    val alt: Boolean = false,
) {
    /** Whether a key event spelled [key], [meta], [ctrl], [alt] and [shift] matches this chord. */
    fun matches(
        key: Key,
        meta: Boolean,
        ctrl: Boolean,
        alt: Boolean,
        shift: Boolean,
        shortcutsUseCommand: Boolean,
    ): Boolean {
        if (key != this.key || alt != this.alt || shift != this.shift) return false
        // The platform modifier: exactly one of the two spellings, never both.
        val platformModifier = if (shortcutsUseCommand) meta && !ctrl else ctrl && !meta
        return if (mod) platformModifier else !meta && !ctrl
    }
}

/**
 * Refuses a list of chords that names the same chord twice.
 *
 * This is how conflicts surface: **an error, never last-wins**. A chord two commands both claim
 * would make the palette and the keyboard disagree about what it does depending on dispatch order,
 * so the registry is built to fail fast instead — and the JVM test pins that a collision throws.
 */
internal fun requireDistinctChords(chords: List<ShortcutChord>) {
    val duplicate = chords.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull()
    require(duplicate == null) {
        "The shortcut registry declares $duplicate twice; a chord must be declared once."
    }
}

/** The app-level command one chord runs: what the window's own shortcuts answer. */
internal enum class AppShortcutAction {
    CloseTab,
    NextTab,
    PreviousTab,
    QuickSwitcher,
    CommandPalette,
    NewNote,
    TrashSelected,
    RenameSelected,
}

/** One app shortcut: the action and the chord that is declared once for it. */
internal data class AppShortcutEntry(val action: AppShortcutAction, val chord: ShortcutChord)

/**
 * The app shortcuts of one platform, in dispatch order.
 *
 * The tab chords are spelled differently on macOS (`Cmd+Shift+[` / `]`) and on the other desktops
 * (`Ctrl+Shift+Tab` / `Ctrl+Tab`); each spelling is still declared once, here, in the one registry.
 * Building refuses a chord two entries both claim, so a future command that takes a used chord is
 * stopped before it can eat a keystroke something else was listening for.
 */
internal fun appShortcutEntries(shortcutsUseCommand: Boolean): List<AppShortcutEntry> {
    val tabBackward = if (shortcutsUseCommand) {
        ShortcutChord(Key.LeftBracket, shift = true)
    } else {
        ShortcutChord(Key.Tab, shift = true)
    }
    val tabForward = if (shortcutsUseCommand) {
        ShortcutChord(Key.RightBracket, shift = true)
    } else {
        ShortcutChord(Key.Tab)
    }
    val entries = listOf(
        AppShortcutEntry(AppShortcutAction.CloseTab, ShortcutChord(Key.W)),
        AppShortcutEntry(AppShortcutAction.PreviousTab, tabBackward),
        AppShortcutEntry(AppShortcutAction.NextTab, tabForward),
        AppShortcutEntry(AppShortcutAction.QuickSwitcher, ShortcutChord(Key.O)),
        AppShortcutEntry(AppShortcutAction.CommandPalette, ShortcutChord(Key.P)),
        AppShortcutEntry(AppShortcutAction.NewNote, ShortcutChord(Key.N)),
        AppShortcutEntry(AppShortcutAction.TrashSelected, ShortcutChord(Key.Backspace)),
        AppShortcutEntry(AppShortcutAction.RenameSelected, ShortcutChord(Key.F2, mod = false)),
    )
    requireDistinctChords(entries.map { it.chord } + editorShortcutEntries.map { it.chord })
    return entries
}

/** The action one key event maps to, or `null` when the chord belongs to nobody. */
internal fun appShortcutFor(
    key: Key,
    meta: Boolean = false,
    ctrl: Boolean = false,
    alt: Boolean = false,
    shift: Boolean = false,
    shortcutsUseCommand: Boolean,
): AppShortcutAction? =
    appShortcutEntries(shortcutsUseCommand)
        .firstOrNull { it.chord.matches(key, meta, ctrl, alt, shift, shortcutsUseCommand) }
        ?.action

/** One editor format chord: the chord and the pure edit it runs on the draft. */
internal data class EditorShortcutEntry(val chord: ShortcutChord, val format: EditorFormat)

/**
 * The editor format chords, each declared once beside its toggle.
 *
 * This is the same map the editor shortcut tests pin, now in the registry: `Mod+B` bold, `Mod+I`
 * italic, `Mod+K` markdown link (Obsidian's own defaults), and the documented defaults the app
 * pins for the commands Obsidian ships no default for. The map names no `Mod+U` on purpose:
 * Obsidian has no underline and ships no such command.
 */
internal val editorShortcutEntries: List<EditorShortcutEntry> = listOf(
    EditorShortcutEntry(ShortcutChord(Key.B), ::toggleBold),
    EditorShortcutEntry(ShortcutChord(Key.I), ::toggleItalic),
    EditorShortcutEntry(ShortcutChord(Key.K), ::toggleMarkdownLink),
    EditorShortcutEntry(ShortcutChord(Key.X, shift = true), ::toggleStrikethrough),
    EditorShortcutEntry(ShortcutChord(Key.H, shift = true), ::toggleHighlight),
    EditorShortcutEntry(ShortcutChord(Key.C, shift = true), ::toggleInlineCode),
    EditorShortcutEntry(ShortcutChord(Key.Q, shift = true), ::toggleBlockquote),
    EditorShortcutEntry(ShortcutChord(Key.Eight, shift = true), ::toggleBulletList),
    EditorShortcutEntry(ShortcutChord(Key.Seven, shift = true), ::toggleNumberedList),
    EditorShortcutEntry(ShortcutChord(Key.Nine, shift = true), ::toggleTaskCheckbox),
    EditorShortcutEntry(ShortcutChord(Key.One, alt = true), ::heading1),
    EditorShortcutEntry(ShortcutChord(Key.Two, alt = true), ::heading2),
    EditorShortcutEntry(ShortcutChord(Key.Three, alt = true), ::heading3),
    EditorShortcutEntry(ShortcutChord(Key.Four, alt = true), ::heading4),
    EditorShortcutEntry(ShortcutChord(Key.Five, alt = true), ::heading5),
    EditorShortcutEntry(ShortcutChord(Key.Six, alt = true), ::heading6),
    EditorShortcutEntry(ShortcutChord(Key.Zero, alt = true), ::removeHeading),
)

/**
 * The editor format command one chord maps to, or `null` when the chord belongs to nobody.
 *
 * Now a lookup in [editorShortcutEntries] rather than a second spelling of it, so the tests that
 * pin the map keep pinning the registry, and a new format chord is declared once and answered
 * everywhere.
 */
internal fun editorFormatShortcut(
    key: Key,
    meta: Boolean = false,
    ctrl: Boolean = false,
    alt: Boolean = false,
    shift: Boolean = false,
    shortcutsUseCommand: Boolean,
): EditorFormat? =
    editorShortcutEntries
        .firstOrNull { it.chord.matches(key, meta, ctrl, alt, shift, shortcutsUseCommand) }
        ?.format

/** Every chord the whole registry declares, for the uniqueness the tests pin. */
internal fun registryChords(shortcutsUseCommand: Boolean): List<ShortcutChord> =
    appShortcutEntries(shortcutsUseCommand).map { it.chord } + editorShortcutEntries.map { it.chord }
