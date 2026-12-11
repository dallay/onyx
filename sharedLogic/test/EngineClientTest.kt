package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A transport that replays scripted response lines, so the client's half of the protocol — request
 * building, `id` correlation, payload mapping and error mapping — is pinned without a process.
 */
private class FakeTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()
    var closeCount = 0
    var failure: EngineException? = null

    fun reply(vararg lines: String) {
        queued += lines
    }

    override fun exchange(requestLine: String): String {
        requests += requestLine
        failure?.let { throw it }
        check(queued.isNotEmpty()) { "no scripted answer for $requestLine" }
        return queued.removeAt(0)
    }

    override fun close() {
        closeCount++
    }
}

private fun client(vararg replies: String): Pair<OnyxClient, FakeTransport> {
    val transport = FakeTransport(*replies)
    return OnyxClient(transport) to transport
}

class EngineClientTest {
    @Test
    fun `check sends the documented request and maps the counts`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"notes":6,"relationships":6,"warnings":[]}}""",
        )

        assertEquals(CheckResult(notes = 6, relationships = 6, warnings = emptyList()), client.check())
        assertEquals("""{"id":1,"cmd":"check"}""", transport.requests.single())
    }

    @Test
    fun `list sends the type filter only when it is present`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"notes":[],"warnings":[]}}""",
            """{"id":2,"ok":true,"result":{"notes":[],"warnings":[]}}""",
        )

        client.list()
        client.list(type = "Project")

        assertEquals("""{"id":1,"cmd":"list"}""", transport.requests[0])
        assertEquals("""{"id":2,"cmd":"list","type":"Project"}""", transport.requests[1])
    }

    @Test
    fun `search sends the query and the optional type`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"notes":[],"warnings":[]}}""",
        )

        client.search("prototipo", type = "Project")

        assertEquals("""{"id":1,"cmd":"search","query":"prototipo","type":"Project"}""", transport.requests.single())
    }

    @Test
    fun `show maps the flattened note with its source and links`() {
        val (client, _) = client(
            """
            {"id":1,"ok":true,"result":{"id":"a","title":"Alpine","kind":"Note","path":"a.md",
             "tags":["draft"],"source":"See [[Boreal]].\n","links":["Boreal"],"warnings":[]}}
            """.trimIndent(),
        )

        val show = client.show("Alpine")

        assertEquals("a", show.id)
        assertEquals("See [[Boreal]].\n", show.source)
        assertEquals(listOf("Boreal"), show.links)
        assertEquals(NoteRef("a", "Alpine", "Note", "a.md", listOf("draft")), show.note)
        assertEquals(emptyList(), show.warnings)
    }

    @Test
    fun `show defaults a missing links list to empty`() {
        val (client, _) = client(
            """{"id":1,"ok":true,"result":{"title":"Untitled","kind":"Note","path":"n.md","source":"","warnings":[]}}""",
        )

        val show = client.show("Untitled")

        assertEquals(null, show.id)
        assertEquals(emptyList(), show.links)
        assertEquals(emptyList(), show.tags)
    }

    @Test
    fun `graph sends the focus direction predicate and type`() {
        val (client, transport) = client(
            """
            {"id":1,"ok":true,"result":{"edges":[{"source":{"id":"a","title":"Alpine","kind":"Note",
             "path":"a.md","tags":[]},"predicate":"LINKS","target":{"id":"b","title":"Boreal",
             "kind":"Project","path":"b.md","tags":[]}}],"warnings":[]}}
            """.trimIndent(),
        )

        val graph = client.graph(
            note = "Alpine",
            direction = EdgeDirection.Outgoing,
            predicate = "links",
            type = "Project",
        )

        assertEquals(
            """{"id":1,"cmd":"graph","note":"Alpine","direction":"outgoing","predicate":"links","type":"Project"}""",
            transport.requests.single(),
        )
        val edge = graph.edges.single()
        assertEquals(NoteRef("a", "Alpine", "Note", "a.md"), edge.source)
        assertEquals("LINKS", edge.predicate)
        assertEquals(NoteRef("b", "Boreal", "Project", "b.md"), edge.target)
    }

    @Test
    fun `graph without filters sends only the command`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"edges":[],"warnings":[]}}""",
        )

        client.graph()

        assertEquals("""{"id":1,"cmd":"graph"}""", transport.requests.single())
    }

    @Test
    fun `local graph sends independent options and maps hop weights`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"nodes":[{"note":{"id":"a","title":"Alpine","kind":"Note","path":"a.md","tags":[]},"hop":0,"weight":30.0}],"edges":[],"warnings":[]}}""",
        )

        val result = client.localGraph(
            note = "Alpine",
            options = LocalGraphOptions(
                depth = 3,
                outgoing = false,
                backlinks = true,
                internalLinks = true,
            ),
        )

        assertEquals(
            """{"id":1,"cmd":"local-graph","note":"Alpine","depth":3,"outgoing":false,"backlinks":true,"internal_links":true}""",
            transport.requests.single(),
        )
        assertEquals(
            listOf(LocalGraphNodeResult(NoteRef("a", "Alpine", "Note", "a.md"), hop = 0, weight = 30f)),
            result.nodes,
        )
        assertEquals(emptyList(), result.edges)
    }

    @Test
    fun `local graph sends the documented default options`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"nodes":[],"edges":[],"warnings":[]}}""",
        )

        client.localGraph("Alpine")

        assertEquals(
            """{"id":1,"cmd":"local-graph","note":"Alpine","depth":1,"outgoing":true,"backlinks":true,"internal_links":false}""",
            transport.requests.single(),
        )
    }

    @Test
    fun `local graph options reject depths outside one through five`() {
        assertFailsWith<IllegalArgumentException> { LocalGraphOptions(depth = 0) }
        assertFailsWith<IllegalArgumentException> { LocalGraphOptions(depth = 6) }
    }

    @Test
    fun `backlinks maps the pointing notes and their predicates`() {
        val (client, transport) = client(
            """
            {"id":1,"ok":true,"result":{"backlinks":[{"source":{"id":"a","title":"Alpine","kind":"Note",
             "path":"a.md","tags":["draft"]},"predicate":"LINKS"}],"warnings":[]}}
            """.trimIndent(),
        )

        val backlinks = client.backlinks("Boreal")

        assertEquals("""{"id":1,"cmd":"backlinks","note":"Boreal"}""", transport.requests.single())
        assertEquals(
            listOf(Backlink(NoteRef("a", "Alpine", "Note", "a.md", listOf("draft")), "LINKS")),
            backlinks.backlinks,
        )
    }

    @Test
    fun `shared sends both notes and the filters`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"notes":[],"warnings":[]}}""",
        )

        client.shared(left = "Alpine", right = "Boreal", predicate = "LINKS", type = "Note")

        assertEquals(
            """{"id":1,"cmd":"shared","left":"Alpine","right":"Boreal","predicate":"LINKS","type":"Note"}""",
            transport.requests.single(),
        )
    }

    @Test
    fun `a note without a frontmatter id maps to a null id`() {
        val (client, _) = client(
            """{"id":1,"ok":true,"result":{"notes":[{"id":null,"title":"Untitled","kind":"Note",
             "path":"untitled.md","tags":[]}],"warnings":[]}}""".trimIndent(),
        )

        assertEquals(listOf(NoteRef(null, "Untitled", "Note", "untitled.md")), client.list().notes)
    }

    @Test
    fun `warnings are passed through on every payload`() {
        val warning = "Multiple matches for Kotlin"
        val (client, _) = client(
            """{"id":1,"ok":true,"result":{"notes":1,"relationships":0,"warnings":["$warning"]}}""",
            """{"id":2,"ok":true,"result":{"notes":[],"warnings":["$warning"]}}""",
            """{"id":3,"ok":true,"result":{"title":"Alpine","kind":"Note","path":"a.md","source":"",
             "links":[],"warnings":["$warning"]}}""".trimIndent(),
            """{"id":4,"ok":true,"result":{"edges":[],"warnings":["$warning"]}}""",
            """{"id":5,"ok":true,"result":{"backlinks":[],"warnings":["$warning"]}}""",
        )

        assertEquals(listOf(warning), client.check().warnings)
        assertEquals(listOf(warning), client.list().warnings)
        assertEquals(listOf(warning), client.show("Alpine").warnings)
        assertEquals(listOf(warning), client.graph("Alpine").warnings)
        assertEquals(listOf(warning), client.backlinks("Alpine").warnings)
    }

    @Test
    fun `ok false becomes a typed request error and leaves the client usable`() {
        val (client, transport) = client(
            """{"id":1,"ok":false,"error":"Note not found: \"Missing\""}""",
            """{"id":2,"ok":true,"result":{"notes":0,"relationships":0,"warnings":[]}}""",
        )

        val error = assertFailsWith<EngineRequestException> { client.show("Missing") }

        assertEquals(1L, error.requestId)
        assertEquals("show", error.command)
        assertEquals("Note not found: \"Missing\"", error.engineMessage)
        assertEquals("onyx show failed: Note not found: \"Missing\"", error.message)
        assertEquals(CheckResult(0, 0, emptyList()), client.check())
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `ids increase with every request so responses stay attributable`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"notes":0,"relationships":0,"warnings":[]}}""",
            """{"id":2,"ok":true,"result":{"notes":[],"warnings":[]}}""",
        )

        client.check()
        client.list()

        assertTrue(transport.requests[1].startsWith("""{"id":2,"""))

        val stale = FakeTransport("""{"id":9,"ok":true,"result":{"notes":[],"warnings":[]}}""")
        val error = assertFailsWith<EngineTransportException> { OnyxClient(stale).list() }
        assertTrue(error.message!!.contains("id 9"), error.message)
        assertTrue(error.message!!.contains("request 1"), error.message)
    }

    @Test
    fun `a response that is not a JSON object is a transport error`() {
        val (notJson, _) = client("not json at all")
        assertTrue(
            assertFailsWith<EngineTransportException> { notJson.check() }.message!!.contains("not a JSON object"),
        )

        val (notAnObject, _) = client("""[1,2,3]""")
        assertTrue(
            assertFailsWith<EngineTransportException> { notAnObject.check() }.message!!.contains("not a JSON object"),
        )
    }

    @Test
    fun `a result that does not match the protocol is a transport error`() {
        val (client, _) = client("""{"id":1,"ok":true,"result":{"notes":"many"}}""")

        val error = assertFailsWith<EngineTransportException> { client.check() }

        assertTrue(error.message!!.contains("does not match the protocol"), error.message)
    }

    @Test
    fun `a response without a boolean ok is a transport error`() {
        val (client, _) = client("""{"id":1,"result":{"notes":0}}""")

        assertTrue(
            assertFailsWith<EngineTransportException> { client.check() }.message!!.contains("without a boolean"),
        )
    }

    @Test
    fun `a transport failure surfaces as the typed transport error`() {
        val (client, transport) = client()
        val failure = EngineTransportException("onyx serve closed its output without answering, exit code 1")
        transport.failure = failure

        val error = assertFailsWith<EngineTransportException> { client.check() }

        assertEquals(failure, error)
    }

    @Test
    fun `unknown fields in a payload are ignored`() {
        val (client, _) = client(
            """{"id":1,"ok":true,"future":true,"result":{"notes":1,"relationships":1,
             "warnings":[],"generatedBy":"onyx 2"}}""".trimIndent(),
        )

        assertEquals(CheckResult(1, 1, emptyList()), client.check())
    }

    @Test
    fun `close closes the transport and refuses further requests`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"notes":0,"relationships":0,"warnings":[]}}""",
        )

        client.check()
        client.close()
        client.close()

        assertEquals(1, transport.closeCount)
        assertTrue(assertFailsWith<EngineTransportException> { client.check() }.message!!.contains("closed"))
    }

    @Test
    fun `every value of the direction enum uses its lowercase wire name`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"edges":[],"warnings":[]}}""",
            """{"id":2,"ok":true,"result":{"edges":[],"warnings":[]}}""",
            """{"id":3,"ok":true,"result":{"edges":[],"warnings":[]}}""",
        )

        EdgeDirection.entries.forEach { client.graph("Alpine", direction = it) }

        assertEquals(
            listOf("incoming", "outgoing", "both"),
            transport.requests.map { it.substringAfter("\"direction\":\"").substringBefore('"', "") },
        )
        assertFalse(transport.requests[0].contains("null"))
    }
}

class EngineFailureTest {
    @Test
    fun `a rejected request reports the engine reason even when the id is null`() {
        // The engine answers a session that could not open with `id: null` and `ok: false`.
        // Turning that into an id-mismatch error would hide why the vault could not be opened.
        val (client, _) = client(
            """{"id":null,"ok":false,"error":"Notes root does not exist: /x"}""",
        )
        val failure = assertFailsWith<EngineRequestException> { client.check() }
        assertEquals("Notes root does not exist: /x", failure.engineMessage)
    }

    @Test
    fun `a successful request still has to echo the id`() {
        val (client, _) = client("""{"id":999,"ok":true,"result":{"notes":0,"relationships":0,"warnings":[]}}""")
        val failure = assertFailsWith<EngineTransportException> { client.check() }
        assertTrue(failure.message!!.contains("belongs to another request"), failure.message)
    }
}
