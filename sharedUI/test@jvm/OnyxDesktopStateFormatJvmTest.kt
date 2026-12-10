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
import kotlin.test.assertTrue

/**
 * The editor format commands, wired through [OnyxDesktopState] onto the draft.
 *
 * The toggles themselves are pure and tested in [EditorFormatsJvmTest]; here the state holds the
 * text, the selection and the edit mode, and a format command changes exactly those — the draft
 * only, never the file behind it and never anything but one text mutation per command.
 */
class OnyxDesktopStateFormatJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `a format command edits the draft and moves the selection with the text`() {
        val state = editingState()

        state.draftSelection = 0..3
        state.applyEditorFormat(::toggleBold)

        assertEquals("**Body** text.\n", state.draft)
        assertEquals(2..5, state.draftSelection)
        assertTrue(state.hasUnsavedDraft)
        assertTrue(state.editing)
    }

    @Test
    fun `a line format command prefixes the lines the selection touches`() {
        val state = editingState()

        state.draft = "one\ntwo\n"
        state.draftSelection = 4..4
        state.applyEditorFormat(::toggleBulletList)

        assertEquals("one\n- two\n", state.draft)
        assertEquals(6..6, state.draftSelection)
    }

    @Test
    fun `a format command does nothing while the editor is closed`() {
        val state = state()
        state.draft = "untouched"
        state.draftSelection = 3..3

        state.applyEditorFormat(::toggleBold)

        assertEquals("untouched", state.draft)
        assertEquals(3..3, state.draftSelection)
        assertFalse(state.hasUnsavedDraft)
    }

    @Test
    fun `starting the edit puts the caret at the start of the draft`() {
        val state = state()
        openAndSelect(state)
        state.startEdit()

        assertEquals(0..0, state.draftSelection)
    }

    /** A state whose selected note is on screen, so the editor can open. */
    private fun editingState(): OnyxDesktopState {
        val state = state()
        openAndSelect(state)
        state.startEdit()
        return state
    }

    private fun state(): OnyxDesktopState =
        OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(FormatTransport()) })
            .also { it.vaultPath = newVaultDir().toString() }

    private fun openAndSelect(state: OnyxDesktopState) {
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
        Files.createTempDirectory("onyx-format-state").also { scratch.add(it) }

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
 * The engine a format test needs: a listing, the structure, one shown note and no backlinks.
 */
private class FormatTransport : EngineTransport {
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
