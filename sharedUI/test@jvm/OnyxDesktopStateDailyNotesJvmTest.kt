package com.dallay.onyx

import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OnyxDesktopStateDailyNotesJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val transport = DailyNotesTransport()
    private val vault = Files.createTempDirectory("onyx-daily-notes")

    private val state = OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) }).apply {
        vaultPath = vault.toString()
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        vault.toFile().walkBottomUp().forEach { it.delete() }
    }

    @Test
    fun `daily note command formats today's title expands its template and opens the result`() {
        state.openVault()
        await { !state.busy }

        state.runPaletteCommand("note.daily")

        await {
            val request = transport.dailyNoteRequest()
            request != null && state.selected?.path == request.path
        }

        val request = transport.dailyNoteRequest() ?: error("daily-note was not requested")
        assertTrue(Regex("\\d{2}\\.\\d{2}\\.\\d{4}").matches(request.title))
        assertEquals("Journal/Daily/${request.title}.md", request.path)
        assertEquals("Daily note for ${request.title}.", request.body)
        assertEquals(request.path, state.selected?.path)
        assertEquals(request.body, state.note?.source?.substringAfter("\n\n"))
    }

    @Test
    fun `daily note command sends nested date path and basename title`() {
        val nestedTransport = DailyNotesTransport(dateFormat = "[2026]/[12]/[11]")
        val nestedState = OnyxDesktopState(
            scope,
            EngineSessionFactory { OnyxClient(nestedTransport) },
        ).apply {
            vaultPath = vault.toString()
        }
        nestedState.openVault()
        await { !nestedState.busy }

        nestedState.openDailyNote()

        await { nestedTransport.dailyNoteRequest() != null || nestedState.error != null }

        val request = nestedTransport.dailyNoteRequest() ?: error("daily-note was not requested")
        assertEquals("2026/12/11", request.datePath)
        assertEquals("11", request.title)
        assertEquals("Journal/Daily/2026/12/11.md", request.path)
        assertEquals("Daily note for 11.", request.body)
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000
        while (!condition()) {
            if (System.nanoTime() > deadline) error("the daily note did not open")
            Thread.sleep(2L)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}

private class DailyNotesTransport(private val dateFormat: String = "DD.MM.YYYY") : EngineTransport {
    private var created: NoteRef? = null
    private var source = ""
    private var requestTitle: String? = null
    private var requestDatePath: String? = null
    private var requestBody: String? = null

    override fun exchange(requestLine: String): String {
        val request = Json.parseToJsonElement(requestLine).jsonObject
        val id = request.getValue("id")
        val command = request.getValue("cmd").jsonPrimitive.content
        val result = when (command) {
            "list" -> notesPayload()
            "tree" -> treePayload()
            "daily-notes-config" -> dailyConfigPayload()
            "templates-config" -> templatesConfigPayload()
            "read-template" -> templatePayload()
            "daily-note" -> createDailyNote(request)
            "show" -> shownPayload(source = source, note = requireNotNull(created))
            "backlinks" -> backlinksPayload()
            else -> error("no scripted result for $command")
        }
        return buildJsonObject {
            put("id", id)
            put("ok", true)
            put("result", result)
        }.toString()
    }

    fun dailyNoteRequest(): DailyNoteRequest? {
        val note = created ?: return null
        return DailyNoteRequest(
            title = requireNotNull(requestTitle),
            datePath = requireNotNull(requestDatePath),
            body = requireNotNull(requestBody),
            path = note.path,
        )
    }

    private fun notesPayload(): JsonObject = notesPayload(*listOfNotNull(created).toTypedArray())

    private fun treePayload(): JsonObject = buildJsonObject {
        putJsonArray("entries") {
            created?.let { note ->
                add(buildJsonObject {
                    put("kind", "note")
                    put("path", note.path)
                })
            }
        }
        putJsonArray("warnings") {}
    }

    private fun dailyConfigPayload(): JsonObject = buildJsonObject {
        put("folder", "Journal/Daily")
        put("date_format", dateFormat)
        put("template", "Templates/daily.md")
    }

    private fun templatesConfigPayload(): JsonObject = buildJsonObject {
        put("folder", "Templates")
        put("date_format", "YYYY-MM-DD")
        put("time_format", "HH:mm")
    }

    private fun templatePayload(): JsonObject = buildJsonObject {
        put("path", "Templates/daily.md")
        put("source", "Daily note for {{title}}.")
    }

    private fun createDailyNote(request: JsonObject): JsonObject {
        val title = request.getValue("title").jsonPrimitive.content
        val datePath = request.getValue("date_path").jsonPrimitive.content
        val body = request.getValue("body").jsonPrimitive.content
        val path = "Journal/Daily/$datePath.md"
        created = NoteRef(id = "daily-note", title = title, kind = "Note", path = path)
        requestTitle = title
        requestDatePath = datePath
        requestBody = body
        source = "---\nid: daily-note\ntitle: $title\n---\n\n$body"
        return shownPayload(source = source, note = requireNotNull(created))
    }
}

private data class DailyNoteRequest(
    val title: String,
    val datePath: String,
    val body: String,
    val path: String,
)