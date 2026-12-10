package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.TreeEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The explorer's mutations through the state holder, driven by a scripted transport.
 *
 * What is pinned here is the wire shape each form produces — the path `new-note` and `new-folder`
 * receive, the `new_path` a rename and a move compose, the confirmation between a click and the
 * trash — and the settlement each one leaves behind: the structure and the listing re-read, the
 * selection following the note it was on to its new path, and the count of rewritten links as a
 * quiet notice. Refusals are the engine's own words, and a refused mutation changes nothing.
 */
class OnyxDesktopStateExplorerJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `opening a vault loads the structure beside the listing`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(PLAN)
        transport.results["tree"] = treePayload(
            TreeEntry("folder", "projects"),
            TreeEntry("note", "projects/plan.md"),
        )
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)

        assertEquals(
            listOf(TreeEntry("folder", "projects"), TreeEntry("note", "projects/plan.md")),
            state.vaultEntries,
        )
        assertTrue(state.vaultEntries.any { it.kind == "folder" })
    }

    @Test
    fun `creating a note in a folder sends the composed path and opens the note`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload()
        transport.results["tree"] = treePayload(folder("projects"))
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        // The vault the engine answers with after the create: the note is in it now.
        transport.results["new-note"] = shownPayload(source = "", note = CREATED)
        transport.results["list"] = notesPayload(CREATED)
        transport.results["tree"] = treePayload(
            folder("projects"),
            noteEntry("projects/plan.md"),
        )
        state.beginCreateNoteIn("projects")
        assertEquals("projects", state.creatingNoteFolder)
        state.createNoteIn("plan")
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "new-note" }
        assertEquals("projects/plan.md", request.getValue("path").jsonPrimitive.content)
        assertEquals(CREATED, state.selected, "the created note opens in a tab")
        assertEquals("projects/plan.md", state.note?.path)
        assertNull(state.creatingNoteFolder, "the form closed on success")
        assertNull(state.createNoteInError)
    }

    @Test
    fun `a name the user typed without the md extension reaches the engine with the extension`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload()
        transport.results["tree"] = treePayload()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        transport.results["new-note"] = shownPayload(source = "", note = CREATED.copy(path = "plan.md", title = "plan"))
        transport.results["list"] = notesPayload(CREATED.copy(path = "plan.md", title = "plan"))
        transport.results["tree"] = treePayload(noteEntry("plan.md"))
        state.beginCreateNoteIn("")
        state.createNoteIn("plan")
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "new-note" }
        assertEquals("plan.md", request.getValue("path").jsonPrimitive.content)
    }

    @Test
    fun `a name typed with the md extension reaches the engine exactly as it was typed`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload()
        transport.results["tree"] = treePayload()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        transport.results["new-note"] = shownPayload(source = "", note = CREATED)
        transport.results["list"] = notesPayload(CREATED)
        state.beginCreateNoteIn("")
        state.createNoteIn("plan.md")
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "new-note" }
        assertEquals("plan.md", request.getValue("path").jsonPrimitive.content)
    }

    @Test
    fun `a blank name is refused before any request`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload()
        transport.results["tree"] = treePayload()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        state.beginCreateNoteIn("")
        state.createNoteIn("   ")
        awaitIdle(state)

        assertEquals("A note needs a name.", state.createNoteInError)
        assertTrue(transport.commands.none { it == "new-note" })
        assertEquals("", state.creatingNoteFolder, "the form stays open")
    }

    @Test
    fun `a refused creation is the engine's own words and writes nothing`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload()
        transport.results["tree"] = treePayload(folder("projects"))
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        transport.rejected["new-note"] =
            "The path is already occupied: projects/plan.md"
        state.beginCreateNoteIn("projects")
        state.createNoteIn("plan.md")
        awaitIdle(state)

        assertEquals(
            "The engine rejected new-note: The path is already occupied: projects/plan.md",
            state.createNoteInError,
        )
        assertEquals("projects", state.creatingNoteFolder, "the form stays open with the words")
        assertFalse(state.busy)
        // Nothing landed: the listing and the structure keep only what was scripted before.
        assertTrue(state.notes.isEmpty())
        assertEquals(listOf(TreeEntry("folder", "projects")), state.vaultEntries)
    }

    @Test
    fun `creating a folder sends new-folder with the composed path and refreshes the structure`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload()
        transport.results["tree"] = treePayload()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        transport.results["new-folder"] = newFolderPayload("projects/archive")
        transport.results["tree"] = treePayload(folder("projects/archive"))
        state.beginCreateFolderIn("projects")
        assertEquals("projects", state.creatingFolderParent)
        state.createFolderIn("archive")
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "new-folder" }
        assertEquals("projects/archive", request.getValue("path").jsonPrimitive.content)
        assertEquals(
            listOf(TreeEntry("folder", "projects/archive")),
            state.vaultEntries,
            "the structure is re-read, so the new folder is on the tree",
        )
        assertNull(state.creatingFolderParent, "the form closed on success")
        assertNull(state.selected, "a folder is not a note: the selection does not change")
    }

    @Test
    fun `a refused folder creation is the engine's own words`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload()
        transport.results["tree"] = treePayload()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        transport.rejected["new-folder"] =
            "The path is already occupied: projects"
        state.beginCreateFolderIn("")
        state.createFolderIn("projects")
        awaitIdle(state)

        assertEquals(
            "The engine rejected new-folder: The path is already occupied: projects",
            state.createFolderError,
        )
        assertEquals("", state.creatingFolderParent, "the form stays open")
        assertTrue(transport.commands.count { it == "new-folder" } == 1)
    }

    @Test
    fun `renaming a note from the tree sends a move within its folder`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["show"] = shownPayload(source = FRONTMATTER + "\nBody.\n")
            t.results["backlinks"] = backlinksPayload()
            t.results["tree"] = treePayload(
                folder("projects"),
                noteEntry("projects/plan.md"),
            )
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)

        transport.results["move"] = movePayload(
            path = "projects/memo.md",
            previousPath = "projects/plan.md",
        )
        transport.results["list"] = notesPayload(RENAMED)
        transport.results["tree"] = treePayload(
            folder("projects"),
            noteEntry("projects/memo.md"),
        )
        state.beginTreeRename("projects/plan.md")
        assertTrue(state.moving)
        assertTrue(state.moveRenames)
        assertEquals("projects/plan.md", state.moveTarget)
        state.commitTreeRename("memo.md")
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "move" }
        assertEquals("projects/plan.md", request.getValue("path").jsonPrimitive.content)
        assertEquals("projects/memo.md", request.getValue("new_path").jsonPrimitive.content)
        assertEquals(RENAMED, state.selected, "the selection followed the note to its new path")
        assertEquals(listOf(RENAMED), state.tabs, "the tab keeps its place, under the new path")
        assertFalse(state.moving, "the dialog closed")
    }

    @Test
    fun `renaming a note without the md extension is refused before any request`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        state.beginTreeRename("projects/plan.md")
        state.commitTreeRename("memo")
        awaitIdle(state)

        assertEquals("A note's name ends with .md.", state.moveError)
        assertTrue(transport.commands.none { it == "move" })
        assertTrue(state.moving, "the dialog stays open")
    }

    @Test
    fun `moving a note through the dialog composes the destination and keeps the note selected`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["show"] = shownPayload(source = FRONTMATTER + "\nBody.\n")
            t.results["backlinks"] = backlinksPayload()
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)

        transport.results["list"] = notesPayload(MOVED)
        transport.results["tree"] = treePayload(
            folder("projects"),
            folder("archive"),
            noteEntry("archive/plan.md"),
        )
        transport.results["move"] = movePayload(
            path = "archive/plan.md",
            previousPath = "projects/plan.md",
            linksUpdated = 2,
            updatedPaths = listOf("reader.md"),
        )
        state.beginTreeMove("projects/plan.md")
        assertFalse(state.moveRenames, "the dialog is in its move mode")
        state.commitTreeMove("archive")
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "move" }
        assertEquals("projects/plan.md", request.getValue("path").jsonPrimitive.content)
        assertEquals("archive/plan.md", request.getValue("new_path").jsonPrimitive.content)
        assertEquals(MOVED, state.selected, "the selection followed the note to its new path")
        assertEquals(listOf(MOVED), state.tabs)
        assertFalse(state.moving)
    }

    @Test
    fun `the links a move rewrote are counted in the quiet notice`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        transport.results["list"] = notesPayload(MOVED)
        transport.results["tree"] = treePayload(folder("projects"), noteEntry("archive/plan.md"))
        transport.results["move"] = movePayload(
            path = "archive/plan.md",
            previousPath = "projects/plan.md",
            linksUpdated = 3,
            updatedPaths = listOf("a.md", "b.md", "c.md"),
        )
        state.beginTreeMove("projects/plan.md")
        state.commitTreeMove("")
        awaitIdle(state)

        assertEquals(
            "Moved plan.md. Updated 3 links in 3 notes.",
            state.moveNotice,
            "the count of what the engine rewrote is the one thing the strip says",
        )
    }

    @Test
    fun `a move that rewrote no links leaves no notice`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        transport.results["list"] = notesPayload(MOVED)
        transport.results["tree"] = treePayload(folder("projects"), noteEntry("archive/plan.md"))
        transport.results["move"] = movePayload(
            path = "archive/plan.md",
            previousPath = "projects/plan.md",
        )
        state.beginTreeMove("projects/plan.md")
        state.commitTreeMove("archive")
        awaitIdle(state)

        assertNull(state.moveNotice)
        assertFalse(state.moving)
    }

    @Test
    fun `moving the folder that holds the selected note selects it at its new path`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["show"] = shownPayload(source = FRONTMATTER + "\nBody.\n")
            t.results["backlinks"] = backlinksPayload()
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)

        transport.results["list"] = notesPayload(FOLDER_MOVED)
        transport.results["tree"] = treePayload(
            folder("archive"),
            folder("archive/projects"),
            noteEntry("archive/projects/plan.md"),
        )
        transport.results["move"] = movePayload(
            path = "archive/projects",
            previousPath = "projects",
        )
        state.beginTreeMove("projects")
        state.commitTreeMove("archive")
        awaitIdle(state)

        assertEquals(FOLDER_MOVED, state.selected, "the note follows the folder it sat in")
        assertEquals("archive/projects/plan.md", state.selected?.path)
        assertEquals(listOf(FOLDER_MOVED), state.tabs)
    }

    @Test
    fun `a refused move is the engine's own words and leaves everything as it was`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["show"] = shownPayload(source = FRONTMATTER + "\nBody.\n")
            t.results["backlinks"] = backlinksPayload()
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)

        transport.rejected["move"] =
            "The destination path is already occupied: archive/plan.md"
        state.beginTreeMove("projects/plan.md")
        state.commitTreeMove("archive")
        awaitIdle(state)

        assertEquals(
            "The engine rejected move: The destination path is already occupied: archive/plan.md",
            state.moveError,
        )
        assertTrue(state.moving, "the dialog stays open with the words")
        assertEquals(PLAN, state.selected, "a refused move changes nothing")
        assertEquals(
            listOf(TreeEntry("folder", "projects"), TreeEntry("note", "projects/plan.md")),
            state.vaultEntries,
        )
        assertFalse(state.busy)
    }

    @Test
    fun `moving onto the path the entry already has sends nothing and closes the dialog`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        state.beginTreeMove("projects/plan.md")
        state.commitTreeMove("projects")
        awaitIdle(state)

        assertTrue(transport.commands.none { it == "move" })
        assertFalse(state.moving)
    }

    @Test
    fun `trashing a note asks first, and cancelling sends nothing`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        state.beginTrash("projects/plan.md")
        assertEquals("projects/plan.md", state.trashTarget)
        assertTrue(transport.commands.none { it == "trash" }, "the confirmation is the only step so far")
        state.cancelTrash()
        assertNull(state.trashTarget)
        assertTrue(transport.commands.none { it == "trash" })
    }

    @Test
    fun `confirming the trash sends trash and the note leaves the tree`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["show"] = shownPayload(source = FRONTMATTER + "\nBody.\n")
            t.results["backlinks"] = backlinksPayload()
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)

        transport.results["trash"] = trashPayload("projects/plan.md", "/Users/me/.Trash/plan.md")
        transport.results["list"] = notesPayload()
        transport.results["tree"] = treePayload(folder("projects"))
        state.beginTrash("projects/plan.md")
        state.confirmTrash()
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "trash" }
        assertEquals("projects/plan.md", request.getValue("path").jsonPrimitive.content)
        assertNull(state.selected, "the trashed note is gone, and the pane says so")
        assertTrue(state.tabs.isEmpty())
        assertTrue(state.vaultEntries.none { it.path == "projects/plan.md" })
        assertFalse(state.moving)
    }

    @Test
    fun `trashing the selected note with a surviving tab closes the confirmation`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN, OTHER)
            t.results["show"] = shownPayload(source = FRONTMATTER + "\nBody.\n")
            t.results["backlinks"] = backlinksPayload()
            t.results["tree"] = treePayload(
                folder("projects"), noteEntry("projects/plan.md"), noteEntry("other.md"),
            )
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)
        state.select(OTHER)
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)

        transport.results["trash"] = trashPayload("projects/plan.md", "/Users/me/.Trash/plan.md")
        transport.results["list"] = notesPayload(OTHER)
        transport.results["tree"] = treePayload(noteEntry("other.md"))
        state.beginTrash("projects/plan.md")
        state.confirmTrash()
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "trash" }
        assertEquals("projects/plan.md", request.getValue("path").jsonPrimitive.content)
        assertNull(state.trashTarget, "the confirmation closes once the trash succeeds")
        assertFalse(state.trashBusy, "no busy state is left behind")
        assertEquals(OTHER, state.selected, "the surviving tab takes over")
        assertFalse(state.vaultEntries.any { it.path == "projects/plan.md" })
    }

    @Test
    fun `a refused trash is the engine's own words and the file stays where it was`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["show"] = shownPayload(source = FRONTMATTER + "\nBody.\n")
            t.results["backlinks"] = backlinksPayload()
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)

        transport.rejected["trash"] =
            "Cannot move projects/plan.md to the OS trash: this platform has no OS trash, " +
                "and Onyx never deletes a note permanently"
        state.beginTrash("projects/plan.md")
        state.confirmTrash()
        awaitIdle(state)

        assertEquals(
            "The engine rejected trash: Cannot move projects/plan.md to the OS trash: this " +
                "platform has no OS trash, and Onyx never deletes a note permanently",
            state.trashError,
        )
        assertTrue(state.trashTarget != null, "the confirmation stays open with the words")
        assertEquals(PLAN, state.selected, "a refused trash changes nothing")
        assertEquals(
            listOf(TreeEntry("folder", "projects"), TreeEntry("note", "projects/plan.md")),
            state.vaultEntries,
        )
        assertFalse(state.busy)
    }

    @Test
    fun `trashing a folder takes the selection and the tabs under it with it`() {
        val transport = openingTransport(transportWith = { t ->
            t.results["list"] = notesPayload(PLAN, OTHER)
            t.results["show"] = shownPayload(source = FRONTMATTER + "\nBody.\n")
            t.results["backlinks"] = backlinksPayload()
            t.results["tree"] = treePayload(folder("projects"), noteEntry("projects/plan.md"))
        })
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(PLAN)
        awaitIdle(state)

        transport.results["trash"] = trashPayload("projects", "/Users/me/.Trash/projects")
        transport.results["list"] = notesPayload(OTHER)
        transport.results["tree"] = treePayload()
        state.beginTrash("projects")
        state.confirmTrash()
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "trash" }
        assertEquals("projects", request.getValue("path").jsonPrimitive.content)
        assertNull(state.selected, "the note under the trashed folder is gone")
        assertTrue(state.tabs.isEmpty())
        assertEquals(emptyList(), state.vaultEntries)
    }

    private fun openingTransport(transportWith: (ScriptedTransport) -> Unit): ScriptedTransport =
        ScriptedTransport().also(transportWith)

    private fun state(
        transport: ScriptedTransport,
        vault: Path,
    ): OnyxDesktopState {
        transport.results.putIfAbsent("tree", treePayload())
        return OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) }).also {
            it.vaultPath = vault.toString()
        }
    }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) fail("the state stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-explorer").also { scratch.add(it) }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }

    private companion object {
        const val AWAIT_TIMEOUT_MS = 10_000L

        val PLAN = NoteRef("plan", "Plan", "Note", "projects/plan.md")
        val CREATED = NoteRef("plan", "Plan", "Note", "projects/plan.md")
        val RENAMED = NoteRef("plan", "Plan", "Note", "projects/memo.md")
        val MOVED = NoteRef("plan", "Plan", "Note", "archive/plan.md")
        val FOLDER_MOVED = NoteRef("plan", "Plan", "Note", "archive/projects/plan.md")
        val OTHER = NoteRef("other", "Other", "Note", "other.md")

        /** A note source with a frontmatter block, so the seeded editor has something to strip. */
        val FRONTMATTER = """
            ---
            id: plan
            title: Plan
            type: Note
            ---
        """.trimIndent()
    }
}

internal fun folder(path: String): TreeEntry = TreeEntry(kind = "folder", path = path)

internal fun noteEntry(path: String): TreeEntry = TreeEntry(kind = "note", path = path)

internal fun treePayload(vararg entries: TreeEntry): JsonObject = buildJsonObject {
    putJsonArray("entries") {
        entries.forEach { entry ->
            addJsonObject {
                put("kind", entry.kind)
                put("path", entry.path)
            }
        }
    }
    putJsonArray("warnings") {}
}

/** One `new-folder` answer: the path it created. */
internal fun newFolderPayload(path: String): JsonObject = buildJsonObject {
    put("path", path)
    putJsonArray("warnings") {}
}

/** One `move` answer: where the entry went, where it was, and what the rewrite touched. */
internal fun movePayload(
    path: String,
    previousPath: String,
    linksUpdated: Int = 0,
    updatedPaths: List<String> = emptyList(),
): JsonObject = buildJsonObject {
    put("path", path)
    put("previous_path", previousPath)
    put("links_updated", linksUpdated)
    putJsonArray("updated_paths") { updatedPaths.forEach { add(it) } }
    putJsonArray("warnings") {}
}

/** One `trash` answer: where the entry was, and where the OS trash left it. */
internal fun trashPayload(path: String, trashed: String): JsonObject = buildJsonObject {
    put("path", path)
    put("trashed", trashed)
    putJsonArray("warnings") {}
}
