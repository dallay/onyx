package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.TreeEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The state holder's embed half, driven by a scripted transport like every other state test: what
 * `resolveEmbed` answers from the structure and listing it already holds, and what a transclusion
 * reads — the body of its target, without the frontmatter, or nothing when the engine refuses.
 */
class OnyxDesktopStateEmbedJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `the state resolves an embed against the vault it has open`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(PLAN)
        transport.results["tree"] = treePayload(
            folder("projects"),
            noteEntry("projects/plan.md"),
            fileEntry("projects/img.png"),
        )
        val state = state(transport)
        state.openVault()
        awaitIdle(state)

        assertEquals(EmbedTarget.Note(PLAN), state.resolveEmbed("plan"))
        assertEquals(EmbedTarget.File("projects/img.png"), state.resolveEmbed("img.png"))
        assertNull(state.resolveEmbed("nowhere"))
    }

    @Test
    fun `a transclusion reads the body of its target without the frontmatter`() {
        val transport = openingTransport { t ->
            t.results["list"] = notesPayload(PLAN)
            t.results["show"] = shownPayload(
                source = FRONTMATTER + "\nBody of the target.\n",
                note = PLAN,
            )
        }
        val state = state(transport)
        state.openVault()
        awaitIdle(state)

        assertEquals("Body of the target.\n", runBlocking { state.embedNoteBody("projects/plan.md") })
        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "show" }
        assertEquals("projects/plan.md", request.getValue("note").jsonPrimitive.content)
    }

    @Test
    fun `a transclusion the engine refuses reads as nothing`() {
        val transport = openingTransport { t ->
            t.results["list"] = notesPayload(PLAN)
            t.rejected["show"] = "Note not found: \"projects/gone.md\""
        }
        val state = state(transport)
        state.openVault()
        awaitIdle(state)

        assertNull(runBlocking { state.embedNoteBody("projects/gone.md") })
    }

    @Test
    fun `with no vault open a transclusion reads as nothing`() {
        val transport = ScriptedTransport()
        val state = state(transport)

        assertNull(runBlocking { state.embedNoteBody("projects/plan.md") })
        assertTrue(transport.commands.none { it == "show" })
    }

    private fun openingTransport(transportWith: (ScriptedTransport) -> Unit): ScriptedTransport =
        ScriptedTransport().also(transportWith)

    private fun state(transport: ScriptedTransport): OnyxDesktopState {
        transport.results.putIfAbsent("tree", treePayload())
        return OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) }).also {
            it.vaultPath = newVaultDir().toString()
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
        Files.createTempDirectory("onyx-embeds").also { scratch.add(it) }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }

    private fun fileEntry(path: String): TreeEntry = TreeEntry(kind = "file", path = path)

    private companion object {
        const val AWAIT_TIMEOUT_MS = 10_000L

        val PLAN = NoteRef("plan", "Plan", "Note", "projects/plan.md")

        val FRONTMATTER = """
            ---
            id: plan
            title: Plan
            type: Note
            ---
        """.trimIndent()
    }
}
