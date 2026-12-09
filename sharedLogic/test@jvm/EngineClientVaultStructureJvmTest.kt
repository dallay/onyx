package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The client's half of the five vault-structure commands: the lines it writes and the payloads it
 * maps back.
 *
 * The transport is scripted, so what is pinned here is the request shape — `id`, `cmd` and the
 * parameters, with `move` naming its destination as `new_path` — and the decoding a caller needs to
 * update a tree, a tab and a status line from one answer.
 */
class EngineClientVaultStructureJvmTest {
    @Test
    fun `tree sends the bare command and maps the entries`() {
        val transport = StructureRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"entries\":[" +
                "{\"kind\":\"folder\",\"path\":\"projects\"}," +
                "{\"kind\":\"note\",\"path\":\"kotlin.md\"}]," +
                "\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val tree = client.tree()

            assertEquals(
                listOf(
                    TreeEntry("folder", "projects"),
                    TreeEntry("note", "kotlin.md"),
                ),
                tree.entries,
            )
            assertTrue(tree.warnings.isEmpty())
        }

        assertEquals("{\"id\":1,\"cmd\":\"tree\"}", transport.requests.single())
    }

    @Test
    fun `new-note sends the path and maps the created note as a show payload`() {
        val transport = StructureRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"id\":null,\"title\":\"plan\",\"kind\":\"Note\"," +
                "\"path\":\"projects/plan.md\",\"tags\":[],\"source\":\"\",\"links\":[]," +
                "\"frontmatter\":{},\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val created = client.newNote("projects/plan.md")

            assertEquals("projects/plan.md", created.path)
            assertEquals("plan", created.title, "the title is the name of the file: nothing is invented")
            assertEquals("", created.source)
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"new-note\""), request)
        assertTrue(request.contains("\"path\":\"projects/plan.md\""), request)
    }

    @Test
    fun `new-folder sends the path and maps it back`() {
        val transport = StructureRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"path\":\"projects/archive\",\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            assertEquals("projects/archive", client.newFolder("projects/archive").path)
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"new-folder\""), request)
        assertTrue(request.contains("\"path\":\"projects/archive\""), request)
    }

    @Test
    fun `move sends path and new_path and maps where the entry went and what followed`() {
        val transport = StructureRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"path\":\"projects/archive/plan.md\"," +
                "\"previous_path\":\"projects/plan.md\",\"links_updated\":2," +
                "\"updated_paths\":[\"projects/archive/reader.md\",\"reader.md\"],\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val moved = client.move("projects/plan.md", "projects/archive/plan.md")

            assertEquals("projects/archive/plan.md", moved.path)
            assertEquals("projects/plan.md", moved.previousPath)
            assertEquals(2, moved.linksUpdated)
            assertEquals(
                listOf("projects/archive/reader.md", "reader.md"),
                moved.updatedPaths,
            )
            assertTrue(moved.warnings.isEmpty())
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"move\""), request)
        assertTrue(request.contains("\"path\":\"projects/plan.md\""), request)
        assertTrue(request.contains("\"new_path\":\"projects/archive/plan.md\""), request)
    }

    @Test
    fun `trash sends the path and maps where the OS trash left it`() {
        val transport = StructureRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"path\":\"projects/plan.md\"," +
                "\"trashed\":\"/Users/me/.Trash/plan.md\",\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val trashed = client.trash("projects/plan.md")

            assertEquals("projects/plan.md", trashed.path)
            assertEquals("/Users/me/.Trash/plan.md", trashed.trashed)
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"trash\""), request)
        assertTrue(request.contains("\"path\":\"projects/plan.md\""), request)
        assertFalse(request.contains("\"new_path\""), request)
    }

    @Test
    fun `a refusal is a typed error with the engine's own reason and the session stays usable`() {
        val transport = StructureRecordingTransport(
            "{\"id\":1,\"ok\":false,\"error\":\"The destination path is already occupied: projects/plan.md\"}",
            "{\"id\":2,\"ok\":true,\"result\":{\"entries\":[],\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val failure = assertFailsWith<EngineRequestException> {
                client.move("plan.md", "projects/plan.md")
            }

            assertEquals("move", failure.command)
            assertEquals(
                "The destination path is already occupied: projects/plan.md",
                failure.engineMessage,
            )

            // The connection stays open after a refusal: the next query is answered normally.
            assertEquals(emptyList(), client.tree().entries)
        }
    }

    @Test
    fun `the five commands are correlated by id like every other command`() {
        val transport = StructureRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"entries\":[],\"warnings\":[]}}",
            "{\"id\":2,\"ok\":true,\"result\":{\"path\":\"a\",\"warnings\":[]}}",
            "{\"id\":3,\"ok\":true,\"result\":{\"path\":\"a\",\"previous_path\":\"b\"," +
                "\"links_updated\":0,\"updated_paths\":[],\"warnings\":[]}}",
            "{\"id\":4,\"ok\":true,\"result\":{\"path\":\"a\",\"trashed\":\"/t/a\",\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            client.tree()
            client.newFolder("a")
            client.move("b", "a")
            client.trash("a")
        }

        assertEquals(4, transport.requests.size)
        transport.requests.forEachIndexed { index, request ->
            assertTrue(request.contains("\"id\":${index + 1}"), request)
        }
    }
}

/** Records the lines it is given and replays the scripted answers in order. */
private class StructureRecordingTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()
    var closeCount = 0

    override fun exchange(requestLine: String): String {
        requests += requestLine
        return queued.removeAt(0)
    }

    override fun close() {
        closeCount++
    }
}
