package com.dallay.onyx

import androidx.compose.ui.graphics.Color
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
import kotlin.test.assertTrue

/**
 * The task checkbox write path, wired through [OnyxDesktopState].
 *
 * Clicking a rendered checkbox is the one write T8 adds: it must edit the note body through the
 * same engine `set-body` path the editor's save uses, change exactly the `[ ]`/`[x]` of the one
 * line the checkbox was rendered from, leave every other byte — the frontmatter first of all —
 * untouched, and refresh the note from the engine's answer. A note whose body is not editable
 * right now refuses the click and sends nothing.
 */
class OnyxDesktopStateTaskJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `toggling a checkbox saves the body once with only that line changed`() {
        val transport = TaskTransport()
        val state = shownState(transport)

        state.toggleTaskCheckbox(2)
        awaitIdle(state)

        assertEquals(1, transport.setBodyRequests.size)
        assertEquals(
            expectedSetBody("# Tasks\\n\\n- [x] alpha\\n- [ ] beta\\nsome text\\n- [x] gamma\\n"),
            withPinnedId(transport.setBodyRequests.single()),
        )
        // The note on screen is the engine's own answer, so the pane re-renders from what landed.
        assertEquals(SAVED_TITLE, state.note?.title)
    }

    @Test
    fun `toggling the second checkbox leaves the first line byte-identical`() {
        val transport = TaskTransport()
        val state = shownState(transport)

        state.toggleTaskCheckbox(5)
        awaitIdle(state)

        assertEquals(
            expectedSetBody("# Tasks\\n\\n- [ ] alpha\\n- [ ] beta\\nsome text\\n- [ ] gamma\\n"),
            withPinnedId(transport.setBodyRequests.single()),
        )
    }

    @Test
    fun `toggling is refused while the editor holds a draft`() {
        val transport = TaskTransport()
        val state = shownState(transport)
        state.startEdit()
        val draft = state.draft

        state.toggleTaskCheckbox(2)
        awaitIdle(state)

        assertEquals(0, transport.setBodyRequests.size)
        assertEquals(draft, state.draft)
        assertTrue(state.editing)
    }

    @Test
    fun `toggling is refused on a line that is not a task`() {
        val transport = TaskTransport()
        val state = shownState(transport)

        state.toggleTaskCheckbox(4)
        awaitIdle(state)

        assertEquals(0, transport.setBodyRequests.size)
    }

    @Test
    fun `toggling without an open vault does nothing`() {
        val transport = TaskTransport()
        val state = OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) })

        state.toggleTaskCheckbox(2)

        assertEquals(0, transport.setBodyRequests.size)
    }

    private fun shownState(transport: TaskTransport): OnyxDesktopState =
        OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) })
            .also { it.vaultPath = newVaultDir().toString() }
            .also { state ->
                state.openVault()
                awaitIdle(state)
                state.select(NOTE)
                awaitIdle(state)
            }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + 10_000L * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) error("the state stayed busy")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-task-state").also { scratch.add(it) }

    private fun deleteRecursively(root: Path) {
        root.toFile().walkBottomUp().forEach { it.delete() }
    }

    /** The one request a toggle sends, with the transport's own id pinned out of it. */
    private fun expectedSetBody(escapedBody: String): String =
        """{"id":N,"cmd":"set-body","note":"Bienvenido","body":"$escapedBody"}"""

    private fun withPinnedId(requestLine: String): String =
        requestLine.replace(Regex(""""id":\d+"""), """"id":N""")

    private companion object {
        val NOTE = NoteRef("welcome", "Bienvenido", "Note", "welcome.md")
        const val SAVED_TITLE = "Bienvenido"
    }
}

/**
 * The shown note's source. Its body as `noteBody` reads it is
 * `# Tasks\n\n- [ ] alpha\n- [ ] beta\nsome text\n- [x] gamma\n`, so the task lines are 2, 3 and 5.
 */
private const val SOURCE =
    "---\nid: welcome\ntitle: Bienvenido\n---\n\n# Tasks\n\n- [ ] alpha\n- [ ] beta\nsome text\n- [x] gamma\n"

/**
 * The engine a task test needs: a listing, the structure, one shown note, no backlinks — and a
 * record of every `set-body` request, so the test can pin that the toggle sent exactly one and
 * that it carried the exact body it should have.
 */
private class TaskTransport : EngineTransport {
    val setBodyRequests = mutableListOf<String>()

    override fun exchange(requestLine: String): String {
        val command = Regex("\"cmd\"\\s*:\\s*\"([^\"]+)\"").find(requestLine)?.groupValues?.get(1)
            ?: error("no command in $requestLine")
        val id = Regex("\"id\"\\s*:\\s*(\\d+)").find(requestLine)?.groupValues?.get(1)
            ?: error("no id in $requestLine")
        val result = when (command) {
            "list" -> """{"notes":[{"id":"welcome","title":"Bienvenido","kind":"Note","path":"welcome.md","tags":["welcome"]}],"warnings":[]}"""
            "tree" -> """{"entries":[{"kind":"note","path":"welcome.md"}],"warnings":[]}"""
            "show" -> """{"id":"welcome","title":"Bienvenido","kind":"Note","path":"welcome.md",""" +
                """"tags":["welcome"],"source":${jsonString(SOURCE)},""" +
                """"links":[],"frontmatter":{"id":"welcome","title":"Bienvenido"},"warnings":[]}"""
            "backlinks" -> """{"backlinks":[],"warnings":[]}"""
            "set-body" -> setBodyRequests.add(requestLine).let {
                """{"id":"welcome","title":"Bienvenido","kind":"Note","path":"welcome.md",""" +
                    """"tags":["welcome"],"source":${jsonString(SOURCE)},""" +
                    """"links":[],"frontmatter":{"id":"welcome","title":"Bienvenido"},"warnings":[]}"""
            }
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
