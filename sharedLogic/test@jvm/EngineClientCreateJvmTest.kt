package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The client's half of `create`: the request it builds on the shared plumbing and the payload it
 * maps back.
 *
 * The transport is scripted, so what is pinned here is exactly the line `OnyxClient` writes — the
 * same `id`/`cmd` shape every other command uses — and the `ShowResult` decoding that lets a caller
 * open the note it just created without a follow-up `show`.
 */
class EngineClientCreateJvmTest {
    @Test
    fun `create sends the note fields and maps the answered note`() {
        val transport = CreateRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"id\":\"a\",\"title\":\"Alpine\",\"kind\":\"Project\"," +
                "\"path\":\"a.md\",\"tags\":[\"backend\",\"local\"]," +
                "\"source\":\"---\\nid: a\\ntitle: Alpine\\n---\\n\\nFirst body.\\n\"," +
                "\"links\":[],\"frontmatter\":{\"id\":\"a\",\"title\":\"Alpine\"},\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val created = client.create(
                title = "Alpine",
                type = "Project",
                tags = listOf("backend", "local"),
                body = "First body.\n",
            )

            assertEquals(
                NoteRef("a", "Alpine", "Project", "a.md", listOf("backend", "local")),
                created.note,
            )
            assertEquals("---\nid: a\ntitle: Alpine\n---\n\nFirst body.\n", created.source)
            assertTrue(created.warnings.isEmpty())
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"create\""), request)
        assertTrue(request.contains("\"title\":\"Alpine\""), request)
        assertTrue(request.contains("\"type\":\"Project\""), request)
        assertTrue(request.contains("\"tags\":[\"backend\",\"local\"]"), request)
        assertTrue(request.contains("\"body\":\"First body.\\n\""), request)
    }

    @Test
    fun `create leaves out what the caller did not ask for`() {
        val transport = CreateRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"id\":\"a\",\"title\":\"Alpine\",\"kind\":\"Note\"," +
                "\"path\":\"a.md\",\"tags\":[],\"source\":\"---\\ntitle: Alpine\\n---\\n\\n\"," +
                "\"links\":[],\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            assertEquals(NoteRef("a", "Alpine", "Note", "a.md"), client.create("Alpine").note)
        }

        // `type`, `tags` and `body` are optional on the wire: the engine supplies the defaults.
        val request = transport.requests.single()
        assertFalse(request.contains("\"type\""), request)
        assertFalse(request.contains("\"tags\""), request)
        assertFalse(request.contains("\"body\""), request)
    }

    @Test
    fun `a rejected create surfaces the engine message and leaves the connection usable`() {
        val transport = CreateRecordingTransport(
            "{\"id\":1,\"ok\":false,\"error\":\"A note needs a title\"}",
        )

        OnyxClient(transport).use { client ->
            val failure = assertFailsWith<EngineRequestException> { client.create("   ") }

            assertEquals("create", failure.command)
            assertEquals(1L, failure.requestId)
            assertEquals("A note needs a title", failure.engineMessage)
            assertEquals("onyx create failed: A note needs a title", failure.message)
        }

        assertEquals(1, transport.requests.size)
    }
}

/** Replays scripted response lines and keeps the request lines it was handed. */
private class CreateRecordingTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()

    override fun exchange(requestLine: String): String {
        requests += requestLine
        check(queued.isNotEmpty()) { "no scripted answer for $requestLine" }
        return queued.removeAt(0)
    }
}
