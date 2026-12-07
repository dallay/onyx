package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The client's half of `rename` and `delete`: the lines it writes on the shared plumbing and the
 * payloads it maps back.
 *
 * The transport is scripted, so what is pinned here is exactly the request shape every other
 * command uses — `id`, `cmd` and the parameters — and the decoding that lets a caller update a tab
 * and a tree from the answer without a second request.
 */
class EngineClientRenameDeleteJvmTest {
    @Test
    fun `rename sends the note and its new title and maps the answered note`() {
        val transport = RenameDeleteRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"id\":\"a\",\"title\":\"Alpine ridge\",\"kind\":\"Note\"," +
                "\"path\":\"alpine-ridge.md\",\"tags\":[]," +
                "\"source\":\"---\\nid: a\\ntitle: Alpine ridge\\n---\\n\\nBody.\\n\"," +
                "\"links\":[],\"frontmatter\":{\"id\":\"a\",\"title\":\"Alpine ridge\"}," +
                "\"previous_path\":\"a.md\",\"rewritten\":2," +
                "\"rewritten_paths\":[\"cortex.md\",\"profile.md\"]," +
                "\"broken_links\":0,\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val renamed = client.rename("Alpine", "Alpine ridge")

            assertEquals(
                NoteRef("a", "Alpine ridge", "Note", "alpine-ridge.md"),
                renamed.note,
            )
            assertEquals("---\nid: a\ntitle: Alpine ridge\n---\n\nBody.\n", renamed.source)
            assertEquals("a.md", renamed.previousPath)
            assertEquals(2, renamed.rewritten)
            assertEquals(listOf("cortex.md", "profile.md"), renamed.rewrittenPaths)
            assertEquals(0, renamed.brokenLinks)
            assertTrue(renamed.warnings.isEmpty())
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"rename\""), request)
        assertTrue(request.contains("\"note\":\"Alpine\""), request)
        assertTrue(request.contains("\"title\":\"Alpine ridge\""), request)
    }

    @Test
    fun `a payload that predates the rename fields still decodes`() {
        // A `show` answer carries none of the rename fields: an older engine must not break the client.
        val transport = RenameDeleteRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"title\":\"Alpine\",\"kind\":\"Note\"," +
                "\"path\":\"a.md\",\"tags\":[],\"source\":\"Body.\\n\",\"links\":[],\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val shown = client.show("Alpine")
            assertEquals(0, shown.brokenLinks)
            assertEquals(null, shown.previousPath)
            assertEquals(0, shown.rewritten)
            assertTrue(shown.rewrittenPaths.isEmpty())
        }
    }

    @Test
    fun `delete sends the note and maps where it landed`() {
        val transport = RenameDeleteRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"path\":\"projects/a.md\"," +
                "\"trashed\":\".trash/2024-06-01T120000-projects/a.md\",\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val deleted = client.delete("Alpine")

            assertEquals("projects/a.md", deleted.path)
            assertEquals(".trash/2024-06-01T120000-projects/a.md", deleted.trashed)
            assertTrue(deleted.warnings.isEmpty())
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"delete\""), request)
        assertTrue(request.contains("\"note\":\"Alpine\""), request)
        assertFalse(request.contains("\"title\""), request)
    }

    @Test
    fun `a rejected rename surfaces the engine message and leaves the connection usable`() {
        val transport = RenameDeleteRecordingTransport(
            "{\"id\":1,\"ok\":false,\"error\":\"A note needs a title\"}",
            "{\"id\":2,\"ok\":true,\"result\":{\"title\":\"Alpine\",\"kind\":\"Note\"," +
                "\"path\":\"a.md\",\"tags\":[],\"source\":\"Body.\\n\",\"links\":[],\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val failure = assertFailsWith<EngineRequestException> { client.rename("Alpine", "   ") }

            assertEquals("rename", failure.command)
            assertEquals(1L, failure.requestId)
            assertEquals("A note needs a title", failure.engineMessage)

            // The session survives a rejected rename: the next request is answered normally.
            assertEquals("Alpine", client.show("Alpine").title)
        }

        assertEquals(2, transport.requests.size)
    }
}

/** Replays scripted response lines and keeps the request lines it was handed. */
private class RenameDeleteRecordingTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()

    override fun exchange(requestLine: String): String {
        requests += requestLine
        check(queued.isNotEmpty()) { "no scripted answer for $requestLine" }
        return queued.removeAt(0)
    }
}
