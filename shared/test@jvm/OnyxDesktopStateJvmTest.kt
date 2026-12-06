package com.dallay.onyx

import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.EngineException
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.EngineTransportException
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The window's state, driven by a scripted transport instead of an `onyx serve` process.
 *
 * The transport answers by command, so a test can change one answer between two calls — which is
 * what an edit made outside the app looks like to the state holder.
 */
class OnyxDesktopStateJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `opening a vault lists its notes sorted by title and then path`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(
            NoteRef("c", "charlie", "Note", "c.md"),
            NoteRef("a", "Alpine", "Project", "a.md"),
            NoteRef("b", "Alpine", "Note", "b.md"),
        )
        val vault = newVaultDir()
        val state = state(transport, vault)

        state.openVault()
        awaitIdle(state)

        assertEquals(
            listOf("Alpine/a.md", "Alpine/b.md", "charlie/c.md"),
            state.notes.map { "${it.title}/${it.path}" },
        )
        assertTrue(state.isOpen)
        assertEquals(vault, state.openedVault)
        assertNull(state.selected)
        assertNull(state.error)
        assertEquals(listOf("list"), transport.commands)
    }

    @Test
    fun `selecting a note loads its body and its links`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n", links = listOf("Boreal"))
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(listOf("list", "show", "backlinks"), transport.commands)
        assertEquals(ALPINE, state.selected)
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
        assertEquals("Body text.\n", noteBody(state.note?.source.orEmpty()))
        assertEquals(listOf("Boreal"), state.note?.links)
        assertNull(state.error)
    }

    @Test
    fun `the selected note loads its backlinks`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nSee [[Boreal]].\n", links = listOf("Boreal"))
        transport.results["backlinks"] = backlinksPayload(BOREAL)
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(listOf(Backlink(BOREAL, "LINKS")), state.backlinks)
        assertNull(state.backlinksError)
    }

    @Test
    fun `a rejected request is a visible message and leaves the other panes intact`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        transport.rejected["show"] = "Note not found: \"Boreal\""
        state.select(BOREAL)
        awaitIdle(state)

        assertEquals("The engine rejected show: Note not found: \"Boreal\"", state.error)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertEquals(BOREAL, state.selected)
        assertFalse(state.busy)
        // The session is still usable: the next selection works and clears the banner.
        transport.rejected.clear()
        state.select(ALPINE)
        awaitIdle(state)
        assertNull(state.error)
        assertNotNull(state.note)
    }

    @Test
    fun `a transport failure is a visible message too`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        transport.failures["show"] =
            EngineTransportException("onyx serve closed its output without answering, exit code 1")

        state.select(ALPINE)
        awaitIdle(state)

        assertEquals("onyx serve closed its output without answering, exit code 1", state.error)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertFalse(state.busy)
    }

    @Test
    fun `re-selecting the open note re-fetches it so an external edit appears`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nOld body.\n")
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        assertEquals(listOf("list", "show", "backlinks"), transport.commands)

        // The file changed on disk, so the same query has a different answer.
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nA new body, written outside the app.\n")
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(listOf("list", "show", "backlinks", "show", "backlinks"), transport.commands)
        assertEquals("A new body, written outside the app.\n", noteBody(state.note?.source.orEmpty()))
        assertEquals(ALPINE, state.selected)
    }

    @Test
    fun `refresh re-runs list and re-fetches the note with its backlinks`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nOld body.\n")
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nA new body, written outside the app.\n")
        transport.results["backlinks"] = backlinksPayload(BOREAL)
        state.refresh()
        awaitIdle(state)

        assertEquals(listOf("list", "show", "backlinks", "list", "show", "backlinks"), transport.commands)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertEquals("A new body, written outside the app.\n", noteBody(state.note?.source.orEmpty()))
        assertEquals(listOf(Backlink(BOREAL, "LINKS")), state.backlinks)
        assertNull(state.error)
    }

    @Test
    fun `refresh without a selection only re-lists`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        state.refresh()
        awaitIdle(state)

        assertEquals(listOf("list", "list"), transport.commands)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertNull(state.selected)
    }

    @Test
    fun `entering edit mode seeds the draft without the frontmatter`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()

        assertTrue(state.editing)
        assertEquals("Body text.\n", state.draft)
        assertFalse(state.hasUnsavedDraft)
        assertFalse(state.draft.contains("---"), state.draft)
        assertFalse(state.draft.contains("id: alpine"), state.draft)
        // Seeding is local: no request is sent to open the editor.
        assertEquals(listOf("list", "show", "backlinks"), transport.commands)
    }

    @Test
    fun `cancelling sends no request and leaves the note unchanged`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Text the user does not want to keep.\n"
        assertTrue(state.hasUnsavedDraft)

        state.cancelEdit()
        awaitIdle(state)

        assertFalse(state.editing)
        assertEquals("", state.draft)
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
        assertEquals(listOf("list", "show", "backlinks"), transport.commands)
        assertNull(state.error)
    }

    @Test
    fun `saving replaces the shown note with the engine's answer`() {
        val transport = editingTransport()
        transport.results["set-body"] = shownPayload(
            source = FRONTMATTER + "\nSaved body.\n",
            links = listOf("Boreal"),
        )
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Saved body.\n"
        state.save()
        awaitIdle(state)

        assertEquals(listOf("list", "show", "backlinks", "set-body"), transport.commands)
        val request = transport.sent.last()
        assertEquals("Alpine", request.getValue("note").jsonPrimitive.content)
        assertEquals("Saved body.\n", request.getValue("body").jsonPrimitive.content)
        // The engine's answer is what the pane shows, not an optimistic guess at the draft.
        assertEquals(FRONTMATTER + "\nSaved body.\n", state.note?.source)
        assertEquals(listOf("Boreal"), state.note?.links)
        assertFalse(state.editing)
        assertEquals("", state.draft)
        assertNull(state.error)
    }

    @Test
    fun `a failed save keeps the draft and reports the engine message`() {
        val transport = editingTransport()
        transport.rejected["set-body"] = "Note not found: \"Alpine\""
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "A draft that must survive the failure.\n"
        state.save()
        awaitIdle(state)

        assertEquals(
            "The engine rejected set-body: Note not found: \"Alpine\"",
            state.error,
        )
        assertTrue(state.editing)
        assertEquals("A draft that must survive the failure.\n", state.draft)
        assertTrue(state.hasUnsavedDraft)
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
        assertFalse(state.busy)
    }

    @Test
    fun `selecting another note is refused while editing so the draft survives`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"

        state.select(BOREAL)
        awaitIdle(state)

        assertEquals(ALPINE, state.selected)
        assertTrue(state.editing)
        assertEquals("Half-written body.\n", state.draft)
        // Nothing was asked of the engine, so the file behind the editor did not move on.
        assertEquals(listOf("list", "show", "backlinks"), transport.commands)
    }

    @Test
    fun `refreshing while editing keeps the draft`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"

        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nChanged on disk.\n")
        state.refresh()
        awaitIdle(state)

        assertEquals("Changed on disk.\n", noteBody(state.note?.source.orEmpty()))
        assertEquals("Half-written body.\n", state.draft)
        assertTrue(state.editing)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
    }

    @Test
    fun `opening another vault is refused while editing`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"
        val opened = state.openedVault

        state.openVault()
        awaitIdle(state)

        assertEquals(opened, state.openedVault)
        assertTrue(state.editing)
        assertEquals("Half-written body.\n", state.draft)
        assertEquals("Save or cancel the body of Alpine before opening another vault.", state.error)
        assertEquals(listOf("list", "show", "backlinks"), transport.commands)
    }

    private fun editingTransport(): ScriptedTransport = ScriptedTransport().also { transport ->
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
    }

    private fun state(transport: EngineTransport, vault: Path): OnyxDesktopState =
        OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) }).also {
            it.vaultPath = vault.toString()
        }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) fail("the state stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-desktop-state").also { scratch.add(it) }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        val paths = Files.walk(root)
        try {
            paths.sorted(Comparator.reverseOrder()).forEach { File(it.toString()).delete() }
        } finally {
            paths.close()
        }
    }

    private companion object {
        const val AWAIT_TIMEOUT_MS = 10_000L

        val ALPINE = NoteRef("alpine", "Alpine", "Note", "alpine.md")
        val BOREAL = NoteRef("boreal", "Boreal", "Project", "boreal.md")

        /** A note source with a frontmatter block, so [noteBody] has something to strip. */
        val FRONTMATTER = """
            ---
            id: alpine
            title: Alpine
            type: Note
            ---
        """.trimIndent()
    }
}

/**
 * Answers the state holder's requests from a script instead of a process.
 *
 * [results] and [rejected] are mutable on purpose: a test swaps one between two calls to stand in
 * for a file that changed on disk. [failures] stands in for a broken connection. [sent] keeps the
 * parameters of every request, so a test can assert what was written, not only which command ran.
 */
private class ScriptedTransport : EngineTransport {
    val results = mutableMapOf<String, JsonObject>()
    val rejected = mutableMapOf<String, String>()
    val failures = mutableMapOf<String, EngineException>()
    val commands = mutableListOf<String>()
    val sent = mutableListOf<JsonObject>()
    var closeCount = 0

    override fun exchange(requestLine: String): String {
        val request = Json.parseToJsonElement(requestLine).jsonObject
        val command = request.getValue("cmd").jsonPrimitive.content
        val id = request.getValue("id")
        commands += command
        sent += request

        failures[command]?.let { throw it }
        rejected[command]?.let { message ->
            return buildJsonObject {
                put("id", id)
                put("ok", false)
                put("error", message)
            }.toString()
        }
        val result = results[command] ?: error("no scripted result for $command")
        return buildJsonObject {
            put("id", id)
            put("ok", true)
            put("result", result)
        }.toString()
    }

    override fun close() {
        closeCount++
    }
}

private fun noteJson(note: NoteRef): JsonObject = buildJsonObject {
    note.id?.let { put("id", it) }
    put("title", note.title)
    put("kind", note.kind)
    put("path", note.path)
    putJsonArray("tags") { note.tags.forEach { add(it) } }
}

private fun notesPayload(vararg notes: NoteRef): JsonObject = buildJsonObject {
    putJsonArray("notes") { notes.forEach { add(noteJson(it)) } }
    putJsonArray("warnings") {}
}

private fun shownPayload(
    source: String,
    links: List<String> = emptyList(),
    note: NoteRef = NoteRef("alpine", "Alpine", "Note", "alpine.md"),
): JsonObject = buildJsonObject {
    note.id?.let { put("id", it) }
    put("title", note.title)
    put("kind", note.kind)
    put("path", note.path)
    putJsonArray("tags") { note.tags.forEach { add(it) } }
    put("source", source)
    putJsonArray("links") { links.forEach { add(it) } }
    putJsonArray("warnings") {}
}

private fun backlinksPayload(vararg sources: NoteRef): JsonObject = buildJsonObject {
    putJsonArray("backlinks") {
        sources.forEach { source ->
            addJsonObject {
                put("source", noteJson(source))
                put("predicate", "LINKS")
            }
        }
    }
    putJsonArray("warnings") {}
}
