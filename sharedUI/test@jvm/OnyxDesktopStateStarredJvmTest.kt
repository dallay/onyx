package com.dallay.onyx

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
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
import kotlin.test.assertTrue

class OnyxDesktopStateStarredJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val vault = Files.createTempDirectory("onyx-starred-state")
    private val transport = StarredTransport()
    private val state = OnyxDesktopState(
        scope,
        EngineSessionFactory { OnyxClient(transport) },
    ).apply {
        vaultPath = vault.toString()
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        vault.toFile().walkBottomUp().forEach { it.delete() }
    }

    @Test
    fun `manifest-starred notes appear in the filter and rename keeps them there`() {
        openVault()

        assertEquals(listOf("Starred"), state.starredNotes.map { it.title })

        state.toggleStarredFilter()
        assertEquals(listOf("Starred"), state.visibleNotes.map { it.title })

        val starred = state.notes.single { it.title == "Starred" }
        state.beginRename(starred)
        state.renameNote("Renamed")
        await { !state.busy }

        assertEquals(listOf("Renamed"), state.visibleNotes.map { it.title })
        assertEquals("Renamed.md", state.visibleNotes.single().path)
        assertTrue(state.visibleNotes.single().starred)
    }

    @Test
    fun `star and unstar use the vault command without changing frontmatter or body`() {
        openVault()
        val plain = state.notes.single { it.title == "Plain" }
        state.select(plain)
        await { state.note?.title == "Plain" && !state.busy }

        state.toggleStarred()
        await { !state.busy }

        assertFalse(state.note?.frontmatter?.containsKey("starred") == true)
        assertTrue(transport.commands.any { (command, value) -> command == "set-starred" && value == "true" })
        assertTrue(state.notes.single { it.path == "Plain.md" }.starred)
        assertTrue(state.note?.source.orEmpty().endsWith("\nBody.\n"))

        state.toggleStarred()
        await { !state.busy }

        assertFalse(state.note?.frontmatter?.containsKey("starred") == true)
        assertTrue(transport.commands.any { (command, value) -> command == "set-starred" && value == "false" })
        assertFalse(state.notes.single { it.path == "Plain.md" }.starred)
        assertTrue(state.note?.source.orEmpty().endsWith("\nBody.\n"))
    }

    @Test
    fun `outline publishes headings jumps to them and persists section moves`() {
        openVault()
        val outline = state.notes.single { it.title == "Outline" }
        state.select(outline)
        await { state.note?.path == outline.path && !state.busy }
        val body = noteBody(state.note!!.source)
        val document = parseMarkdown(body)

        state.publishOutline(outline.path, body, document)
        assertEquals(listOf("First", "Second"), state.outlineHeadings.map { it.title })
        state.jumpToHeading(outline.path, state.outlineHeadings.last().line)
        assertEquals(state.outlineHeadings.last().line, state.outlineJumpRequest?.line)

        state.moveOutlineHeading(outline.path, state.outlineHeadings.first().line, state.outlineHeadings.last().line)
        await { !state.busy }

        val savedBody = noteBody(state.note!!.source)
        assertEquals("# Second\nSecond body.\n\n# First\nFirst body.\n", savedBody)
        assertTrue(transport.commands.any { (command, value) -> command == "set-body" && value == savedBody })
    }

    @Test
    fun `slash command removes its query before running the selected editor action`() {
        openVault()
        val plain = state.notes.single { it.title == "Plain" }
        state.select(plain)
        await { state.note?.title == "Plain" && !state.busy }
        state.startEdit()
        state.updateDraft("Before /scf", 11..11)

        assertTrue(state.slashCommandOptions.any { it.spec.id == "draft.save" })
        state.runSlashCommand("draft.save")
        await { !state.busy }

        assertFalse(state.editing)
        assertEquals("Before ", noteBody(state.note!!.source))
        assertTrue(transport.commands.any { (command, value) -> command == "set-body" && value == "Before " })
    }

    @Test
    fun `markdown import refreshes the explorer and reports copied paths`() {
        openVault()
        val source = vault.resolveSibling("markdown-import-source")

        state.importMarkdown(source, "Imported")
        await { !state.busy }

        assertEquals("Imported 2 Markdown files.", state.importNotice)
        assertTrue(state.vaultEntries.any { it.path == "Imported/one.md" })
        assertTrue(transport.importRequests.single()["source"]?.jsonPrimitive?.content == source.toString())
        assertTrue(transport.importRequests.single()["destination"]?.jsonPrimitive?.content == "Imported")
    }

    @Test
    fun `zettel creation uses configured timestamp and avoids repeated prefixes`() {
        openVault()

        state.createZettel()
        await { !state.busy }
        val firstTitle = state.note!!.title
        assertTrue(firstTitle.matches(Regex("\\d{12}")), firstTitle)

        state.createZettel()
        await { !state.busy && state.note?.title != firstTitle }

        assertEquals("$firstTitle-1", state.note?.title)
        assertEquals(2, transport.commands.count { it.first == "create-zettel" })
    }

    @Test
    fun `slide presentation splits notes and keeps navigation within the deck`() {
        openVault()
        val note = state.notes.single { it.title == "Slides" }
        state.select(note)
        await { state.note?.path == note.path && !state.busy }

        state.startPresentation()
        await { state.slidePresentation != null }

        assertEquals(3, state.slidePresentation?.slides?.size)
        assertEquals(0, state.slidePresentation?.index)
        state.movePresentation(1)
        assertEquals(1, state.slidePresentation?.index)
        state.movePresentation(20)
        assertEquals(2, state.slidePresentation?.index)
        state.movePresentation(1)
        assertEquals(2, state.slidePresentation?.index)
        state.closePresentation()
        assertEquals(null, state.slidePresentation)
    }

    @Test
    fun `workspace save and restore returns tabs selection and starred filter`() {
        openVault()
        val plain = state.notes.single { it.title == "Plain" }
        val starred = state.notes.single { it.title == "Starred" }
        state.select(plain)
        await { state.note?.path == plain.path && !state.busy }
        state.select(starred)
        await { state.note?.path == starred.path && !state.busy }
        state.toggleStarredFilter()
        state.saveWorkspace()
        await { !state.workspaceBusy }

        state.toggleStarredFilter()
        state.select(plain)
        await { state.note?.path == plain.path && !state.busy }
        state.restoreWorkspace()
        await { !state.workspaceBusy && !state.busy && state.selected?.path == starred.path }

        assertEquals(listOf(plain.path, starred.path), state.tabs.map { it.path })
        assertEquals(starred.path, state.selected?.path)
        assertTrue(state.starredFilterEnabled)
        assertEquals("Workspace restored.", state.workspaceNotice)
    }

    @Test
    fun `audio link is inserted at the editor selection and rejects paths outside Audio`() {
        openVault()
        val plain = state.notes.single { it.title == "Plain" }
        state.select(plain)
        await { state.note?.path == plain.path && !state.busy }
        state.startEdit()
        state.updateDraft("Before after", 7..7)

        state.insertAudioAttachmentLink("Audio/Recording.wav")

        assertEquals("Before ![[Audio/Recording.wav]]after", state.draft)
        state.insertAudioAttachmentLink("../outside.wav")
        assertEquals("The audio attachment path is invalid.", state.audioRecordingError)
        state.cancelEdit()
    }

    @Test
    fun `audio capture inserts a WAV link and cancellation removes the unsaved attachment`() {
        openVault()
        val plain = state.notes.single { it.title == "Plain" }
        state.select(plain)
        await { state.note?.path == plain.path && !state.busy }
        state.startEdit()
        state.updateDraft("Before after", 7..7)
        val host = FakeAudioHostServices { destination ->
            AudioCaptureResult.Started(FakeAudioRecordingSession(destination))
        }

        state.startAudioRecording(host)
        await { state.audioRecording }
        state.stopAudioRecording()
        await { !state.audioRecordingBusy }
        val attachment = vault.resolve(stateAudioPath(state))

        assertTrue(Files.exists(attachment))
        assertTrue(state.draft.contains("![[Audio/Recording-"))
        state.cancelEdit()
        assertFalse(Files.exists(attachment))
    }

    private fun openVault() {
        state.openVault()
        await { state.isOpen && !state.busy }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000
        while (!condition()) {
            if (System.nanoTime() > deadline) error("the starred state did not settle")
            Thread.sleep(2L)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}

private fun stateAudioPath(state: OnyxDesktopState): String =
    state.draft.substringAfter("![[").substringBefore("]]", missingDelimiterValue = "")

private class FakeAudioRecordingSession(override val destination: Path) : AudioRecordingSession {
    override fun stop(): Path {
        Files.createDirectories(destination.parent)
        val bytes = pcmWavHeader(4) + byteArrayOf(1, 2, 3, 4)
        Files.write(destination, bytes)
        return destination
    }

    override fun cancel() {
        Files.deleteIfExists(destination)
    }
}

private class FakeAudioHostServices(
    private val starter: suspend (Path) -> AudioCaptureResult,
) : HostServices {
    override val chrome = OnyxChrome(0.dp, 0.dp, isMac = false)
    override val shortcutsUseCommand = false
    override val engineNotice: String? = null
    override val revealMenuLabel: String? = null
    override val canChooseFolders = false
    override val folderPickingLimitation: String? = null
    override val autoOpenVault: Path? = null
    override val supportsAudioRecording = true

    override fun defaultVaultParent(): Path? = null

    override suspend fun chooseFolder(title: String, startIn: Path?): Path? = null

    override suspend fun startAudioRecording(destination: Path): AudioCaptureResult = starter(destination)

    override fun revealInFileManager(path: Path) = Unit

    override fun openUrl(url: String) = Unit

    override fun openExternally(path: Path): String? = null

    override fun decodeImage(path: Path, maxWidthPx: Int): ImageBitmap? = null

    @Composable
    override fun Tooltip(text: String, modifier: Modifier, content: @Composable () -> Unit) {
        content()
    }
}

private class StarredTransport : EngineTransport {
    private data class Note(
        var title: String,
        var path: String,
        var starred: Boolean = false,
        var body: String = "Body.\n",
    )

    private val notes = mutableListOf(
        Note("Starred", "Starred.md", true),
        Note("False", "False.md"),
        Note("Text", "Text.md"),
        Note("Plain", "Plain.md"),
        Note("Outline", "Outline.md", body = "# First\nFirst body.\n\n# Second\nSecond body.\n"),
        Note("Slides", "Slides.md", body = "# One\nFirst.\n---\n# Two\nSecond.\n---\n# Three\nThird.\n"),
    )
    val commands = mutableListOf<Pair<String, String>>()
    val importRequests = mutableListOf<JsonObject>()

    override fun exchange(requestLine: String): String {
        val request = Json.parseToJsonElement(requestLine).jsonObject
        val command = request.getValue("cmd").jsonPrimitive.content
        val result = when (command) {
            "list" -> notesPayload()
            "tree" -> buildJsonObject {
                putJsonArray("entries") {
                    if (importRequests.isNotEmpty()) {
                        add(buildJsonObject {
                            put("kind", "folder")
                            put("path", "Imported")
                        })
                        add(buildJsonObject {
                            put("kind", "note")
                            put("path", "Imported/one.md")
                        })
                    }
                }
                putJsonArray("warnings") {}
            }

            "show" -> shown(request.getValue("note").jsonPrimitive.content)
            "backlinks" -> buildJsonObject {
                putJsonArray("backlinks") {}
                putJsonArray("warnings") {}
            }
            "unlinked-mentions" -> buildJsonObject {
                putJsonArray("mentions") {}
                putJsonArray("warnings") {}
            }

            "set-starred" -> setStarred(request)
            "set-body" -> setBody(request)
            "import-markdown" -> {
                importRequests += request
                buildJsonObject {
                    put("count", 2)
                    putJsonArray("imported") {
                        add("Imported/one.md")
                        add("Imported/two.md")
                    }
                }
            }
            "zk-prefixer-config" -> buildJsonObject {
                put("format", "YYYYMMDDHHmm")
                put("template", null as String?)
            }
            "templates-config" -> buildJsonObject {
                put("folder", "Templates")
                put("date_format", "YYYY-MM-DD")
                put("time_format", "HH:mm")
            }
            "create-zettel" -> {
                val prefix = request.getValue("prefix").jsonPrimitive.content
                val suffix = if (notes.any { it.path == "$prefix.md" }) {
                    notes.count { it.title.startsWith(prefix) }.toString()
                } else {
                    ""
                }
                val title = if (suffix.isEmpty()) prefix else "$prefix-$suffix"
                val path = "$title.md"
                val body = request["body"]?.jsonPrimitive?.content.orEmpty()
                notes += Note(title, path, body = body)
                commands += "create-zettel" to prefix
                shown(path)
            }
            "rename" -> rename(request)
            else -> error("no scripted result for $command")
        }
        return buildJsonObject {
            put("id", request.getValue("id"))
            put("ok", true)
            put("result", result)
        }.toString()
    }

    private fun notesPayload(): JsonObject = buildJsonObject {
        putJsonArray("notes") {
            notes.forEach { note ->
                add(buildJsonObject {
                    put("id", note.title.lowercase())
                    put("title", note.title)
                    put("kind", "Note")
                    put("path", note.path)
                    putJsonArray("tags") {}
                    put("starred", note.starred)
                })
            }
        }
        putJsonArray("warnings") {}
    }

    private fun shown(target: String): JsonObject {
        val note = notes.first { it.title == target || it.path == target }
        val frontmatter = buildJsonObject {
            put("title", note.title)
        }
        val source = buildString {
            append("---\n")
            append("title: ${note.title}\n")
            append("---\n\n")
            append(note.body)
        }
        return buildJsonObject {
            put("id", note.title.lowercase())
            put("title", note.title)
            put("kind", "Note")
            put("path", note.path)
            putJsonArray("tags") {}
            put("source", source)
            putJsonArray("links") {}
            put("frontmatter", frontmatter)
            put("starred", note.starred)
            putJsonArray("warnings") {}
        }
    }

    private fun setStarred(request: JsonObject): JsonObject {
        val target = request.getValue("note").jsonPrimitive.content
        val note = notes.first { it.title == target || it.path == target }
        val value = requireNotNull(request["starred"]?.jsonPrimitive?.booleanOrNull) {
            "a set-starred request needs a boolean starred value"
        }
        note.starred = value
        commands += "set-starred" to value.toString()
        return shown(note.title)
    }

    private fun setBody(request: JsonObject): JsonObject {
        val target = request.getValue("note").jsonPrimitive.content
        val note = notes.first { it.title == target || it.path == target }
        note.body = request.getValue("body").jsonPrimitive.content
        commands += "set-body" to note.body
        return shown(note.path)
    }

    private fun rename(request: JsonObject): JsonObject {
        val note = notes.first { it.title == request.getValue("note").jsonPrimitive.content }
        val previousPath = note.path
        note.title = request.getValue("title").jsonPrimitive.content
        note.path = "${note.title}.md"
        return buildJsonObject {
            shown(note.title).forEach { (key, value) -> put(key, value) }
            put("previous_path", previousPath)
            put("rewritten", 0)
            put("broken_links", 0)
            putJsonArray("rewritten_paths") {}
        }
    }
}