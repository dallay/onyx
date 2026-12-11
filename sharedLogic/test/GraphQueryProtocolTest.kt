package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals

private class GraphQueryTransport(private val reply: String) : EngineTransport {
    val requests = mutableListOf<String>()

    override fun exchange(requestLine: String): String {
        requests += requestLine
        return reply
    }
}

class GraphQueryProtocolTest {
    @Test
    fun `graph query sends all query modes and maps batch results in order`() {
        val transport = GraphQueryTransport(
            """{"id":1,"ok":true,"result":{"results":[{"matches":["a.md"],"error":null},{"matches":["b.md"],"error":null},{"matches":["c.md"],"error":null},{"matches":["d.md"],"error":null},{"matches":["e.md"],"error":null},{"matches":["f.md"],"error":null},{"matches":[],"error":"regex syntax error"}]}}""",
        )
        val client = OnyxClient(transport)
        val queries = listOf(
            "path:Alpha",
            "tag:Research",
            "line:RIVER",
            "Atlas",
            "/^North/",
            "line:/^blue/",
            "/[/",
        )

        val result = client.graphQuery(queries)

        assertEquals(
            listOf(
                GraphQueryMatch(matches = listOf("a.md")),
                GraphQueryMatch(matches = listOf("b.md")),
                GraphQueryMatch(matches = listOf("c.md")),
                GraphQueryMatch(matches = listOf("d.md")),
                GraphQueryMatch(matches = listOf("e.md")),
                GraphQueryMatch(matches = listOf("f.md")),
                GraphQueryMatch(matches = emptyList(), error = "regex syntax error"),
            ),
            result.results,
        )
        assertEquals(
            """{"id":1,"cmd":"graph-query","queries":["path:Alpha","tag:Research","line:RIVER","Atlas","/^North/","line:/^blue/","/[/"]}""",
            transport.requests.single(),
        )
    }
}