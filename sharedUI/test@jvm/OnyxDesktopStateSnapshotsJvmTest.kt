package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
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
 * The snapshot browser, driven by a scripted transport like every other state test: the list the
 * engine answers lands in the dialog in the engine's own order, a restore asks first, sends exactly
 * one request for the confirmed index, and the browser is refreshed so the restore itself shows as
 * the newest snapshot.
 */
class OnyxDesktopStateSnapshotsJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `the browser lists the history the engine answers, in the engine's order`() {
        val transport = ScriptedTransport()
        val state = openNoteState(transport)

        state.beginSnapshots()
        awaitIdle(state)

        assertTrue(state.snapshotsOpen)
        assertNull(state.snapshotsError)
        assertFalse(state.snapshotsBusy)
        assertEquals(listOf("set-body", "new-note"), state.snapshotEntries.map { it.op })
        assertEquals(listOf(0, 1), state.snapshotEntries.map { it.index })
        assertEquals("Alpine", state.snapshotsNote)
        // The listing names the note it was read for, and nothing was restored to get it.
        val request = transport.sent.single { it.getValue("cmd").jsonPrimitive.content == "snapshots" }
        assertEquals("Alpine", request.getValue("note").jsonPrimitive.content)
        assertFalse(
            transport.commands.contains("restore-snapshot"),
            "opening the browser must not restore anything: ${transport.commands}",
        )
        assertNull(state.error)
    }

    @Test
    fun `a restore asks for confirmation and sends the confirmed index once`() {
        val transport = ScriptedTransport()
        val state = openNoteState(transport)
        state.beginSnapshots()
        awaitIdle(state)
        val preEdit = state.snapshotEntries.first { it.op == "set-body" }

        state.beginRestore(preEdit)
        // The click on Restore is the confirmation step: the target is named and nothing is sent.
        assertEquals(preEdit, state.restoreTarget)
        assertEquals(0, countCommands(transport, "restore-snapshot"))
        assertEquals(1, countCommands(transport, "snapshots"))

        // The engine's next answer to `snapshots` is the history after the restore, which names
        // the restore itself as the newest snapshot.
        transport.results["snapshots"] = snapshotsPayload(
            SnapshotRow(0, "2026-07-13T10:16:00.000Z", "restore-snapshot"),
            SnapshotRow(1, "2026-07-13T10:15:00.000Z", "set-body"),
            SnapshotRow(2, "2026-07-13T10:14:00.000Z", "new-note"),
        )
        state.confirmRestore()
        awaitIdle(state)

        // Exactly one restore, for the index the confirmation named.
        assertEquals(1, countCommands(transport, "restore-snapshot"))
        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "restore-snapshot" }
        assertEquals("Alpine", request.getValue("note").jsonPrimitive.content)
        assertEquals(preEdit.index, request.getValue("index").jsonPrimitive.content.toInt())
        // The note on screen is the one the restore answered with.
        assertEquals(FRONTMATTER + "\nThe body before the edit.\n", state.note?.source)
        // The browser was refreshed: the restore itself is now the newest snapshot.
        assertEquals(2, countCommands(transport, "snapshots"))
        assertEquals(
            listOf("restore-snapshot", "set-body", "new-note"),
            state.snapshotEntries.map { it.op },
        )
        assertNull(state.restoreTarget)
        assertNull(state.error)
    }

    @Test
    fun `a refused restore keeps the dialog open with the engine's words verbatim`() {
        val transport = ScriptedTransport()
        transport.rejected["restore-snapshot"] = "No snapshot 0 for \"alpine.md\": the note has 1 snapshot"
        val state = openNoteState(transport)
        state.beginSnapshots()
        awaitIdle(state)

        state.beginRestore(state.snapshotEntries.first())
        state.confirmRestore()
        awaitIdle(state)

        assertEquals(
            "No snapshot 0 for \"alpine.md\": the note has 1 snapshot",
            state.restoreError,
        )
        assertTrue(state.snapshotsOpen, "the dialog stays open, so the user can choose another entry")
        // Nothing was published: the note on screen is the one it was before the refused restore.
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
    }

    @Test
    fun `confirming with nothing staged sends no restore`() {
        val transport = ScriptedTransport()
        val state = openNoteState(transport)
        state.beginSnapshots()
        awaitIdle(state)

        state.confirmRestore()
        awaitIdle(state)

        assertEquals(0, countCommands(transport, "restore-snapshot"))
    }

    @Test
    fun `the browser is refused while a draft is open, with the state's sentence`() {
        val transport = ScriptedTransport()
        val state = openNoteState(transport)
        state.startEdit()

        state.beginSnapshots()

        assertFalse(state.snapshotsOpen)
        assertEquals(
            "Save or cancel the body of Alpine before viewing its snapshots.",
            state.error,
        )
        assertEquals(0, countCommands(transport, "snapshots"))
    }

    /** Opens the vault, selects Alpine and waits, so every test starts from the same state. */
    private fun openNoteState(transport: ScriptedTransport): OnyxDesktopState {
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["snapshots"] = snapshotsPayload(
            SnapshotRow(0, "2026-07-13T10:15:00.000Z", "set-body"),
            SnapshotRow(1, "2026-07-13T10:14:00.000Z", "new-note"),
        )
        transport.results["restore-snapshot"] = shownPayload(
            source = FRONTMATTER + "\nThe body before the edit.\n",
        )
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        return state
    }

    /** The same state builder every state test uses, so the scripted transport is wired in. */
    private fun state(transport: ScriptedTransport, vault: Path): OnyxDesktopState {
        transport.results.putIfAbsent("tree", treePayload())
        return OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) }).also {
            it.vaultPath = vault.toString()
        }
    }

    private fun countCommands(transport: ScriptedTransport, command: String): Int =
        transport.commands.count { it == command }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.busy || state.snapshotsBusy || state.restoreBusy) {
            if (System.nanoTime() > deadline) fail("the state stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-snapshots").also { scratch.add(it) }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        val paths = Files.walk(root)
        try {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach { java.io.File(it.toString()).delete() }
        } finally {
            paths.close()
        }
    }

    /** One `{index, timestamp, op}` entry of a `snapshots` answer, newest first. */
    private data class SnapshotRow(val index: Int, val timestamp: String, val op: String)

    private fun snapshotsPayload(vararg rows: SnapshotRow): JsonObject = buildJsonObject {
        put("path", "alpine.md")
        putJsonArray("snapshots") {
            rows.forEach { row ->
                addJsonObject {
                    put("index", row.index)
                    put("timestamp", row.timestamp)
                    put("op", row.op)
                }
            }
        }
        putJsonArray("warnings") {}
    }

    private companion object {
        const val AWAIT_TIMEOUT_MS = 10_000L

        val ALPINE = NoteRef("alpine", "Alpine", "Note", "alpine.md")

        val FRONTMATTER = """
            ---
            id: alpine
            title: Alpine
            type: Note
            ---
        """.trimIndent()
    }
}
