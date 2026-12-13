package com.dallay.onyx

import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The command palette: its query matching, its command registry and the state wiring that runs a
 * command.
 *
 * The matching is the switcher's own rule — the engine's `search` normalisation, stated in Kotlin
 * for the command titles that live on this side — so the two palettes cannot answer one query two
 * ways. The registry filters by context: editor commands only while a draft is open, file commands
 * only with a vault open. The chord a command declares comes from the shortcut registry, so no
 * chord is spelled twice (its uniqueness is pinned in [ShortcutRegistryJvmTest]).
 */
class CommandPaletteJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    // -- Query matching: the engine's search rule, pinned -------------------------------------

    @Test
    fun `palette matching answers like the engine's search for the same query and label`() {
        val cases = listOf(
            ("bold" to "Toggle bold") to true,
            ("BOLD" to "Toggle bold") to true,
            ("  bold  " to "Toggle bold") to true,
            ("bol" to "Toggle bold") to true,
            ("toggle" to "Toggle bold") to true,
            ("italic" to "Toggle bold") to false,
            ("new note" to "New note") to true,
        )
        for ((pair, expected) in cases) {
            val (query, label) = pair
            // The engine's rule: normalize both sides (trim, lowercase) and the query must be a
            // substring of the label. The palette matcher is that rule, not a second opinion.
            val engineRule = if (query.trim().lowercase().isEmpty()) {
                true
            } else {
                label.trim().lowercase().contains(query.trim().lowercase())
            }
            assertEquals(expected, matchesPaletteQuery(query, label), "query \"$query\"")
            assertEquals(engineRule, matchesPaletteQuery(query, label), "engine rule for \"$query\"")
        }
    }

    @Test
    fun `an empty query lists every command, like Obsidian's palette`() {
        assertTrue(matchesPaletteQuery("", "New note"))
        assertTrue(matchesPaletteQuery("   ", "New note"))
    }

    // -- Registry filtering -------------------------------------------------------------------

    @Test
    fun `no editor command is available while the editor is closed`() {
        val context = PaletteContext(
            vaultOpen = true,
            hasNotes = true,
            editing = false,
            hasSelection = true,
            hasNote = true,
            showingGraph = false,
            hasTabs = true,
        )
        val visible = commandPaletteSpecs().filter { it.available(context) }
        assertFalse(visible.any { it.id.startsWith("editor.") }, "editor commands leaked: $visible")
        assertFalse(visible.any { it.id.startsWith("draft.") }, "draft commands leaked: $visible")
        assertTrue(visible.any { it.id == "note.new" })
        assertTrue(visible.any { it.id == "note.trash" })
        assertTrue(visible.any { it.id == "palette.open" })
    }

    @Test
    fun `every editor command is available while editing`() {
        val context = PaletteContext(
            vaultOpen = true,
            hasNotes = true,
            editing = true,
            hasSelection = true,
            hasNote = true,
            showingGraph = false,
            hasTabs = true,
        )
        val visible = commandPaletteSpecs().filter { it.available(context) }
        val editorIds = setOf(
            "edit.toggle",
            "draft.save",
            "draft.cancel",
            "editor.bold",
            "editor.italic",
            "editor.strikethrough",
            "editor.highlight",
            "editor.inline-code",
            "editor.heading-1",
            "editor.heading-2",
            "editor.heading-3",
            "editor.heading-4",
            "editor.heading-5",
            "editor.heading-6",
            "editor.remove-heading",
            "editor.blockquote",
            "editor.bullet-list",
            "editor.numbered-list",
            "editor.task-checkbox",
            "editor.markdown-link",
            "editor.wikilink",
        )
        val missing = editorIds - visible.map { it.id }.toSet()
        assertTrue(missing.isEmpty(), "editor commands missing while editing: $missing")
    }

    @Test
    fun `file commands need a vault open`() {
        val context = PaletteContext(
            vaultOpen = false,
            hasNotes = false,
            editing = false,
            hasSelection = false,
            hasNote = false,
            showingGraph = false,
            hasTabs = false,
        )
        assertTrue(
            commandPaletteSpecs().none { it.available(context) },
            "commands leaked without a vault",
        )
    }

    @Test
    fun `the random note command is available only when the vault contains notes`() {
        val command = commandPaletteSpecs().first { it.id == "note.random" }
        assertEquals("Open random note", command.title)

        val open = PaletteContext(
            vaultOpen = true,
            hasNotes = true,
            editing = false,
            hasSelection = false,
            hasNote = false,
            showingGraph = false,
            hasTabs = false,
        )
        assertTrue(command.available(open))
        assertFalse(command.available(open.copy(hasNotes = false)))
    }

    @Test
    fun `ids are unique, so one command cannot shadow another`() {
        val ids = commandPaletteSpecs().map { it.id }
        assertEquals(ids.distinct().size, ids.size)
    }

    @Test
    fun `switching vaults is listed with a vault open and not while editing`() {
        val open = PaletteContext(
            vaultOpen = true,
            hasNotes = true,
            editing = false,
            hasSelection = false,
            hasNote = false,
            showingGraph = false,
            hasTabs = false,
        )
        val command = commandPaletteSpecs().first { it.id == "vault.switch" }
        assertTrue(command.available(open), "the switcher is a vault command")
        assertFalse(command.available(open.copy(editing = true)), "the state refuses a switch while editing")
    }

    // -- State wiring -------------------------------------------------------------------------

    @Test
    fun `the palette does not open without a vault`() {
        val state = state()

        state.openCommandPalette()

        assertFalse(state.commandPaletteOpen)
    }

    @Test
    fun `the palette opens with a vault open and lists the commands of the context`() {
        val state = openVaultState()

        state.openCommandPalette()

        assertTrue(state.commandPaletteOpen)
        val titles = state.commandPaletteResults().map { it.spec.title }
        assertTrue(titles.contains("New note"), "missing New note in $titles")
        assertTrue(titles.contains("Open command palette"), "missing the palette itself in $titles")
        assertFalse(titles.contains("Toggle bold"), "editor command while not editing: $titles")
    }

    @Test
    fun `running Open random note selects a vault note and closes the palette`() {
        val state = openVaultState()
        state.openCommandPalette()
        state.updateCommandPaletteQuery("Open random note")

        assertEquals(listOf("Open random note"), state.commandPaletteResults().map { it.spec.title })

        state.runCommandPaletteSelection()
        awaitIdle(state)

        assertEquals(NOTE.path, state.selected?.path)
        assertEquals(listOf(NOTE.path), state.tabs.map { it.path })
        assertFalse(state.commandPaletteOpen)
    }

    @Test
    fun `random note selection does nothing and does not request an index for an empty vault`() {
        val state = openVaultState(hasNotes = false)
        var indexRequested = false

        state.openRandomNote { indexRequested = true; 0 }

        assertFalse(indexRequested)
        assertNull(state.selected)
        assertTrue(state.tabs.isEmpty())
    }

    @Test
    fun `the random note command is hidden when the open vault has no notes`() {
        val state = openVaultState(hasNotes = false)
        state.openCommandPalette()

        assertFalse(state.commandPaletteResults().any { it.spec.title == "Open random note" })
    }

    @Test
    fun `opening the command palette puts the quick switcher away`() {
        val state = openVaultState()
        state.openQuickSwitcher()
        awaitIdle(state)
        assertTrue(state.quickSwitcherOpen)

        state.openCommandPalette()

        assertTrue(state.commandPaletteOpen)
        assertFalse(state.quickSwitcherOpen)
    }

    @Test
    fun `opening the quick switcher puts the command palette away`() {
        val state = openVaultState()
        state.openCommandPalette()
        assertTrue(state.commandPaletteOpen)

        state.openQuickSwitcher()
        awaitIdle(state)

        assertTrue(state.quickSwitcherOpen)
        assertFalse(state.commandPaletteOpen)
    }

    @Test
    fun `a query filters the list and resets the highlight`() {
        val state = openVaultState()
        state.openCommandPalette()
        state.moveCommandPaletteSelection(3)
        assertTrue(state.commandPaletteSelection != 0)

        state.updateCommandPaletteQuery("new")

        assertEquals(listOf("New note", "New folder"), state.commandPaletteResults().map { it.spec.title })
        assertEquals(0, state.commandPaletteSelection)
    }

    @Test
    fun `a query that matches nothing leaves an empty list`() {
        val state = openVaultState()
        state.openCommandPalette()

        state.updateCommandPaletteQuery("zzzz-no-command")

        assertTrue(state.commandPaletteResults().isEmpty())
    }

    @Test
    fun `running the highlighted command executes it and closes the palette`() {
        val state = editingState()
        state.openCommandPalette()
        state.updateCommandPaletteQuery("bold")
        // A selection over "Body", so the bold toggle wraps it instead of inserting empty markers.
        state.draftSelection = 0..3

        state.runCommandPaletteSelection()

        assertEquals("**Body** text.\n", state.draft)
        assertFalse(state.commandPaletteOpen)
    }

    @Test
    fun `running a command from an empty list does nothing`() {
        val state = editingState()
        state.openCommandPalette()
        state.updateCommandPaletteQuery("zzzz-no-command")

        state.runCommandPaletteSelection()

        assertFalse(state.commandPaletteOpen)
        assertEquals("Body text.\n", state.draft)
    }

    @Test
    fun `closing the palette forgets its query`() {
        val state = openVaultState()
        state.openCommandPalette()
        state.updateCommandPaletteQuery("bold")

        state.closeCommandPalette()

        assertFalse(state.commandPaletteOpen)
        assertEquals("", state.commandPaletteQuery)
        assertEquals(0, state.commandPaletteSelection)
    }

    @Test
    fun `running Switch vault closes the palette and opens the vault menu`() {
        val state = openVaultState()
        state.openCommandPalette()
        state.updateCommandPaletteQuery("switch vault")

        state.runCommandPaletteSelection()

        assertFalse(state.commandPaletteOpen)
        assertTrue(state.vaultMenuOpen)
    }

    @Test
    fun `the highlighted command moves within the visible list and wraps`() {
        val state = openVaultState()
        state.openCommandPalette()
        val count = state.commandPaletteResults().size
        assertTrue(count > 1)

        state.moveCommandPaletteSelection(1)
        assertEquals(1, state.commandPaletteSelection)
        state.moveCommandPaletteSelection(-1)
        assertEquals(0, state.commandPaletteSelection)
        state.moveCommandPaletteSelection(-1)
        assertEquals(count - 1, state.commandPaletteSelection)
    }

    // -- Fixtures -----------------------------------------------------------------------------

    /** A state with no vault opened. */
    private fun state(transport: EngineTransport = PaletteTransport()): OnyxDesktopState =
        OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) })
            .also { it.vaultPath = newVaultDir().toString() }

    /** A state whose vault is open, so the palette lists its file commands. */
    private fun openVaultState(hasNotes: Boolean = true): OnyxDesktopState {
        val state = state(PaletteTransport(hasNotes))
        state.openVault()
        awaitIdle(state)
        return state
    }

    /** A state editing the body of its selected note, so the palette lists the editor commands. */
    private fun editingState(): OnyxDesktopState {
        val state = openVaultState()
        state.select(NOTE)
        awaitIdle(state)
        state.startEdit()
        return state
    }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + 10_000L * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) error("the state stayed busy")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-palette-state").also { scratch.add(it) }

    private fun deleteRecursively(root: Path) {
        root.toFile().walkBottomUp().forEach { it.delete() }
    }

    private companion object {
        val NOTE = NoteRef("welcome", "Bienvenido", "Note", "welcome.md")
    }
}

/** The shown note's source, frontmatter and all, so the body the editor opens with is `Body text.\n`. */
private const val SOURCE = "---\nid: welcome\ntitle: Bienvenido\n---\n\nBody text.\n"

/**
 * The engine a palette test needs: a listing, the structure, one shown note and no backlinks.
 */
private class PaletteTransport(private val hasNotes: Boolean = true) : EngineTransport {
    override fun exchange(requestLine: String): String {
        val command = Regex("\"cmd\"\\s*:\\s*\"([^\"]+)\"").find(requestLine)?.groupValues?.get(1)
            ?: error("no command in $requestLine")
        val id = Regex("\"id\"\\s*:\\s*(\\d+)").find(requestLine)?.groupValues?.get(1)
            ?: error("no id in $requestLine")
        val result = when (command) {
            "list" -> if (hasNotes) {
                """{"notes":[{"id":"welcome","title":"Bienvenido","kind":"Note","path":"welcome.md","tags":["welcome"]}],"warnings":[]}"""
            } else {
                """{"notes":[],"warnings":[]}"""
            }
            "tree" -> if (hasNotes) {
                """{"entries":[{"kind":"note","path":"welcome.md"}],"warnings":[]}"""
            } else {
                """{"entries":[],"warnings":[]}"""
            }
            "show" -> """{"id":"welcome","title":"Bienvenido","kind":"Note","path":"welcome.md",""" +
                """"tags":["welcome"],"source":${jsonString(SOURCE)},""" +
                """"links":[],"frontmatter":{"id":"welcome","title":"Bienvenido"},"warnings":[]}"""
            "backlinks" -> """{"backlinks":[],"warnings":[]}"""
            else -> error("no scripted result for $command")
        }
        return """{"id":$id,"ok":true,"result":$result}"""
    }

    private fun jsonString(value: String): String =
        buildString {
            append('"')
            for (char in value) {
                when (char) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    else -> append(char)
                }
            }
            append('"')
        }
}
