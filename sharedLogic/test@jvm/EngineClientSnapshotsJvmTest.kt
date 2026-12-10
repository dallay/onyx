package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The client's half of the recovery-snapshot commands (`engine/README.md`, "Recuperación de
 * archivos"): the history a `snapshots` query answers with and the restore that answers with the
 * note in the same shape `show` produces.
 *
 * The transport is scripted, so what is pinned here is exactly the line `OnyxClient` writes — the
 * same `id`/`cmd` shape every other command uses — and the decoding that keeps the engine's own
 * order: newest first, index 0 the newest.
 */
class EngineClientSnapshotsJvmTest {
    @Test
    fun `snapshots sends the note and maps the history newest first`() {
        val transport = SnapshotsRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"path\":\"alpine.md\",\"snapshots\":" +
                "[{\"index\":0,\"timestamp\":\"2026-07-13T10:15:30.123Z\",\"op\":\"restore-snapshot\"}," +
                "{\"index\":1,\"timestamp\":\"2026-07-13T10:14:02.456Z\",\"op\":\"set-body\"}]," +
                "\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val history = client.snapshots("Alpine")

            assertEquals("alpine.md", history.path)
            assertEquals(
                listOf(
                    SnapshotEntry(0, "2026-07-13T10:15:30.123Z", "restore-snapshot"),
                    SnapshotEntry(1, "2026-07-13T10:14:02.456Z", "set-body"),
                ),
                history.snapshots,
            )
            assertTrue(history.warnings.isEmpty())
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"snapshots\""), request)
        assertTrue(request.contains("\"note\":\"Alpine\""), request)
    }

    @Test
    fun `restore-snapshot sends the note and the index and maps the answered note`() {
        val transport = SnapshotsRecordingTransport(
            "{\"id\":1,\"ok\":true,\"result\":{\"id\":\"a\",\"title\":\"Alpine\",\"kind\":\"Note\"," +
                "\"path\":\"alpine.md\",\"tags\":[]," +
                "\"source\":\"---\\ntitle: Alpine\\n---\\n\\nThe snapshot's body.\\n\"," +
                "\"links\":[],\"warnings\":[]}}",
        )

        OnyxClient(transport).use { client ->
            val restored = client.restoreSnapshot("Alpine", 1)

            assertEquals("Alpine", restored.title)
            assertEquals("---\ntitle: Alpine\n---\n\nThe snapshot's body.\n", restored.source)
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"restore-snapshot\""), request)
        assertTrue(request.contains("\"note\":\"Alpine\""), request)
        assertTrue(request.contains("\"index\":1"), request)
    }

    @Test
    fun `a refused restore surfaces the engine message`() {
        val transport = SnapshotsRecordingTransport(
            "{\"id\":1,\"ok\":false,\"error\":\"No snapshot 5 for \\\"alpine.md\\\": the note has 2 snapshots\"}",
        )

        OnyxClient(transport).use { client ->
            val failure = assertFailsWith<EngineRequestException> {
                client.restoreSnapshot("Alpine", 5)
            }

            assertEquals("restore-snapshot", failure.command)
            assertEquals(1L, failure.requestId)
            assertEquals("No snapshot 5 for \"alpine.md\": the note has 2 snapshots", failure.engineMessage)
            assertEquals(
                "onyx restore-snapshot failed: No snapshot 5 for \"alpine.md\": the note has 2 snapshots",
                failure.message,
            )
        }
    }

    @Test
    fun `a refused listing surfaces the engine message`() {
        val transport = SnapshotsRecordingTransport(
            "{\"id\":1,\"ok\":false,\"error\":\"Note not found: \\\"Missing\\\"\"}",
        )

        OnyxClient(transport).use { client ->
            val failure = assertFailsWith<EngineRequestException> {
                client.snapshots("Missing")
            }

            assertEquals("snapshots", failure.command)
            assertEquals("Note not found: \"Missing\"", failure.engineMessage)
        }
    }
}

/** Replays scripted response lines and keeps the request lines it was handed. */
private class SnapshotsRecordingTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()

    override fun exchange(requestLine: String): String {
        requests += requestLine
        check(queued.isNotEmpty()) { "no scripted answer for $requestLine" }
        return queued.removeAt(0)
    }
}
