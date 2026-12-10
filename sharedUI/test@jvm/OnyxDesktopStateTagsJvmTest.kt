package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The state holder's tag pane half, driven by a scripted transport like every other state test: a
 * tag chosen in the pane filters the notes the window shows, to the notes that carry it, in the
 * same pane order, and choosing it again clears the filter.
 */
class OnyxDesktopStateTagsJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `choosing a tag filters the notes to the ones carrying it, in the pane order`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(
            NoteRef("c", "charlie", "Note", "c.md", tags = listOf("language")),
            NoteRef("a", "Alpine", "Project", "a.md", tags = listOf("language")),
            NoteRef("b", "Boreal", "Note", "b.md", tags = listOf("winter")),
        )
        val state = state(transport)
        state.openVault()
        awaitIdle(state)

        state.toggleTagFilter("language")
        awaitIdle(state)

        assertEquals("language", state.selectedTag)
        assertEquals(listOf("a.md", "c.md"), state.visibleNotes.map { it.path })
        assertNull(state.error)
    }

    @Test
    fun `choosing the active tag again clears the filter`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(
            NoteRef("a", "Alpine", "Note", "a.md", tags = listOf("language")),
        )
        val state = state(transport)
        state.openVault()
        awaitIdle(state)

        state.toggleTagFilter("language")
        state.toggleTagFilter("language")
        awaitIdle(state)

        assertEquals(null, state.selectedTag)
        assertEquals(state.notes, state.visibleNotes)
    }

    @Test
    fun `the filter matches the tag without case`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(
            NoteRef("a", "Alpine", "Note", "a.md", tags = listOf("Language")),
        )
        val state = state(transport)
        state.openVault()
        awaitIdle(state)

        state.toggleTagFilter("LANGUAGE")
        awaitIdle(state)

        assertEquals(listOf("a.md"), state.visibleNotes.map { it.path })
    }

    @Test
    fun `with no vault open there is nothing to filter`() {
        val state = state(ScriptedTransport())

        state.toggleTagFilter("language")

        assertEquals(null, state.selectedTag)
    }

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
        Files.createTempDirectory("onyx-tags").also { scratch.add(it) }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }
}

private const val AWAIT_TIMEOUT_MS = 10_000L
