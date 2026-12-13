package com.dallay.onyx

import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.TemplatesConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The editor's vault-template workflow, driven through the same scripted engine boundary as the
 * window.
 */
class OnyxDesktopStateTemplatesJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `opening the selector loads configuration and sorted vault relative paths`() {
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig("Notes", "D/M/YYYY", "H:mm"))
            results["templates"] = templatesPayload("Notes/z.md", "Notes/sub/a.md", "Notes/a.md")
        }
        val state = editingState(transport)

        state.openTemplateSelector()
        awaitTemplatesIdle(state)

        assertTrue(state.templateDialogOpen)
        assertEquals(TemplatesConfig("Notes", "D/M/YYYY", "H:mm"), state.templatesConfig)
        assertEquals(listOf("Notes/a.md", "Notes/sub/a.md", "Notes/z.md"), state.templatePaths)
        assertEquals(listOf("templates-config", "templates"), transport.commands.takeLast(2))
        assertNull(state.templateError)
    }

    @Test
    fun `saving settings sends the configuration and leaves engine failures visible`() {
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig())
            results["templates"] = templatesPayload()
            rejected["set-templates-config"] = "The vault is read-only."
        }
        val state = editingState(transport)
        openTemplateSelector(state)
        state.openTemplateSettings()
        val changed = TemplatesConfig("Journal", "YYYY[ year]", "HH:mm")
        state.updateTemplatesConfig(changed)

        state.saveTemplatesConfig()
        awaitTemplatesIdle(state)

        val request = transport.sent.last()
        assertEquals("set-templates-config", request["cmd"]?.jsonPrimitive?.content)
        assertEquals("Journal", request["folder"]?.jsonPrimitive?.content)
        assertEquals("YYYY[ year]", request["date_format"]?.jsonPrimitive?.content)
        assertEquals("HH:mm", request["time_format"]?.jsonPrimitive?.content)
        assertEquals(changed, state.templatesConfig)
        assertTrue(state.templateSettingsOpen)
        assertTrue(state.templateError.orEmpty().contains("read-only"))
        assertFalse(transport.commands.contains("set-body"), "settings must not save the note")
    }

    @Test
    fun `saving accepted settings publishes the saved configuration`() {
        val initial = TemplatesConfig("Templates", "YYYY-MM-DD", "HH:mm")
        val changed = TemplatesConfig("Journal", "YYYY[ year]", "h:mm")
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(initial)
            results["templates"] = templatesPayload()
            results["set-templates-config"] = configPayload(changed)
        }
        val state = editingState(transport)
        openTemplateSelector(state)
        state.openTemplateSettings()
        state.updateTemplatesConfig(changed)

        state.saveTemplatesConfig()
        awaitTemplatesIdle(state)

        assertEquals(changed, state.templatesConfig)
        assertFalse(state.templateSettingsOpen)
        assertTrue(state.templateDialogOpen)
        assertNull(state.templateError)
    }

    @Test
    fun `saving a new templates folder reloads the selector paths`() {
        val initial = TemplatesConfig("Templates", "YYYY-MM-DD", "HH:mm")
        val changed = TemplatesConfig("Journal", "YYYY[ year]", "h:mm")
        val newPaths = listOf("Journal/daily.md", "Journal/weekly.md")
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(initial)
            results["templates"] = templatesPayload("Templates/daily.md")
            results["set-templates-config"] = configPayload(changed)
        }
        val state = editingState(transport)
        openTemplateSelector(state)
        assertEquals(listOf("Templates/daily.md"), state.templatePaths)

        transport.results["templates"] = templatesPayload("Journal/daily.md", "Journal/weekly.md")
        state.openTemplateSettings()
        state.updateTemplatesConfig(changed)

        state.saveTemplatesConfig()
        awaitTemplatesIdle(state)

        assertEquals(changed, state.templatesConfig)
        assertEquals(newPaths, state.templatePaths)
        assertEquals(2, transport.commands.count { it == "templates" })
        assertFalse(state.templateSettingsOpen)
        assertNull(state.templateError)
    }

    @Test
    fun `a successful template read replaces the selection and leaves the note unsaved`() {
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig())
            results["templates"] = templatesPayload("Templates/Daily.md")
            results["read-template"] = templatePayload("Templates/Daily.md", "Hello {{title}}")
        }
        val state = editingState(transport)
        openTemplateSelector(state)
        state.draft = "🙂old!"
        state.draftSelection = 2..4

        state.insertTemplate("Templates/Daily.md")
        awaitTemplatesIdle(state)

        val inserted = "Hello Bienvenido"
        assertEquals("🙂$inserted!", state.draft)
        assertEquals((2 + inserted.length)..(2 + inserted.length), state.draftSelection)
        assertTrue(state.hasUnsavedDraft)
        assertTrue(state.editing)
        assertFalse(state.templateDialogOpen)
        assertEquals(NOTE_SOURCE, state.note?.source)
        assertFalse(transport.commands.contains("set-body"), "insertion must not save the note")
    }

    @Test
    fun `a template inserts at the caret`() {
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig())
            results["templates"] = templatesPayload("Templates/Daily.md")
            results["read-template"] = templatePayload("Templates/Daily.md", "X")
        }
        val state = editingState(transport)
        openTemplateSelector(state)
        state.draft = "🙂!"
        state.draftSelection = 2..2

        state.insertTemplate("Templates/Daily.md")
        awaitTemplatesIdle(state)

        assertEquals("🙂X!", state.draft)
        assertEquals(3..3, state.draftSelection)
        assertFalse(transport.commands.contains("set-body"), "insertion must not save the note")
    }

    @Test
    fun `a template read failure preserves text and selection`() {
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig())
            results["templates"] = templatesPayload("Templates/Daily.md")
            rejected["read-template"] = "Template is unavailable."
        }
        val state = editingState(transport)
        openTemplateSelector(state)
        state.draft = "keep this draft"
        state.draftSelection = 5..8

        state.insertTemplate("Templates/Daily.md")
        awaitTemplatesIdle(state)

        assertEquals("keep this draft", state.draft)
        assertEquals(5..8, state.draftSelection)
        assertTrue(state.templateError.orEmpty().contains("unavailable"))
        assertTrue(state.templateDialogOpen)
        assertFalse(transport.commands.contains("set-body"), "a read failure must not save the note")
    }

    @Test
    fun `a failed template listing is visible without changing the draft`() {
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig("NotesArchive", "D/M/YYYY", "h:mm"))
            rejected["templates"] = "The templates folder is invalid."
        }
        val state = editingState(transport)
        state.draft = "typed while editing"
        state.draftSelection = 3..8

        state.openTemplateSelector()
        awaitTemplatesIdle(state)

        assertTrue(state.templateDialogOpen)
        assertTrue(state.templateError.orEmpty().contains("invalid"))
        assertEquals("typed while editing", state.draft)
        assertEquals(3..8, state.draftSelection)
        assertEquals(TemplatesConfig("NotesArchive", "D/M/YYYY", "h:mm"), state.templatesConfig)
        assertFalse(transport.commands.contains("set-body"))
    }

    @Test
    fun `an empty template folder has no load error`() {
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig())
            results["templates"] = templatesPayload()
        }
        val state = editingState(transport)

        openTemplateSelector(state)

        assertTrue(state.templatePaths.isEmpty())
        assertNull(state.templateError)
        assertTrue(state.templateDialogOpen)
    }

    @Test
    fun `a late template response after closing the selector cannot publish stale state`() {
        val delegate = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig("Stale", "YYYY", "HH"))
            results["templates"] = templatesPayload("Stale/old.md")
        }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val transport = GatedTemplateTransport(delegate, entered, release, completed)
        val state = editingState(transport)

        state.openTemplateSelector()
        assertTrue(entered.await(5, TimeUnit.SECONDS), "the config request did not start")
        state.closeTemplateSelector()
        release.countDown()
        assertTrue(completed.await(5, TimeUnit.SECONDS), "the gated config request did not finish")

        assertFalse(state.templateDialogOpen)
        assertFalse(state.templateBusy)
        assertEquals(TemplatesConfig(), state.templatesConfig)
        assertTrue(state.templatePaths.isEmpty())
        assertFalse(delegate.commands.contains("templates"), "a stale config response must stop the load")
    }

    @Test
    fun `insert template is listed only while editing and runs from the command palette`() {
        val transport = scriptedTransport().apply {
            results["templates-config"] = configPayload(TemplatesConfig())
            results["templates"] = templatesPayload()
        }
        val state = openVaultState(transport)
        state.openCommandPalette()
        assertFalse(state.commandPaletteResults().any { it.spec.id == "editor.insert-template" })

        state.select(NOTE)
        awaitIdle(state)
        state.startEdit()
        state.openCommandPalette()
        state.updateCommandPaletteQuery("insert template")

        val command = state.commandPaletteResults().single()
        assertEquals("editor.insert-template", command.spec.id)
        assertEquals("Insert template", command.spec.title)
        state.runCommandPaletteSelection()
        awaitTemplatesIdle(state)

        assertFalse(state.commandPaletteOpen)
        assertTrue(state.templateDialogOpen)
        assertEquals(listOf("templates-config", "templates"), transport.commands.takeLast(2))
        assertEquals("Body text.\n", state.draft)
        assertFalse(transport.commands.contains("set-body"))
    }

    private fun openTemplateSelector(state: OnyxDesktopState) {
        state.openTemplateSelector()
        awaitTemplatesIdle(state)
    }

    private fun openVaultState(transport: EngineTransport): OnyxDesktopState {
        val state = state(transport)
        state.openVault()
        awaitIdle(state)
        return state
    }

    private fun editingState(transport: EngineTransport): OnyxDesktopState {
        val state = openVaultState(transport)
        state.select(NOTE)
        awaitIdle(state)
        state.startEdit()
        return state
    }

    private fun state(transport: EngineTransport): OnyxDesktopState {
        val state = OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) })
        state.vaultPath = newVaultDir().toString()
        return state
    }

    private fun scriptedTransport(): ScriptedTransport = ScriptedTransport().apply {
        results["list"] = notesPayload(NOTE)
        results["tree"] = treePayload(noteEntry(NOTE.path))
        results["show"] = shownPayload(source = NOTE_SOURCE, note = NOTE)
        results["backlinks"] = backlinksPayload()
    }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) error("the state stayed busy")
            Thread.sleep(2L)
        }
    }

    private fun awaitTemplatesIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000
        while (state.templateBusy || state.templateSaving) {
            if (System.nanoTime() > deadline) error("the template state stayed busy")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-templates-state").also(scratch::add)

    private fun deleteRecursively(root: Path) {
        root.toFile().walkBottomUp().forEach { it.delete() }
    }

    private fun configPayload(config: TemplatesConfig): JsonObject = buildJsonObject {
        put("folder", config.folder)
        put("date_format", config.dateFormat)
        put("time_format", config.timeFormat)
    }

    private fun templatesPayload(vararg paths: String): JsonObject = buildJsonObject {
        putJsonArray("templates") { paths.forEach(::add) }
    }

    private fun templatePayload(path: String, source: String): JsonObject = buildJsonObject {
        put("path", path)
        put("source", source)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        val NOTE = NoteRef("welcome", "Bienvenido", "Note", "welcome.md")
        const val NOTE_SOURCE = "---\nid: welcome\ntitle: Bienvenido\n---\n\nBody text.\n"
    }
}

/** Blocks one config reply while the test closes the selector, then returns the normal scripted result. */
private class GatedTemplateTransport(
    private val delegate: ScriptedTransport,
    private val entered: CountDownLatch,
    private val release: CountDownLatch,
    private val completed: CountDownLatch,
) : EngineTransport {
    override fun exchange(requestLine: String): String {
        val command = Json.parseToJsonElement(requestLine).jsonObject.getValue("cmd").jsonPrimitive.content
        if (command != "templates-config") return delegate.exchange(requestLine)
        entered.countDown()
        try {
            check(release.await(5, TimeUnit.SECONDS)) { "the test did not release the config request" }
            return delegate.exchange(requestLine)
        } finally {
            completed.countDown()
        }
    }

    override fun close() = delegate.close()
}