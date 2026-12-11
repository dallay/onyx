package com.dallay.onyx

import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.graphmodel.VaultNodeType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private class WholeVaultReplyTransport(private val reply: String) : EngineTransport {
    override fun exchange(requestLine: String): String = reply
}

class WholeVaultEngineTest {
    @Test
    fun `graph timestamps are parsed into the note model`() {
        val engine = WholeVaultEngine(
            WholeVaultReplyTransport(
                """{"id":1,"ok":true,"result":{"nodes":[{"index":0,"path":"notes/a.md","title":"A","kind":"Note","tags":[],"createdAt":0,"modifiedAt":1765392000123}],"predicates":[],"edges":[],"warnings":[]}}""",
            ),
        )

        val note = engine.graph().toVaultGraph().nodes.single()

        assertEquals(VaultNodeType.Note, note.type)
        assertEquals(0L, note.createdAt)
        assertEquals(1_765_392_000_123L, note.modifiedAt)
    }

    @Test
    fun `older graph payloads without timestamps remain readable`() {
        val engine = WholeVaultEngine(
            WholeVaultReplyTransport(
                """{"id":1,"ok":true,"result":{"nodes":[{"index":0,"path":"notes/old.md","title":"Old","kind":"Note"}],"edges":[]}}""",
            ),
        )

        val note = engine.graph().toVaultGraph().nodes.single()

        assertNull(note.createdAt)
        assertNull(note.modifiedAt)
    }

    @Test
    fun `explicit null filesystem timestamps remain null`() {
        val engine = WholeVaultEngine(
            WholeVaultReplyTransport(
                """{"id":1,"ok":true,"result":{"nodes":[{"index":0,"path":"notes/unavailable.md","title":"Unavailable","kind":"Note","createdAt":null,"modifiedAt":null}],"edges":[]}}""",
            ),
        )

        val note = engine.graph().toVaultGraph().nodes.single()

        assertNull(note.createdAt)
        assertNull(note.modifiedAt)
    }
}