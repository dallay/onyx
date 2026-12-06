package com.dallay.onyx.engine

import com.dallay.onyx.noteBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The client's half of `set-body`: the request it builds on the shared plumbing and the payload it
 * maps back.
 *
 * The transport is scripted, so what is pinned here is exactly the line `OnyxClient` writes — the
 * same `id`/`cmd` shape every other command uses — and the `ShowResult` decoding that makes a save
 * need no follow-up `show`.
 */
class EngineClientSetBodyJvmTest {
    @Test
    fun `set-body sends the note and the body and maps the answered note`() {
        val transport = RecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"id\":\"a\",\"title\":\"Alpine\",\"kind\":\"Note\"," +
                "\"path\":\"alpine.md\",\"tags\":[\"evergreen\"]," +
                "\"source\":\"---\\nid: a\\n---\\n\\nA brand new body.\\n\"," +
                "\"links\":[\"Boreal\"],\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val saved = client.setBody("Alpine", "A brand new body.\n")

            assertEquals(NoteRef("a", "Alpine", "Note", "alpine.md", listOf("evergreen")), saved.note)
            assertEquals("---\nid: a\n---\n\nA brand new body.\n", saved.source)
            assertEquals(listOf("Boreal"), saved.links)
            assertTrue(saved.warnings.isEmpty())
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"set-body\""), request)
        assertTrue(request.contains("\"note\":\"Alpine\""), request)
        assertTrue(request.contains("\"body\":\"A brand new body.\\n\""), request)
    }

    @Test
    fun `a set-body failure surfaces the engine message`() {
        val transport = RecordingTransport(
            "{\"id\":1,\"ok\":false,\"error\":\"Note not found: \\\"Missing\\\"\"}",
        )

        OnyxClient(transport).use { client ->
            val failure = assertFailsWith<EngineRequestException> {
                client.setBody("Missing", "Whatever the user typed.\n")
            }

            assertEquals("set-body", failure.command)
            assertEquals(1L, failure.requestId)
            assertEquals("Note not found: \"Missing\"", failure.engineMessage)
            assertEquals("onyx set-body failed: Note not found: \"Missing\"", failure.message)

            // A rejected write keeps the connection usable, so a retry after fixing the title works.
            transport.reply(
                "{\"id\":2,\"ok\":true,\"result\":{\"id\":\"a\",\"title\":\"Alpine\",\"kind\":\"Note\"," +
                    "\"path\":\"alpine.md\",\"tags\":[]," +
                    "\"source\":\"---\\ntitle: Alpine\\n---\\n\\nKept.\\n\",\"warnings\":[]}}",
            )
            assertEquals("Kept.\n", noteBody(client.setBody("Alpine", "Kept.\n").source))
        }

        assertEquals(2, transport.requests.size)
    }
}

/** Replays scripted response lines and keeps the request lines it was handed. */
private class RecordingTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()

    fun reply(vararg lines: String) {
        queued += lines
    }

    override fun exchange(requestLine: String): String {
        requests += requestLine
        check(queued.isNotEmpty()) { "no scripted answer for $requestLine" }
        return queued.removeAt(0)
    }
}
