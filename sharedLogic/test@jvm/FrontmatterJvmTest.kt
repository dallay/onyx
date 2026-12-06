package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The `frontmatter` field of `show`, as `engine/README.md` documents it: every key of the note's
 * YAML block under its original name, in the order the engine publishes, with the value shape YAML
 * resolved it to.
 *
 * What is pinned here is the decode step: a string must stay a string, a number a number, a boolean
 * a boolean, and a list or a mapping must keep its own shape instead of being flattened to text.
 * The payloads are the engine's own, replayed through a scripted transport, so the client is
 * exercised exactly as it is against `onyx serve`.
 */
class FrontmatterJvmTest {
    @Test
    fun `show decodes a value of every shape without flattening it`() {
        val (client, _) = client(
            """
            {"id":1,"ok":true,"result":{"id":"alpine","title":"Alpine","kind":"Note","path":"a.md",
             "tags":["draft"],"source":"---\ntitle: Alpine\n---\n\nBody.\n","links":[],
             "frontmatter":{"author":"Alguien","draft":true,"meta":{"rank":2,"region":"eu"},
             "published":"2024-01-02","tags":["saas","tool"],"weight":7},"warnings":[]}}
            """.trimIndent(),
        )

        val properties = client.show("Alpine").properties

        assertEquals(
            listOf(
                NoteProperty("author", NotePropertyValue.Text("Alguien")),
                NoteProperty("draft", NotePropertyValue.Bool(true)),
                NoteProperty(
                    "meta",
                    NotePropertyValue.Fields(
                        listOf(
                            NoteProperty("rank", NotePropertyValue.Number("2")),
                            NoteProperty("region", NotePropertyValue.Text("eu")),
                        ),
                    ),
                ),
                NoteProperty("published", NotePropertyValue.Text("2024-01-02")),
                NoteProperty(
                    "tags",
                    NotePropertyValue.Items(
                        listOf(NotePropertyValue.Text("saas"), NotePropertyValue.Text("tool")),
                    ),
                ),
                NoteProperty("weight", NotePropertyValue.Number("7")),
            ),
            properties,
        )
        // The order is the one the engine published: it sorts by key, so the panel is stable.
        assertEquals(properties.map { it.key }.sorted(), properties.map { it.key })
    }

    @Test
    fun `a YAML number and a YAML string that look alike stay different shapes`() {
        val (client, _) = client(
            """
            {"id":1,"ok":true,"result":{"title":"Alpine","kind":"Note","path":"a.md","source":"",
             "links":[],"frontmatter":{"code":"7","n":7,"off":false,"on":"false","ratio":1.5},
             "warnings":[]}}
            """.trimIndent(),
        )

        val byKey = client.show("Alpine").properties.associate { it.key to it.value }

        assertEquals(NotePropertyValue.Text("7"), byKey["code"])
        assertEquals(NotePropertyValue.Number("7"), byKey["n"])
        assertEquals(NotePropertyValue.Bool(false), byKey["off"])
        assertEquals(NotePropertyValue.Text("false"), byKey["on"])
        // An integer does not turn into a decimal, and a decimal keeps its own literal.
        assertEquals("7", byKey.getValue("n").compact)
        assertEquals("1.5", byKey.getValue("ratio").compact)
    }

    @Test
    fun `keys the engine does not model arrive under their original names`() {
        val (client, _) = client(
            """
            {"id":1,"ok":true,"result":{"id":"a","title":"Alpine","kind":"Project","path":"a.md",
             "tags":[],"source":"","links":[],
             "frontmatter":{"id":"a","status":"active","title":"Alpine","type":"Project"},"warnings":[]}}
            """.trimIndent(),
        )

        val keys = client.show("Alpine").properties.map { it.key }

        assertEquals(listOf("id", "status", "title", "type"), keys)
        // `type` is the frontmatter's own name; `kind` is the modeled field, not this one.
        assertFalse("kind" in keys)
    }

    @Test
    fun `a note without frontmatter publishes an empty object and no properties`() {
        val (client, _) = client(
            """
            {"id":1,"ok":true,"result":{"title":"Loose","kind":"Note","path":"loose.md",
             "tags":[],"source":"No block here.\n","links":[],"frontmatter":{},"warnings":[]}}
            """.trimIndent(),
        )

        val shown = client.show("Loose")

        assertTrue(shown.frontmatter.isEmpty())
        assertEquals(emptyList(), shown.properties)
    }

    @Test
    fun `a payload from an engine that predates frontmatter still decodes`() {
        val (client, _) = client(
            """
            {"id":1,"ok":true,"result":{"id":"a","title":"Alpine","kind":"Note","path":"a.md",
             "tags":["draft"],"source":"Older engine.\n","links":["Boreal"],"warnings":[]}}
            """.trimIndent(),
        )

        val shown = client.show("Alpine")

        assertEquals(emptyList(), shown.properties)
        // Nothing else about the payload changed, so an older engine is fully readable.
        assertEquals(NoteRef("a", "Alpine", "Note", "a.md", listOf("draft")), shown.note)
        assertEquals("Older engine.\n", shown.source)
        assertEquals(listOf("Boreal"), shown.links)
    }

    @Test
    fun `set-body answers with the same frontmatter shape as show`() {
        val (client, _) = client(
            """
            {"id":1,"ok":true,"result":{"title":"Alpine","kind":"Note","path":"a.md","tags":[],
             "source":"---\nstatus: active\nweight: 7\n---\n\nSaved.\n","links":[],
             "frontmatter":{"status":"active","weight":7},"warnings":[]}}
            """.trimIndent(),
        )

        val saved = client.setBody("Alpine", "Saved.\n")

        assertEquals(
            listOf(
                NoteProperty("status", NotePropertyValue.Text("active")),
                NoteProperty("weight", NotePropertyValue.Number("7")),
            ),
            saved.properties,
        )
    }

    @Test
    fun `a nested value reads as one compact line`() {
        assertEquals(
            "[saas, tool]",
            NotePropertyValue.Items(
                listOf(NotePropertyValue.Text("saas"), NotePropertyValue.Text("tool")),
            ).compact,
        )
        assertEquals("7", NotePropertyValue.Number("7").compact)
        assertEquals("true", NotePropertyValue.Bool(true).compact)
        assertEquals(
            "{rank: 2, tags: [a, b]}",
            NotePropertyValue.Fields(
                listOf(
                    NoteProperty("rank", NotePropertyValue.Number("2")),
                    NoteProperty(
                        "tags",
                        NotePropertyValue.Items(
                            listOf(NotePropertyValue.Text("a"), NotePropertyValue.Text("b")),
                        ),
                    ),
                ),
            ).compact,
        )
        assertEquals("null", NotePropertyValue.Empty.compact)
    }

    @Test
    fun `only an http or https value is a web address`() {
        assertTrue(NotePropertyValue.Text("https://example.com/onyx").isWebAddress)
        assertTrue(NotePropertyValue.Text("http://example.com").isWebAddress)
        assertTrue(NotePropertyValue.Text("HTTPS://Example.com").isWebAddress)
        assertFalse(NotePropertyValue.Text("example.com").isWebAddress)
        assertFalse(NotePropertyValue.Text("ftp://example.com").isWebAddress)
        assertFalse(NotePropertyValue.Text("onyx://vault/note").isWebAddress)
        assertFalse(NotePropertyValue.Number("1").isWebAddress)
    }

    private fun client(vararg replies: String): Pair<OnyxClient, FrontmatterTransport> {
        val transport = FrontmatterTransport(*replies)
        return OnyxClient(transport) to transport
    }
}

/** Replays the scripted answer lines and keeps the request lines it was handed. */
private class FrontmatterTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()

    override fun exchange(requestLine: String): String {
        requests += requestLine
        check(queued.isNotEmpty()) { "no scripted answer for $requestLine" }
        return queued.removeAt(0)
    }

    override fun close() {}
}
