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
    fun templatesConfigIsDecodedFromProtocol() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"folder":"Templates","date_format":"YYYY-MM-DD","time_format":"HH:mm"}}""",
        )
        val expected = TemplatesConfig()

        assertEquals(expected, client.templatesConfig())
        assertEquals("""{"id":1,"cmd":"templates-config"}""", transport.requests.single())
    }

    @Test
    fun templateListAndReadOperationsMatchProtocol() {
        val config = TemplatesConfig("Journal", "D/M/YYYY", "h:mm")
        val source = "Daily {{date}} — café"
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"folder":"Journal","date_format":"D/M/YYYY","time_format":"h:mm"}}""",
            """{"id":2,"ok":true,"result":{"templates":["Journal/daily.md"]}}""",
            """{"id":3,"ok":true,"result":{"path":"Journal/daily.md","source":"$source"}}""",
        )

        assertEquals(config, client.setTemplatesConfig(config))
        assertEquals(TemplatesResult(listOf("Journal/daily.md")), client.templates())
        assertEquals(TemplateResult("Journal/daily.md", source), client.readTemplate("Journal/daily.md"))
        assertEquals(
            listOf(
                """{"id":1,"cmd":"set-templates-config","folder":"Journal","date_format":"D/M/YYYY","time_format":"h:mm"}""",
                """{"id":2,"cmd":"templates"}""",
                """{"id":3,"cmd":"read-template","path":"Journal/daily.md"}""",
            ),
            transport.requests,
        )
    }

    @Test
    fun dailyNotesConfigAndOpenRequestMatchTheProtocol() {
        val config = DailyNotesConfig(
            folder = "Journal/Daily",
            dateFormat = "DD.MM.YYYY",
            template = "Templates/daily.md",
        )
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"folder":"","date_format":"YYYY-MM-DD","template":null}}""",
            """{"id":2,"ok":true,"result":{"folder":"Journal/Daily","date_format":"DD.MM.YYYY","template":"Templates/daily.md"}}""",
            """{"id":3,"ok":true,"result":{"title":"11.12.2026","kind":"Note","path":"Journal/Daily/11.12.2026.md","source":"Expanded body","links":[],"tags":[]}}""",
        )

        assertEquals(DailyNotesConfig(), client.dailyNotesConfig())
        assertEquals(config, client.setDailyNotesConfig(config))
        assertEquals("Journal/Daily/11.12.2026.md", client.dailyNote("11.12.2026", "Expanded body").path)
        assertEquals(
            listOf(
                """{"id":1,"cmd":"daily-notes-config"}""",
                """{"id":2,"cmd":"set-daily-notes-config","folder":"Journal/Daily","date_format":"DD.MM.YYYY","template":"Templates/daily.md"}""",
                """{"id":3,"cmd":"daily-note","title":"11.12.2026","date_path":"11.12.2026","body":"Expanded body"}""",
            ),
            transport.requests,
        )
    }

    @Test
    fun zkPrefixerConfigSendsTheDocumentedRequestsAndMapsTheSettings() {
        val config = ZkPrefixerConfig(format = "YYYYMMDD-HHmmss", template = "Templates/Zettel.md")
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"format":"YYYYMMDDHHmm","template":null}}""",
            """{"id":2,"ok":true,"result":{"format":"YYYYMMDD-HHmmss","template":"Templates/Zettel.md"}}""",
        )

        assertEquals(ZkPrefixerConfig(), client.zkPrefixerConfig())
        assertEquals(config, client.setZkPrefixerConfig(config))
        assertEquals(
            listOf(
                """{"id":1,"cmd":"zk-prefixer-config"}""",
                """{"id":2,"cmd":"set-zk-prefixer-config","format":"YYYYMMDD-HHmmss","template":"Templates/Zettel.md"}""",
            ),
            transport.requests,
        )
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
    fun `global search decodes typed results and sends the query`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"results":[{"title":"Release plan","path":"Projects/Release plan.md","type":"note","snippets":[{"line":5,"text":"Review the release plan."}]}],"warnings":[]}}""",
        )

        val result = client.globalSearch("tag:saas")

        assertEquals(
            GlobalSearchResult(
                results = listOf(
                    GlobalSearchHit(
                        title = "Release plan",
                        path = "Projects/Release plan.md",
                        type = "note",
                        snippets = listOf(SearchSnippet(line = 5, text = "Review the release plan.")),
                    ),
                ),
                warnings = emptyList(),
            ),
            result,
        )
        assertEquals(
            """{"id":1,"cmd":"global-search","query":"tag:saas"}""",
            transport.requests.single(),
        )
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
    fun `set starred uses the vault command and maps its independent state`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"title":"Starred","kind":"Note","path":"Starred.md","source":"","starred":true}}""",
            """{"id":2,"ok":true,"result":{"title":"Starred","kind":"Note","path":"Starred.md","source":"","starred":false}}""",
        )

        val starred = client.setStarred("Starred.md", true)
        val unstarred = client.setStarred("Starred.md", false)

        assertEquals(true, starred.note.starred)
        assertEquals(false, unstarred.note.starred)
        assertEquals(
            listOf(
                """{"id":1,"cmd":"set-starred","note":"Starred.md","starred":true}""",
                """{"id":2,"cmd":"set-starred","note":"Starred.md","starred":false}""",
            ),
            transport.requests,
        )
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
            """{"id":1,"ok":true,"result":{"nodes":[{"index":0,"id":"path:a.md","note_id":"alpha","path":"a.md","title":"Alpine","kind":"Note","tags":[],"node_type":"note","hop":0,"weight":30.0},{"index":1,"id":"tag:draft","path":"tag:draft","title":"draft","kind":"Tag","tags":["draft"],"node_type":"tag","hop":0,"weight":30.0}],"edges":[{"source":0,"target":1,"predicate":"TAG"}],"warnings":[]}}""",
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
            listOf(
                LocalGraphNodeResult(
                    index = 0,
                    id = "path:a.md",
                    noteId = "alpha",
                    path = "a.md",
                    title = "Alpine",
                    kind = "Note",
                    nodeType = "note",
                    hop = 0,
                    weight = 30f,
                ),
                LocalGraphNodeResult(
                    index = 1,
                    id = "tag:draft",
                    path = "tag:draft",
                    title = "draft",
                    kind = "Tag",
                    tags = listOf("draft"),
                    nodeType = "tag",
                    hop = 0,
                    weight = 30f,
                ),
            ),
            result.nodes,
        )
        assertEquals(listOf(LocalGraphEdgeResult(0, 1, "TAG")), result.edges)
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
    fun `unlinked mentions sends the note and maps source and term`() {
        val (client, transport) = client(
            """
            {"id":1,"ok":true,"result":{"mentions":[{"source":{"id":"a","title":"Alias note",
             "kind":"Note","path":"alias.md","tags":[],"starred":false},"term":"Polaris"}],"warnings":[]}}
            """.trimIndent(),
        )

        val mentions = client.unlinkedMentions("North Star")

        assertEquals(
            """{"id":1,"cmd":"unlinked-mentions","note":"North Star"}""",
            transport.requests.single(),
        )
        assertEquals(
            listOf(UnlinkedMention(NoteRef("a", "Alias note", "Note", "alias.md"), "Polaris")),
            mentions.mentions,
        )
        assertEquals(emptyList(), mentions.warnings)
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
    fun `markdown import sends source and destination and maps imported paths`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"count":2,"imported":["Imported/a.md","Imported/b.md"]}}""",
        )

        val imported = client.importMarkdown("/tmp/source.zip", "Imported")

        assertEquals(2, imported.count)
        assertEquals(listOf("Imported/a.md", "Imported/b.md"), imported.imported)
        assertEquals(
            """{"id":1,"cmd":"import-markdown","source":"/tmp/source.zip","destination":"Imported"}""",
            transport.requests.single(),
        )
    }

    @Test
    fun `create zettel sends prefix and body and maps the generated note`() {
        val (client, transport) = client(
            """{"id":1,"ok":true,"result":{"title":"202601011200-1","kind":"Note","path":"202601011200-1.md","source":"---\ntitle: 202601011200-1\n---\n\nBody.\n","starred":false}}""",
        )

        val created = client.createZettel("202601011200", "Body.\n")

        assertEquals("202601011200-1", created.title)
        assertEquals("202601011200-1.md", created.path)
        assertEquals(
            """{"id":1,"cmd":"create-zettel","prefix":"202601011200","body":"Body.\n"}""",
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
